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

final class WorkBlock extends FacingBlock {
    private final Job job;

    WorkBlock(Job job, Properties properties) {
        super(job.blockId, properties);
        this.job = job;
    }

    Job job() {
        return this.job;
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity living, ItemStack stack) {
        if (living instanceof ServerPlayer player) {
            VillageManager.INSTANCE.placedWork(player, pos, this.job);
        }
    }

    // clicar com uma semente/muda na mão marca ela como referência do local de trabalho (o item não é gasto)
    @Override
    protected net.minecraft.world.ItemInteractionResult useItemOn(
        ItemStack stack, BlockState state, Level level, BlockPos pos, Player player, net.minecraft.world.InteractionHand hand, BlockHitResult hit
    ) {
        if (Reference.accepts(this.job, stack)) {
            if (player instanceof ServerPlayer who) {
                VillageManager.INSTANCE.setReference(who, pos, this.job, stack);
            }

            return net.minecraft.world.ItemInteractionResult.sidedSuccess(level.isClientSide);
        }

        return net.minecraft.world.ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (player instanceof ServerPlayer who) {
            VillageManager.INSTANCE.useWork(who, pos, this.job);
        }

        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}
