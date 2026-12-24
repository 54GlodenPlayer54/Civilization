package com.civilization;

import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;

/** Maçã Doce: usada no bloco de uma casa onde mora um casal, faz nascer um filho depois de um tempo. */
final class LoveAppleItem extends Item {
    LoveAppleItem(Properties props) {
        super(props);
    }

    @Override
    public InteractionResult useOn(UseOnContext ctx) {
        if (!ctx.getLevel().getBlockState(ctx.getClickedPos()).is(Registry.HOUSE.get())) {
            return InteractionResult.PASS;
        }

        if (ctx.getPlayer() instanceof ServerPlayer player) {
            if (Family.placeApple(player, ctx.getClickedPos()) && !player.isCreative()) {
                ctx.getItemInHand().shrink(1);
            }
        }

        return InteractionResult.sidedSuccess(ctx.getLevel().isClientSide);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext ctx, List<Component> lines, TooltipFlag flag) {
        lines.add(Lang.tr("tooltip.love_apple").withStyle(ChatFormatting.GRAY));
    }
}
