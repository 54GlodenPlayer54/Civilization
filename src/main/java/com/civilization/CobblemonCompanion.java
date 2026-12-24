package com.civilization;

import com.cobblemon.mod.common.CobblemonEntities;
import com.cobblemon.mod.common.api.types.ElementalType;
import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import com.cobblemon.mod.common.pokemon.Pokemon;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Mob;

/**
 * Compatibilidade com o Cobblemon: o Pokémon parceiro de cada morador.
 * Só é carregada (por nome, em {@link Companion#get()}) quando o Cobblemon está instalado.
 */
final class CobblemonCompanion implements Companion {
    private static final Set<String> STRONG = Set.of("fighting", "ground", "rock", "steel");

    // próxima batalha de treino de cada vila (tempo do jogo)
    private final Map<UUID, Long> nextDuel = new HashMap<>();

    CobblemonCompanion() {
        Duels.init();
    }

    @Override
    public boolean present() {
        return true;
    }

    @Override
    public String pickSpecies(Random random, List<String> taken) {
        return Partner.pick(random, taken);
    }

    @Override
    public void spawn(ServerLevel level, VillageData.Village village, int index, BlockPos at) {
        VillageData.Resident resident = village.residents.get(index);
        if (resident.species == null || resident.species.isEmpty()) {
            resident.species = Partner.pick(new Random(level.getRandom().nextLong()), village.residents.stream().map(r -> r.species).toList());
        }

        Pokemon pokemon = Partner.create(level, resident);
        PokemonEntity entity = new PokemonEntity(level, pokemon, CobblemonEntities.POKEMON);
        entity.moveTo(at.getX() + 1.0, at.getY(), at.getZ() + 0.5, 0.0F, 0.0F);
        Mates.own(entity, village);
        resident.pokemonId = entity.getUUID();
        level.addFreshEntity(entity);
    }

    @Override
    public void refresh(ServerLevel level, VillageData.Resident resident) {
        if (level != null && VillageManager.entity(level, resident.pokemonId) instanceof PokemonEntity pk) {
            resident.pkHp = Partner.hp(pk);
            resident.pkMax = Partner.maxHp(pk);
            resident.pkBond = Partner.bond(pk);
            resident.pkLevel = Partner.levelOf(pk);
        }
    }

    private static final com.cobblemon.mod.common.api.pokemon.stats.Stats[] STATS = {
        com.cobblemon.mod.common.api.pokemon.stats.Stats.HP,
        com.cobblemon.mod.common.api.pokemon.stats.Stats.ATTACK,
        com.cobblemon.mod.common.api.pokemon.stats.Stats.DEFENCE,
        com.cobblemon.mod.common.api.pokemon.stats.Stats.SPECIAL_ATTACK,
        com.cobblemon.mod.common.api.pokemon.stats.Stats.SPECIAL_DEFENCE,
        com.cobblemon.mod.common.api.pokemon.stats.Stats.SPEED
    };

    @Override
    public net.minecraft.nbt.CompoundTag details(ServerLevel level, VillageData.Resident resident) {
        Pokemon pokemon = null;
        if (VillageManager.entity(level, resident.pokemonId) instanceof PokemonEntity pk) {
            pokemon = pk.getPokemon();
        } else if (resident.pokemon != null) {
            pokemon = new Pokemon();
            pokemon.loadFromNBT(level.registryAccess(), resident.pokemon);
        }

        if (pokemon == null) {
            return null;
        }

        net.minecraft.nbt.CompoundTag out = new net.minecraft.nbt.CompoundTag();
        out.putString("species", pokemon.getSpecies().getResourceIdentifier().getPath());
        out.putInt("level", pokemon.getLevel());
        out.putInt("hp", pokemon.getCurrentHealth());
        out.putInt("friendship", pokemon.getFriendship());
        out.putString("nature", pokemon.getNature().getDisplayName());
        out.putString("ability", pokemon.getAbility().getDisplayName());
        out.putBoolean("shiny", pokemon.getShiny());
        net.minecraft.nbt.ListTag types = new net.minecraft.nbt.ListTag();
        for (ElementalType type : pokemon.getTypes()) {
            types.add(net.minecraft.nbt.StringTag.valueOf(type.getName()));
        }

        out.put("types", types);
        int[] stats = new int[STATS.length];
        int[] ivs = new int[STATS.length];
        int[] evs = new int[STATS.length];
        for (int i = 0; i < STATS.length; i++) {
            stats[i] = pokemon.getStat(STATS[i]);
            ivs[i] = pokemon.getIvs().getOrDefault(STATS[i]);
            evs[i] = pokemon.getEvs().getOrDefault(STATS[i]);
        }

        out.putIntArray("stats", stats);
        out.putIntArray("ivs", ivs);
        out.putIntArray("evs", evs);
        return out;
    }

    @Override
    public boolean healOne(ServerLevel level, VillageData.Village village) {
        for (VillageData.Resident resident : village.residents) {
            if (VillageManager.entity(level, resident.pokemonId) instanceof PokemonEntity pk && Partner.hurt(pk)) {
                Partner.heal(pk);
                Partner.befriend(pk, 1);
                Partner.save(level, resident, pk);
                Fx.sparkles(level, pk.position().add(0.0, pk.getBbHeight() * 0.5, 0.0));
                Fx.joy(pk);
                return true;
            }
        }

        return false;
    }

    @Override
    public void assist(ServerLevel level, VillageData.Village village, VillageData.Resident resident, Mob body, BlockPos work) {
        PokemonHelp.assist(level, village, resident, body, work);
    }

    @Override
    public boolean healPlayers(ServerLevel level, BlockPos center) {
        return PokemonHelp.healPlayers(level, center);
    }

    @Override
    public boolean fastHelper(Mob helper) {
        if (helper instanceof PokemonEntity pk) {
            for (ElementalType type : pk.getPokemon().getTypes()) {
                if (STRONG.contains(type.getShowdownId())) {
                    return true;
                }
            }
        }

        return false;
    }

    @Override
    public void care(
        MinecraftServer server,
        VillageData villageData,
        VillageData.Village village,
        ServerLevel level,
        ServerPlayer player,
        int n,
        VillageData.Resident resident,
        Mob mob,
        BlockPos pos
    ) {
        if (VillageManager.entity(level, resident.pokemonId) instanceof PokemonEntity pokemonEntity) {
            resident.pkHp = Partner.hp(pokemonEntity);
            resident.pkMax = Partner.maxHp(pokemonEntity);
            resident.pkBond = Partner.bond(pokemonEntity);
            resident.pkLevel = Partner.levelOf(pokemonEntity);
            resident.syncTicks -= 20;
            if (resident.syncTicks <= 0) {
                resident.syncTicks = 200;
                Partner.save(level, resident, pokemonEntity);
                villageData.setDirty();
            }

            boolean busy = ConstructionManager.INSTANCE.busy(server, village, n);
            if (pos != null && resident.healTicks <= 0 && resident.pkHp * 2 < resident.pkMax && !busy) {
                resident.healTicks = 500;
            }

            if (resident.healTicks > 0) {
                resident.healTicks -= 20;
                boolean ok = mob != null && mob.blockPosition().closerThan(pos == null ? mob.blockPosition() : pos, 5.0);
                if (pos == null || ok || resident.healTicks <= 0) {
                    resident.healTicks = 0;
                    if (pos != null) {
                        Partner.heal(pokemonEntity);
                        Partner.befriend(pokemonEntity, 2);
                        Partner.save(level, resident, pokemonEntity);
                        level.playSound(null, pos, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS, 0.8F, 1.2F);
                        Fx.sparkles(level, pokemonEntity.position().add(0.0, pokemonEntity.getBbHeight() * 0.5, 0.0));
                        Fx.joy(pokemonEntity);
                        villageData.setDirty();
                    }
                }
            } else {
                resident.restTicks -= 20;
                if (resident.restTicks <= 0) {
                    resident.restTicks = 200;
                    if (Partner.hurt(pokemonEntity)) {
                        Partner.rest(pokemonEntity, Math.max(1, resident.pkMax / 30));
                    }
                }

                long time = level.getDayTime() % 24000L;
                boolean ok = time >= 12700L && time < 23300L;
                resident.trainTicks -= 20;
                int count = pos != null ? 30 : 60;
                if (resident.trainTicks <= 0 && mob != null && !busy && !ok && resident.hunger >= 7 && resident.pkHp * 100 >= resident.pkMax * count) {
                    resident.trainTicks = (pos != null ? 900 : 1800) * (resident.job == Job.NONE ? 1 : 2);
                    boolean train = Partner.train(pokemonEntity, Config.POKEMON_LEVEL_CAP.get(), Config.TRAINING_SPEED.get());
                    mob.swing(InteractionHand.MAIN_HAND);
                    // treino: um golpe no ar, com a animação e o som da espécie
                    Fx.animate(pokemonEntity, level.getRandom().nextBoolean() ? "physical" : "special", "cry");
                    Fx.murmur(pokemonEntity);
                    net.minecraft.world.phys.Vec3 front = net.minecraft.world.phys.Vec3.directionFromRotation(0.0F, pokemonEntity.yBodyRot).scale(pokemonEntity.getBbWidth() + 0.6);
                    Fx.particle(level, "impact_" + pokemonEntity.getPokemon().getPrimaryType().getShowdownId(), pokemonEntity.position().add(front.x, pokemonEntity.getBbHeight() * 0.6, front.z));
                    if (train) {
                        Fx.particle(pokemonEntity, "statup_actor");
                        Fx.cry(pokemonEntity);
                    }
                    MutableComponent translatable = Component.translatable("cobblemon.species." + resident.species + ".name");
                    if (train && Partner.levelOf(pokemonEntity) % 5 == 0 && player != null) {
                        VillageManager.say(player, resident, Lang.tr("say.pokemon_level", translatable, Partner.levelOf(pokemonEntity)));
                    }

                    String evolve = Partner.evolve(pokemonEntity, () -> {
                        Partner.save(level, resident, pokemonEntity);
                        villageData.setDirty();
                    });
                    if (evolve != null && player != null) {
                        VillageManager.say(player, resident, Lang.tr("say.pokemon_evolved", translatable, Component.translatable("cobblemon.species." + evolve + ".name")));
                    }

                    Partner.save(level, resident, pokemonEntity);
                    villageData.setDirty();
                }
            }
        }
    }

    // time, batalhas e brincadeiras

    @Override
    public void tick(MinecraftServer server) {
        Bonding.tick(server);
        Duels.tick(server);
        if (server.getTickCount() % 10 == 0) {
            for (VillageData.Village village : VillageData.get(server).villages) {
                ServerLevel level = server.getLevel(village.dimension);
                if (level != null) {
                    village.residents.forEach(r -> Bonding.mingle(level, r, level.getGameTime() / 10L * 10L));
                }
            }
        }
    }

    @Override
    public boolean watch(ServerPlayer player, net.minecraft.world.entity.Entity target) {
        return target == null ? Duels.watchNearest(player) : Duels.watch(player, target);
    }

    @Override
    public boolean allowed(net.minecraft.world.entity.Entity entity) {
        return Duels.allowed(entity);
    }

    @Override
    public boolean resting(VillageData.Resident resident) {
        long left = resident.leadRest - Life.now();
        return Duels.fighting(resident) || left > 0L && left <= Mates.REST;
    }

    // livre para brincar, assistir ou batalhar
    static boolean can(ServerLevel level, VillageData.Village village, int i, VillageData.Resident res, ResidentEntity body) {
        return body.isAlive() && !Sleep.asleep(body) && !Life.busy(res) && res.scene == null && !Life.still(res) && !Psycho.busy(res) && !Romance.busy(res)
            && res.guardTarget == null && res.escortOf == null && !res.scared && !res.wounded && res.hunger > 4 && !res.exposed && !Errands.active(res)
            && !body.isPassenger() && !Prison.jailed(village, res) && !Invasions.INSTANCE.active(village) && !Sleep.bedtime(level, village, res)
            && !ConstructionManager.INSTANCE.busy(level.getServer(), village, i);
    }

    private static ResidentEntity body(ServerLevel level, VillageData.Resident res) {
        return VillageManager.entity(level, res.entityId) instanceof ResidentEntity body ? body : null;
    }

    private static boolean strong(VillageData.Resident res) {
        return !res.child() && res.pkMax > 0 && res.pkHp * 10 >= res.pkMax * 4;
    }

    @Override
    public void second(MinecraftServer server, VillageData data, VillageData.Village village, ServerLevel level) {
        long now = level.getGameTime();
        for (int i = 0; i < village.residents.size(); i++) {
            VillageData.Resident res = village.residents.get(i);
            ResidentEntity body = body(level, res);
            if (body == null) {
                continue;
            }

            if (res.petNext == 0L) {
                // mundo recém-aberto: espalha as primeiras atividades
                res.petNext = now + 200 + level.getRandom().nextInt(2400);
                res.outNext = now + 400 + level.getRandom().nextInt(3600);
                res.huntNext = now + 400 + level.getRandom().nextInt(1200 * Config.NPC_CAPTURE_MINUTES.get());
            }

            Mates.second(server, data, village, level, i, res, body);
            if (!Mates.watched(level, body, 56.0) || !can(level, village, i, res, body)) {
                continue;
            }

            this.live(level, village, res, body, now);
        }

        this.duel(level, village, now);
    }

    // um segundo livre de um morador: solta o time, brinca ou vai atrás de um selvagem
    private void live(ServerLevel level, VillageData.Village village, VillageData.Resident res, ResidentEntity body, long now) {
        if (now >= res.huntNext && Config.NPC_CAPTURES.get() && strong(res) && Duels.room(village)) {
            boolean full = res.team.size() + 1 >= Config.NPC_TEAM_MAX.get();
            PokemonEntity wild = Duels.wild(level, res, body, 28.0);
            if (wild == null) {
                res.huntNext = now + 200 + level.getRandom().nextInt(200);
            } else {
                // o time cresce mais devagar conforme enche
                double minutes = Config.NPC_CAPTURE_MINUTES.get() * (1.0 + 0.25 * res.team.size()) * (0.5 + level.getRandom().nextDouble());
                res.huntNext = now + (long)(1200.0 * minutes);
                if (Duels.hunt(level, village, res, wild, !full)) {
                    return;
                }
            }
        }

        if (now >= res.outNext && !res.team.isEmpty()) {
            res.outNext = now + 20L * (240 + level.getRandom().nextInt(300));
            if (res.outUntil < now && Mates.release(level, village, res, body, Mates.roll(level, res)) > 0) {
                return;
            }
        }

        if (now >= res.petNext && res.zoneSpot == null) {
            res.petNext = now + 600L;
            int roll = level.getRandom().nextInt(10);
            boolean lively = res.child() || res.personality == Personality.PLAYFUL;
            Bonding.Kind kind = roll < (lively ? 2 : 5) ? Bonding.Kind.PET : (roll < 7 ? Bonding.Kind.FETCH : (roll < 9 ? Bonding.Kind.CHASE : Bonding.Kind.DANCE));
            Bonding.start(level, village, res, body, kind);
        }
    }

    // de vez em quando dois moradores livres e perto um do outro batalham
    private void duel(ServerLevel level, VillageData.Village village, long now) {
        if (!Config.NPC_BATTLES.get() || now % 60 >= 20) {
            return;
        }

        long gap = 1200L * Config.NPC_BATTLE_MINUTES.get();
        long next = this.nextDuel.computeIfAbsent(village.id, k -> now + gap / 3 + level.getRandom().nextInt((int)gap));
        if (now < next && next - now <= gap * 2 || !Duels.room(village)) {
            return;
        }

        List<Integer> ready = new java.util.ArrayList<>();
        for (int i = 0; i < village.residents.size(); i++) {
            VillageData.Resident res = village.residents.get(i);
            ResidentEntity body = body(level, res);
            if (body != null && strong(res) && !this.resting(res) && Mates.watched(level, body, 56.0) && can(level, village, i, res, body)) {
                ready.add(i);
            }
        }

        java.util.Collections.shuffle(ready, new Random(level.getRandom().nextLong()));
        for (int i : ready) {
            for (int j : ready) {
                VillageData.Resident a = village.residents.get(i);
                VillageData.Resident b = village.residents.get(j);
                if (i != j && body(level, a).distanceToSqr(body(level, b)) < 32.0 * 32.0 && Duels.challenge(level, village, a, b, size(level))) {
                    this.nextDuel.put(village.id, now + gap / 2 + level.getRandom().nextInt((int)gap));
                    return;
                }
            }
        }

        this.nextDuel.put(village.id, now + 300L);
    }

    @Override
    public boolean order(ServerLevel level, VillageData.Village village, List<Integer> near, String action) {
        for (int i : near) {
            VillageData.Resident res = village.residents.get(i);
            ResidentEntity body = body(level, res);
            boolean done = switch (action) {
                case "release" -> !res.team.isEmpty() && Mates.release(level, village, res, body, Mates.roll(level, res)) > 0;
                case "recall" -> {
                    boolean any = res.team.stream().anyMatch(m -> m.entity != null);
                    Mates.recall(level, res, body, true);
                    yield any;
                }
                case "catch" -> {
                    PokemonEntity wild = res.child() || res.team.size() + 1 >= Config.NPC_TEAM_MAX.get() ? null : Duels.wild(level, res, body, 40.0);
                    yield wild != null && Duels.hunt(level, village, res, wild, true);
                }
                case "battle" -> {
                    for (int j : near) {
                        if (j != i && Duels.challenge(level, village, res, village.residents.get(j), 6)) {
                            yield true;
                        }
                    }

                    yield false;
                }
                case "pet" -> Bonding.start(level, village, res, body, Bonding.Kind.PET);
                case "fetch" -> Bonding.start(level, village, res, body, Bonding.Kind.FETCH);
                case "run" -> Bonding.start(level, village, res, body, Bonding.Kind.CHASE);
                default -> Bonding.start(level, village, res, body, Bonding.Kind.DANCE);
            };
            if (done) {
                return true;
            }
        }

        return false;
    }

    // regra da batalha: um contra um, três contra três ou time completo
    static int size(ServerLevel level) {
        int roll = level.getRandom().nextInt(10);
        return roll < 4 ? 1 : (roll < 8 ? 3 : 6);
    }
}
