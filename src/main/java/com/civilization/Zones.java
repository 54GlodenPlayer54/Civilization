package com.civilization;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.Blocks;

/**
 * Zonas de uma construção, tiradas dos blocos de referência da planta (em coordenadas do mundo).
 * Azul = plantio, vermelho = quebra constante, amarelo = colocação (escadas da mina) e os marcadores extras.
 */
final class Zones {
    final Map<Marker, List<BlockPos>> points = new EnumMap<>(Marker.class);
    // cache da mina (não salvo)
    private Mine mine;
    // primeira camada da mina ainda não verificada (cache, não salvo)
    int checkedLayer = Integer.MAX_VALUE;
    // composteira da fazenda e quando procurar de novo (cache, não salvo)
    BlockPos composter;
    long composterAt;
    long checkedAt;
    // minérios achados perto do poço que o minerador ainda vai tirar (cache, não salvo)
    final java.util.Set<BlockPos> ores = new java.util.HashSet<>();

    // árvores da madeireira (cache, não salvo)
    final Felling.Cache felling = new Felling.Cache();

    List<BlockPos> get(Marker marker) {
        return this.points.getOrDefault(marker, List.of());
    }

    boolean isEmpty() {
        return this.points.values().stream().allMatch(List::isEmpty);
    }

    // lê os marcadores de uma planta já girada, posicionada em origin
    static Zones collect(Blueprint plan, BlockPos origin) {
        Zones zones = new Zones();
        for (Blueprint.Piece piece : plan.pieces()) {
            Marker marker = Marker.of(piece.state());
            if (marker != null && marker != Marker.CLOUD) {
                zones.points.computeIfAbsent(marker, k -> new ArrayList<>()).add(origin.offset(piece.pos()).immutable());
            }
        }
        return zones;
    }

    // a planta que o construtor faz: marcadores viram ar e o Bloco de Nuvem some
    static Blueprint strip(Blueprint plan) {
        boolean any = plan.pieces().stream().anyMatch(p -> Marker.of(p.state()) != null);
        if (!any) {
            return plan;
        }
        List<Blueprint.Piece> out = new ArrayList<>(plan.pieces().size());
        for (Blueprint.Piece piece : plan.pieces()) {
            Marker marker = Marker.of(piece.state());
            if (marker == null) {
                out.add(piece);
            } else if (marker != Marker.CLOUD) {
                out.add(new Blueprint.Piece(piece.pos(), Blocks.AIR.defaultBlockState(), null));
            }
        }
        return new Blueprint(plan.name(), plan.sizeX(), plan.sizeY(), plan.sizeZ(), out, plan.level());
    }

    CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        this.points.forEach((marker, list) -> tag.putLongArray(marker.key, list.stream().mapToLong(BlockPos::asLong).toArray()));
        return tag;
    }

    static Zones load(CompoundTag tag) {
        Zones zones = new Zones();
        for (String key : tag.getAllKeys()) {
            Marker marker = Marker.byKey(key);
            if (marker != null) {
                List<BlockPos> list = new ArrayList<>();
                for (long l : tag.getLongArray(key)) {
                    list.add(BlockPos.of(l));
                }
                zones.points.put(marker, list);
            }
        }
        return zones;
    }

    Mine mine() {
        if (this.mine == null) {
            this.mine = new Mine(this);
        }
        return this.mine;
    }

    static long xz(int x, int z) {
        return ((long)x << 32) ^ (z & 0xFFFFFFFFL);
    }

    // uma escada do molde: coluna (x,z), camada relativa r (0 = a de cima) e para onde sobe
    record Step(int x, int z, int r, Direction facing) {
    }

    /**
     * Geometria da mina. Dentro da planta só os blocos vermelhos/amarelos contam; abaixo dela o poço é a
     * união das colunas vermelhas e amarelas. As escadas seguem os amarelos: se eles ocupam várias camadas o
     * desenho se repete a cada "period" camadas; se estão numa camada só, viram um caminho e cada camada que
     * desce usa o próximo amarelo (escada em espiral).
     */
    static final class Mine {
        final Set<Long> shaft = new HashSet<>();
        final Set<BlockPos> red = new HashSet<>();
        final Set<BlockPos> yellow = new HashSet<>();
        final List<Step> steps = new ArrayList<>();
        int topY;
        int bottomY;
        int stairTop;
        int period = 1;

        Mine(Zones zones) {
            this.red.addAll(zones.get(Marker.BREAK));
            this.yellow.addAll(zones.get(Marker.PLACE));
            int top = Integer.MIN_VALUE;
            int bottom = Integer.MAX_VALUE;
            for (BlockPos p : this.red) {
                this.shaft.add(xz(p.getX(), p.getZ()));
                top = Math.max(top, p.getY());
                bottom = Math.min(bottom, p.getY());
            }
            for (BlockPos p : this.yellow) {
                this.shaft.add(xz(p.getX(), p.getZ()));
                top = Math.max(top, p.getY());
                bottom = Math.min(bottom, p.getY());
            }
            this.topY = top;
            this.bottomY = bottom;
            if (this.yellow.isEmpty()) {
                return;
            }

            int maxY = this.yellow.stream().mapToInt(BlockPos::getY).max().getAsInt();
            int minY = this.yellow.stream().mapToInt(BlockPos::getY).min().getAsInt();
            List<int[]> raw = new ArrayList<>();
            if (maxY > minY) {
                this.stairTop = maxY;
                this.period = maxY - minY + 1;
                for (BlockPos p : this.yellow) {
                    raw.add(new int[]{p.getX(), p.getZ(), maxY - p.getY()});
                }
            } else {
                this.stairTop = maxY;
                List<BlockPos> path = path(new ArrayList<>(this.yellow), zones.get(Marker.WORK));
                this.period = path.size();
                for (int i = 0; i < path.size(); i++) {
                    raw.add(new int[]{path.get(i).getX(), path.get(i).getZ(), i});
                }
            }

            for (int[] e : raw) {
                int above = Math.floorMod(e[2] - 1, this.period);
                int below = Math.floorMod(e[2] + 1, this.period);
                Direction facing = toward(e, raw, above, true);
                if (facing == null) {
                    Direction away = toward(e, raw, below, true);
                    facing = away != null ? away.getOpposite() : null;
                }
                if (facing == null) {
                    facing = toward(e, raw, above, false);
                }
                this.steps.add(new Step(e[0], e[1], e[2], facing == null ? Direction.NORTH : facing));
            }
        }

        private static Direction toward(int[] e, List<int[]> raw, int layer, boolean adjacent) {
            int[] best = null;
            int bestD = Integer.MAX_VALUE;
            for (int[] o : raw) {
                if (o[2] != layer || o == e) {
                    continue;
                }
                int d = Math.abs(o[0] - e[0]) + Math.abs(o[1] - e[1]);
                if (d == 0 || adjacent && d != 1) {
                    continue;
                }
                if (d < bestD) {
                    bestD = d;
                    best = o;
                }
            }
            if (best == null) {
                return null;
            }
            int dx = best[0] - e[0];
            int dz = best[1] - e[1];
            return Math.abs(dx) >= Math.abs(dz) ? (dx > 0 ? Direction.EAST : Direction.WEST) : (dz > 0 ? Direction.SOUTH : Direction.NORTH);
        }

        // ordena os amarelos de uma camada num caminho, começando pela ponta mais perto do ponto de trabalho
        private static List<BlockPos> path(List<BlockPos> left, List<BlockPos> work) {
            List<BlockPos> out = new ArrayList<>();
            BlockPos anchor = work.isEmpty() ? null : work.get(0);
            BlockPos start = null;
            int fewest = Integer.MAX_VALUE;
            for (BlockPos p : left) {
                int n = (int)left.stream().filter(o -> o != p && Math.abs(o.getX() - p.getX()) <= 1 && Math.abs(o.getZ() - p.getZ()) <= 1).count();
                if (start == null || n < fewest || n == fewest && anchor != null && anchor.distSqr(p) < anchor.distSqr(start)) {
                    fewest = n;
                    start = p;
                }
            }
            BlockPos cur = start;
            while (cur != null) {
                out.add(cur);
                left.remove(cur);
                BlockPos from = cur;
                cur = left.stream()
                    .min((a, b) -> Double.compare(cost(from, a), cost(from, b)))
                    .orElse(null);
            }
            return out;
        }

        private static double cost(BlockPos a, BlockPos b) {
            int dx = Math.abs(a.getX() - b.getX());
            int dz = Math.abs(a.getZ() - b.getZ());
            return dx + dz == 1 ? 0 : (dx <= 1 && dz <= 1 ? 1 : 2 + dx + dz);
        }

        boolean inShaft(int x, int z) {
            return this.shaft.contains(xz(x, z));
        }

        // a escada que fica nessa posição, se houver
        Step stairAt(int x, int y, int z) {
            if (this.steps.isEmpty() || y > this.stairTop) {
                return null;
            }
            for (Step s : this.steps) {
                if (s.x == x && s.z == z) {
                    int d = this.stairTop - y - s.r;
                    if (d >= 0 && d % this.period == 0) {
                        return s;
                    }
                }
            }
            return null;
        }
    }
}
