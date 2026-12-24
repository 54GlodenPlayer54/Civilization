package com.civilization;

import java.util.function.BiConsumer;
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

final class VillageBlock extends FacingBlock {
    private final BiConsumer<ServerPlayer, BlockPos> placed;
    private final BiConsumer<ServerPlayer, BlockPos> used;

    VillageBlock(String id, Properties properties, BiConsumer<ServerPlayer, BlockPos> biConsumer, BiConsumer<ServerPlayer, BlockPos> otherBiConsumer) {
        super(id, properties);
        this.placed = biConsumer;
        this.used = otherBiConsumer;
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, LivingEntity living, ItemStack stack) {
        if (living instanceof ServerPlayer player) {
            this.placed.accept(player, pos);
        }
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (player instanceof ServerPlayer who) {
            this.used.accept(who, pos);
        }

        return InteractionResult.sidedSuccess(level.isClientSide);
    }
}
