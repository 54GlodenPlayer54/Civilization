package com.civilization;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;

record BoxArea(BlockPos min, BlockPos max) {
    static BoxArea of(BlockPos pos, Blueprint blueprint) {
        return new BoxArea(pos.immutable(), pos.offset(blueprint.sizeX() - 1, blueprint.sizeY() - 1, blueprint.sizeZ() - 1));
    }

    boolean contains(int n, int count, int index) {
        return n >= this.min.getX()
            && n <= this.max.getX()
            && index >= this.min.getZ()
            && index <= this.max.getZ()
            && count >= this.min.getY() - 1
            && count <= this.max.getY() + 1;
    }

    boolean contains(BlockPos pos) {
        return this.contains(pos.getX(), pos.getY(), pos.getZ());
    }

    CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putLong("min", this.min.asLong());
        tag.putLong("max", this.max.asLong());
        return tag;
    }

    static BoxArea load(CompoundTag tag) {
        return new BoxArea(BlockPos.of(tag.getLong("min")), BlockPos.of(tag.getLong("max")));
    }
}
