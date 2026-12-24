package com.civilization;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity;
import net.minecraft.world.level.storage.loot.LootTable;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Conteúdo dos baús e barris das cidades de NPC (0.39.0). Cada construção tem a sua tabela em
 * data/civilization/loot_table/chests, sorteada quando alguém abre. Baú esvaziado volta a ter coisas depois de
 * Config.LOOT_DAYS dias. Vale também pras cidades que já existiam no mundo.
 */
final class Loot {
    static final Loot INSTANCE = new Loot();
    // o armazém chega a ter mais de cem baús e o estoque de verdade fica no bloco dele
    private static final int WAREHOUSE_CHESTS = 4;

    private Loot() {
    }

    static ResourceKey<LootTable> table(String building) {
        String name = switch (building) {
            case Levels.HOUSE -> "casa";
            case Levels.HALL -> "prefeitura";
            case "warehouse" -> "armazem";
            case "fazenda", "taverna", "mercado", "estalagem", "apricorn_collector" -> "comida";
            case "ferraria" -> "ferraria";
            case "quartel", "portao" -> "quartel";
            case "enfermaria", "pokemon_center" -> "cura";
            default -> "oficina";
        };
        return ResourceKey.create(Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Civilization.ID, "chests/vila_" + name));
    }

    @SubscribeEvent
    public void onTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (server.getTickCount() % 100 != 41) {
            return;
        }

        for (VillageData.Village v : VillageData.get(server).villages) {
            ServerLevel level = v.auto ? server.getLevel(v.dimension) : null;
            if (level != null && level.isPositionEntityTicking(v.center)) {
                Civilization.guard("NPC city chests", () -> stock(level, v));
            }
        }
    }

    // Enche os baús novos e os vazios que já esperaram o prazo. Devolve quantos encheu
    static int stock(ServerLevel level, VillageData.Village v) {
        Map<BlockPos, String> places = new LinkedHashMap<>();
        places.put(v.center, Levels.HALL);
        if (v.hut != null) {
            places.put(v.hut, Levels.HUT);
        }

        if (v.warehouse != null) {
            places.put(v.warehouse, "warehouse");
        }

        v.works.forEach((job, pos) -> places.put(pos, job.blockId));
        v.houses.stream().filter(h -> h.built).forEach(h -> places.put(h.pos, Levels.HOUSE));
        long now = level.getGameTime();
        int filled = 0;
        for (Map.Entry<BlockPos, String> place : places.entrySet()) {
            BoxArea box = v.buildings.stream().filter(b -> b.contains(place.getKey())).findFirst().orElse(null);
            if (box == null || !Cities.ready(level, box.min().getX(), box.min().getZ(), box.max().getX(), box.max().getZ())) {
                continue;
            }

            int limit = place.getValue().equals("warehouse") ? WAREHOUSE_CHESTS : Integer.MAX_VALUE;
            for (RandomizableContainerBlockEntity chest : chests(level, box)) {
                if (limit-- <= 0) {
                    break;
                }

                long key = chest.getBlockPos().asLong();
                Long next = v.lootAt.get(key);
                if (next != null && now < next || chest.getLootTable() != null || ConstructionManager.INSTANCE.inSite(level.getServer(), v.id, chest.getBlockPos())) {
                    continue;
                }

                // com coisas dentro (guardadas pela cidade ou deixadas por alguém): não mexe
                if (!chest.isEmpty()) {
                    continue;
                }

                chest.setLootTable(table(place.getValue()), level.getRandom().nextLong());
                chest.setChanged();
                v.lootAt.put(key, now + 24000L * Config.LOOT_DAYS.get());
                VillageData.get(level.getServer()).setDirty();
                filled++;
            }
        }

        return filled;
    }

    private static List<RandomizableContainerBlockEntity> chests(ServerLevel level, BoxArea box) {
        List<RandomizableContainerBlockEntity> out = new ArrayList<>();
        for (int x = box.min().getX() >> 4; x <= box.max().getX() >> 4; x++) {
            for (int z = box.min().getZ() >> 4; z <= box.max().getZ() >> 4; z++) {
                for (Map.Entry<BlockPos, BlockEntity> e : level.getChunk(x, z).getBlockEntities().entrySet()) {
                    if (box.contains(e.getKey()) && (e.getValue() instanceof ChestBlockEntity || e.getValue() instanceof BarrelBlockEntity)) {
                        out.add((RandomizableContainerBlockEntity)e.getValue());
                    }
                }
            }
        }

        out.sort(Comparator.comparing(BlockEntity::getBlockPos));
        return out;
    }
}
