package com.civilization;

import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

final class PreviewPayloadSender {
    private PreviewPayloadSender() {
    }

    static void send(ServerPlayer player, PreviewPayload payload) {
        PacketDistributor.sendToPlayer(player, payload);
    }
}
