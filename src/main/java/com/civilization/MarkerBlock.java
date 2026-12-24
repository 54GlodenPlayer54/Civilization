package com.civilization;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/** Bloco de referência das plantas (ver {@link Marker}). A Entrada é uma placa fina que também funciona posta no mundo (ver Entrances). */
final class MarkerBlock extends Block {
    private static final VoxelShape PLATE = Block.box(0.0, 0.0, 0.0, 16.0, 1.0, 16.0);
    final Marker marker;

    MarkerBlock(Marker marker, Properties properties) {
        super(properties);
        this.marker = marker;
    }

    @Override
    protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
        return this.marker == Marker.ENTRANCE ? PLATE : Shapes.block();
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity who, ItemStack stack) {
        if (this.marker == Marker.ENTRANCE && level instanceof ServerLevel server && who instanceof ServerPlayer player) {
            Entrances.placed(player, server, pos);
        }
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState now, boolean moved) {
        if (this.marker == Marker.ENTRANCE && level instanceof ServerLevel server && !now.is(this)) {
            Entrances.removed(server, pos);
        }

        super.onRemove(state, level, pos, now, moved);
    }
}
