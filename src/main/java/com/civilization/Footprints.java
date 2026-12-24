package com.civilization;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Espaço que cada construção ocupa no terreno, contando até o último nível dela.
 *
 * Duas construções nunca podem se sobrepor: ao começar uma obra, o espaço do último nível dela é comparado com o
 * espaço do último nível de tudo o que já existe ou está em obra. Só o terreno conta (x e z); a altura não importa.
 *
 * Nada disso é salvo: o espaço é descoberto na hora, pela área da construção, pelo bloco dela e pelas plantas, e por
 * isso vale também para mundos antigos.
 */
final class Footprints {
    // cidades com o centro mais longe que isso nao têm como encostar na obra
    private static final int REACH = 320;

    private Footprints() {
    }

    // retângulo no chão, com as bordas incluídas
    record Rect(int x0, int z0, int x1, int z1) {
        static Rect of(BoxArea box) {
            return new Rect(box.min().getX(), box.min().getZ(), box.max().getX(), box.max().getZ());
        }

        static Rect of(BlockPos origin, int sizeX, int sizeZ) {
            return new Rect(origin.getX(), origin.getZ(), origin.getX() + sizeX - 1, origin.getZ() + sizeZ - 1);
        }

        boolean overlaps(Rect o) {
            return this.x0 <= o.x1 && this.x1 >= o.x0 && this.z0 <= o.z1 && this.z1 >= o.z0;
        }

        boolean contains(Rect o) {
            return this.x0 <= o.x0 && this.z0 <= o.z0 && this.x1 >= o.x1 && this.z1 >= o.z1;
        }

        Rect cut(Rect o) {
            return new Rect(Math.max(this.x0, o.x0), Math.max(this.z0, o.z0), Math.min(this.x1, o.x1), Math.min(this.z1, o.z1));
        }

        Rect join(Rect o) {
            return new Rect(Math.min(this.x0, o.x0), Math.min(this.z0, o.z0), Math.max(this.x1, o.x1), Math.max(this.z1, o.z1));
        }
    }

    // qual planta foi usada numa construção e para que lado ela foi girada
    record Match(Library.Entry entry, Rotation rotation) {
    }

    /**
     * Espaço ocupado: now = o que está de pé (ou em obra), all = now e os níveis seguintes.
     * key e pivot são null quando a área não tem bloco de construção registrado; match é null se a planta não foi achada.
     */
    record Taken(String key, BlockPos pivot, Rect now, List<Rect> all, boolean site, Match match) {
    }

    // o que já existe

    // construções e obras de todas as cidades em volta de um ponto
    static List<Taken> taken(ServerLevel level, BlockPos around) {
        MinecraftServer server = level.getServer();
        List<Taken> out = new ArrayList<>();
        for (VillageData.Village v : VillageData.get(server).villages) {
            if (v.dimension != level.dimension() || v.center == null || v.center.distSqr(around) > (double)REACH * REACH) {
                continue;
            }

            for (BoxArea box : v.buildings) {
                Taken t = building(level, v, box);
                if (t != null) {
                    out.add(t);
                }
            }

            for (ConstructionData.Site site : ConstructionManager.villageSites(server, v.id)) {
                BlockPos pivot = pivot(site.plan, site.origin);
                String key = pivot == null ? null : Levels.target(site.plan);
                BoxArea box = BoxArea.of(site.origin, site.plan);
                Match match = key == null ? null : match(level, key, pivot, site.plan.level(), box, site.plan);
                out.add(new Taken(key, pivot, Rect.of(box), all(server, key, pivot, site.plan.level(), Rect.of(box), match), true, match));
            }
        }

        return out;
    }

    // lugares já escolhidos pelos pedidos do prefeito que esperam resposta
    static List<Taken> proposed(MinecraftServer server, VillageData.Village village) {
        List<Taken> out = new ArrayList<>();
        for (Proposals.Proposal p : village.proposals) {
            Rect now = Rect.of(p.origin, p.sizeX, p.sizeZ);
            Blueprint plan = p.plan(server);
            out.add(new Taken(p.block, p.pivot, now, plan == null ? List.of(now) : reserve(server, plan, p.origin), false, null));
        }

        return out;
    }

    private static Taken building(ServerLevel level, VillageData.Village v, BoxArea box) {
        String key = null;
        BlockPos pivot = null;
        int at = 0;
        for (Map.Entry<BlockPos, String> e : registered(v).entrySet()) {
            if (!box.contains(e.getKey())) {
                continue;
            }

            int current = Math.max(1, e.getValue().equals(Levels.HOUSE) ? v.house(e.getKey()).level : Levels.of(v, e.getValue()));
            Match match = match(level, e.getValue(), e.getKey(), current, box, null);
            if (match != null) {
                Rect now = Rect.of(box);
                return new Taken(e.getValue(), e.getKey(), now, all(level.getServer(), e.getValue(), e.getKey(), current, now, match), false, match);
            }

            key = e.getValue();
            pivot = e.getKey();
            at = current;
        }

        Rect now = Rect.of(box);
        if (key == null) {
            // sem bloco registrado: enfeite, construção que mudou de lugar ou já demolida (aí o terreno está livre)
            return standing(level, box) ? new Taken(null, null, now, List.of(now), false, null) : null;
        }

        return new Taken(key, pivot, now, all(level.getServer(), key, pivot, at, now, null), false, null);
    }

    // blocos das construções prontas da cidade, com o id de cada um
    private static Map<BlockPos, String> registered(VillageData.Village v) {
        Map<BlockPos, String> out = new HashMap<>();
        out.put(v.center, Levels.HALL);
        if (v.hut != null && v.built.contains(Levels.HUT)) {
            out.put(v.hut, Levels.HUT);
        }

        if (v.warehouse != null && v.built.contains("warehouse")) {
            out.put(v.warehouse, "warehouse");
        }

        v.works.forEach((job, pos) -> {
            if (v.built.contains(job.blockId)) {
                out.put(pos, job.blockId);
            }
        });
        for (VillageData.House h : v.houses) {
            if (h.built) {
                out.put(h.pos, Levels.HOUSE);
            }
        }

        return out;
    }

    // ainda tem construção ali? (blocos trabalhados em pelo menos um quarto da área)
    private static boolean standing(ServerLevel level, BoxArea box) {
        BlockPos a = box.min();
        BlockPos b = box.max();
        if (!level.hasChunksAt(a, b)) {
            return true;
        }

        int need = Math.max(1, (b.getX() - a.getX() + 1) * (b.getZ() - a.getZ() + 1) / 4);
        for (BlockPos p : BlockPos.betweenClosed(a, b)) {
            BlockState s = level.getBlockState(p);
            boolean natural = s.isAir() || s.canBeReplaced() || s.is(BlockTags.DIRT) || s.is(BlockTags.SAND) || s.is(BlockTags.BASE_STONE_OVERWORLD)
                || s.is(BlockTags.LOGS) || s.is(BlockTags.LEAVES) || s.is(BlockTags.FLOWERS) || s.is(BlockTags.SAPLINGS) || s.is(BlockTags.SNOW)
                || s.is(BlockTags.TERRACOTTA) || s.is(Blocks.GRAVEL) || s.is(Blocks.CLAY) || s.is(Blocks.SANDSTONE) || s.is(Blocks.DIRT_PATH)
                || s.is(Blocks.FARMLAND);
            if (!natural && --need <= 0) {
                return true;
            }
        }

        return false;
    }

    // plantas

    // lugar do bloco da construção que a planta representa, ou null se ela não tiver nenhum
    static BlockPos pivot(Blueprint plan, BlockPos origin) {
        String key = Levels.target(plan);
        if (key != null) {
            for (Blueprint.Piece piece : plan.pieces()) {
                Block block = piece.state().getBlock();
                if (Levels.levelled(block) && Levels.key(block).equals(key)) {
                    return origin.offset(piece.pos());
                }
            }
        }

        return null;
    }

    // todos os níveis da planta posta em origin, do nível dela até o último
    static List<Rect> reserve(MinecraftServer server, Blueprint plan, BlockPos origin) {
        BlockPos pivot = pivot(plan, origin);
        String key = pivot == null ? null : Levels.target(plan);
        BoxArea box = BoxArea.of(origin, plan);
        return all(server, key, pivot, plan.level(), Rect.of(box), key == null ? null : match(server, key, pivot, plan.level(), box, plan, null));
    }

    // menor retângulo com todos os níveis
    static Rect bounds(List<Rect> rects) {
        return rects.stream().reduce(Rect::join).orElseThrow();
    }

    private static List<Rect> all(MinecraftServer server, String key, BlockPos pivot, int level, Rect now, Match match) {
        List<Rect> out = new ArrayList<>();
        out.add(now);
        if (key == null) {
            return out;
        }

        for (int n = level + 1; n <= Levels.MAX; n++) {
            Library.Entry next = next(server, key, n, match == null ? null : match.entry);
            if (next == null) {
                continue;
            }

            // sem saber o lado da construção, guarda espaço pros quatro
            for (Rotation rotation : match == null ? Rotation.values() : new Rotation[]{match.rotation}) {
                Rect r = rect(next, rotation, pivot);
                if (!out.contains(r)) {
                    out.add(r);
                }
            }
        }

        return out;
    }

    // planta do nível pedido: a da mesma construção, senão outra do mesmo projeto, senão a primeira que servir
    private static Library.Entry next(MinecraftServer server, String key, int level, Library.Entry from) {
        Library.Entry best = null;
        int bestScore = -1;
        for (Library.Entry e : Library.index(server)) {
            if (e.plan().level() == level && key.equals(e.key())) {
                int score = from == null || !e.ref().project().equalsIgnoreCase(from.ref().project()) ? 0
                    : Planner.group(e.ref()).equalsIgnoreCase(Planner.group(from.ref())) ? 2 : 1;
                if (score > bestScore) {
                    bestScore = score;
                    best = e;
                }
            }
        }

        return best;
    }

    private static Rect rect(Library.Entry e, Rotation rotation, BlockPos pivot) {
        BlockPos p = turn(e.pivot(), e.plan(), rotation);
        boolean swap = rotation == Rotation.CLOCKWISE_90 || rotation == Rotation.COUNTERCLOCKWISE_90;
        return Rect.of(pivot.subtract(p), swap ? e.plan().sizeZ() : e.plan().sizeX(), swap ? e.plan().sizeX() : e.plan().sizeZ());
    }

    // mesma conta de Blueprint.rotated, pra um ponto só
    private static BlockPos turn(BlockPos p, Blueprint plan, Rotation rotation) {
        return switch (rotation) {
            case CLOCKWISE_90 -> new BlockPos(plan.sizeZ() - 1 - p.getZ(), p.getY(), p.getX());
            case CLOCKWISE_180 -> new BlockPos(plan.sizeX() - 1 - p.getX(), p.getY(), plan.sizeZ() - 1 - p.getZ());
            case COUNTERCLOCKWISE_90 -> new BlockPos(p.getZ(), p.getY(), plan.sizeX() - 1 - p.getX());
            default -> p;
        };
    }

    private static Match match(ServerLevel level, String key, BlockPos pivot, int current, BoxArea box, Blueprint plan) {
        return match(level.getServer(), key, pivot, current, box, plan, level);
    }

    /**
     * Acha a planta (e o giro) que ocupa exatamente essa área com o bloco nesse lugar. No empate, fica a que mais se
     * parece com plan, se houver, ou com os blocos do mundo.
     */
    private static Match match(MinecraftServer server, String key, BlockPos pivot, int current, BoxArea box, Blueprint plan, ServerLevel level) {
        List<Match> fit = new ArrayList<>();
        Rect area = Rect.of(box);
        int height = box.max().getY() - box.min().getY() + 1;
        for (Library.Entry e : Library.index(server)) {
            if (e.plan().level() == current && key.equals(e.key()) && e.plan().sizeY() == height
                && pivot.getY() - e.pivot().getY() == box.min().getY()) {
                for (Rotation rotation : Rotation.values()) {
                    if (rect(e, rotation, pivot).equals(area)) {
                        fit.add(new Match(e, rotation));
                    }
                }
            }
        }

        if (fit.size() <= 1 || plan == null && !level.hasChunksAt(box.min(), box.max())) {
            return fit.isEmpty() ? null : fit.get(0);
        }

        Map<BlockPos, BlockState> known = new HashMap<>();
        if (plan != null) {
            plan.pieces().forEach(p -> known.put(p.pos(), p.state()));
        }

        Match best = null;
        int bestScore = -1;
        for (Match m : fit) {
            int score = 0;
            for (Blueprint.Piece p : m.entry.plan().rotated(m.rotation).pieces()) {
                if (!p.state().isAir() && Marker.of(p.state()) == null) {
                    BlockState there = plan != null ? known.get(p.pos()) : level.getBlockState(box.min().offset(p.pos()));
                    if (there != null && (there == p.state() || plan == null && there.is(p.state().getBlock()))) {
                        score++;
                    }
                }
            }

            if (score > bestScore) {
                bestScore = score;
                best = m;
            }
        }

        return best;
    }

    // planta e giro da construção pronta que tem o bloco nesse lugar, ou null
    static Match standingAt(ServerLevel level, BlockPos pivot) {
        for (VillageData.Village v : VillageData.get(level.getServer()).villages) {
            if (v.dimension == level.dimension() && v.center != null && v.center.distSqr(pivot) <= (double)REACH * REACH) {
                for (BoxArea box : v.buildings) {
                    if (box.contains(pivot)) {
                        Taken t = building(level, v, box);
                        if (t != null && t.match != null && pivot.equals(t.pivot)) {
                            return t.match;
                        }
                    }
                }
            }
        }

        return null;
    }

    // a regra

    /**
     * null se a planta pode ser construída ali; senão, a mensagem dizendo em qual construção ela bateria.
     * house = casa que vai receber a planta, quando for uma evolução de casa.
     */
    static MutableComponent check(ServerLevel level, VillageData.Village village, Blueprint plan, BlockPos origin, VillageData.House house) {
        String key = Levels.target(plan);
        BlockPos pivot = pivot(plan, origin);
        Rect now = Rect.of(origin, plan.sizeX(), plan.sizeZ());
        List<Rect> all = reserve(level.getServer(), plan, origin);
        List<Taken> taken = taken(level, origin);

        // a própria construção, quando a obra é pra evoluir ou refazer
        BlockPos old = plan.level() <= 1 ? pivot : Levels.HOUSE.equals(key) ? (house == null ? null : house.pos) : position(village, key);
        List<Taken> self = new ArrayList<>();
        if (key != null) {
            for (Taken t : taken) {
                if (!t.site && key.equals(t.key) && t.pivot.equals(old) && (t.match != null || plan.level() > 1)) {
                    self.add(t);
                }
            }
        } else {
            // enfeite sem bloco: a mesma área é a mesma construção
            for (Taken t : taken) {
                if (!t.site && t.key == null && t.now.equals(now)) {
                    self.add(t);
                }
            }
        }

        boolean inPlace = pivot == null || pivot.equals(old);
        for (Taken t : taken) {
            if (self.contains(t)) {
                continue;
            }

            for (Rect mine : all) {
                for (Rect other : t.all) {
                    // em mundos antigos as duas já podem estar sobrepostas: o que a construção já ocupava não conta de novo
                    boolean known = inPlace && mine.overlaps(other) && self.stream().anyMatch(s -> s.all.stream().anyMatch(r -> r.contains(mine.cut(other))));
                    if (mine.overlaps(other) && !known) {
                        return message(plan, t, mine, other, !self.isEmpty() && inPlace);
                    }
                }
            }

            // ...mas ela também não pode crescer por cima do que já está de pé
            if (now.overlaps(t.now) && self.stream().noneMatch(s -> s.now.contains(now.cut(t.now)))) {
                return message(plan, t, now, t.now, !self.isEmpty() && inPlace);
            }
        }

        return null;
    }

    private static BlockPos position(VillageData.Village v, String key) {
        if (Levels.HALL.equals(key)) {
            return v.center;
        } else if (Levels.HUT.equals(key)) {
            return v.hut;
        } else if ("warehouse".equals(key)) {
            return v.warehouse;
        }

        for (Map.Entry<Job, BlockPos> e : v.works.entrySet()) {
            if (e.getKey().blockId.equals(key)) {
                return e.getValue();
            }
        }

        return null;
    }

    private static MutableComponent message(Blueprint plan, Taken t, Rect mine, Rect other, boolean upgrade) {
        Component name = t.key == null ? Lang.tr("msg.overlap_other") : Levels.name(t.key);
        BlockPos at = t.pivot != null ? t.pivot : new BlockPos((t.now.x0 + t.now.x1) / 2, 0, (t.now.z0 + t.now.z1) / 2);
        String where = at.getX() + ", " + at.getZ();
        if (upgrade) {
            return Lang.tr("msg.overlap_upgrade", plan.level(), name, where);
        }

        // para que lado é mais curto sair de cima da outra
        int[] move = {mine.z1 - other.z0 + 1, other.z1 - mine.z0 + 1, mine.x1 - other.x0 + 1, other.x1 - mine.x0 + 1};
        String[] side = {"north", "south", "west", "east"};
        int best = 0;
        for (int i = 1; i < 4; i++) {
            if (move[i] < move[best]) {
                best = i;
            }
        }

        return Lang.tr("msg.overlap", name, where, move[best], Lang.tr("dir." + side[best]));
    }
}
