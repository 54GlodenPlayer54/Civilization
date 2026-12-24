package com.civilization;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.Map.Entry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.BlockPos.MutableBlockPos;
import net.minecraft.core.Direction.Axis;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.LadderBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent.Post;

public final class Walking {
    static final Walking INSTANCE = new Walking();
    static final double PERSON_SPEED = 0.23;
    static final double POKEMON_SPEED = 0.28;
    private static final int SEARCH = 4000;
    // até onde alguém fechado num bloco passa apertado para sair
    private static final int SQUEEZE = 5;
    private static final double SLIDE_STEP = 0.12;
    private final Map<UUID, Walking.Slide> slides = new HashMap<>();
    private final Map<UUID, Walking.Block> blocks = new HashMap<>();
    private final Map<UUID, Walking.Walk> walks = new HashMap<>();

    static void calm(Mob mob, double amount) {
        AttributeInstance attribute = mob.getAttribute(Attributes.MOVEMENT_SPEED);
        if (attribute != null && attribute.getBaseValue() != amount) {
            attribute.setBaseValue(amount);
        }
    }

    static Pathfinder.Terrain terrain(ServerLevel level, BoxArea avoid) {
        return terrain(level, avoid, false);
    }

    // rough = o jeito difícil: vale escalar parede e nadar (ver Pathfinder.climbs)
    private static Pathfinder.Terrain terrain(final ServerLevel level, final BoxArea boxArea, final boolean rough) {
        final MutableBlockPos cursor = new MutableBlockPos();
        return new Pathfinder.Terrain() {
            @Override
            public boolean rough() {
                return rough;
            }

            @Override
            public boolean water(int x, int y, int z) {
                cursor.set(x, y, z);
                return rough && level.isLoaded(cursor) && level.getFluidState(cursor).is(FluidTags.WATER);
            }

            @Override
            public double height(int n, int count, int index) {
                cursor.set(n, count, index);
                if (level.isLoaded(cursor) && (boxArea == null || !boxArea.contains(n, count, index))) {
                    BlockState state = level.getBlockState(cursor);
                    if (state.isAir() || state.getBlock() instanceof LadderBlock) {
                        return 0.0;
                    } else if (state.getBlock() instanceof StairBlock) {
                        return state.getValue(StairBlock.HALF) == Half.BOTTOM ? 0.5 : 1.0;
                    } else if (state.getBlock() instanceof TrapDoorBlock && state.getValue(TrapDoorBlock.OPEN)) {
                        return 0.0;
                    } else {
                        VoxelShape collisionShape = state.getCollisionShape(level, cursor);
                        return collisionShape.isEmpty() ? 0.0 : collisionShape.max(Axis.Y);
                    }
                } else {
                    return 2.0;
                }
            }

            @Override
            public boolean door(int n, int count, int index) {
                cursor.set(n, count, index);
                return level.isLoaded(cursor) && (boxArea == null || !boxArea.contains(n, count, index)) ? Walking.opens(level.getBlockState(cursor)) : false;
            }

            @Override
            public boolean stair(int n, int count, int index) {
                cursor.set(n, count, index);
                if (!level.isLoaded(cursor)) {
                    return false;
                } else {
                    BlockState state = level.getBlockState(cursor);
                    return state.getBlock() instanceof StairBlock && state.getValue(StairBlock.HALF) == Half.BOTTOM;
                }
            }

            @Override
            public boolean danger(int n, int count, int index) {
                cursor.set(n, count, index);
                if (!level.isLoaded(cursor)) {
                    return false;
                } else {
                    BlockState state = level.getBlockState(cursor);
                    return !state.getFluidState().isEmpty() && !(rough && state.getFluidState().is(FluidTags.WATER))
                        || state.is(Blocks.FIRE)
                        || state.is(Blocks.SOUL_FIRE)
                        || state.is(Blocks.CACTUS)
                        || state.is(Blocks.MAGMA_BLOCK)
                        || state.is(Blocks.POWDER_SNOW)
                        || state.is(Blocks.SWEET_BERRY_BUSH)
                        || state.getBlock() instanceof CampfireBlock && state.getValue(CampfireBlock.LIT);
                }
            }
        };
    }

    private static boolean opens(BlockState state) {
        return state.getBlock() instanceof FenceGateBlock || state.getBlock() instanceof DoorBlock doorBlock && doorBlock.type().canOpenByHand();
    }

    static Pathfinder.Node at(Entity entity) {
        return new Pathfinder.Node(entity.getBlockX(), (int)Math.floor(entity.getY() + 0.1), entity.getBlockZ());
    }

    static void go(Mob mob, BlockPos target, BoxArea avoid) {
        go(mob, target, avoid, 1.0);
    }

    /**
     * Manda andar até lá. Ninguém é posto no destino: sem caminho normal ele escala ou nada, e se nem assim houver jeito
     * chega o mais perto que dá e tenta de novo mais tarde.
     */
    static void go(Mob mob, BlockPos target, BoxArea avoid, double speed) {
        if (sliding(mob)) {
            return;
        }

        // sentado num banco ou deitado: levanta antes de andar
        Places.stand(mob);
        Sleep.wake(mob);
        Walking.Walk walk = INSTANCE.walks.get(mob.getUUID());
        if (walk != null && walk.target.equals(target) && walk.dimension == mob.level().dimension()) {
            walk.speed = speed;
            return;
        }

        Walking.Block block = INSTANCE.blocks.get(mob.getUUID());
        if (block != null && block.target.closerThan(target, 3.0) && mob.level().getGameTime() < block.until) {
            return;
        }

        if (walk == null) {
            walk = new Walking.Walk();
            INSTANCE.walks.put(mob.getUUID(), walk);
        }

        walk.dimension = mob.level().dimension();
        walk.target = target.immutable();
        walk.avoid = avoid;
        walk.speed = speed;
        walk.path = null;
        walk.retries = 0;
        walk.waited = 0;
        walk.climbing = false;
        mob.getNavigation().stop();
    }

    // vai atrás de alguém que se mexe: só refaz o caminho quando ele já se afastou do último destino
    static void chase(ServerLevel level, Mob mob, Entity leader, double speed) {
        Walking.Walk walk = INSTANCE.walks.get(mob.getUUID());
        if (walk != null && walk.target.closerThan(leader.blockPosition(), 5.0)) {
            walk.speed = speed;
            return;
        }

        // quem está voando ou pulando é seguido pelo chão
        Pathfinder.Terrain terrain = terrain(level, null);
        BlockPos at = leader.blockPosition();
        for (int down = 0; down <= 40; down++) {
            if (Pathfinder.standable(terrain, at.getX(), at.getY() - down, at.getZ())) {
                go(mob, at.below(down), null, speed);
                return;
            }
        }
    }

    static boolean walking(Mob mob) {
        return INSTANCE.walks.containsKey(mob.getUUID()) || sliding(mob);
    }

    static void stop(Mob mob) {
        Walking.Walk walk = INSTANCE.walks.remove(mob.getUUID());
        if (walk != null && mob.level() instanceof ServerLevel level) {
            shut(level, walk, null);
        }
    }

    // passar apertado

    static boolean sliding(Mob mob) {
        return INSTANCE.slides.containsKey(mob.getUUID());
    }

    // atravessa devagar um trecho curto que não tem passagem (grade da cela, bloco posto em cima dele)
    static void slide(Mob mob, BlockPos to) {
        if (!(mob.level() instanceof ServerLevel level) || sliding(mob)) {
            return;
        }

        Places.stand(mob);
        Sleep.wake(mob);
        stop(mob);
        mob.getNavigation().stop();
        double floor = Pathfinder.floor(terrain(level, null), to.getX(), to.getY(), to.getZ());
        Walking.Slide slide = new Walking.Slide();
        slide.dimension = level.dimension();
        slide.at = mob.position();
        slide.to = new Vec3(to.getX() + 0.5, Double.isNaN(floor) ? to.getY() : floor, to.getZ() + 0.5);
        INSTANCE.slides.put(mob.getUUID(), slide);
    }

    // preso dentro de um bloco ou num lugar todo fechado: passa apertado para o lugar livre mais perto
    static boolean free(ServerLevel level, Mob mob) {
        if (sliding(mob)) {
            return true;
        }

        Pathfinder.Terrain terrain = terrain(level, null);
        BlockPos at = mob.blockPosition();
        List<BlockPos> near = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(at.offset(-SQUEEZE, -SQUEEZE, -SQUEEZE), at.offset(SQUEEZE, SQUEEZE, SQUEEZE))) {
            if (Pathfinder.standable(terrain, p.getX(), p.getY(), p.getZ())) {
                near.add(p.immutable());
            }
        }

        near.sort(Comparator.comparingDouble(p -> p.distToCenterSqr(mob.position())));
        int tries = 0;
        for (BlockPos p : near) {
            if (!enclosed(terrain, new Pathfinder.Node(p.getX(), p.getY(), p.getZ()))) {
                slide(mob, p);
                return true;
            }

            if (++tries >= 60) {
                break;
            }
        }

        return false;
    }

    // lugar de onde não se sai: nem 10 blocos para longe
    private static boolean enclosed(Pathfinder.Terrain terrain, Pathfinder.Node from) {
        Pathfinder.Result result = Pathfinder.find(terrain, from, new Pathfinder.Goal() {
            @Override
            public boolean reached(Pathfinder.Node n) {
                return Math.abs(n.x() - from.x()) + Math.abs(n.z() - from.z()) >= 10;
            }

            @Override
            public double estimate(Pathfinder.Node n) {
                return 0.0;
            }
        }, 600);
        return !result.reached() && result.exhausted();
    }

    private void slideAll(MinecraftServer server) {
        this.slides.entrySet().removeIf(entry -> {
            Walking.Slide slide = entry.getValue();
            ServerLevel level = server.getLevel(slide.dimension);
            if (level == null || !(level.getEntity(entry.getKey()) instanceof Mob mob) || !mob.isAlive()) {
                return true;
            }

            Vec3 left = slide.to.subtract(slide.at);
            boolean done = left.length() <= SLIDE_STEP;
            slide.at = done ? slide.to : slide.at.add(left.normalize().scale(SLIDE_STEP));
            // sem física não sufoca dentro do bloco enquanto passa
            mob.noPhysics = !done;
            mob.setDeltaMovement(Vec3.ZERO);
            mob.resetFallDistance();
            mob.setPos(slide.at.x, slide.at.y, slide.at.z);
            return done;
        });
    }

    @SubscribeEvent
    public void onServerTick(Post event) {
        MinecraftServer server = event.getServer();
        this.slideAll(server);
        if (server.getTickCount() % 1200 == 0) {
            this.blocks.values().removeIf(b -> server.overworld().getGameTime() > b.until + 1200L);
        }

        // cópia: passar apertado (free) tira o próprio passeio da lista no meio da volta
        for (Entry<UUID, Walking.Walk> entry : new ArrayList<>(this.walks.entrySet())) {
            Walking.Walk walk = entry.getValue();
            ServerLevel level = server.getLevel(walk.dimension);
            boolean going = level != null && level.getEntity(entry.getKey()) instanceof Mob mob && mob.isAlive() && step(level, mob, walk);
            if (!going) {
                if (level != null) {
                    shut(level, walk, null);
                }

                this.walks.remove(entry.getKey(), walk);
            }
        }
    }

    @SubscribeEvent
    public void onServerStopping(ServerStoppingEvent event) {
        for (Walking.Walk walk : this.walks.values()) {
            ServerLevel level = event.getServer().getLevel(walk.dimension);
            if (level != null) {
                shut(level, walk, null);
            }
        }

        this.walks.clear();
        this.slides.clear();
        this.blocks.clear();
    }

    private static boolean step(ServerLevel level, Mob mob, Walking.Walk walk) {
        if (walk.path == null) {
            if (!mob.onGround() && !mob.isInWater() && !mob.isPassenger() && ++walk.waited < 40) {
                // ainda caindo: escolhe o caminho quando pousar
                return true;
            }

            if (!plan(level, mob, walk)) {
                return false;
            }
        }

        Pathfinder.Terrain terrain = terrain(level, walk.avoid, walk.rough);
        Pathfinder.Node node = walk.path.get(walk.next);
        double floor = Pathfinder.floor(terrain, node.x(), node.y(), node.z());
        double y = Double.isNaN(floor) ? node.y() : floor;
        double dx = node.x() + 0.5 - mob.getX();
        double dz = node.z() + 0.5 - mob.getZ();
        double flat = dx * dx + dz * dz;
        if (flat < 0.12 && Math.abs(mob.getY() - y) < 1.2) {
            walk.next++;
            walk.stalled = 0;
            walk.climbing = false;
            walk.last = Double.MAX_VALUE;
            if (walk.next < walk.path.size()) {
                return true;
            }

            if (walk.reached) {
                INSTANCE.blocks.remove(mob.getUUID());
            }
            return false;
        }

        for (int i = Math.max(0, walk.next - 1); i < Math.min(walk.path.size(), walk.next + 2); i++) {
            Pathfinder.Node n = walk.path.get(i);
            BlockPos door = new BlockPos(n.x(), n.y(), n.z());
            if (mob.distanceToSqr(n.x() + 0.5, n.y(), n.z() + 0.5) < 3.0 && set(level, door, true)) {
                walk.doors.add(door);
            }
        }

        shut(level, walk, mob);
        if (!mob.getNavigation().isDone()) {
            mob.getNavigation().stop();
        }

        mob.getBrain().eraseMemory(MemoryModuleType.WALK_TARGET);
        double rise = y - mob.getY();
        if (walk.rough) {
            // desce agarrado à parede, sem se machucar
            mob.resetFallDistance();
            Vec3 v = mob.getDeltaMovement();
            if (v.y < -0.25) {
                mob.setDeltaMovement(v.x, -0.25, v.z);
            }

            if (rise > 1.05 || mob.isInWater() && rise > 0.3) {
                walk.climbing = true;
            }
        }

        if (walk.climbing) {
            climb(mob, walk, node, rise);
        } else {
            mob.getMoveControl().setWantedPosition(node.x() + 0.5, y, node.z() + 0.5, walk.speed);
            if (mob.horizontalCollision && mob.onGround() && rise > 0.1) {
                // degrau de escada pelo lado ou por trás: tem 1 bloco de altura ali, só passa pulando
                mob.getJumpControl().jump();
            }
        }

        if (++walk.age % 20 == 0) {
            if (mob.isInWall() && free(level, mob)) {
                return false;
            }

            double left = flat + rise * rise;
            walk.stalled = left > walk.last - 0.2 ? walk.stalled + 1 : 0;
            walk.last = left;
            if (walk.stalled >= 2) {
                walk.stalled = 0;
                walk.path = null;
                walk.climbing = false;
                if (++walk.retries >= 5) {
                    if (mob.isInWall()) {
                        free(level, mob);
                    }

                    block(mob, walk.target);
                    return false;
                }
            }
        }

        return true;
    }

    // sobe rente à parede e, lá em cima, passa para o bloco
    private static void climb(Mob mob, Walking.Walk walk, Pathfinder.Node node, double rise) {
        Pathfinder.Node goal = rise > 0.05 && walk.next > 0 ? walk.path.get(walk.next - 1) : node;
        Vec3 side = new Vec3(goal.x() + 0.5 - mob.getX(), 0.0, goal.z() + 0.5 - mob.getZ());
        if (side.length() > 0.14) {
            side = side.normalize().scale(0.14);
        }

        // a parte alta de um degrau ainda barra: sobe mais um pouco
        double up = rise > 0.05 ? Math.min(0.2, rise + 0.08) : mob.horizontalCollision && rise > -0.7 ? 0.2 : 0.0;
        mob.setDeltaMovement(side.x, up, side.z);
        mob.getLookControl().setLookAt(node.x() + 0.5, node.y() + 1.0, node.z() + 0.5);
    }

    // não deu para chegar: espera antes de procurar caminho para o mesmo lugar, cada vez um pouco mais
    private static void block(Mob mob, BlockPos target) {
        Walking.Block old = INSTANCE.blocks.get(mob.getUUID());
        Walking.Block block = new Walking.Block();
        block.target = target;
        block.count = old != null && old.target.closerThan(target, 3.0) ? old.count + 1 : 1;
        block.until = mob.level().getGameTime() + Math.min(600, 100 * block.count);
        INSTANCE.blocks.put(mob.getUUID(), block);
    }

    private static boolean plan(ServerLevel level, Mob mob, Walking.Walk walk) {
        Pathfinder.Node at = at(mob);
        BlockPos t = walk.target;
        Pathfinder.Goal goal = Pathfinder.near(t.getX(), t.getY(), t.getZ(), 0);
        BoxArea avoid = walk.avoid != null && walk.avoid.contains(at.x(), at.y(), at.z()) ? null : walk.avoid;
        Pathfinder.Terrain terrain = terrain(level, avoid);
        Pathfinder.Node start = Pathfinder.settle(terrain, at.x(), at.y(), at.z());
        Pathfinder.Result found = null;
        boolean rough = false;
        double before = goal.estimate(at);
        if (start != null && walk.retries < 3) {
            found = Pathfinder.find(terrain, start, goal, SEARCH);
            if (!found.reached() && avoid != null) {
                terrain = terrain(level, null);
                found = Pathfinder.find(terrain, start, goal, SEARCH);
            }
        }

        // longe demais para uma busca só: vai até onde achou, e de lá continua
        if (found == null || !found.reached() && (found.exhausted() || before - goal.estimate(end(found)) < 6.0)) {
            Pathfinder.Terrain hard = terrain(level, null, true);
            Pathfinder.Node from = Pathfinder.settle(hard, at.x(), at.y(), at.z());
            if (from == null) {
                from = beside(hard, at, mob);
            }

            if (from != null) {
                Pathfinder.Result other = Pathfinder.find(hard, from, goal, SEARCH);
                if (found == null || other.reached() || goal.estimate(end(other)) < goal.estimate(end(found)) - 2.0) {
                    found = other;
                    start = from;
                    rough = true;
                }
            }
        }

        boolean aside = start != null && (start.x() != at.x() || start.z() != at.z());
        if (found == null || found.path().size() < 2 && !aside) {
            if (found == null || !found.reached()) {
                block(mob, t);
                Walking.Block block = INSTANCE.blocks.get(mob.getUUID());
                if (block.count >= 3 && (start == null || enclosed(terrain(level, null, true), start))) {
                    // fechado por todos os lados há um tempo: passa apertado para fora
                    free(level, mob);
                }
            }

            return false;
        }

        walk.path = rough ? found.path() : Pathfinder.smooth(terrain, found.path());
        walk.rough = rough;
        walk.reached = found.reached();
        walk.next = aside ? 0 : 1;
        walk.age = 0;
        walk.last = Double.MAX_VALUE;
        return true;
    }

    private static Pathfinder.Node end(Pathfinder.Result result) {
        return result.path().get(result.path().size() - 1);
    }

    // em cima de algo onde não se fica em pé: o lugar firme mais perto
    private static Pathfinder.Node beside(Pathfinder.Terrain terrain, Pathfinder.Node at, Mob mob) {
        Pathfinder.Node best = null;
        double least = Double.MAX_VALUE;
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dy = 1; dy >= -4; dy--) {
                    double d = mob.distanceToSqr(at.x() + dx + 0.5, at.y() + dy, at.z() + dz + 0.5);
                    if (d < least && Pathfinder.standable(terrain, at.x() + dx, at.y() + dy, at.z() + dz)) {
                        least = d;
                        best = new Pathfinder.Node(at.x() + dx, at.y() + dy, at.z() + dz);
                    }
                }
            }
        }

        return best;
    }

    private static boolean set(ServerLevel level, BlockPos pos, boolean ok) {
        BlockState state = level.getBlockState(pos);
        if (opens(state) && state.getValue(BlockStateProperties.OPEN) != ok) {
            if (state.getBlock() instanceof DoorBlock doorBlock) {
                doorBlock.setOpen(null, level, state, pos, ok);
            } else {
                level.setBlock(pos, state.setValue(FenceGateBlock.OPEN, ok), 10);
            }

            return true;
        } else {
            return false;
        }
    }

    private static void shut(ServerLevel level, Walking.Walk walk, Mob mob) {
        walk.doors.removeIf(pos -> {
            if (mob != null && mob.distanceToSqr(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5) < 5.0) {
                return false;
            } else {
                set(level, pos, false);
                return true;
            }
        });
    }

    private static final class Walk {
        ResourceKey<Level> dimension;
        BlockPos target;
        BoxArea avoid;
        List<Pathfinder.Node> path;
        int next;
        int age;
        int waited;
        double speed = 1.0;
        boolean rough;
        boolean reached;
        boolean climbing;
        int stalled;
        int retries;
        double last = Double.MAX_VALUE;
        final Set<BlockPos> doors = new HashSet<>();
    }

    private static final class Slide {
        ResourceKey<Level> dimension;
        Vec3 at;
        Vec3 to;
    }

    // destino que não deu para alcançar
    private static final class Block {
        BlockPos target;
        long until;
        int count;
    }
}
