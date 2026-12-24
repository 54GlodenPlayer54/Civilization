package com.civilization;

import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.Item.Properties;
import net.minecraft.world.item.Item.TooltipContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;

final class ProjectItem extends Item {
    ProjectItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult onItemUseFirst(ItemStack stack, UseOnContext useOnContext) {
        if (useOnContext.getPlayer() instanceof ServerPlayer player) {
            Planner.INSTANCE.place(player, useOnContext.getClickedPos().relative(useOnContext.getClickedFace()));
        }

        return InteractionResult.sidedSuccess(useOnContext.getLevel().isClientSide);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        if (player instanceof ServerPlayer who) {
            Planner.INSTANCE.openMenu(who);
        }

        return InteractionResultHolder.sidedSuccess(player.getItemInHand(hand), level.isClientSide);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext tooltipContext, List<Component> texts, TooltipFlag tooltipFlag) {
        texts.add(Lang.tr("tooltip.project.1").withStyle(ChatFormatting.GRAY));
        texts.add(Lang.tr("tooltip.project.2").withStyle(ChatFormatting.GRAY));
    }
}
