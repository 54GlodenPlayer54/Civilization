package com.civilization;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FallingBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

enum Fill {
    BLUE("blue", -11891736),
    YELLOW("yellow", -996292),
    RED("red", -2600376);

    final String key;
    final int color;

    private Fill(String key, int color) {
        this.key = key;
        this.color = color;
    }

    MutableComponent label() {
        return Lang.tr("fill." + this.key);
    }

    Block filler() {
        return Registry.FILLERS.get(this.ordinal()).get();
    }

    static Fill of(BlockState state) {
        for (Fill fill : values()) {
            if (state.is(fill.filler())) {
                return fill;
            }
        }

        return null;
    }

    static Fill byKey(String word) {
        for (Fill fill : values()) {
            if (fill.key.equals(CommandWords.en(word))) {
                return fill;
            }
        }

        return null;
    }

    static boolean allowed(Block block) {
        BlockState state = block.defaultBlockState();
        return block.asItem() instanceof BlockItem blockItem
            && blockItem.getBlock() == block
            && of(state) == null
            && !state.hasBlockEntity()
            && !(block instanceof FallingBlock)
            && !Blueprint.isForbidden(state)
            && state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
    }

    static BlockState stateFor(Block block) {
        BlockState state = block.defaultBlockState();
        return state.hasProperty(BlockStateProperties.PERSISTENT) ? state.setValue(BlockStateProperties.PERSISTENT, true) : state;
    }
}
