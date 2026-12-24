package com.civilization;

import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Mundos de antes da 0.46.0: os blocos das construções não tinham frente e carregam todos virados pro sul.
 * Uma vez só, quando a área de cada um carrega, vira o bloco pro lado da planta que fez a construção ou,
 * se ela não for conhecida, pro lado livre, de costas pra parede.
 */
final class OldFacing {
    static final OldFacing INSTANCE = new OldFacing();

    @SubscribeEvent
    public void onTick(ServerTickEvent.Post event) {
        if (event.getServer().getTickCount() % 40 == 0) {
            Civilization.guard("old facing", () -> this.turn(event.getServer()));
        }
    }

    private void turn(MinecraftServer server) {
        VillageData data = VillageData.get(server);
        for (VillageData.Village village : data.villages) {
            if (village.unturned.isEmpty()) {
                continue;
            }

            ServerLevel level = server.getLevel(village.dimension);
            if (level == null) {
                continue;
            }

            for (Iterator<BlockPos> it = village.unturned.iterator(); it.hasNext(); ) {
                BlockPos pos = it.next();
                BoxArea box = village.buildings.stream().filter(b -> b.contains(pos)).findFirst().orElse(new BoxArea(pos.offset(-1, 0, -1), pos.offset(1, 1, 1)));
                if (!level.hasChunksAt(box.min(), box.max())) {
                    continue;
                }

                it.remove();
                data.setDirty();
                BlockState state = level.getBlockState(pos);
                if (state.getBlock() instanceof FacingBlock) {
                    Direction now = state.getValue(FacingBlock.FACING);
                    Predicate<Direction> wall = dir -> {
                        BlockPos side = pos.relative(dir);
                        // parede tem pelo menos dois blocos de altura; um barril do lado não conta
                        return level.getBlockState(side).isFaceSturdy(level, side, dir.getOpposite())
                            && level.getBlockState(side.above()).isFaceSturdy(level, side.above(), dir.getOpposite());
                    };
                    Direction planned = planned(level, pos, state);
                    Direction best = planned != null ? planned : Direction.Plane.HORIZONTAL.stream().anyMatch(wall)
                        ? FacingBlock.best(now, wall, dir -> level.getBlockState(pos.relative(dir)).getCollisionShape(level, pos.relative(dir)).isEmpty())
                        : toEntrance(village, pos, now);
                    if (best != now) {
                        level.setBlock(pos, state.setValue(FacingBlock.FACING, best), Block.UPDATE_CLIENTS);
                    }
                }
            }
        }
    }

    // construção feita por uma planta conhecida: o lado certo é o da planta, girada como a construção está
    private static Direction planned(ServerLevel level, BlockPos pos, BlockState state) {
        Footprints.Match match = Footprints.standingAt(level, pos);
        if (match != null) {
            for (Blueprint.Piece piece : match.entry().plan().pieces()) {
                if (piece.state().is(state.getBlock())) {
                    return match.rotation().rotate(piece.state().getValue(FacingBlock.FACING));
                }
            }
        }

        return null;
    }

    // sem parede por perto (Praça, Mercado, Parque): vira pra entrada da construção
    private static Direction toEntrance(VillageData.Village village, BlockPos pos, Direction now) {
        for (Map.Entry<BoxArea, List<BlockPos>> e : village.entrances.entrySet()) {
            if (!e.getValue().isEmpty() && e.getKey().contains(pos)) {
                BlockPos to = e.getValue().get(0);
                return Direction.getNearest(to.getX() - pos.getX(), 0, to.getZ() - pos.getZ());
            }
        }

        return now;
    }

    // todos os blocos de construção que a vila conhece, pra conferência acima
    static void collect(VillageData.Village village) {
        village.unturned.add(village.center);
        if (village.hut != null) {
            village.unturned.add(village.hut);
        }

        if (village.warehouse != null) {
            village.unturned.add(village.warehouse);
        }

        village.houses.forEach(house -> village.unturned.add(house.pos));
        village.unturned.addAll(village.works.values());
    }
}
