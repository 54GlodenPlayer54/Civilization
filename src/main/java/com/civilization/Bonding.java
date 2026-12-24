package com.civilization;

import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

/**
 * O carinho entre o morador e os Pokémon dele (só com Cobblemon): faz carinho, joga bolinha pra ele buscar, corre em
 * volta e dança com ele. Cada brincadeira aumenta a amizade. Enquanto os donos conversam, os Pokémon também "conversam".
 */
final class Bonding {
    enum Kind {
        PET,
        FETCH,
        CHASE,
        DANCE
    }

    private static final int GIVE_UP = 20 * 14;
    private static final List<Moment> MOMENTS = new ArrayList<>();

    /** Uma brincadeira em andamento. {@code step} conta as fases; {@code since} é quando a fase começou. */
    private static final class Moment {
        final ServerLevel level;
        final VillageData.Village village;
        final VillageData.Resident res;
        final PokemonEntity pk;
        final Kind kind;
        int step;
        long since;
        int rounds;
        ItemEntity toy;

        Moment(ServerLevel level, VillageData.Village village, VillageData.Resident res, PokemonEntity pk, Kind kind) {
            this.level = level;
            this.village = village;
            this.res = res;
            this.pk = pk;
            this.kind = kind;
            this.since = level.getGameTime();
        }

        void next(long now) {
            this.step++;
            this.since = now;
        }
    }

    private Bonding() {
    }

    static boolean start(ServerLevel level, VillageData.Village village, VillageData.Resident res, ResidentEntity body, Kind kind) {
        List<PokemonEntity> around = Mates.loose(level, res);
        around.removeIf(p -> p.isBattling() || p.getBeamMode() != 0 || p.distanceToSqr(body) > 144.0);
        if (around.isEmpty() || Life.busy(res)) {
            return false;
        }

        PokemonEntity pk = around.get(level.getRandom().nextInt(around.size()));
        res.busyUntil = level.getGameTime() + 40L;
        res.pkTask = null;
        Walking.stop(body);
        MOMENTS.add(new Moment(level, village, res, pk, kind));
        return true;
    }

    static void tick(net.minecraft.server.MinecraftServer server) {
        MOMENTS.removeIf(m -> m.level.getServer() != server);
        MOMENTS.removeIf(m -> {
            long now = m.level.getGameTime();
            boolean go = m.village.residents.contains(m.res) && !m.res.scared && !m.res.wounded && !Life.talking(m.res) && m.res.guardTarget == null
                && !Invasions.INSTANCE.active(m.village) && m.pk.isAlive() && !m.pk.isBattling() && m.pk.getBeamMode() == 0
                && VillageManager.entity(m.level, m.res.entityId) instanceof ResidentEntity body && body.isAlive() && !Sleep.asleep(body)
                && body.distanceToSqr(m.pk) < 24.0 * 24.0 && step(m, body, now);
            if (!go) {
                m.res.busyUntil = 0L;
                m.res.poseUntil = Math.min(m.res.poseUntil, now + 10L);
                m.res.petNext = now + 20L * (100 + m.level.getRandom().nextInt(200));
                if (m.toy != null) {
                    m.toy.discard();
                }
            }

            return !go;
        });
    }

    private static boolean step(Moment m, ResidentEntity body, long now) {
        m.res.busyUntil = now + 40L;
        if (now - m.since > GIVE_UP) {
            return false;
        }

        return switch (m.kind) {
            case PET -> pet(m, body, now);
            case FETCH -> fetch(m, body, now);
            case CHASE -> chase(m, body, now);
            case DANCE -> dance(m, body, now);
        };
    }

    private static void still(PokemonEntity pk) {
        Walking.stop(pk);
        pk.getNavigation().stop();
        pk.setDeltaMovement(0.0, pk.getDeltaMovement().y, 0.0);
    }

    // chega perto: true quando já dá pra alcançar o Pokémon
    private static boolean reach(ResidentEntity body, PokemonEntity pk, long now) {
        double want = 1.15 + pk.getBbWidth() / 2.0;
        still(pk);
        pk.getLookControl().setLookAt(body, 30.0F, 30.0F);
        if (Math.sqrt(body.distanceToSqr(pk)) <= want + 0.35) {
            Walking.stop(body);
            return true;
        }

        if (now % 10 == 0) {
            Walking.go(body, pk.blockPosition(), null);
        }

        return false;
    }

    // carinho

    private static boolean pet(Moment m, ResidentEntity body, long now) {
        if (m.step == 0) {
            if (reach(body, m.pk, now)) {
                m.next(now);
                Life.pose(m.res, ResidentEntity.PETTING, 84, m.pk);
                if (m.level.getRandom().nextInt(3) == 0) {
                    Speech.draw(body, "heart");
                } else {
                    Speech.say(body, Lang.tr("say.pet_" + (1 + m.level.getRandom().nextInt(5)), Mates.name(species(m.pk))));
                }
            }

            return true;
        }

        still(m.pk);
        m.pk.getLookControl().setLookAt(body, 30.0F, 30.0F);
        long t = now - m.since;
        if (t == 18) {
            Fx.joy(m.pk);
            Speech.draw(m.pk, "heart");
        } else if (t > 18 && t % 16 == 0) {
            m.level.sendParticles(ParticleTypes.HEART, m.pk.getX(), m.pk.getY() + m.pk.getBbHeight() + 0.2, m.pk.getZ(), 1, 0.3, 0.1, 0.3, 0.0);
        } else if (t == 60) {
            Fx.murmur(m.pk);
            Fx.hop(m.pk);
        }

        if (t >= 84) {
            Partner.befriend(m.pk, 2);
            return false;
        }

        return true;
    }

    // buscar a bolinha

    private static boolean fetch(Moment m, ResidentEntity body, long now) {
        long t = now - m.since;
        switch (m.step) {
            case 0 -> {
                if (reach(body, m.pk, now)) {
                    Speech.around(body, Lang.tr("say.fetch"), "ball", Speech.Style.SPEECH, 0);
                    Life.pose(m.res, ResidentEntity.IDLE, 24, m.pk);
                    m.next(now);
                }
            }
            case 1 -> {
                still(m.pk);
                if (t == 22) {
                    // joga a bolinha: ninguém pega do chão e ela some no fim da brincadeira
                    double turn = Math.toRadians(body.getYHeadRot() + (m.level.getRandom().nextFloat() - 0.5) * 90.0);
                    m.toy = new ItemEntity(m.level, body.getX(), body.getEyeY() - 0.2, body.getZ(), new ItemStack(Items.SLIME_BALL),
                        -Math.sin(turn) * 0.42, 0.34, Math.cos(turn) * 0.42);
                    m.toy.setNeverPickUp();
                    m.toy.lifespan = 500;
                    m.level.addFreshEntity(m.toy);
                    body.swing(InteractionHand.MAIN_HAND, true);
                    body.playSound(SoundEvents.SNOWBALL_THROW, 0.5F, 0.8F);
                    Fx.cry(m.pk);
                    m.next(now);
                }
            }
            case 2 -> {
                if (m.toy == null || !m.toy.isAlive()) {
                    return false;
                }

                Walking.calm(m.pk, 0.36);
                Life.pose(m.res, m.rounds > 0 ? ResidentEntity.CLAPPING : ResidentEntity.IDLE, 5, m.toy);
                if (t > 10 && m.pk.distanceToSqr(m.toy) < 1.6 + m.pk.getBbWidth() * m.pk.getBbWidth()) {
                    m.toy.setNoGravity(true);
                    Fx.murmur(m.pk);
                    m.next(now);
                } else if (t > 6 && t % 8 == 0) {
                    Walking.go(m.pk, m.toy.blockPosition(), null);
                }
            }
            case 3 -> {
                if (m.toy == null || !m.toy.isAlive()) {
                    return false;
                }

                // traz na boca
                Vec3 look = Vec3.directionFromRotation(0.0F, m.pk.yBodyRot).scale(m.pk.getBbWidth() / 2.0 + 0.15);
                m.toy.setPos(m.pk.getX() + look.x, m.pk.getY() + m.pk.getBbHeight() * 0.6, m.pk.getZ() + look.z);
                m.toy.setDeltaMovement(Vec3.ZERO);
                Life.pose(m.res, ResidentEntity.CLAPPING, 5, m.pk);
                if (Math.sqrt(m.pk.distanceToSqr(body)) < 1.7 + m.pk.getBbWidth() / 2.0) {
                    m.toy.discard();
                    m.toy = null;
                    Fx.joy(m.pk);
                    Partner.befriend(m.pk, 1);
                    m.rounds++;
                    Life.pose(m.res, ResidentEntity.PETTING, 34, m.pk);
                    Speech.draw(body, m.rounds > 1 ? "heart" : "star");
                    m.next(now);
                } else if (t % 8 == 0) {
                    Walking.go(m.pk, body.blockPosition(), null);
                }
            }
            default -> {
                still(m.pk);
                if (t >= 38) {
                    if (m.rounds >= 3) {
                        return false;
                    }

                    m.step = 1;
                    m.since = now;
                }
            }
        }

        return true;
    }

    // correr em volta

    private static boolean chase(Moment m, ResidentEntity body, long now) {
        long t = now - m.since;
        if (t == 1) {
            Speech.draw(body, "laugh");
            Fx.cry(m.pk);
        }

        if (t >= 200) {
            Fx.joy(m.pk);
            Speech.draw(m.pk, "heart");
            Partner.befriend(m.pk, 2);
            return false;
        }

        Walking.calm(m.pk, 0.38);
        Life.pose(m.res, t % 80 < 40 ? ResidentEntity.LAUGHING : ResidentEntity.CLAPPING, 5, m.pk);
        if (t % 14 == 0) {
            // dá voltas em torno do dono
            double turn = t / 14.0 * 1.1;
            BlockPos spot = Playtime.ground(m.level, BlockPos.containing(body.getX() + Math.cos(turn) * 3.2, body.getY(), body.getZ() + Math.sin(turn) * 3.2));
            if (spot != null) {
                Walking.go(m.pk, spot, null);
            }
        }

        if (t % 45 == 20) {
            Fx.hop(m.pk);
            Speech.draw(m.pk, m.level.getRandom().nextBoolean() ? "note" : "laugh");
            Fx.murmur(m.pk);
        }

        return true;
    }

    // dançar

    private static final int[] TUNE = {0, 4, 7, 12, 7, 4, 5, 9, 12, 9, 7, 4};

    private static boolean dance(Moment m, ResidentEntity body, long now) {
        if (m.step == 0) {
            if (reach(body, m.pk, now)) {
                Speech.draw(body, "note");
                m.next(now);
            }

            return true;
        }

        long t = now - m.since;
        if (t >= 144) {
            Fx.joy(m.pk);
            Partner.befriend(m.pk, 2);
            Life.pose(m.res, ResidentEntity.CHEERING, 30, m.pk);
            return false;
        }

        Life.pose(m.res, ResidentEntity.DANCING, 5, m.pk);
        for (PokemonEntity pk : Mates.loose(m.level, m.res)) {
            if (pk.distanceToSqr(body) < 49.0) {
                still(pk);
                pk.getLookControl().setLookAt(body, 30.0F, 30.0F);
                if ((t + pk.getId() % 2 * 6) % 12 == 0) {
                    Fx.hop(pk);
                }

                if (t % 48 == 30) {
                    Fx.cry(pk);
                    Speech.draw(pk, "note");
                }
            }
        }

        if (t % 6 == 0) {
            int note = TUNE[(int)(t / 6 % TUNE.length)];
            m.level.playSound(null, body.blockPosition(), SoundEvents.NOTE_BLOCK_FLUTE.value(), SoundSource.NEUTRAL, 0.35F, (float)Math.pow(2.0, (note - 6) / 12.0));
            m.level.sendParticles(ParticleTypes.NOTE, body.getX(), body.getEyeY() + 0.7, body.getZ(), 0, note / 24.0, 0.0, 0.0, 1.0);
        }

        return true;
    }

    // Pokémon com Pokémon

    private static final String[] CHAT = {"heart", "note", "paw", "smile", "laugh", "dots", "star", "question"};

    // enquanto os donos conversam, os parceiros se olham, pulam, gritam baixinho e trocam desenhos
    static void mingle(ServerLevel level, VillageData.Resident res, long now) {
        if (res.scene == null || res.scene.a != res || now % 50 != 0) {
            return;
        }

        PokemonEntity a = Mates.lead(level, res.scene.a);
        PokemonEntity b = Mates.lead(level, res.scene.b);
        if (a == null || b == null || a.distanceToSqr(b) > 100.0) {
            return;
        }

        PokemonEntity talks = now / 50 % 2 == 0 ? a : b;
        PokemonEntity hears = talks == a ? b : a;
        if (a.distanceToSqr(b) > 9.0) {
            Walking.go(talks, hears.blockPosition(), null);
        }

        talks.getLookControl().setLookAt(hears, 40.0F, 40.0F);
        hears.getLookControl().setLookAt(talks, 40.0F, 40.0F);
        Speech.draw(talks, res.scene.quarrel ? "anger" : CHAT[level.getRandom().nextInt(CHAT.length)]);
        if (level.getRandom().nextInt(3) == 0) {
            Fx.cry(talks);
        } else {
            Fx.murmur(talks);
        }

        if (level.getRandom().nextInt(2) == 0) {
            Fx.hop(talks);
        }
    }

    static String species(PokemonEntity pk) {
        return pk.getPokemon().getSpecies().getResourceIdentifier().getPath();
    }
}
