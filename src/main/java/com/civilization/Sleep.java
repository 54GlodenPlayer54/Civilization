package com.civilization;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.phys.AABB;

/**
 * Sono dos moradores: à noite cada um vai para uma cama da própria casa; sem casa (ou sem cama livre) deita no chão,
 * de preferência debaixo de um telhado. Guardas ficam de vigia e o curandeiro só dorme se não houver ferido.
 * Acorda de manhã, quando apanha, quando um monstro aparece à vista, na invasão ou quando o jogador fala com ele.
 *
 * Na cama é o sono do próprio Minecraft (startSleeping). No chão é só a pose: o corpo fica no meio dos dois blocos em
 * que está deitado e o giro dele diz para que lado fica a cabeça (ver ResidentRenderer).
 */
final class Sleep {
    /**
     * Hora de deitar e de levantar, cada um com um atraso próprio de até 15 s. Vão para casa no pôr do sol, para
     * chegar antes de os monstros nascerem, e só levantam depois que o sol já queimou os zumbis e esqueletos.
     */
    private static final long BED_TIME = 12000L;
    private static final long WAKE_TIME = 300L;
    // de manhã, com monstro ainda rondando a casa, fica na cama no máximo até esta hora
    private static final long LATEST = 3000L;
    // depois de um susto espera isto antes de deitar de novo
    private static final long SCARE_TICKS = 200L;
    // tempo tentando chegar à cama antes de se deitar no chão
    private static final long WALK_MAX = 1200L;

    private Sleep() {
    }

    // é hora de este morador estar dormindo (e não trabalhando)?
    static boolean bedtime(ServerLevel level, VillageData.Village village, VillageData.Resident res) {
        if (Psycho.busy(res)) {
            return false;
        }

        if (Prison.jailed(village, res)) {
            // preso dorme na cela, em pé (ver Prison)
            return false;
        }

        if (res.retreat) {
            // guarda muito ferido: descansa a qualquer hora
            return true;
        }

        long time = level.getDayTime() % 24000L;
        int own = Math.floorMod(res.id.hashCode(), 300);
        if (time < BED_TIME + own && time >= WAKE_TIME + own && level.getGameTime() >= res.lingerUntil) {
            return false;
        }

        if (res.job == Job.GUARDA || res.job == Job.CURANDEIRO && village.residents.stream().anyMatch(r -> r.wounded)) {
            return false;
        }

        return !Invasions.INSTANCE.active(village);
    }

    static boolean asleep(LivingEntity body) {
        return body.hasPose(Pose.SLEEPING);
    }

    // levanta (não faz nada se estiver acordado)
    static void wake(LivingEntity body) {
        if (!(body instanceof ResidentEntity) || !asleep(body)) {
            return;
        }

        if (body.isSleeping()) {
            body.stopSleeping();
        } else {
            body.setPose(Pose.STANDING);
        }
    }

    private static void end(VillageData.Resident res, LivingEntity body) {
        wake(body);
        res.bed = null;
        res.floor = null;
        res.floorHead = null;
        res.bedSince = 0L;
    }

    /**
     * Uma vez por segundo. true = está dormindo ou indo dormir e quem cuida de onde ele fica é aqui.
     * floorNear = perto de onde deitar no chão quando não há cama.
     */
    static boolean step(ServerLevel level, VillageData.Village village, VillageData.Resident res, ResidentEntity body, BlockPos floorNear) {
        long now = level.getGameTime();
        if (asleep(body) && level.getDayTime() % 24000L < LATEST && prowling(level, body)) {
            res.lingerUntil = now + 40L;
        }

        if (!bedtime(level, village, res) || res.wounded || res.escortOf != null || res.guardTarget != null) {
            end(res, body);
            return false;
        }

        // o golpe ainda conta 40 ticks depois, então esta conferência de 1 em 1 segundo sempre o vê
        // quem ainda está a caminho continua indo para casa, que é o melhor abrigo
        boolean danger = body.getLastDamageSource() != null || threatened(level, body);
        if (danger && asleep(body)) {
            // o guarda achado na cama não tem mais para onde recuar: luta
            res.retreat = false;
            res.awakeUntil = now + SCARE_TICKS;
        }

        if (now < res.awakeUntil && res.awakeUntil - now <= SCARE_TICKS || Life.still(res)) {
            end(res, body);
            return false;
        }

        if (asleep(body)) {
            if (body.isSleeping()) {
                // o mundo salva quem estava na cama
                res.bed = body.getSleepingPos().orElse(null);
            }

            rest(res, body, now);
            return true;
        }

        if (res.bed != null && !free(level, village, res, res.bed)) {
            res.bed = null;
            res.bedSince = 0L;
        }

        if (res.bed == null && res.floor == null) {
            res.bed = findBed(level, village, res, body);
            if (res.bed == null && !findFloor(level, village, res, res.home != null ? res.home : floorNear)) {
                return false;
            }

            res.bedSince = now;
            res.leisure = null;
            res.seat = null;
        }

        BlockPos target = res.bed != null ? beside(level, res.bed, body) : res.floor;
        boolean late = now - res.bedSince > WALK_MAX;
        if (target != null && !late && body.blockPosition().distManhattan(target) > 1) {
            Places.stand(body);
            Walking.go(body, target, null);
            return true;
        }

        if (target == null ? !body.blockPosition().closerThan(res.bed, 3.0) : body.blockPosition().distManhattan(target) > 1) {
            // não conseguiu chegar à cama: dorme no chão, onde está
            res.bed = null;
            res.floor = null;
            res.bedSince = now;
            if (!findFloor(level, village, res, body.blockPosition())) {
                return false;
            }

            Walking.go(body, res.floor, null);
            return true;
        }

        Places.stand(body);
        Walking.stop(body);
        body.getNavigation().stop();
        if (danger) {
            // chegou, mas com monstro à vista não deita
            return true;
        }

        body.setDeltaMovement(0.0, 0.0, 0.0);
        if (res.bed != null) {
            Direction head = level.getBlockState(res.bed).getValue(BedBlock.FACING);
            turn(body, head.toYRot());
            body.startSleeping(res.bed);
        } else {
            lie(level, res, body);
        }

        rest(res, body, now);
        return true;
    }

    // dormindo não segura nada na mão nem gesticula
    private static void rest(VillageData.Resident res, ResidentEntity body, long now) {
        res.showing = now + 40;
        res.leisure = null;
        res.seat = null;
        body.setAction(ResidentEntity.IDLE);
        if (!body.getMainHandItem().isEmpty()) {
            body.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
        }
    }

    private static void turn(LivingEntity body, float yaw) {
        body.setYRot(yaw);
        body.setYBodyRot(yaw);
        body.setYHeadRot(yaw);
        body.setXRot(0.0F);
    }

    private static void lie(ServerLevel level, VillageData.Resident res, ResidentEntity body) {
        double y = Pathfinder.floor(Walking.terrain(level, null), res.floor.getX(), res.floor.getY(), res.floor.getZ());
        if (Double.isNaN(y)) {
            // mudou o chão: escolhe outro lugar no próximo segundo
            res.floor = null;
            return;
        }

        body.teleportTo((res.floor.getX() + res.floorHead.getX() + 1) / 2.0, y, (res.floor.getZ() + res.floorHead.getZ() + 1) / 2.0);
        Direction head = Direction.fromDelta(res.floorHead.getX() - res.floor.getX(), 0, res.floorHead.getZ() - res.floor.getZ());
        turn(body, head == null ? 0.0F : head.toYRot());
        body.setPose(Pose.SLEEPING);
    }

    // Monstro à vista e perto. Os que só estão do outro lado da parede não acordam ninguém
    private static boolean threatened(ServerLevel level, ResidentEntity body) {
        AABB box = body.getBoundingBox().inflate(8.0, 4.0, 8.0);
        return !level.getEntitiesOfClass(Monster.class, box, m -> m.isAlive() && (!(m instanceof NeutralMob) || m.getTarget() == body) && m.hasLineOfSight(body)).isEmpty();
    }

    // monstro que caça moradores rondando perto, mesmo do outro lado da parede
    private static boolean prowling(ServerLevel level, ResidentEntity body) {
        return !level.getEntitiesOfClass(Monster.class, body.getBoundingBox().inflate(16.0, 6.0, 16.0), m -> m.isAlive() && Dangers.hunts(m)).isEmpty();
    }

    // cama

    private static BlockPos findBed(ServerLevel level, VillageData.Village village, VillageData.Resident res, ResidentEntity body) {
        BlockPos home = res.home;
        if (home == null) {
            return null;
        }

        BoxArea box = null;
        for (BoxArea b : village.buildings) {
            if (b.contains(home)) {
                box = b;
            }
        }

        BoxArea house = box;
        // casal dorme perto um do outro; os outros pegam a cama livre mais próxima
        BlockPos partner = res.partner >= 0 && res.partner < village.residents.size() ? village.residents.get(res.partner).bed : null;
        BlockPos from = partner != null ? partner : body.blockPosition();
        List<BlockPos> beds = new ArrayList<>();
        level.getPoiManager()
            .getInRange(h -> h.is(PoiTypes.HOME), home, house == null ? 7 : 32, PoiManager.Occupancy.ANY)
            .map(r -> r.getPos().immutable())
            .filter(p -> house == null || house.contains(p))
            .forEach(beds::add);
        beds.sort(Comparator.comparingDouble(p -> p.distSqr(from)));
        for (BlockPos p : beds) {
            if (free(level, village, res, p)) {
                return p;
            }
        }

        return null;
    }

    private static boolean free(ServerLevel level, VillageData.Village village, VillageData.Resident res, BlockPos bed) {
        BlockState state = level.getBlockState(bed);
        if (!(state.getBlock() instanceof BedBlock) || state.getValue(BedBlock.PART) != BedPart.HEAD) {
            return false;
        }

        for (VillageData.Resident r : village.residents) {
            if (r != res && bed.equals(r.bed)) {
                return false;
            }
        }

        // a cama onde um jogador renasce é dele
        for (ServerPlayer player : level.players()) {
            BlockPos own = player.getRespawnPosition();
            if (own != null && player.getRespawnDimension() == level.dimension() && own.distManhattan(bed) <= 1) {
                return false;
            }
        }

        return level.getEntitiesOfClass(LivingEntity.class, new AABB(bed).inflate(1.0), e -> e.getSleepingPos().filter(bed::equals).isPresent()).isEmpty();
    }

    // de onde se deita: o lugar livre ao lado da cama mais perto do morador (null = cama fechada por todos os lados)
    private static BlockPos beside(ServerLevel level, BlockPos bed, LivingEntity body) {
        BlockState state = level.getBlockState(bed);
        BlockPos foot = bed.relative(state.getValue(BedBlock.FACING).getOpposite());
        Pathfinder.Terrain terrain = Walking.terrain(level, null);
        BlockPos best = null;
        for (BlockPos half : new BlockPos[]{bed, foot}) {
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos p = half.relative(d);
                if (!p.equals(bed) && !p.equals(foot) && !(level.getBlockState(p).getBlock() instanceof BedBlock)
                    && Pathfinder.standable(terrain, p.getX(), p.getY(), p.getZ())
                    && (best == null || p.distSqr(body.blockPosition()) < best.distSqr(body.blockPosition()))) {
                    best = p;
                }
            }
        }

        return best;
    }

    // chão

    /**
     * Dois blocos livres lado a lado, no mesmo nível: primeiro debaixo de um telhado, depois ao ar livre e, se nada
     * servir, em qualquer canto (só aqui valem as beiradas, para ninguém dormir em cima da mesa).
     */
    private static boolean findFloor(ServerLevel level, VillageData.Village village, VillageData.Resident res, BlockPos near) {
        Pathfinder.Terrain terrain = Walking.terrain(level, null);
        Random random = new Random(level.getRandom().nextLong());
        List<int[]> offsets = new ArrayList<>();
        for (int dx = -12; dx <= 12; dx++) {
            for (int dz = -12; dz <= 12; dz++) {
                offsets.add(new int[]{dx, dz});
            }
        }

        java.util.Collections.shuffle(offsets, random);
        offsets.sort(Comparator.comparingInt(o -> Math.max(Math.abs(o[0]), Math.abs(o[1])) / 3));
        List<BlockPos> taken = new ArrayList<>();
        village.residents.forEach(r -> reserve(taken, r, res));
        village.guests.forEach(g -> reserve(taken, g.who, res));
        Direction[] sides = Direction.Plane.HORIZONTAL.stream().toArray(Direction[]::new);
        for (int pass = 0; pass < 3; pass++) {
            int tries = 0;
            for (int[] o : offsets) {
                for (int dy : new int[]{0, 1, -1, 2, -2, 3, -3}) {
                    BlockPos feet = near.offset(o[0], dy, o[1]);
                    if (!lies(level, terrain, feet, taken) || pass < 2 && ((pass == 0) == level.canSeeSky(feet) || edge(terrain, feet))) {
                        continue;
                    }

                    Direction side = null;
                    int first = random.nextInt(sides.length);
                    for (int i = 0; i < sides.length && side == null; i++) {
                        Direction d = sides[(first + i) % sides.length];
                        BlockPos head = feet.relative(d);
                        if (lies(level, terrain, head, taken) && (pass == 2 || !edge(terrain, head))
                            && Pathfinder.floor(terrain, head.getX(), head.getY(), head.getZ()) == Pathfinder.floor(terrain, feet.getX(), feet.getY(), feet.getZ())) {
                            side = d;
                        }
                    }

                    if (side == null) {
                        continue;
                    }

                    Pathfinder.Result out = Pathfinder.find(terrain, new Pathfinder.Node(feet.getX(), feet.getY(), feet.getZ()), Spots.wayOut(level, village, feet), 500);
                    if (out.reached() || !out.exhausted()) {
                        res.floor = feet;
                        res.floorHead = feet.relative(side);
                        return true;
                    }

                    if (++tries > 30) {
                        break;
                    }
                }

                if (tries > 30) {
                    break;
                }
            }
        }

        return false;
    }

    private static void reserve(List<BlockPos> taken, VillageData.Resident other, VillageData.Resident res) {
        if (other != res && other.floor != null) {
            taken.add(other.floor);
            taken.add(other.floorHead);
        }
    }

    // em cima de um móvel ou na beira de um degrau: ao lado o chão é mais baixo
    private static boolean edge(Pathfinder.Terrain terrain, BlockPos p) {
        if (Pathfinder.floor(terrain, p.getX(), p.getY(), p.getZ()) != p.getY()) {
            return true;
        }

        for (Direction d : Direction.Plane.HORIZONTAL) {
            if (Pathfinder.standable(terrain, p.getX() + d.getStepX(), p.getY() - 1, p.getZ() + d.getStepZ())) {
                return true;
            }
        }

        return false;
    }

    private static boolean lies(ServerLevel level, Pathfinder.Terrain terrain, BlockPos p, List<BlockPos> taken) {
        return Pathfinder.standable(terrain, p.getX(), p.getY(), p.getZ())
            && !terrain.door(p.getX(), p.getY(), p.getZ())
            && !terrain.stair(p.getX(), p.getY(), p.getZ())
            && !terrain.stair(p.getX(), p.getY() - 1, p.getZ())
            && !(level.getBlockState(p).getBlock() instanceof BedBlock)
            && taken.stream().noneMatch(t -> t.distManhattan(p) <= 1);
    }
}
