package com.civilization;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.HolderLookup.Provider;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedData.Factory;

/** Clãs dos jogadores (salvos no mundo, em data/civilization_clas.dat). */
final class ClanData extends SavedData {
    final Map<UUID, Clan> clans = new LinkedHashMap<>();

    static ClanData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(new Factory<>(ClanData::new, ClanData::load), "civilization_clas");
    }

    // clã do jogador, ou null
    Clan of(UUID player) {
        for (Clan clan : this.clans.values()) {
            if (clan.members.contains(player)) {
                return clan;
            }
        }

        return null;
    }

    Clan byName(String name) {
        for (Clan clan : this.clans.values()) {
            if (clan.name.equalsIgnoreCase(name)) {
                return clan;
            }
        }

        return null;
    }

    // os dois jogadores estão no mesmo clã
    boolean allies(UUID a, UUID b) {
        if (a.equals(b)) {
            return true;
        }

        Clan clan = this.of(a);
        return clan != null && clan.members.contains(b);
    }

    private static ClanData load(CompoundTag tag, Provider registries) {
        ClanData data = new ClanData();
        for (Tag t : tag.getList("clans", Tag.TAG_COMPOUND)) {
            CompoundTag c = (CompoundTag)t;
            if (!c.hasUUID("id") || !c.hasUUID("leader")) {
                continue;
            }

            Clan clan = new Clan(c.getUUID("id"), c.getString("name"), c.getUUID("leader"));
            clan.tag = c.getString("tag");
            clan.color = c.contains("color") ? c.getString("color") : "aqua";
            for (Tag m : c.getList("members", Tag.TAG_INT_ARRAY)) {
                clan.members.add(NbtUtils.loadUUID(m));
            }

            for (Tag m : c.getList("invites", Tag.TAG_INT_ARRAY)) {
                clan.invites.add(NbtUtils.loadUUID(m));
            }

            for (Tag m : c.getList("officers", Tag.TAG_INT_ARRAY)) {
                clan.officers.add(NbtUtils.loadUUID(m));
            }

            clan.members.add(clan.leader);
            data.clans.put(clan.id, clan);
        }

        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag, Provider registries) {
        ListTag list = new ListTag();
        for (Clan clan : this.clans.values()) {
            CompoundTag c = new CompoundTag();
            c.putUUID("id", clan.id);
            c.putString("name", clan.name);
            c.putString("tag", clan.tag);
            c.putString("color", clan.color);
            c.putUUID("leader", clan.leader);
            ListTag members = new ListTag();
            clan.members.forEach(m -> members.add(NbtUtils.createUUID(m)));
            c.put("members", members);
            ListTag invites = new ListTag();
            clan.invites.forEach(m -> invites.add(NbtUtils.createUUID(m)));
            c.put("invites", invites);
            ListTag officers = new ListTag();
            clan.officers.forEach(m -> officers.add(NbtUtils.createUUID(m)));
            c.put("officers", officers);
            list.add(c);
        }

        tag.put("clans", list);
        return tag;
    }

    enum Rank {
        NONE,
        MEMBER,
        OFFICER,
        LEADER;

        String key() {
            return this.name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    static final class Clan {
        Rank rank(UUID player) {
            if (player.equals(this.leader)) {
                return Rank.LEADER;
            } else if (this.officers.contains(player) && this.members.contains(player)) {
                return Rank.OFFICER;
            } else {
                return this.members.contains(player) ? Rank.MEMBER : Rank.NONE;
            }
        }

        // líder ou oficial
        boolean manages(UUID player) {
            Rank r = this.rank(player);
            return r == Rank.LEADER || r == Rank.OFFICER;
        }

        // clã de uma cidade de NPC: o nome foi inventado pelo mod e aparece no idioma de quem lê (nao salvo, ver Clans.onStarted)
        boolean auto;

        net.minecraft.network.chat.MutableComponent label() {
            return this.auto ? Names.clan(this.name) : net.minecraft.network.chat.Component.literal(this.name);
        }

        net.minecraft.network.chat.MutableComponent tagLabel() {
            return this.auto ? Names.clanTag(this.name, this.tag) : net.minecraft.network.chat.Component.literal(this.tag);
        }

        final UUID id;
        String name;
        // sigla curta mostrada antes do nome do jogador, como [ABC]
        String tag = "";
        // cor da sigla (nome de cor do Minecraft: red, gold, aqua...)
        String color = "aqua";
        UUID leader;
        final Set<UUID> members = new LinkedHashSet<>();
        // oficiais: podem convidar, expulsar membros comuns e mudar as permissões da cidade
        final Set<UUID> officers = new LinkedHashSet<>();
        // convites pendentes (jogadores que podem entrar com /clan join)
        final Set<UUID> invites = new LinkedHashSet<>();

        Clan(UUID id, String name, UUID leader) {
            this.id = id;
            this.name = name;
            this.leader = leader;
            this.members.add(leader);
        }
    }
}
