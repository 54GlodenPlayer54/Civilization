package com.civilization;

import java.util.Locale;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.state.BlockState;

enum ToolKind {
    AXE(ItemTags.AXES, Items.WOODEN_AXE, Items.STONE_AXE),
    PICKAXE(ItemTags.PICKAXES, Items.WOODEN_PICKAXE, Items.STONE_PICKAXE),
    SHOVEL(ItemTags.SHOVELS, Items.WOODEN_SHOVEL, Items.STONE_SHOVEL),
    SHEARS(net.neoforged.neoforge.common.Tags.Items.TOOLS_SHEAR, Items.SHEARS, null);

    final TagKey<Item> tag;
    final Item icon;
    final Item stone;

    private ToolKind(TagKey<Item> tagKey, Item item, Item wanted) {
        this.tag = tagKey;
        this.icon = item;
        this.stone = wanted;
    }

    boolean required() {
        return this != SHEARS;
    }

    boolean matches(ItemStack stack) {
        return !stack.isEmpty() && stack.is(this.tag);
    }

    MutableComponent label() {
        return Lang.tr("tool." + this.name().toLowerCase(Locale.ROOT));
    }

    static ToolKind forBlock(BlockState state) {
        if (!state.is(BlockTags.LEAVES) && !state.is(BlockTags.WOOL)) {
            if ((state.getFluidState().isEmpty() || !state.liquid()) && !(state.getBlock().defaultDestroyTime() < 0.3F)) {
                if (state.is(BlockTags.MINEABLE_WITH_PICKAXE)) {
                    return PICKAXE;
                } else if (state.is(BlockTags.MINEABLE_WITH_AXE)) {
                    return AXE;
                } else {
                    return state.is(BlockTags.MINEABLE_WITH_SHOVEL) ? SHOVEL : null;
                }
            } else {
                return null;
            }
        } else {
            return SHEARS;
        }
    }

    static boolean isTool(ItemStack stack) {
        if (stack.is(ItemTags.HOES)) {
            return true;
        } else {
            for (ToolKind toolKind : values()) {
                if (toolKind.matches(stack)) {
                    return true;
                }
            }

            return false;
        }
    }
}
