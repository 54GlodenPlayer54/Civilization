package com.civilization;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup.Provider;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedData.Factory;

final class ConstructionData extends SavedData {
    final Map<UUID, ConstructionData.Site> sites = new HashMap<>();

    static ConstructionData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(new Factory<>(ConstructionData::new, ConstructionData::load), "civilization_obras");
    }

    private static ConstructionData load(CompoundTag tag, Provider registries) {
        ConstructionData constructionData = new ConstructionData();

        for (Tag data : tag.getList("sites", 10)) {
            CompoundTag entry = (CompoundTag)data;
            if (entry.hasUUID("village")) {
                ConstructionData.Site site = new ConstructionData.Site();
                site.owner = entry.getUUID("owner");
                site.id = entry.hasUUID("id") ? entry.getUUID("id") : UUID.randomUUID();
                site.dimension = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(entry.getString("dimension")));
                site.origin = BlockPos.of(entry.getLong("origin"));
                site.chest = BlockPos.of(entry.getLong("chest"));
                site.plan = Blueprint.read(entry.getString("name"), entry.getCompound("plan"), registries);
                site.unturned = entry.getBoolean("unturned") || Blueprint.faceless(entry.getCompound("plan"));
                site.free = entry.getBoolean("free");
                site.village = entry.getUUID("village");
                site.crew = entry.getIntArray("crew");
                if (entry.contains("house")) {
                    site.house = BlockPos.of(entry.getLong("house"));
                }

                if (entry.contains("zones")) {
                    site.zones = Zones.load(entry.getCompound("zones"));
                }

                for (Tag out : entry.getList("stock", 10)) {
                    CompoundTag nbt = (CompoundTag)out;
                    BuiltInRegistries.ITEM
                        .getOptional(ResourceLocation.parse(nbt.getString("item")))
                        .ifPresent(item -> site.stock.put(item, nbt.getInt("count")));
                }

                constructionData.sites.put(site.id, site);
            }
        }

        return constructionData;
    }

    @Override
    public CompoundTag save(CompoundTag tag, Provider registries) {
        ListTag list = new ListTag();

        for (ConstructionData.Site site : this.sites.values()) {
            CompoundTag data = new CompoundTag();
            data.putUUID("owner", site.owner);
            data.putUUID("id", site.id);
            data.putString("dimension", site.dimension.location().toString());
            data.putLong("origin", site.origin.asLong());
            data.putLong("chest", site.chest.asLong());
            data.putString("name", site.plan.name());
            data.put("plan", site.plan.write());
            data.putBoolean("free", site.free);
            data.putBoolean("unturned", site.unturned);
            data.putUUID("village", site.village);
            data.putIntArray("crew", site.crew);
            if (site.house != null) {
                data.putLong("house", site.house.asLong());
            }

            if (!site.zones.isEmpty()) {
                data.put("zones", site.zones.save());
            }

            ListTag found = new ListTag();
            site.stock.forEach((item, number) -> {
                CompoundTag entry = new CompoundTag();
                entry.putString("item", BuiltInRegistries.ITEM.getKey(item).toString());
                entry.putInt("count", number);
                found.add(entry);
            });
            data.put("stock", found);
            list.add(data);
        }

        tag.put("sites", list);
        return tag;
    }

    // obras pela id da obra: um jogador pode ter várias ao mesmo tempo (uma por construtor livre)
    static final class Site {
        UUID id = UUID.randomUUID();
        UUID owner;
        ResourceKey<Level> dimension = Level.OVERWORLD;
        BlockPos origin = BlockPos.ZERO;
        BlockPos chest = BlockPos.ZERO;
        Blueprint plan;
        boolean free;
        // obra começada antes da 0.46.0: a planta não guardava a frente do bloco, que é conferida no fim (ver OldFacing)
        boolean unturned;
        UUID village;
        BlockPos house;
        int[] crew = new int[0];
        final Map<Item, Integer> stock = new LinkedHashMap<>();
        ConstructionManager.Work work;
        // zonas dos blocos de referência da planta
        Zones zones = new Zones();
    }
}
