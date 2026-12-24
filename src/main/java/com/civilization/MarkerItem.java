package com.civilization;

import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

/** Item dos blocos de referência: mostra a função do bloco na dica. */
final class MarkerItem extends BlockItem {
    private final Marker marker;

    MarkerItem(MarkerBlock block, Properties properties) {
        super(block, properties);
        this.marker = block.marker;
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> lines, TooltipFlag flag) {
        for (String line : Lang.tr("marker." + this.marker.key + ".desc").getString().split("\n")) {
            lines.add(Component.literal(line).withStyle(ChatFormatting.GRAY));
        }
        if (this.marker == Marker.ENTRANCE) {
            return;
        }

        lines.add(Lang.tr("marker.creative_only").withStyle(ChatFormatting.DARK_PURPLE, ChatFormatting.ITALIC));
    }
}
