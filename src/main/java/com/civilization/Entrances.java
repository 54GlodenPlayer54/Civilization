package com.civilization;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Entradas (0.30.0): onde a rua de cada construção começa. Em ordem de preferência:
 * 1. blocos Entrada postos no mundo, na construção ou a até 3 blocos dela;
 * 2. o bloco Entrada que veio na planta;
 * 3. para construções de antes da 0.30.0, o da planta embutida com que ela foi feita;
 * 4. sem nenhum deles, a porta que dá para a rua e, sem porta, a beirada mais perto da City Hall.
 * Um bloco Entrada longe de qualquer construção registrada vale por ele mesmo: é assim que o jogador liga à cidade
 * uma construção feita à mão.
 */
final class Entrances {
    private static final int NEAR = 3;

    private Entrances() {
    }

    // uma construção para ligar: entradas (onde se pisa), o terreno dela (null = feita à mão) e se é casa
    record Stop(List<BlockPos> at, Footprints.Rect own, boolean house) {
    }

    // salvar ----------

    static ListTag save(VillageData.Village v) {
        ListTag out = new ListTag();
        v.entrances.forEach((box, list) -> {
            CompoundTag t = box.save();
            t.putLongArray("at", list.stream().mapToLong(BlockPos::asLong).toArray());
            out.add(t);
        });
        return out;
    }

    static void load(VillageData.Village v, ListTag list) {
        for (Tag raw : list) {
            CompoundTag t = (CompoundTag)raw;
            List<BlockPos> at = new ArrayList<>();
            for (long l : t.getLongArray("at")) {
                at.add(BlockPos.of(l));
            }

            v.entrances.put(BoxArea.load(t), at);
        }
    }

    // blocos postos no mundo ----------

    static void placed(ServerPlayer player, ServerLevel level, BlockPos pos) {
        VillageData.Village v = CityProtection.cityAt(level, pos);
        if (v == null) {
            VillageManager.tell(player, Lang.tr("msg.entrance_no_city"), ChatFormatting.GRAY);
            return;
        }

        v.marks.add(pos.immutable());
        v.stops = null;
        VillageData.get(level.getServer()).setDirty();
        VillageManager.tell(player, Lang.tr("msg.entrance_marked", v.name), ChatFormatting.GREEN);
    }

    static void removed(ServerLevel level, BlockPos pos) {
        VillageData data = VillageData.get(level.getServer());
        for (VillageData.Village v : data.villages) {
            if (v.dimension.equals(level.dimension()) && v.marks.remove(pos)) {
                v.roadDone.remove(pos.asLong());
                v.stops = null;
                data.setDirty();
            }
        }
    }

    // achar ----------

    // tudo o que a cidade liga por rua: a City Hall primeiro e o resto da mais perto para a mais longe
    static List<Stop> stops(ServerLevel level, VillageData.Village v) {
        int sign = v.buildings.hashCode() * 31 + v.marks.hashCode() * 7 + v.houses.size() + v.works.hashCode() + v.built.hashCode();
        long now = level.getGameTime();
        if (v.stops != null && v.stopsSign == sign && now - v.stopsAt < 1200L && now >= v.stopsAt) {
            return v.stops;
        }

        List<Stop> out = new ArrayList<>();
        Set<BlockPos> used = new HashSet<>();
        Set<BoxArea> boxes = new HashSet<>();
        Stop hall = stop(level, v, v.center, false, used, boxes);
        if (hall == null) {
            // terreno ainda não carregado, ou City Hall fechada: tenta de novo depois
            return List.of();
        }

        if (v.hut != null && v.built.contains(Levels.HUT)) {
            add(out, stop(level, v, v.hut, false, used, boxes));
        }

        if (v.warehouse != null && v.built.contains("warehouse")) {
            add(out, stop(level, v, v.warehouse, false, used, boxes));
        }

        v.works.forEach((job, pos) -> {
            if (v.built.contains(job.blockId)) {
                add(out, stop(level, v, pos, false, used, boxes));
            }
        });
        for (VillageData.House h : v.houses) {
            if (h.built) {
                add(out, stop(level, v, h.pos, true, used, boxes));
            }
        }

        // plantas sem bloco de construção (enfeites, muros...) que têm Entrada
        v.entrances.forEach((box, at) -> {
            if (!boxes.contains(box) && v.buildings.contains(box)) {
                out.add(new Stop(at, Footprints.Rect.of(box), false));
            }
        });
        // blocos Entrada em construções feitas à mão
        for (BlockPos mark : v.marks) {
            if (!used.contains(mark)) {
                out.add(new Stop(List.of(mark), null, false));
            }
        }

        out.sort(Comparator.comparingDouble(s -> s.at.get(0).distSqr(v.center)));
        out.add(0, hall);
        v.stops = out;
        v.stopsAt = now;
        v.stopsSign = sign;
        return out;
    }

    private static void add(List<Stop> out, Stop stop) {
        if (stop != null) {
            out.add(stop);
        }
    }

    private static BoxArea box(VillageData.Village v, BlockPos pivot) {
        BoxArea out = null;
        for (BoxArea b : v.buildings) {
            // a última construída vale (evoluir pode ter mudado o tamanho)
            if (b.contains(pivot)) {
                out = b;
            }
        }

        return out;
    }

    // terreno da construção em que o ponto está, ou null
    static Footprints.Rect own(ServerLevel level, VillageData.Village v, BlockPos at) {
        BoxArea box = box(v, at);
        return box == null ? null : Footprints.Rect.of(box);
    }

    private static Stop stop(ServerLevel level, VillageData.Village v, BlockPos pivot, boolean house, Set<BlockPos> used, Set<BoxArea> boxes) {
        BoxArea box = box(v, pivot);
        Footprints.Rect own = box == null ? null : Footprints.Rect.of(box);
        if (box != null) {
            boxes.add(box);
        }

        List<BlockPos> marks = new ArrayList<>();
        for (BlockPos m : v.marks) {
            boolean here = box == null ? m.closerThan(pivot, 8.0)
                : m.getX() >= own.x0() - NEAR && m.getX() <= own.x1() + NEAR && m.getZ() >= own.z0() - NEAR && m.getZ() <= own.z1() + NEAR;
            if (here && used.add(m)) {
                marks.add(m);
            }
        }

        if (!marks.isEmpty()) {
            return new Stop(marks, own, house);
        }

        if (box != null) {
            List<BlockPos> saved = v.entrances.get(box);
            if (saved != null && !saved.isEmpty()) {
                return new Stop(saved, own, house);
            }
        }

        if (!level.isLoaded(pivot)) {
            return null;
        }

        if (box != null) {
            Footprints.Match match = Footprints.standingAt(level, pivot);
            if (match != null) {
                List<BlockPos> at = Zones.collect(match.entry().plan().rotated(match.rotation()), box.min()).get(Marker.ENTRANCE);
                if (!at.isEmpty()) {
                    v.entrances.put(box, List.copyOf(at));
                    return new Stop(at, own, house);
                }
            }
        }

        BlockPos guess = door(level, pivot, box);
        if (guess == null) {
            guess = edge(level, v, pivot, own);
        }

        return guess == null ? null : new Stop(List.of(guess), own, house);
    }

    private static boolean sky(ServerLevel level, BlockPos p) {
        return level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, p.getX(), p.getZ()) <= p.getY();
    }

    private static boolean standable(ServerLevel level, BlockPos feet) {
        BlockPos under = feet.below();
        return level.getBlockState(feet).getCollisionShape(level, feet).isEmpty() && level.getFluidState(feet).isEmpty()
            && level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty()
            && !level.getBlockState(under).getCollisionShape(level, under).isEmpty();
    }

    // lado de fora da porta mais perto da beirada da construção
    private static BlockPos door(ServerLevel level, BlockPos pivot, BoxArea box) {
        BlockPos min = box == null ? pivot.offset(-8, -4, -8) : box.min();
        BlockPos max = box == null ? pivot.offset(8, 4, 8) : box.max();
        if (!level.hasChunksAt(min, max)) {
            return null;
        }

        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;
        for (BlockPos p : BlockPos.betweenClosed(min, max)) {
            BlockState s = level.getBlockState(p);
            if (!(s.getBlock() instanceof DoorBlock) || s.getValue(DoorBlock.HALF) != DoubleBlockHalf.LOWER) {
                continue;
            }

            Direction facing = s.getValue(DoorBlock.FACING);
            for (Direction out : new Direction[]{facing.getOpposite(), facing}) {
                // até 4 passos para fora, para passar da varanda
                BlockPos feet = p.immutable();
                for (int i = 1; i <= 4; i++) {
                    feet = feet.relative(out);
                    if (!standable(level, feet) && standable(level, feet.below())) {
                        feet = feet.below();
                    }

                    if (!standable(level, feet)) {
                        break;
                    }

                    if (sky(level, feet)) {
                        double edge = box == null ? feet.distSqr(pivot)
                            : Math.min(Math.min(feet.getX() - min.getX(), max.getX() - feet.getX()), Math.min(feet.getZ() - min.getZ(), max.getZ() - feet.getZ()));
                        double score = edge + i * 0.5 + Math.abs(feet.getY() - pivot.getY()) * 3.0;
                        if (score < bestScore) {
                            bestScore = score;
                            best = feet;
                        }

                        break;
                    }
                }
            }
        }

        return best;
    }

    // chão livre em volta da construção, do lado da City Hall
    private static BlockPos edge(ServerLevel level, VillageData.Village v, BlockPos pivot, Footprints.Rect own) {
        Footprints.Rect r = own != null ? own : new Footprints.Rect(pivot.getX() - 5, pivot.getZ() - 5, pivot.getX() + 5, pivot.getZ() + 5);
        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;
        for (int x = r.x0() - 1; x <= r.x1() + 1; x++) {
            for (int z = r.z0() - 1; z <= r.z1() + 1; z++) {
                if (x >= r.x0() && x <= r.x1() && z >= r.z0() && z <= r.z1()) {
                    continue;
                }

                BlockPos at = new BlockPos(x, pivot.getY(), z);
                if (!level.isLoaded(at)) {
                    continue;
                }

                at = at.atY(level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z));
                if (Math.abs(at.getY() - pivot.getY()) > 6 || !standable(level, at)) {
                    continue;
                }

                // City Hall: o meio do lado sul, que é a frente das plantas
                double score = pivot.equals(v.center) ? at.distSqr(new BlockPos((r.x0() + r.x1()) / 2, pivot.getY(), r.z1() + 1)) : at.distSqr(v.center);
                if (score < bestScore) {
                    bestScore = score;
                    best = at;
                }
            }
        }

        return best;
    }

    // portão ----------

    // entrada do Portão da Cidade: a de fora (a mais longe da City Hall) ou a de dentro; null se a cidade nao tem portão pronto
    static BlockPos gate(ServerLevel level, VillageData.Village v, boolean outside) {
        BlockPos pivot = v.works.get(Job.PORTEIRO);
        if (pivot == null || !v.built.contains(Job.PORTEIRO.blockId)) {
            return null;
        }

        BoxArea box = box(v, pivot);
        Comparator<BlockPos> far = Comparator.comparingDouble(p -> p.distSqr(v.center));
        for (Stop s : stops(level, v)) {
            if (box != null && Footprints.Rect.of(box).equals(s.own)) {
                return s.at.stream().max(outside ? far : far.reversed()).orElse(null);
            }
        }

        return null;
    }
}
