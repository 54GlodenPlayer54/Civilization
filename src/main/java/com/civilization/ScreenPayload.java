package com.civilization;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload.Type;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

record ScreenPayload(String kind, CompoundTag data) implements CustomPacketPayload {
    static final Type<ScreenPayload> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("civilization", "janela"));
    static final StreamCodec<RegistryFriendlyByteBuf, ScreenPayload> CODEC = StreamCodec.of((buf, screenPayload) -> {
        buf.writeUtf(screenPayload.kind);
        buf.writeNbt(screenPayload.data);
    }, buf -> new ScreenPayload(buf.readUtf(), buf.readNbt()));

    static void send(ServerPlayer player, String kind, CompoundTag tag) {
        PacketDistributor.sendToPlayer(player, new ScreenPayload(kind, tag));
    }

    @Override
    public Type<ScreenPayload> type() {
        return TYPE;
    }
}
