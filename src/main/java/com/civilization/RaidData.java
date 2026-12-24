package com.civilization;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup.Provider;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedData.Factory;

final class RaidData extends SavedData {
    final Map<UUID, RaidData.Raid> raids = new HashMap<>();
    final Map<UUID, Integer> nextRaid = new HashMap<>();

    static RaidData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(new Factory<>(RaidData::new, RaidData::load), "civilization_raids");
    }

    static RaidData load(CompoundTag tag, Provider registries) {
        RaidData raidData = new RaidData();

        for (Tag data : tag.getList("raids", 10)) {
            CompoundTag entry = (CompoundTag)data;
            RaidData.Raid raid = new RaidData.Raid();
            raid.id = entry.getUUID("id");
            raid.type = RaidType.byId(entry.getString("type"));
            if (raid.type != null) {
                raid.state = RaidData.State.valueOf(entry.getString("state"));
                raid.timer = entry.getInt("timer");
                raid.rematchLeft = entry.getInt("rematchLeft");
                if (entry.hasUUID("raider")) {
                    raid.raiderId = entry.getUUID("raider");
                }

                raid.dimension = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(entry.getString("dimension")));
                raid.pos = BlockPos.of(entry.getLong("pos"));

                for (Tag out : entry.getList("stolen", 10)) {
                    ItemStack stack = ItemStack.parseOptional(registries, (CompoundTag)out);
                    if (!stack.isEmpty()) {
                        raid.stolen.add(stack);
                    }
                }

                for (Tag out : entry.getList("team", 8)) {
                    raid.team.add(out.getAsString());
                }

                raidData.raids.put(entry.getUUID("player"), raid);
            }
        }

        CompoundTag compound = tag.getCompound("next");

        for (String text : compound.getAllKeys()) {
            raidData.nextRaid.put(UUID.fromString(text), compound.getInt(text));
        }

        return raidData;
    }

    @Override
    public CompoundTag save(CompoundTag tag, Provider registries) {
        ListTag list = new ListTag();
        this.raids.forEach((id, raid) -> {
            CompoundTag data = new CompoundTag();
            data.putUUID("player", id);
            data.putUUID("id", raid.id);
            data.putString("type", raid.type.id);
            data.putString("state", raid.state.name());
            data.putInt("timer", raid.timer);
            data.putInt("rematchLeft", raid.rematchLeft);
            if (raid.raiderId != null) {
                data.putUUID("raider", raid.raiderId);
            }

            data.putString("dimension", raid.dimension.location().toString());
            data.putLong("pos", raid.pos.asLong());
            ListTag found = new ListTag();

            for (ItemStack stack : raid.stolen) {
                found.add(stack.save(registries));
            }

            data.put("stolen", found);
            ListTag otherList = new ListTag();

            for (String text : raid.team) {
                otherList.add(StringTag.valueOf(text));
            }

            data.put("team", otherList);
            list.add(data);
        });
        tag.put("raids", list);
        CompoundTag entry = new CompoundTag();
        this.nextRaid.forEach((id, number) -> entry.putInt(id.toString(), number));
        tag.put("next", entry);
        return tag;
    }

    static final class Raid {
        UUID id = UUID.randomUUID();
        RaidType type;
        RaidData.State state = RaidData.State.WARNING;
        int timer;
        int rematchLeft;
        UUID raiderId;
        ResourceKey<Level> dimension = Level.OVERWORLD;
        BlockPos pos = BlockPos.ZERO;
        final List<ItemStack> stolen = new ArrayList<>();
        final List<String> team = new ArrayList<>();
        UUID battleId;
        int missingBattle;
        int interruptions;
        int cooldown;
    }

    static enum State {
        WARNING,
        APPROACHING,
        BATTLING,
        CAMPING;
    }
}
