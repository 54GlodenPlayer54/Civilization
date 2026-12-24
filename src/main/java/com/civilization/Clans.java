package com.civilization;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.GameProfileArgument;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

/**
 * Clãs dos jogadores: /clan create, invite, join, leave, kick, leader, promote, demote, tag, color, chat, info, list, disband (em português, ver CommandWords).
 * E as permissões da cidade: /city allow, remove, info.
 *
 * Quem é do mesmo clã que o dono de uma cidade pode interagir nela (ver CityProtection).
 */
final class Clans {
    static final Clans INSTANCE = new Clans();
    static final List<String> COLORS = List.of(
        "white", "gray", "dark_gray", "red", "dark_red", "gold", "yellow", "green", "dark_green", "aqua", "dark_aqua", "blue", "dark_blue",
        "light_purple", "dark_purple"
    );

    private Clans() {
    }

    // marca os clãs das cidades de NPC, que têm o nome traduzido
    @SubscribeEvent
    public void onStarted(net.neoforged.neoforge.event.server.ServerStartedEvent event) {
        ClanData data = ClanData.get(event.getServer());
        for (VillageData.Village v : VillageData.get(event.getServer()).villages) {
            ClanData.Clan clan = v.auto ? data.of(v.owner) : null;
            if (clan != null) {
                clan.auto = true;
            }
        }
    }

    // nome com a sigla do clã

    @SubscribeEvent
    public void onNameFormat(PlayerEvent.NameFormat event) {
        MinecraftServer server = event.getEntity().getServer();
        if (server == null) {
            return;
        }

        ClanData.Clan clan = ClanData.get(server).of(event.getEntity().getUUID());
        if (clan != null && !clan.tag.isEmpty()) {
            event.setDisplayname(prefix(clan).append(event.getDisplayname()));
        }
    }

    @SubscribeEvent
    public void onTabName(PlayerEvent.TabListNameFormat event) {
        MinecraftServer server = event.getEntity().getServer();
        if (server == null) {
            return;
        }

        ClanData.Clan clan = ClanData.get(server).of(event.getEntity().getUUID());
        if (clan != null && !clan.tag.isEmpty()) {
            Component base = event.getDisplayName() != null ? event.getDisplayName() : event.getEntity().getName();
            event.setDisplayName(prefix(clan).append(base));
        }
    }

    static MutableComponent prefix(ClanData.Clan clan) {
        ChatFormatting color = ChatFormatting.getByName(clan.color);
        return Component.literal("[").append(clan.tagLabel()).append("] ").withStyle(color == null ? ChatFormatting.AQUA : color);
    }

    // atualiza o nome mostrado (chat e lista do Tab) dos membros online do clã
    private static void refresh(MinecraftServer server, Collection<UUID> players) {
        for (UUID id : players) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null) {
                p.refreshDisplayName();
                p.refreshTabListName();
            }
        }
    }

    // comandos

    @SubscribeEvent
    public void onCommands(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> d = event.getDispatcher();
        d.register(
            Commands.literal("clan")
                .executes(c -> this.info(c.getSource(), null))
                .then(Commands.literal("create").then(Commands.argument("name", StringArgumentType.greedyString())
                    .executes(c -> this.create(c.getSource().getPlayerOrException(), StringArgumentType.getString(c, "name")))))
                .then(Commands.literal("invite").then(Commands.argument("player", EntityArgument.player())
                    .executes(c -> this.invite(c.getSource().getPlayerOrException(), EntityArgument.getPlayer(c, "player")))))
                .then(Commands.literal("join").then(Commands.argument("name", StringArgumentType.greedyString())
                    .suggests((c, b) -> SharedSuggestionProvider.suggest(this.invitesOf(c.getSource()), b))
                    .executes(c -> this.join(c.getSource().getPlayerOrException(), StringArgumentType.getString(c, "name")))))
                .then(Commands.literal("leave").executes(c -> this.leave(c.getSource().getPlayerOrException())))
                .then(Commands.literal("kick").then(Commands.argument("player", GameProfileArgument.gameProfile())
                    .executes(c -> this.kick(c.getSource().getPlayerOrException(), GameProfileArgument.getGameProfiles(c, "player")))))
                .then(Commands.literal("leader").then(Commands.argument("player", EntityArgument.player())
                    .executes(c -> this.leader(c.getSource().getPlayerOrException(), EntityArgument.getPlayer(c, "player")))))
                .then(Commands.literal("promote").then(Commands.argument("player", GameProfileArgument.gameProfile())
                    .executes(c -> this.promote(c.getSource().getPlayerOrException(), GameProfileArgument.getGameProfiles(c, "player"), true))))
                .then(Commands.literal("demote").then(Commands.argument("player", GameProfileArgument.gameProfile())
                    .executes(c -> this.promote(c.getSource().getPlayerOrException(), GameProfileArgument.getGameProfiles(c, "player"), false))))
                .then(Commands.literal("tag").then(Commands.argument("tag", StringArgumentType.word())
                    .executes(c -> this.tag(c.getSource().getPlayerOrException(), StringArgumentType.getString(c, "tag")))))
                .then(Commands.literal("color").then(Commands.argument("color", StringArgumentType.word())
                    .suggests((c, b) -> CommandWords.suggest(c.getSource(), b, COLORS))
                    .executes(c -> this.color(c.getSource().getPlayerOrException(), StringArgumentType.getString(c, "color")))))
                .then(Commands.literal("chat").then(Commands.argument("message", StringArgumentType.greedyString())
                    .executes(c -> this.chat(c.getSource().getPlayerOrException(), StringArgumentType.getString(c, "message")))))
                .then(Commands.literal("info")
                    .executes(c -> this.info(c.getSource(), null))
                    .then(Commands.argument("name", StringArgumentType.greedyString())
                        .suggests((c, b) -> SharedSuggestionProvider.suggest(ClanData.get(c.getSource().getServer()).clans.values().stream()
                            .map(x -> c.getSource().getEntity() instanceof ServerPlayer p && Names.portuguese(p) ? x.name : x.label().getString()), b))
                        .executes(c -> this.info(c.getSource(), StringArgumentType.getString(c, "name")))))
                .then(Commands.literal("list").executes(c -> this.list(c.getSource())))
                .then(Commands.literal("disband").executes(c -> this.disband(c.getSource().getPlayerOrException())))
        );
        d.register(
            Commands.literal("city")
                .executes(c -> this.cityInfo(c.getSource().getPlayerOrException()))
                .then(Commands.literal("info").executes(c -> this.cityInfo(c.getSource().getPlayerOrException())))
                .then(Commands.literal("allow").then(Commands.argument("player", GameProfileArgument.gameProfile())
                    .executes(c -> this.trust(c.getSource().getPlayerOrException(), GameProfileArgument.getGameProfiles(c, "player"), true))))
                .then(Commands.literal("pvp").then(Commands.argument("mode", StringArgumentType.word())
                    .suggests((c, b) -> CommandWords.suggest(c.getSource(), b, PVP_MODES))
                    .executes(c -> this.pvp(c.getSource().getPlayerOrException(), StringArgumentType.getString(c, "mode")))))
                .then(Commands.literal("perm").then(Commands.argument("group", StringArgumentType.word())
                    .suggests((c, b) -> CommandWords.suggest(c.getSource(), b, List.of("officers", "members", "allowed")))
                    .then(Commands.argument("action", StringArgumentType.word())
                        .suggests((c, b) -> CommandWords.suggest(c.getSource(), b, List.of("build", "use")))
                        .then(Commands.argument("value", com.mojang.brigadier.arguments.BoolArgumentType.bool())
                            .executes(c -> this.perm(c.getSource().getPlayerOrException(), StringArgumentType.getString(c, "group"),
                                StringArgumentType.getString(c, "action"), com.mojang.brigadier.arguments.BoolArgumentType.getBool(c, "value")))))))
                .then(Commands.literal("escort").executes(c -> this.escort(c.getSource().getPlayerOrException(), true)))
                .then(Commands.literal("patrol").executes(c -> this.escort(c.getSource().getPlayerOrException(), false)))
                .then(Commands.literal("remove").then(Commands.argument("player", GameProfileArgument.gameProfile())
                    .executes(c -> this.trust(c.getSource().getPlayerOrException(), GameProfileArgument.getGameProfiles(c, "player"), false))))
        );
    }

    private List<String> invitesOf(CommandSourceStack source) {
        List<String> out = new ArrayList<>();
        if (source.getEntity() instanceof ServerPlayer p) {
            for (ClanData.Clan clan : ClanData.get(source.getServer()).clans.values()) {
                if (clan.invites.contains(p.getUUID())) {
                    out.add(clan.name);
                }
            }
        }

        return out;
    }

    private int create(ServerPlayer player, String rawName) {
        ClanData data = ClanData.get(player.server);
        String name = rawName.replaceAll("[\\p{Cntrl}§]", "").strip();
        if (name.length() > 24) {
            name = name.substring(0, 24).strip();
        }

        if (name.length() < 2) {
            return fail(player, Lang.tr("clan.bad_name"));
        } else if (data.of(player.getUUID()) != null) {
            return fail(player, Lang.tr("clan.already_in"));
        } else if (data.byName(name) != null) {
            return fail(player, Lang.tr("clan.name_taken", name));
        }

        ClanData.Clan clan = new ClanData.Clan(UUID.randomUUID(), name, player.getUUID());
        clan.tag = autoTag(name);
        data.clans.put(clan.id, clan);
        for (ClanData.Clan other : data.clans.values()) {
            other.invites.remove(player.getUUID());
        }

        data.setDirty();
        refresh(player.server, List.of(player.getUUID()));
        tell(player, Lang.tr("clan.created", name, clan.tag), ChatFormatting.GREEN);
        return 1;
    }

    static String autoTag(String name) {
        String letters = name.replaceAll("[^\\p{L}\\p{N}]", "").toUpperCase(Locale.ROOT);
        return letters.isEmpty() ? "CLA" : letters.substring(0, Math.min(3, letters.length()));
    }

    private ClanData.Clan ledBy(ServerPlayer player) {
        ClanData.Clan clan = ClanData.get(player.server).of(player.getUUID());
        if (clan == null) {
            fail(player, Lang.tr("clan.not_in"));
            return null;
        } else if (!clan.leader.equals(player.getUUID())) {
            fail(player, Lang.tr("clan.only_leader"));
            return null;
        }

        return clan;
    }

    // clã em que o jogador é líder ou oficial (avisa e devolve null se não for)
    private ClanData.Clan managedBy(ServerPlayer player) {
        ClanData.Clan clan = ClanData.get(player.server).of(player.getUUID());
        if (clan == null) {
            fail(player, Lang.tr("clan.not_in"));
            return null;
        } else if (!clan.manages(player.getUUID())) {
            fail(player, Lang.tr("clan.only_officer"));
            return null;
        }

        return clan;
    }

    private int invite(ServerPlayer player, ServerPlayer target) {
        ClanData data = ClanData.get(player.server);
        ClanData.Clan clan = this.managedBy(player);
        if (clan == null) {
            return 0;
        } else if (data.of(target.getUUID()) != null) {
            return fail(player, Lang.tr("clan.target_in_clan", target.getDisplayName()));
        }

        clan.invites.add(target.getUUID());
        data.setDirty();
        tell(player, Lang.tr("clan.invited", target.getDisplayName()), ChatFormatting.GREEN);
        tell(target, Lang.tr("clan.invite_received", player.getDisplayName(), clan.label()), ChatFormatting.GOLD);
        return 1;
    }

    private int join(ServerPlayer player, String name) {
        ClanData data = ClanData.get(player.server);
        ClanData.Clan clan = data.byName(name.strip());
        if (data.of(player.getUUID()) != null) {
            return fail(player, Lang.tr("clan.already_in"));
        } else if (clan == null || !clan.invites.contains(player.getUUID())) {
            return fail(player, Lang.tr("clan.no_invite", name));
        }

        clan.invites.remove(player.getUUID());
        clan.members.add(player.getUUID());
        for (ClanData.Clan other : data.clans.values()) {
            other.invites.remove(player.getUUID());
        }

        data.setDirty();
        refresh(player.server, List.of(player.getUUID()));
        broadcast(player.server, clan, Lang.tr("clan.joined", player.getDisplayName(), clan.label()), ChatFormatting.GREEN);
        return 1;
    }

    private int leave(ServerPlayer player) {
        ClanData data = ClanData.get(player.server);
        ClanData.Clan clan = data.of(player.getUUID());
        if (clan == null) {
            return fail(player, Lang.tr("clan.not_in"));
        }

        clan.members.remove(player.getUUID());
        clan.officers.remove(player.getUUID());
        if (clan.members.isEmpty()) {
            data.clans.remove(clan.id);
            tell(player, Lang.tr("clan.disbanded", clan.label()), ChatFormatting.YELLOW);
        } else {
            if (clan.leader.equals(player.getUUID())) {
                clan.leader = clan.officers.isEmpty() ? clan.members.iterator().next() : clan.officers.iterator().next();
                clan.officers.remove(clan.leader);
                broadcast(player.server, clan, Lang.tr("clan.new_leader", name(player.server, clan.leader)), ChatFormatting.GOLD);
            }

            broadcast(player.server, clan, Lang.tr("clan.left", player.getDisplayName()), ChatFormatting.YELLOW);
            tell(player, Lang.tr("clan.you_left", clan.label()), ChatFormatting.YELLOW);
        }

        data.setDirty();
        refresh(player.server, List.of(player.getUUID()));
        return 1;
    }

    private int kick(ServerPlayer player, Collection<GameProfile> targets) {
        ClanData data = ClanData.get(player.server);
        ClanData.Clan clan = this.managedBy(player);
        if (clan == null) {
            return 0;
        }

        int done = 0;
        for (GameProfile target : targets) {
            ClanData.Rank rank = clan.rank(target.getId());
            if (target.getId().equals(player.getUUID())) {
                fail(player, Lang.tr("clan.kick_self"));
            } else if (rank == ClanData.Rank.LEADER || rank == ClanData.Rank.OFFICER && clan.rank(player.getUUID()) != ClanData.Rank.LEADER) {
                fail(player, Lang.tr("clan.only_leader"));
            } else if (clan.members.remove(target.getId())) {
                clan.officers.remove(target.getId());
                done++;
                broadcast(player.server, clan, Lang.tr("clan.kicked", target.getName()), ChatFormatting.YELLOW);
                ServerPlayer online = player.server.getPlayerList().getPlayer(target.getId());
                if (online != null) {
                    tell(online, Lang.tr("clan.you_were_kicked", clan.label()), ChatFormatting.RED);
                }

                refresh(player.server, List.of(target.getId()));
            } else if (clan.invites.remove(target.getId())) {
                done++;
                tell(player, Lang.tr("clan.invite_cancelled", target.getName()), ChatFormatting.YELLOW);
            } else {
                fail(player, Lang.tr("clan.not_member", target.getName()));
            }
        }

        data.setDirty();
        return done;
    }

    private int leader(ServerPlayer player, ServerPlayer target) {
        ClanData data = ClanData.get(player.server);
        ClanData.Clan clan = this.ledBy(player);
        if (clan == null) {
            return 0;
        } else if (!clan.members.contains(target.getUUID())) {
            return fail(player, Lang.tr("clan.not_member", target.getName().getString()));
        }

        clan.officers.remove(target.getUUID());
        clan.officers.add(player.getUUID());
        clan.leader = target.getUUID();
        data.setDirty();
        broadcast(player.server, clan, Lang.tr("clan.new_leader", target.getDisplayName()), ChatFormatting.GOLD);
        return 1;
    }

    private int promote(ServerPlayer player, Collection<GameProfile> targets, boolean up) {
        ClanData data = ClanData.get(player.server);
        ClanData.Clan clan = this.ledBy(player);
        if (clan == null) {
            return 0;
        }

        int done = 0;
        for (GameProfile target : targets) {
            ClanData.Rank rank = clan.rank(target.getId());
            if (rank == ClanData.Rank.NONE) {
                fail(player, Lang.tr("clan.not_member", target.getName()));
            } else if (rank == ClanData.Rank.LEADER) {
                fail(player, Lang.tr("clan.leader_rank"));
            } else if (up ? clan.officers.add(target.getId()) : clan.officers.remove(target.getId())) {
                done++;
                broadcast(player.server, clan, Lang.tr(up ? "clan.promoted" : "clan.demoted", target.getName()), ChatFormatting.GOLD);
            }
        }

        data.setDirty();
        return done;
    }

    // liga/desliga uma permissão de um grupo na cidade onde o jogador está (aba Clã da prefeitura)
    // /city escort (dentro da cidade): os guardas seguem o jogador. /city patrol (em qualquer lugar): voltam à ronda
    private int escort(ServerPlayer player, boolean on) {
        if (on) {
            VillageData.Village village = CityProtection.cityAt(player.serverLevel(), player.blockPosition());
            if (village == null) {
                return fail(player, Lang.tr("city.not_in_city"));
            }

            return GuardWork.order(player, village, true) ? 1 : 0;
        }

        int count = 0;
        for (VillageData.Village village : VillageData.get(player.server).villages) {
            if (player.getUUID().equals(village.escort) && GuardWork.order(player, village, false)) {
                count++;
            }
        }

        if (count == 0) {
            return fail(player, Lang.tr("msg.guards_not_escorting"));
        }

        return count;
    }

    static final List<String> PVP_MODES = List.of("off", "outsiders", "all");

    // /city pvp: quem pode lutar com quem dentro desta cidade. Dono, líder e oficiais do clã (e operadores) mudam
    private int pvp(ServerPlayer player, String mode) {
        VillageData.Village village = CityProtection.cityAt(player.serverLevel(), player.blockPosition());
        int value = PVP_MODES.indexOf(CommandWords.en(mode));
        if (village == null) {
            return fail(player, Lang.tr("city.not_in_city"));
        } else if (!CityProtection.manages(player.server, player, village)) {
            return fail(player, Lang.tr("clan.only_officer"));
        } else if (value < 0) {
            return 0;
        }

        village.pvp = value;
        VillageData.get(player.server).setDirty();
        // avisa quem é da cidade e quem está dentro dela
        for (ServerPlayer p : player.server.getPlayerList().getPlayers()) {
            if (p == player || CityProtection.belongs(p, village) || CityProtection.cityAt(p.level(), p.blockPosition()) == village) {
                tell(p, Lang.tr("city.pvp_set_" + value, village.name), value == 0 ? ChatFormatting.GREEN : ChatFormatting.RED);
            }
        }

        if (value != 0 && !player.server.isPvpAllowed()) {
            tell(player, Lang.tr("city.pvp_server_off"), ChatFormatting.YELLOW);
        }

        return 1;
    }

    private int perm(ServerPlayer player, String group, String what, boolean value) {
        VillageData.Village village = CityProtection.cityAt(player.serverLevel(), player.blockPosition());
        if (village == null) {
            return fail(player, Lang.tr("city.not_in_city"));
        } else if (!CityProtection.manages(player.server, player, village)) {
            return fail(player, Lang.tr("clan.only_officer"));
        }

        int index = switch (CommandWords.en(group)) {
            case "officers" -> 0;
            case "members" -> 1;
            case "allowed" -> 2;
            default -> -1;
        };
        int flag = CommandWords.en(what).equals("build") ? CityProtection.BUILD : (CommandWords.en(what).equals("use") ? CityProtection.USE : 0);
        if (index < 0 || flag == 0) {
            return 0;
        }

        village.perms[index] = value ? village.perms[index] | flag : village.perms[index] & ~flag;
        VillageData.get(player.server).setDirty();
        return 1;
    }

    // dados da aba Clã da prefeitura: clã do dono da cidade, membros, permitidos e permissões
    static CompoundTag guiTag(ServerPlayer viewer, VillageData.Village village) {
        MinecraftServer server = viewer.server;
        CompoundTag tag = new CompoundTag();
        ClanData.Clan clan = ClanData.get(server).of(village.owner);
        tag.putBoolean("manage", CityProtection.manages(server, viewer, village));
        tag.putBoolean("owner", village.owner.equals(viewer.getUUID()));
        tag.putBoolean("pvp", Rules.cityPvp(server));
        tag.putInt("pvpMode", village.pvp);
        tag.putBoolean("serverPvp", server.isPvpAllowed());
        tag.putIntArray("perms", village.perms);
        ClanData.Clan own = ClanData.get(server).of(viewer.getUUID());
        tag.putBoolean("viewerHasClan", own != null);
        if (own == null) {
            // convites que o jogador recebeu (de qualquer clã) pra aceitar pela tela
            ListTag mine = new ListTag();
            for (ClanData.Clan c : ClanData.get(server).clans.values()) {
                if (c.invites.contains(viewer.getUUID())) {
                    mine.add(net.minecraft.nbt.StringTag.valueOf(c.name));
                }
            }

            tag.put("myInvites", mine);
        }
        if (clan != null) {
            tag.putString("name", clan.name);
            tag.putString("tag", clan.tag);
            tag.putBoolean("auto", clan.auto);
            tag.putString("color", clan.color);
            tag.putString("viewerRank", clan.rank(viewer.getUUID()).key());
            ListTag members = new ListTag();
            List<UUID> order = new ArrayList<>(clan.members);
            order.sort(java.util.Comparator.comparingInt((UUID id) -> -clan.rank(id).ordinal()).thenComparing(id -> plainName(server, id).toLowerCase(Locale.ROOT)));
            for (UUID id : order) {
                CompoundTag m = new CompoundTag();
                m.putString("name", plainName(server, id));
                m.putString("rank", clan.rank(id).key());
                m.putBoolean("online", server.getPlayerList().getPlayer(id) != null);
                m.putBoolean("self", id.equals(viewer.getUUID()));
                members.add(m);
            }

            tag.put("members", members);
            ListTag invites = new ListTag();
            clan.invites.forEach(id -> invites.add(net.minecraft.nbt.StringTag.valueOf(plainName(server, id))));
            tag.put("invites", invites);
        }

        ListTag trusted = new ListTag();
        for (UUID id : village.trusted) {
            CompoundTag m = new CompoundTag();
            m.putString("name", plainName(server, id));
            m.putBoolean("online", server.getPlayerList().getPlayer(id) != null);
            trusted.add(m);
        }

        tag.put("trusted", trusted);
        return tag;
    }

    private int tag(ServerPlayer player, String raw) {
        ClanData data = ClanData.get(player.server);
        ClanData.Clan clan = this.ledBy(player);
        if (clan == null) {
            return 0;
        }

        String tag = raw.replaceAll("[^\\p{L}\\p{N}]", "").toUpperCase(Locale.ROOT);
        if (tag.length() < 1 || tag.length() > 5) {
            return fail(player, Lang.tr("clan.bad_tag"));
        }

        clan.tag = tag;
        data.setDirty();
        refresh(player.server, clan.members);
        broadcast(player.server, clan, Lang.tr("clan.tag_set", tag), ChatFormatting.GREEN);
        return 1;
    }

    private int color(ServerPlayer player, String word) {
        String raw = CommandWords.en(word);
        ClanData data = ClanData.get(player.server);
        ClanData.Clan clan = this.ledBy(player);
        if (clan == null) {
            return 0;
        } else if (!COLORS.contains(raw)) {
            return fail(player, Lang.tr("clan.bad_color", String.join(", ", COLORS.stream().map(x -> CommandWords.word(player.createCommandSourceStack(), x)).toList())));
        }

        clan.color = raw;
        data.setDirty();
        refresh(player.server, clan.members);
        tell(player, Lang.tr("clan.color_set"), ChatFormatting.GREEN);
        return 1;
    }

    private int chat(ServerPlayer player, String message) {
        ClanData.Clan clan = ClanData.get(player.server).of(player.getUUID());
        if (clan == null) {
            return fail(player, Lang.tr("clan.not_in"));
        }

        MutableComponent line = prefix(clan).append(Component.literal("<").append(player.getName()).append("> ").withStyle(ChatFormatting.WHITE))
            .append(Component.literal(message).withStyle(ChatFormatting.WHITE));
        for (UUID id : clan.members) {
            ServerPlayer p = player.server.getPlayerList().getPlayer(id);
            if (p != null) {
                p.sendSystemMessage(line);
            }
        }

        return 1;
    }

    private int disband(ServerPlayer player) {
        ClanData data = ClanData.get(player.server);
        ClanData.Clan clan = this.ledBy(player);
        if (clan == null) {
            return 0;
        }

        broadcast(player.server, clan, Lang.tr("clan.disbanded", clan.label()), ChatFormatting.YELLOW);
        data.clans.remove(clan.id);
        data.setDirty();
        refresh(player.server, clan.members);
        return 1;
    }

    private int info(CommandSourceStack source, String name) throws CommandSyntaxException {
        ClanData data = ClanData.get(source.getServer());
        ClanData.Clan clan;
        if (name == null) {
            ServerPlayer player = source.getPlayerOrException();
            clan = data.of(player.getUUID());
            if (clan == null) {
                source.sendSystemMessage(Lang.tr("clan.help").withStyle(ChatFormatting.GRAY));
                return 0;
            }
        } else {
            clan = data.byName(name.strip());
            if (clan == null) {
                source.sendFailure(Lang.tr("clan.unknown", name));
                return 0;
            }
        }

        MinecraftServer server = source.getServer();
        source.sendSystemMessage(prefix(clan).append(clan.label().withStyle(ChatFormatting.BOLD)));
        source.sendSystemMessage(Lang.tr("clan.info_leader", name(server, clan.leader)).withStyle(ChatFormatting.GRAY));
        MutableComponent members = Lang.tr("clan.info_members", clan.members.size()).withStyle(ChatFormatting.GRAY);
        boolean first = true;
        for (UUID id : clan.members) {
            members.append(first ? " " : ", ");
            first = false;
            boolean online = server.getPlayerList().getPlayer(id) != null;
            members.append(name(server, id).copy().withStyle(online ? ChatFormatting.GREEN : ChatFormatting.DARK_GRAY));
        }

        source.sendSystemMessage(members);
        List<String> cities = new ArrayList<>();
        for (VillageData.Village v : VillageData.get(server).villages) {
            if (clan.members.contains(v.owner)) {
                cities.add(v.name);
            }
        }

        source.sendSystemMessage(Lang.tr("clan.info_cities", cities.isEmpty() ? "-" : Names.join(cities)).withStyle(ChatFormatting.GRAY));
        source.sendSystemMessage(Lang.tr(Rules.cityPvp(server) ? "clan.pvp_on" : "clan.pvp_off").withStyle(ChatFormatting.GRAY));
        return 1;
    }

    private int list(CommandSourceStack source) {
        ClanData data = ClanData.get(source.getServer());
        if (data.clans.isEmpty()) {
            source.sendSystemMessage(Lang.tr("clan.none").withStyle(ChatFormatting.GRAY));
            return 0;
        }

        for (ClanData.Clan clan : data.clans.values()) {
            source.sendSystemMessage(prefix(clan).append(clan.label().append(" (" + clan.members.size() + ")").withStyle(ChatFormatting.WHITE)));
        }

        return data.clans.size();
    }

    private int trust(ServerPlayer player, Collection<GameProfile> targets, boolean add) {
        VillageData data = VillageData.get(player.server);
        VillageData.Village village = CityProtection.cityAt(player.serverLevel(), player.blockPosition());
        if (village == null) {
            return fail(player, Lang.tr("city.not_in_city"));
        } else if (!CityProtection.manages(player.server, player, village)) {
            return fail(player, Lang.tr("clan.only_officer"));
        }

        int done = 0;
        for (GameProfile target : targets) {
            if (add ? village.trusted.add(target.getId()) : village.trusted.remove(target.getId())) {
                done++;
                tell(player, Lang.tr(add ? "city.trusted" : "city.untrusted", target.getName(), village.name), add ? ChatFormatting.GREEN : ChatFormatting.YELLOW);
            }
        }

        data.setDirty();
        return done;
    }

    private int cityInfo(ServerPlayer player) {
        VillageData.Village village = CityProtection.cityAt(player.serverLevel(), player.blockPosition());
        if (village == null) {
            return fail(player, Lang.tr("city.not_in_city"));
        }

        MinecraftServer server = player.server;
        ClanData.Clan clan = ClanData.get(server).of(village.owner);
        tell(player, Lang.tr("city.info_name", village.name, name(server, village.owner)), ChatFormatting.GOLD);
        tell(player, Lang.tr("city.info_clan", clan == null ? "-" : clan.label()), ChatFormatting.GRAY);
        List<String> names = new ArrayList<>();
        village.trusted.forEach(id -> names.add(plainName(server, id)));
        tell(player, Lang.tr("city.info_trusted", names.isEmpty() ? "-" : Names.join(names)), ChatFormatting.GRAY);
        tell(player, Lang.tr(CityProtection.allowed(server, player, village) ? "city.you_can" : "city.you_cannot"), ChatFormatting.GRAY);
        tell(player, Rules.cityPvp(server) ? Lang.tr("clan.pvp_on") : Lang.tr("gui.clan.pvp_mode_" + village.pvp), ChatFormatting.GRAY);
        return 1;
    }

    // utilidades

    static Component name(MinecraftServer server, UUID id) {
        ServerPlayer online = server.getPlayerList().getPlayer(id);
        return online != null ? online.getName() : Names.show(plainName(server, id));
    }

    // nome como está guardado, pras telas (que traduzem sozinhas o dos moradores) e para ordenar
    static String plainName(MinecraftServer server, UUID id) {
        ServerPlayer online = server.getPlayerList().getPlayer(id);
        if (online != null) {
            return online.getName().getString();
        }

        // membros dos clãs das cidades de NPC são moradores
        for (VillageData.Village v : VillageData.get(server).villages) {
            if (v.auto) {
                for (VillageData.Resident r : v.residents) {
                    if (r.id.equals(id)) {
                        return r.fullName();
                    }
                }
            }
        }

        return server.getProfileCache() == null ? id.toString().substring(0, 8)
            : server.getProfileCache().get(id).map(GameProfile::getName).orElse(id.toString().substring(0, 8));
    }

    static void broadcast(MinecraftServer server, ClanData.Clan clan, MutableComponent text, ChatFormatting color) {
        for (UUID id : clan.members) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null) {
                tell(p, text.copy(), color);
            }
        }
    }

    private static int fail(ServerPlayer player, MutableComponent text) {
        tell(player, text, ChatFormatting.RED);
        return 0;
    }

    static void tell(ServerPlayer player, MutableComponent text, ChatFormatting color) {
        player.sendSystemMessage(text.withStyle(color));
    }
}
