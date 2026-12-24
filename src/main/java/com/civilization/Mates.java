package com.civilization;

import com.cobblemon.mod.common.CobblemonSounds;
import com.cobblemon.mod.common.api.pokemon.PokemonProperties;
import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import com.cobblemon.mod.common.pokemon.Pokemon;
import java.util.List;
import java.util.UUID;
import kotlin.Unit;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.Vec3;

/**
 * O time de cada morador (só com Cobblemon). O parceiro principal anda sempre com ele; os outros, que ele captura
 * (ver Duels), ficam nas Poké Balls e de vez em quando ele solta 1, 2, 3 ou o time inteiro pra passear, com a
 * animação de verdade da Poké Ball.
 */
final class Mates {
    // um desmaiado fica este tempo descansando na bola
    static final long REST = 20L * 180L;
    private static final double FAR = 24.0;
    private static final double LOST = 40.0;

    private Mates() {
    }

    static MutableComponent name(String species) {
        return Component.translatable("cobblemon.species." + species + ".name");
    }

    static Pokemon load(ServerLevel level, CompoundTag data) {
        Pokemon pokemon = new Pokemon();
        pokemon.loadFromNBT(level.registryAccess(), data);
        PokemonProperties.Companion.parse("uncatchable=true").apply(pokemon);
        return pokemon;
    }

    static void save(ServerLevel level, VillageData.Mate mate, Pokemon pokemon) {
        mate.species = pokemon.getSpecies().getResourceIdentifier().getPath();
        mate.pokemon = pokemon.saveToNBT(level.registryAccess(), new CompoundTag());
        mate.level = pokemon.getLevel();
        mate.hp = pokemon.getCurrentHealth();
        mate.max = Math.max(1, pokemon.getMaxHealth());
        mate.bond = pokemon.getFriendship();
    }

    static PokemonEntity entity(ServerLevel level, UUID id) {
        return VillageManager.entity(level, id) instanceof PokemonEntity pk && pk.isAlive() ? pk : null;
    }

    static PokemonEntity lead(ServerLevel level, VillageData.Resident res) {
        return entity(level, res.pokemonId);
    }

    // marca um Pokémon de morador: não é selvagem para ninguém, não morre nem some
    static void own(PokemonEntity entity, VillageData.Village village) {
        entity.getEntityData().set(PokemonEntity.getUNBATTLEABLE(), true);
        entity.setInvulnerable(true);
        entity.setPersistenceRequired();
        entity.setCountsTowardsSpawnCap(false);
        Walking.calm(entity, 0.3);
        entity.getPersistentData().putString("civilization_morador", village.id.toString());
    }

    static int out(VillageData.Village village) {
        int n = 0;
        for (VillageData.Resident r : village.residents) {
            for (VillageData.Mate m : r.team) {
                if (m.entity != null) {
                    n++;
                }
            }
        }

        return n;
    }

    // soltar e guardar

    /** Solta até {@code count} Pokémon do time. Devolve quantos saíram. */
    static int release(ServerLevel level, VillageData.Village village, VillageData.Resident res, ResidentEntity body, int count) {
        long now = level.getGameTime();
        int done = 0;
        for (VillageData.Mate mate : res.team) {
            if (done >= count || out(village) >= Config.NPC_POKEMON_OUT.get()) {
                break;
            }

            if (mate.entity != null || now < mate.restUntil && mate.restUntil - now <= REST) {
                continue;
            }

            double turn = Math.toRadians(body.getYRot()) + (done - 1) * 0.9;
            BlockPos near = Playtime.ground(level, BlockPos.containing(body.getX() - Math.sin(turn) * 2.6, body.getY(), body.getZ() + Math.cos(turn) * 2.6));
            if (near == null) {
                near = body.blockPosition();
            }

            Pokemon pokemon = load(level, mate.pokemon);
            pokemon.setCurrentHealth(Math.max(1, pokemon.getCurrentHealth()));
            pokemon.sendOutWithAnimation(body, level, Vec3.atBottomCenterOf(near), null, true, null, entity -> {
                own(entity, village);
                mate.entity = entity.getUUID();
                mate.gone = 0;
                return Unit.INSTANCE;
            });
            done++;
        }

        if (done > 0) {
            body.swing(InteractionHand.MAIN_HAND, true);
            level.playSound(null, body.blockPosition(), CobblemonSounds.POKE_BALL_THROW, SoundSource.NEUTRAL, 0.6F, 1.0F);
            if (done == 1) {
                String species = res.team.stream().filter(m -> m.entity != null).reduce((a, b) -> b).map(m -> m.species).orElse("");
                Speech.around(body, Lang.tr("say.release_one", name(species)), "item:cobblemon:poke_ball", Speech.Style.SPEECH, 0);
            } else {
                Speech.around(body, Lang.tr(done >= res.team.size() ? "say.release_team" : "say.release_many"), "item:cobblemon:poke_ball", Speech.Style.SPEECH, 0);
            }

            res.outUntil = now + 20L * (90 + level.getRandom().nextInt(150));
        }

        return done;
    }

    // o parceiro volta pro lado do dono depois de uma batalha, saindo da Poké Ball
    static void sendLead(ServerLevel level, VillageData.Village village, VillageData.Resident res, ResidentEntity body) {
        if (res.pokemon == null) {
            return;
        }

        BlockPos near = Playtime.ground(level, body.blockPosition().offset(level.getRandom().nextInt(3) - 1, 0, level.getRandom().nextBoolean() ? 2 : -2));
        load(level, res.pokemon).sendOutWithAnimation(body, level, Vec3.atBottomCenterOf(near == null ? body.blockPosition() : near), null, true, null, entity -> {
            own(entity, village);
            res.pokemonId = entity.getUUID();
            res.gonePokemon = 0;
            return Unit.INSTANCE;
        });
        body.swing(InteractionHand.MAIN_HAND, true);
        level.playSound(null, body.blockPosition(), CobblemonSounds.POKE_BALL_THROW, SoundSource.NEUTRAL, 0.5F, 1.0F);
    }

    // guarda na bola os que estão soltos, com o raio vermelho
    static void recall(ServerLevel level, VillageData.Resident res, ResidentEntity body, boolean speak) {
        boolean any = false;
        for (VillageData.Mate mate : res.team) {
            PokemonEntity pk = entity(level, mate.entity);
            if (pk != null) {
                save(level, mate, pk.getPokemon());
                beam(pk, body);
                any = true;
            }

            mate.entity = null;
        }

        res.outUntil = 0L;
        if (any && speak && body != null) {
            body.swing(InteractionHand.MAIN_HAND, true);
            Speech.say(body, Lang.tr("say.recall_" + (1 + level.getRandom().nextInt(2))));
        }
    }

    // o raio da Poké Ball puxando o Pokémon pra mão de quem guarda
    static void beam(PokemonEntity pk, ResidentEntity body) {
        Walking.stop(pk);
        if (body == null || pk.distanceToSqr(body) > FAR * FAR * 2) {
            pk.discard();
            return;
        }

        pk.level().playSound(null, pk.blockPosition(), CobblemonSounds.POKE_BALL_RECALL, SoundSource.NEUTRAL, 0.6F, 1.0F);
        pk.setPhasingTargetId(body.getId());
        pk.setBeamMode(3);
        pk.setNoGravity(true);
        pk.setDeltaMovement(Vec3.ZERO);
        pk.after(1.5F, () -> {
            pk.discard();
            return Unit.INSTANCE;
        });
    }

    // cada segundo

    static void second(MinecraftServer server, VillageData data, VillageData.Village village, ServerLevel level, int i, VillageData.Resident res, ResidentEntity body) {
        long now = level.getGameTime();
        if (res.team.isEmpty()) {
            return;
        }

        boolean loose = false;
        for (VillageData.Mate mate : res.team) {
            if (mate.hp < mate.max && mate.entity == null && now % 200 < 20) {
                // descansando na bola
                mate.hp = Math.min(mate.max, mate.hp + Math.max(1, mate.max / 25));
                Pokemon p = load(level, mate.pokemon);
                p.setCurrentHealth(mate.hp);
                save(level, mate, p);
                data.setDirty();
            }

            if (mate.entity == null) {
                continue;
            }

            PokemonEntity pk = entity(level, mate.entity);
            mate.gone = pk == null ? mate.gone + 1 : 0;
            if (mate.gone >= 4) {
                // ficou num pedaço do mundo que não está carregado: conta como guardado
                mate.entity = null;
                continue;
            }

            loose = true;
            if (pk != null && pk.getBeamMode() == 0) {
                if (pk.distanceToSqr(body) > LOST * LOST) {
                    // ficou pra trás: volta pra Poké Ball
                    save(level, mate, pk.getPokemon());
                    beam(pk, body);
                    mate.entity = null;
                    data.setDirty();
                    continue;
                }

                follow(level, pk, body);
            }
        }

        if (!loose) {
            return;
        }

        boolean trouble = res.scared || res.wounded || Invasions.INSTANCE.active(village) || Prison.jailed(village, res) || Sleep.bedtime(level, village, res) || Sleep.asleep(body);
        if (trouble || now >= res.outUntil) {
            recall(level, res, body, !trouble);
            data.setDirty();
        }
    }

    private static void follow(ServerLevel level, PokemonEntity pk, ResidentEntity body) {
        Walking.calm(pk, 0.3);
        double dist = pk.distanceToSqr(body);
        if (dist > 25.0) {
            Walking.go(pk, body.blockPosition(), null);
        } else if (level.getRandom().nextInt(6) == 0) {
            // passeia em volta do dono
            BlockPos spot = Playtime.ground(level, body.blockPosition().offset(level.getRandom().nextInt(9) - 4, 0, level.getRandom().nextInt(9) - 4));
            if (spot != null && spot.distManhattan(pk.blockPosition()) > 1) {
                Walking.go(pk, spot, null);
            }
        } else if (level.getRandom().nextInt(40) == 0) {
            Fx.murmur(pk);
        }
    }

    // quantos soltar desta vez: 1, 2, 3 ou o time inteiro
    static int roll(ServerLevel level, VillageData.Resident res) {
        int roll = level.getRandom().nextInt(10);
        return roll < 4 ? 1 : (roll < 6 ? 2 : (roll < 8 ? 3 : 6));
    }

    static boolean watched(ServerLevel level, Mob body, double range) {
        for (ServerPlayer p : level.players()) {
            if (!p.isSpectator() && p.distanceToSqr(body) <= range * range) {
                return true;
            }
        }

        return false;
    }

    // todos os Pokémon do morador que estão no mundo, o parceiro primeiro
    static List<PokemonEntity> loose(ServerLevel level, VillageData.Resident res) {
        List<PokemonEntity> out = new java.util.ArrayList<>();
        PokemonEntity lead = lead(level, res);
        if (lead != null) {
            out.add(lead);
        }

        for (VillageData.Mate m : res.team) {
            PokemonEntity pk = entity(level, m.entity);
            if (pk != null && pk.getBeamMode() == 0) {
                out.add(pk);
            }
        }

        return out;
    }
}
