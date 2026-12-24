package com.civilization;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.phys.Vec3;

/** Pega-pega das crianças da vila: uma corre atrás da outra e, quando pega, troca. */
final class Playtime {
    private static final int LENGTH = 20 * 30;
    private static final List<Tag> GAMES = new ArrayList<>();

    private static final class Tag {
        final VillageData.Resident a;
        final VillageData.Resident b;
        final long start;
        boolean second;
        long safeUntil;

        Tag(VillageData.Resident a, VillageData.Resident b, long start) {
            this.a = a;
            this.b = b;
            this.start = start;
        }
    }

    private Playtime() {
    }

    // marca uma partida para quando a conversa das duas acabar
    static void after(VillageData.Resident a, VillageData.Resident b, long when) {
        GAMES.removeIf(g -> g.a == a || g.b == a || g.a == b || g.b == b);
        GAMES.add(new Tag(a, b, when));
    }

    static void tick(ServerLevel level, VillageData.Village village, long now) {
        GAMES.removeIf(game -> village.residents.contains(game.a) && !step(level, village, game, now));
    }

    private static boolean step(ServerLevel level, VillageData.Village village, Tag game, long now) {
        if (now < game.start) {
            return game.start - now < 1200L;
        }

        if (now >= game.start + LENGTH || !can(level, village, game.a) || !can(level, village, game.b)
            || !(VillageManager.entity(level, game.a.entityId) instanceof ResidentEntity ea) || !(VillageManager.entity(level, game.b.entityId) instanceof ResidentEntity eb)
            || ea.distanceToSqr(eb) > 32.0 * 32.0) {
            game.a.busyUntil = 0L;
            game.b.busyUntil = 0L;
            return false;
        }

        game.a.busyUntil = now + 20L;
        game.b.busyUntil = now + 20L;
        ResidentEntity hunter = game.second ? eb : ea;
        ResidentEntity runner = game.second ? ea : eb;
        Walking.calm(hunter, 0.34);
        Walking.calm(runner, 0.32);
        if (now >= game.safeUntil && hunter.distanceToSqr(runner) < 2.4) {
            // pegou!
            game.second = !game.second;
            game.safeUntil = now + 50L;
            Walking.stop(hunter);
            Walking.stop(runner);
            VillageData.Resident caught = game.second ? game.b : game.a;
            Life.pose(caught, ResidentEntity.LAUGHING, 30, hunter);
            Speech.draw(hunter, "laugh");
            Speech.draw(runner, "bang");
            hunter.playSound(SoundEvents.PLAYER_ATTACK_WEAK, 0.4F, 1.8F);
            return true;
        }

        if (now % 12 == 0) {
            Vec3 away = runner.position().subtract(hunter.position()).multiply(1.0, 0.0, 1.0);
            away = away.lengthSqr() < 0.01 ? new Vec3(1.0, 0.0, 0.0) : away.normalize();
            away = away.yRot((level.getRandom().nextFloat() - 0.5F) * 2.2F).scale(6.0);
            BlockPos to = ground(level, BlockPos.containing(runner.position().add(away)));
            if (to != null && !Spots.inside(level, village, to)) {
                Walking.go(runner, to, null);
            }

            Walking.go(hunter, runner.blockPosition(), null);
        }

        return true;
    }

    private static boolean can(ServerLevel level, VillageData.Village village, VillageData.Resident res) {
        return village.residents.contains(res) && !res.scared && !res.wounded && !Life.talking(res) && res.scene == null && !Sleep.bedtime(level, village, res)
            && !Invasions.INSTANCE.active(village);
    }

    // lugar para ficar em pé nesta coluna, até 3 blocos acima ou abaixo
    static BlockPos ground(ServerLevel level, BlockPos at) {
        Pathfinder.Terrain terrain = Walking.terrain(level, null);
        for (int dy : new int[]{0, 1, -1, 2, -2, 3, -3}) {
            if (level.isLoaded(at) && Pathfinder.standable(terrain, at.getX(), at.getY() + dy, at.getZ())) {
                return at.above(dy);
            }
        }

        return null;
    }
}
