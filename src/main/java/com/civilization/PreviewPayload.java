package com.civilization;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type;
import net.minecraft.resources.ResourceLocation;

record PreviewPayload(BlockPos origin, int sizeX, int sizeY, int sizeZ, int[] index, int[] states) implements CustomPacketPayload {
    static final Type<PreviewPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("civilization", "preview"));
    static final StreamCodec<RegistryFriendlyByteBuf, PreviewPayload> CODEC = StreamCodec.of((buf, previewPayload) -> {
        buf.writeBlockPos(previewPayload.origin);
        buf.writeVarInt(previewPayload.sizeX);
        buf.writeVarInt(previewPayload.sizeY);
        buf.writeVarInt(previewPayload.sizeZ);
        buf.writeVarIntArray(previewPayload.index);
        buf.writeVarIntArray(previewPayload.states);
    }, buf -> new PreviewPayload(buf.readBlockPos(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readVarIntArray(), buf.readVarIntArray()));

    static PreviewPayload empty() {
        return new PreviewPayload(BlockPos.ZERO, 0, 0, 0, new int[0], new int[0]);
    }

    @Override
    public Type<PreviewPayload> type() {
        return TYPE;
    }
}
