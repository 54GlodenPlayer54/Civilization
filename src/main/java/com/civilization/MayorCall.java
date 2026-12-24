package com.civilization;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Vila com a primeira construção pronta e sem prefeito: avisa o jogo de quem governa a vila (CityProtection.runs) para
 * mostrar o ícone da coroa (MayorIcon). Vale também quando o prefeito morre e em vilas antigas que nunca escolheram um.
 */
final class MayorCall {
    static final MayorCall INSTANCE = new MayorCall();
    // até onde o ícone aparece, a partir da City Hall
    private static final int RANGE = 128;
    // o que cada jogador está vendo agora ("" = nada), para só mandar quando muda
    private final Map<UUID, String> shown = new HashMap<>();

    @SubscribeEvent
    public void onTick(ServerTickEvent.Post event) {
        if (event.getServer().getTickCount() % 20 == 0) {
            Civilization.guard("mayor icon", () -> this.refresh(event.getServer()));
        }
    }

    @SubscribeEvent
    public void onLogout(PlayerLoggedOutEvent event) {
        this.shown.remove(event.getEntity().getUUID());
    }

    // confere todos os jogadores já (também chamado assim que a obra termina ou o prefeito é escolhido)
    void refresh(MinecraftServer server) {
        VillageData data = VillageData.get(server);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            VillageData.Village village = waiting(data, player);
            String key = village == null ? "" : village.id + "|" + village.center.asLong() + "|" + village.name;
            if (key.equals(this.shown.getOrDefault(player.getUUID(), ""))) {
                continue;
            }

            this.shown.put(player.getUUID(), key);
            CompoundTag tag = new CompoundTag();
            if (village != null) {
                tag.putLong("pos", village.center.asLong());
                tag.putString("name", village.name);
            }

            ScreenPayload.send(player, "mayor_icon", tag);
        }
    }

    // a vila sem prefeito mais perto que este jogador governa, ou null
    private static VillageData.Village waiting(VillageData data, ServerPlayer player) {
        VillageData.Village best = null;
        double bestDist = (double)RANGE * RANGE;
        for (VillageData.Village village : data.villages) {
            if (needsMayor(village) && village.dimension == player.level().dimension()) {
                double dist = village.center.distSqr(player.blockPosition());
                if (dist <= bestDist && CityProtection.runs(player, village)) {
                    best = village;
                    bestDist = dist;
                }
            }
        }

        return best;
    }

    // já pode ter prefeito, não tem, e há algum adulto pra escolher
    static boolean needsMayor(VillageData.Village village) {
        return village.firstBuilt && village.mayor < 0 && village.residents.stream().anyMatch(r -> !r.child());
    }
}
