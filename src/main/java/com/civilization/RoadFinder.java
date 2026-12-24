package com.civilization;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.StemBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Traça uma rua: o caminho mais barato entre duas entradas. Prefere ruas que já existem, chão natural, reta e terreno
 * plano; desvia de construções, obras, plantações e coisas feitas pelos jogadores. Os pontos são onde se pisa
 * (o bloco de cima do chão).
 */
final class RoadFinder {
    private static final int LIMIT = 24000;
    private static final double REUSE = 0.35;
    private static final double BLOCKED = -1.0;

    private final ServerLevel level;
    private final VillageData.Village village;
    private final List<Footprints.Rect> hard = new ArrayList<>();
    private final List<Footprints.Rect> soft = new ArrayList<>();
    private final List<Footprints.Rect> own = new ArrayList<>();
    private final CityLayout.Grid grid;
    private final Set<Long> planned = new HashSet<>();
    private final Map<Long, Double> cost = new HashMap<>();
    private Map<BlockPos, BlockPos> from = new HashMap<>();
    private BlockPos nearest;
    private BlockPos origin;

    // a e b = terrenos das construções nas duas pontas (a rua pode passar por dentro deles), ou null
    RoadFinder(ServerLevel level, VillageData.Village village, Footprints.Rect a, Footprints.Rect b) {
        this.level = level;
        this.village = village;
        this.grid = village.auto ? CityLayout.grid(level, village) : null;
        if (a != null) {
            this.own.add(a);
        }

        if (b != null) {
            this.own.add(b);
        }

        for (Footprints.Taken t : Footprints.taken(level, village.roadAt != null && village.roadTo != null ? village.roadAt : village.center)) {
            if (!this.own.contains(t.now())) {
                this.hard.add(t.now());
            }

            t.all().stream().filter(r -> !r.equals(t.now())).forEach(this.soft::add);
        }

        // enfeites das ruas: melhor dar a volta
        village.decor.forEach(d -> this.soft.add(Footprints.Rect.of(d)));
        village.roadQueue.forEach(p -> this.planned.add(p.asLong()));
    }

    private static boolean in(List<Footprints.Rect> rects, int x, int z, int grow) {
        for (Footprints.Rect r : rects) {
            if (x >= r.x0() - grow && x <= r.x1() + grow && z >= r.z0() - grow && z <= r.z1() + grow) {
                return true;
            }
        }

        return false;
    }

    // dá pra passar pelo bloco (ar, capim, tapete, o próprio bloco Entrada...)
    private boolean open(BlockPos p, BlockState s, boolean mine) {
        if (s.isAir()) {
            return true;
        }

        if (!s.getFluidState().isEmpty() || s.getBlock() instanceof CropBlock || s.getBlock() instanceof StemBlock || s.is(BlockTags.SAPLINGS)
            || s.is(Blocks.SWEET_BERRY_BUSH) || s.is(BlockTags.FIRE)) {
            return false;
        }

        return s.getCollisionShape(this.level, p).isEmpty() || mine && s.getBlock() instanceof FenceGateBlock;
    }

    private double cost(int x, int y, int z) {
        return this.cost.computeIfAbsent(BlockPos.asLong(x, y, z), k -> this.measure(new BlockPos(x, y, z)));
    }

    private double measure(BlockPos feet) {
        int x = feet.getX();
        int z = feet.getZ();
        if (!Cities.ready(this.level, x - 1, z - 1, x + 1, z + 1)) {
            return BLOCKED;
        }

        boolean mine = in(this.own, x, z, 0);
        if (!mine && in(this.hard, x, z, 0)) {
            return BLOCKED;
        }

        BlockPos under = feet.below();
        BlockState ground = this.level.getBlockState(under);
        if (!this.open(feet, this.level.getBlockState(feet), mine) || !this.open(feet.above(), this.level.getBlockState(feet.above()), mine)) {
            return BLOCKED;
        }

        double c;
        if (this.village.paved.contains(under.asLong()) || this.planned.contains(under.asLong())) {
            return REUSE;
        } else if (!ground.getFluidState().isEmpty()) {
            // ponte: só sobre água parada
            if (!ground.getFluidState().is(FluidTags.WATER) || !ground.getFluidState().isSource() || !ground.canBeReplaced()) {
                return BLOCKED;
            }

            c = 4.0;
        } else if (Roads.natural(ground)) {
            // cidade de NPC: puxa pras ruas do traçado (CityLayout)
            c = this.grid != null && this.grid.onStreet(x, z) ? 0.6 : 1.0;
        } else if (ground.is(Blocks.FARMLAND) || ground.is(BlockTags.LEAVES) || ground.is(BlockTags.LOGS)
            || !ground.isFaceSturdy(this.level, under, Direction.UP)) {
            return BLOCKED;
        } else {
            c = 2.5;
        }

        if (mine) {
            c += 1.0;
        } else {
            // embaixo de um teto que não é árvore: casa ou base de alguém
            if (this.level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) > feet.getY() + 1) {
                c += 6.0;
            }

            // folga dos muros e do espaço que as construções ainda vão ocupar
            if (in(this.hard, x, z, 1)) {
                c += 1.5;
            }

            if (in(this.soft, x, z, 0)) {
                c += 3.0;
            }

            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos side = feet.relative(d);
                if (!this.level.getBlockState(side).getCollisionShape(this.level, side).isEmpty()) {
                    c += 0.4;
                }
            }
        }

        return c;
    }

    private record Open(BlockPos pos, double score) {
    }

    // caminho de start até a menos de near blocos de um dos goals, ou null
    List<BlockPos> find(BlockPos start, Collection<BlockPos> goals, int near) {
        PriorityQueue<Open> open = new PriorityQueue<>((a, b) -> Double.compare(a.score, b.score));
        Map<BlockPos, Double> best = new HashMap<>();
        Set<BlockPos> done = new HashSet<>();
        this.from = new HashMap<>();
        this.origin = start;
        this.nearest = start;
        double nearestLeft = left(start, goals);
        best.put(start, 0.0);
        open.add(new Open(start, 0.0));
        while (!open.isEmpty() && done.size() < LIMIT) {
            BlockPos at = open.poll().pos;
            if (!done.add(at)) {
                continue;
            }

            for (BlockPos g : goals) {
                if (Math.abs(g.getX() - at.getX()) + Math.abs(g.getZ() - at.getZ()) <= near && (near > 0 || Math.abs(g.getY() - at.getY()) <= 1)) {
                    return this.trace(at);
                }
            }

            double l = left(at, goals);
            if (l < nearestLeft) {
                nearestLeft = l;
                this.nearest = at;
            }

            BlockPos prev = this.from.get(at);
            for (Direction d : Direction.Plane.HORIZONTAL) {
                for (int dy = 1; dy >= -1; dy--) {
                    BlockPos to = at.offset(d.getStepX(), dy, d.getStepZ());
                    if (done.contains(to)) {
                        continue;
                    }

                    double c = this.cost(to.getX(), to.getY(), to.getZ());
                    if (c < 0) {
                        continue;
                    }

                    // pra subir ou descer precisa de espaço pra cabeça
                    BlockPos head = (dy > 0 ? at : to).above(2);
                    if (dy != 0 && !this.level.getBlockState(head).getCollisionShape(this.level, head).isEmpty()) {
                        continue;
                    }

                    c += dy == 0 ? 0.0 : 1.5;
                    if (prev != null && (at.getX() - prev.getX() != d.getStepX() || at.getZ() - prev.getZ() != d.getStepZ())) {
                        c += 0.7;
                    }

                    double sum = best.get(at) + c;
                    if (sum < best.getOrDefault(to, Double.MAX_VALUE)) {
                        best.put(to, sum);
                        this.from.put(to, at);
                        open.add(new Open(to, sum + left(to, goals) * REUSE));
                    }
                }
            }
        }

        return null;
    }

    // depois de um find sem resultado: até o ponto mais perto do destino, se avançou pelo menos min blocos
    List<BlockPos> closest(int min) {
        List<BlockPos> path = this.nearest == null ? List.of() : this.trace(this.nearest);
        return this.nearest != null && this.nearest.distManhattan(this.origin) >= min ? path : null;
    }

    private static double left(BlockPos p, Collection<BlockPos> goals) {
        double out = Double.MAX_VALUE;
        for (BlockPos g : goals) {
            out = Math.min(out, Math.abs(g.getX() - p.getX()) + Math.abs(g.getZ() - p.getZ()));
        }

        return out;
    }

    private List<BlockPos> trace(BlockPos end) {
        List<BlockPos> out = new ArrayList<>();
        for (BlockPos p = end; p != null; p = this.from.get(p)) {
            out.add(p);
        }

        Collections.reverse(out);
        return out;
    }
}
