package com.civilization;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Derrubada das árvores da madeireira (0.49.0), do tamanho que forem.
 * A árvore é o conjunto de toras ligadas às Zonas de Plantio. Só sai a tora que não segura nenhuma outra (pontas dos galhos
 * primeiro, pé do tronco por último), então nenhum galho fica solto no ar. O que já estava solto (galhos sem apoio e
 * folhas sem tronco perto) também é recolhido.
 */
final class Felling {
    // até onde os galhos e a copa podem ir pros lados e para cima, a partir das Zonas de Plantio
    private static final int SIDE = 9;
    private static final int UP = 48;
    private static final int MAX_LOGS = 6000;
    // de quanto em quanto tempo procura galhos e folhas soltos
    private static final int LOOSE_TICKS = 60;
    // distância pros lados em que o lenhador alcança a árvore; pra cima ele corta de pé no chão
    private static final int ARM = 5;

    // cache da madeireira (não salvo)
    static final class Cache {
        long at = Long.MIN_VALUE;
        List<BlockPos> loose = List.of();
        // blocos da planta da própria madeireira; as toras dela não são árvore
        Map<BlockPos, BlockState> plan;
        long planAt = Long.MIN_VALUE;
    }

    private Felling() {
    }

    static boolean wood(BlockState state) {
        return state.is(BlockTags.LOGS) || state.is(Blocks.MANGROVE_ROOTS);
    }

    // folha natural que já não tem tronco por perto
    static boolean looseLeaf(BlockState state) {
        return state.getBlock() instanceof LeavesBlock && !state.getValue(LeavesBlock.PERSISTENT)
            && state.getValue(LeavesBlock.DISTANCE) >= LeavesBlock.DECAY_DISTANCE;
    }

    // O pé da árvore que nasceu nesse lugar, ou null. O mangue nasce suspenso sobre as raízes
    static BlockPos foot(ServerLevel level, BlockPos plant) {
        BlockState state = level.getBlockState(plant);
        if (wood(state)) {
            return plant;
        }
        if (state.isAir()) {
            for (int dy = 1; dy <= 3; dy++) {
                BlockState above = level.getBlockState(plant.above(dy));
                if (above.is(Blocks.MANGROVE_ROOTS)) {
                    return plant.above(dy);
                }
                if (!above.isAir()) {
                    break;
                }
            }
        }
        return null;
    }

    // toras que podem sair agora sem deixar nada pendurado, e galhos e folhas que já estão soltos
    static List<BlockPos> next(ServerLevel level, VillageData.Village village, Zones zones) {
        List<BlockPos> plants = zones.get(Marker.PLANT);
        if (plants.isEmpty()) {
            return List.of();
        }
        long now = level.getGameTime();
        Cache cache = zones.felling;
        if (village != null && (cache.planAt == Long.MIN_VALUE || now < cache.planAt || now - cache.planAt > 6000L)) {
            cache.plan = plan(level, village);
            cache.planAt = now;
        }
        Map<BlockPos, BlockState> plan = cache.plan == null ? Map.of() : cache.plan;
        BlockPos min = plants.get(0), max = min;
        for (BlockPos p : plants) {
            min = BlockPos.min(min, p);
            max = BlockPos.max(max, p);
        }
        BoxArea area = new BoxArea(min.offset(-SIDE, 0, -SIDE), max.offset(SIDE, UP, SIDE));

        List<BlockPos> out = new ArrayList<>(tree(level, village, plants, area, plan));
        if (now < cache.at || now - cache.at >= LOOSE_TICKS || cache.at == Long.MIN_VALUE) {
            cache.loose = loose(level, area, plan);
            cache.at = now;
        }
        for (BlockPos p : cache.loose) {
            BlockState state = level.isLoaded(p) ? level.getBlockState(p) : Blocks.AIR.defaultBlockState();
            if (wood(state) || looseLeaf(state)) {
                out.add(p);
            }
        }
        return out;
    }

    private static Map<BlockPos, BlockState> plan(ServerLevel level, VillageData.Village village) {
        BlockPos pivot = village.works.get(Job.LENHADOR);
        Footprints.Match match = pivot == null ? null : Footprints.standingAt(level, pivot);
        if (match == null) {
            return Map.of();
        }
        for (BoxArea box : village.buildings) {
            if (box.contains(pivot)) {
                Map<BlockPos, BlockState> out = new HashMap<>();
                for (Blueprint.Piece piece : match.entry().plan().rotated(match.rotation()).pieces()) {
                    if (!piece.state().isAir() && Marker.of(piece.state()) == null) {
                        out.put(box.min().offset(piece.pos()).immutable(), piece.state());
                    }
                }
                return out;
            }
        }
        return Map.of();
    }

    private static List<BlockPos> tree(
        ServerLevel level, VillageData.Village village, List<BlockPos> plants, BoxArea area, Map<BlockPos, BlockState> plan
    ) {
        Set<BlockPos> feet = new HashSet<>();
        for (BlockPos p : plants) {
            BlockPos foot = level.isLoaded(p) ? foot(level, p) : null;
            if (foot != null) {
                feet.add(foot);
            }
        }
        if (feet.isEmpty()) {
            return List.of();
        }
        // tronco 2x2 que passou da zona: as toras vizinhas no mesmo chão são da mesma árvore
        for (BlockPos p : List.copyOf(feet)) {
            BlockState own = level.getBlockState(p);
            for (BlockPos q : BlockPos.betweenClosed(p.offset(-1, 0, -1), p.offset(1, 0, 1))) {
                if (!plan.containsKey(q) && level.isLoaded(q) && own.is(BlockTags.LOGS) && level.getBlockState(q).is(own.getBlock())) {
                    feet.add(q.immutable());
                }
            }
        }

        BlockPos works = village == null ? null : village.works.get(Job.LENHADOR);
        List<BoxArea> others = village == null ? List.of()
            : village.buildings.stream().filter(b -> works == null || !b.contains(works)).toList();

        // tudo que está ligado às árvores, e as toras que são de outra coisa (árvore de fora, poste, cerca, parede)
        Set<BlockPos> all = new HashSet<>(feet);
        Set<BlockPos> foreign = new HashSet<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>(feet);
        while (!queue.isEmpty() && all.size() < MAX_LOGS) {
            BlockPos p = queue.poll();
            for (BlockPos q : BlockPos.betweenClosed(p.offset(-1, -1, -1), p.offset(1, 1, 1))) {
                if (!inside(area, q) || all.contains(q) || !level.isLoaded(q) || !wood(level.getBlockState(q)) || own(plan, q)
                    || others.stream().anyMatch(b -> b.contains(q))) {
                    continue;
                }
                BlockPos n = q.immutable();
                all.add(n);
                queue.add(n);
                if (!level.getBlockState(n).is(Blocks.MANGROVE_ROOTS) && held(level, n, plan)) {
                    foreign.add(n);
                }
            }
        }

        // cada tora é do pé mais próximo, seguindo a madeira; a que não leva a nenhuma outra é uma ponta
        Map<BlockPos, Boolean> mine = new HashMap<>();
        Map<BlockPos, BlockPos> from = new HashMap<>();
        Set<BlockPos> holds = new HashSet<>();
        List<BlockPos> order = new ArrayList<>();
        for (BlockPos p : feet) {
            mine.put(p, true);
            queue.add(p);
        }
        for (BlockPos p : foreign) {
            if (mine.putIfAbsent(p, false) == null) {
                queue.add(p);
            }
        }
        while (!queue.isEmpty()) {
            BlockPos p = queue.poll();
            boolean owner = mine.get(p);
            if (owner) {
                order.add(p);
            }
            for (BlockPos q : BlockPos.betweenClosed(p.offset(-1, -1, -1), p.offset(1, 1, 1))) {
                if (all.contains(q) && !mine.containsKey(q)) {
                    BlockPos n = q.immutable();
                    mine.put(n, owner);
                    from.put(n, p);
                    queue.add(n);
                }
            }
        }
        for (BlockPos p : order) {
            BlockPos parent = from.get(p);
            if (parent != null) {
                holds.add(parent);
            }
        }
        order.removeIf(holds::contains);
        return order;
    }

    // folhas sem tronco e galhos que não encostam em nada que os segure
    private static List<BlockPos> loose(ServerLevel level, BoxArea area, Map<BlockPos, BlockState> plan) {
        List<BlockPos> out = new ArrayList<>();
        Set<BlockPos> seen = new HashSet<>();
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int x = area.min().getX(); x <= area.max().getX(); x++) {
            for (int z = area.min().getZ(); z <= area.max().getZ(); z++) {
                if (!level.isLoaded(at.set(x, area.min().getY(), z))) {
                    continue;
                }
                int top = Math.min(area.max().getY(), level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) - 1);
                for (int y = area.min().getY(); y <= top; y++) {
                    BlockState state = level.getBlockState(at.set(x, y, z));
                    if (looseLeaf(state)) {
                        out.add(at.immutable());
                    } else if (wood(state) && !seen.contains(at)) {
                        List<BlockPos> branch = branch(level, area, plan, at.immutable(), seen);
                        if (branch != null) {
                            out.addAll(branch);
                        }
                    }
                }
            }
        }
        return out;
    }

    // o pedaço de madeira inteiro, se ele está solto no ar; null se algo o segura ou se ele sai da área
    private static List<BlockPos> branch(ServerLevel level, BoxArea area, Map<BlockPos, BlockState> plan, BlockPos start, Set<BlockPos> seen) {
        List<BlockPos> out = new ArrayList<>();
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        queue.add(start);
        seen.add(start);
        boolean free = true;
        while (!queue.isEmpty()) {
            BlockPos p = queue.poll();
            out.add(p);
            if (free && (own(plan, p) || touches(level, p))) {
                free = false;
            }
            for (BlockPos q : BlockPos.betweenClosed(p.offset(-1, -1, -1), p.offset(1, 1, 1))) {
                if (seen.contains(q)) {
                    continue;
                }
                if (!level.isLoaded(q)) {
                    free = false;
                } else if (wood(level.getBlockState(q))) {
                    if (!inside(area, q)) {
                        free = false;
                        continue;
                    }
                    BlockPos n = q.immutable();
                    seen.add(n);
                    queue.add(n);
                }
            }
        }
        return free ? out : null;
    }

    private static boolean inside(BoxArea area, BlockPos p) {
        return p.getX() >= area.min().getX() && p.getX() <= area.max().getX() && p.getY() >= area.min().getY() && p.getY() <= area.max().getY()
            && p.getZ() >= area.min().getZ() && p.getZ() <= area.max().getZ();
    }

    // tora que faz parte da planta da madeireira (parede, pilha de toras)
    private static boolean own(Map<BlockPos, BlockState> plan, BlockPos p) {
        BlockState state = plan.get(p);
        return state != null && wood(state);
    }

    // bloco firme que não é madeira, folha nem coisa que cresce na árvore
    private static boolean firm(ServerLevel level, BlockPos p) {
        if (!level.isLoaded(p)) {
            return true;
        }
        BlockState state = level.getBlockState(p);
        return !state.isAir() && !wood(state) && !(state.getBlock() instanceof LeavesBlock) && !state.is(Blocks.BEE_NEST) && !state.is(Blocks.COCOA)
            && !state.is(Blocks.SNOW) && !state.is(Blocks.MOSS_CARPET) && !state.getCollisionShape(level, p).isEmpty();
    }

    private static boolean ground(BlockState state) {
        return state.is(BlockTags.DIRT) || state.is(BlockTags.SAND) || state.is(BlockTags.BASE_STONE_OVERWORLD);
    }

    private static boolean touches(ServerLevel level, BlockPos p) {
        for (Direction d : Direction.values()) {
            if (firm(level, p.relative(d))) {
                return true;
            }
        }
        return false;
    }

    // tora de outra coisa: tem chão ou alicerce embaixo (árvore de fora, poste, parede)
    private static boolean held(ServerLevel level, BlockPos p, Map<BlockPos, BlockState> plan) {
        BlockPos below = p.below();
        return firm(level, below) && (ground(level.getBlockState(below)) || !plan.containsKey(below));
    }

    // alcance ----------------

    static boolean reaches(Mob mob, BlockPos pos) {
        int dx = Math.abs(mob.getBlockX() - pos.getX()), dz = Math.abs(mob.getBlockZ() - pos.getZ()), dy = pos.getY() - mob.getBlockY();
        return dx <= ARM && dz <= ARM && dy >= -4 && dy <= UP + 4;
    }

    // um lugar firme no chão, embaixo ou ao lado do que vai cortar (nunca em cima da copa)
    static BlockPos stand(ServerLevel level, BlockPos target, Mob mob, int plantY) {
        Pathfinder.Terrain terrain = Walking.terrain(level, null);
        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;
        int from = Math.min(target.getY() + 4, plantY + 6), to = Math.max(target.getY() - UP, plantY - 6);
        for (int dx = -ARM; dx <= ARM; dx++) {
            for (int dz = -ARM; dz <= ARM; dz++) {
                int x = target.getX() + dx, z = target.getZ() + dz;
                for (int y = from; y >= to; y--) {
                    BlockPos p = new BlockPos(x, y, z);
                    if (p.equals(target) || p.below().equals(target) || !level.isLoaded(p) || !Pathfinder.standable(terrain, x, y, z)) {
                        continue;
                    }
                    BlockState floor = level.getBlockState(p.below());
                    if (wood(floor) || floor.getBlock() instanceof LeavesBlock) {
                        continue;
                    }
                    double score = Math.sqrt(dx * dx + dz * dz) + Math.abs(y - plantY) * 3.0 + (dx == 0 && dz == 0 ? 3.0 : 0.0)
                        + Math.sqrt(mob.blockPosition().distSqr(p)) * 0.3;
                    if (score < bestScore) {
                        bestScore = score;
                        best = p;
                    }
                }
            }
        }
        return best;
    }
}
