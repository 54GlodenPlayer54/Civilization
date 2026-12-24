package com.civilization;

import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;

/** Item da carroça: clique no chão para colocar a carroça do nível dele. */
final class CartItem extends Item {
    final int level;

    CartItem(int level, Properties props) {
        super(props);
        this.level = level;
    }

    @Override
    public InteractionResult useOn(UseOnContext ctx) {
        if (ctx.getLevel() instanceof ServerLevel level) {
            BlockPos at = ctx.getClickedPos().relative(ctx.getClickedFace());
            CartEntity cart = Registry.CART.get().create(level);
            if (cart == null) {
                return InteractionResult.FAIL;
            }

            cart.setCartLevel(this.level);
            float yaw = ctx.getPlayer() != null ? ctx.getPlayer().getYRot() : 0.0F;
            cart.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, yaw, 0.0F);
            cart.setYBodyRot(yaw);
            cart.setYHeadRot(yaw);
            if (!level.noCollision(cart, cart.getBoundingBox())) {
                return InteractionResult.FAIL;
            }

            level.addFreshEntity(cart);
            if (ctx.getPlayer() == null || !ctx.getPlayer().getAbilities().instabuild) {
                ctx.getItemInHand().shrink(1);
            }
        }

        return InteractionResult.sidedSuccess(ctx.getLevel().isClientSide);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext ctx, List<Component> lines, TooltipFlag flag) {
        int slots = switch (this.level) {
            case 1 -> 9;
            case 2 -> 18;
            case 3 -> 27;
            default -> 54;
        };
        lines.add(Lang.tr("tooltip.cart.stats", this.level, slots, this.level >= 3 ? 2 : 1).withStyle(ChatFormatting.GRAY));
        lines.add(Lang.tr("tooltip.cart.use").withStyle(ChatFormatting.DARK_GRAY));
    }
}
