package com.civilization;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.BlockBehaviour.Properties;
import net.minecraft.world.phys.BlockHitResult;

final class TownHallBlock extends FacingBlock {
    TownHallBlock(Properties properties) {
        super("marco_da_vila", properties);
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity living, ItemStack stack) {
        if (living instanceof ServerPlayer player) {
            VillageManager.INSTANCE.useMarker(player, pos);
        }
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (player instanceof ServerPlayer who) {
            VillageManager.INSTANCE.useMarker(who, pos);
        }

        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}
