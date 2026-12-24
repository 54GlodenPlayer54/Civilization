package com.civilization;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.Commands;
import net.minecraft.core.HolderLookup.Provider;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedData.Factory;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Relações entre as vilas (0.40.0).
 *
 * Entre cidades de NPC: cada uma conhece as vizinhas (até NEIGHBORS, a menos de REACH blocos) e tem com elas um laço de
 * -100 a 100 que muda todo dia (personalidade dos líderes, festas, roubos, brigas de fronteira, comércio). O laço vira
 * acordo comercial, aliança ou guerra. A guerra entre elas anda por contas uma vez por dia, com a cidade descarregada; com
 * um jogador na cidade, os guerreiros aparecem de verdade (ver Wars.startBetween).
 *
 * Com o jogador: o que ele faz numa cidade repercute nas amigas e nas inimigas dela (deed), e ele pode dar presentes,
 * cumprir encomendas, fazer acordo comercial e aliança, e mediar a paz entre duas cidades. A reputação em si fica em
 * Reputation.
 */
final class Relations {
    static final Relations INSTANCE = new Relations();
    static final int NONE = 0;
    static final int TRADE = 1;
    static final int ALLY = 2;
    static final int WAR = 3;
    static final int REACH = 1500;
    static final int GIFT = 8;
    static final int GIFT_POINTS = 5;
    static final int ALLY_COST = 16;
    static final int MEDIATE_COST = 16;
    private static final int NEIGHBORS = 4;
    private static final int NEWS = 30;
    private static final int WAR_DAYS = 8;
    private static final int WAR_POINTS = 10;
    private static final int TRUCE_DAYS = 6;
    private static final int ORDER_DAYS = 3;

    record Pair(UUID a, UUID b) {
        static Pair of(UUID x, UUID y) {
            return x.compareTo(y) <= 0 ? new Pair(x, y) : new Pair(y, x);
        }

        UUID other(UUID id) {
            return id.equals(this.a) ? this.b : this.a;
        }

        boolean has(UUID id) {
            return id.equals(this.a) || id.equals(this.b);
        }
    }

    static final class Bond {
        int score;
        // para onde o laço tende com o tempo; muda de tempos em tempos, para nenhuma amizade ou briga durar para sempre
        int mood;
        int state = NONE;
        // dia em que o estado atual começou, e até quando não há guerra nova
        long since;
        long truce;
        // guerra: pontos de cada lado, o último dia com batalha de verdade e o tempo (com jogador perto) até a próxima
        int pointsA;
        int pointsB;
        long fought = -1L;
        long left;
    }

    // encomenda de uma cidade: quem levar os itens lá ganha esmeraldas e reputação
    static final class Order {
        Item item = Items.WHEAT;
        int count;
        int pay;
        int points;
        // último dia do prazo; cumprida, a próxima só vem depois dele
        long until;
        boolean done;
    }

    private record News(long day, String key, List<String> args, List<UUID> cities) {
    }

    private Relations() {
    }

    // consultas

    static long day(MinecraftServer server) {
        return server.overworld().getDayTime() / 24000L;
    }

    static Bond between(MinecraftServer server, UUID a, UUID b) {
        return Data.get(server).bonds.get(Pair.of(a, b));
    }

    static boolean is(MinecraftServer server, UUID a, UUID b, int state) {
        Bond bond = between(server, a, b);
        return bond != null && bond.state == state;
    }

    // as cidades que têm este estado com ela
    static List<VillageData.Village> with(MinecraftServer server, VillageData.Village v, int state) {
        VillageData villages = VillageData.get(server);
        List<VillageData.Village> out = new ArrayList<>();
        Data.get(server).bonds.forEach((pair, bond) -> {
            VillageData.Village o = bond.state == state && pair.has(v.id) ? villages.byId(pair.other(v.id)) : null;
            if (o != null) {
                out.add(o);
            }
        });
        return out;
    }

    static String name(int state) {
        return switch (state) {
            case TRADE -> "trade";
            case ALLY -> "ally";
            case WAR -> "war";
            default -> "none";
        };
    }

    // vizinhas

    // cria os laços que faltam desta cidade com as mais perto
    private static void meet(MinecraftServer server, VillageData.Village v) {
        if (!v.auto) {
            return;
        }

        Data data = Data.get(server);
        List<VillageData.Village> near = VillageData.get(server).villages.stream()
            .filter(o -> o != v && o.auto && o.dimension == v.dimension && o.center.closerThan(v.center, REACH))
            .sorted(Comparator.comparingDouble(o -> o.center.distSqr(v.center))).limit(NEIGHBORS).toList();
        for (VillageData.Village o : near) {
            data.bonds.computeIfAbsent(Pair.of(v.id, o.id), p -> {
                Random random = new Random(p.a.getLeastSignificantBits() ^ p.b.getMostSignificantBits());
                Bond bond = new Bond();
                bond.score = random.nextInt(71) - 35 + temper(v) + temper(o) + (v.style.equals(o.style) ? 8 : 0);
                bond.mood = mood(random, v, o);
                bond.since = day(server);
                data.setDirty();
                return bond;
            });
        }
    }

    // um humor novo entre as duas, de -90 a 90, puxado pelo temperamento dos líderes
    private static int mood(Random random, VillageData.Village a, VillageData.Village b) {
        return Math.max(-90, Math.min(90, random.nextInt(181) - 90 + 2 * (temper(a) + temper(b))));
    }

    // o líder puxa as relações da cidade para cima ou pra baixo
    private static int temper(VillageData.Village v) {
        VillageData.Resident leader = v.residents.stream().filter(r -> r.id.equals(v.owner)).findFirst().orElse(null);
        if (leader == null) {
            return 0;
        }

        return switch (leader.personality) {
            case SWEET, CHARMING -> 6;
            case OPTIMIST, PLAYFUL -> 4;
            case GRUMPY -> -8;
            case BRAVE -> -4;
            case GOSSIP -> -2;
            default -> 0;
        };
    }

    // o que o jogador faz repercute

    /**
     * Muda a reputação por algo que o jogador fez à vista de todos: além da cidade, as aliadas e parceiras dela reagem do
     * mesmo jeito (mais fraco) e as inimigas ao contrário.
     */
    static void deed(MinecraftServer server, VillageData.Village city, UUID who, int delta) {
        Reputation.change(server, city, who, delta);
        ripple(server, city, who, delta);
    }

    static void ripple(MinecraftServer server, VillageData.Village city, UUID who, int delta) {
        if (!city.auto || Math.abs(delta) < 3) {
            return;
        }

        meet(server, city);
        VillageData villages = VillageData.get(server);
        List<String> same = new ArrayList<>();
        List<String> against = new ArrayList<>();
        for (Map.Entry<Pair, Bond> e : new ArrayList<>(Data.get(server).bonds.entrySet())) {
            VillageData.Village o = e.getKey().has(city.id) ? villages.byId(e.getKey().other(city.id)) : null;
            if (o == null) {
                continue;
            }

            int part = switch (e.getValue().state) {
                case ALLY -> delta / 3;
                case TRADE -> delta / 6;
                case WAR -> Math.max(-5, Math.min(5, -delta / 4));
                default -> 0;
            };
            if (part != 0) {
                Reputation.change(server, o, who, part, true);
                (part > 0 == delta > 0 ? same : against).add(o.name);
            }
        }

        ServerPlayer player = server.getPlayerList().getPlayer(who);
        if (player != null && Math.abs(delta) >= 10) {
            if (!same.isEmpty()) {
                player.sendSystemMessage(Lang.tr(delta > 0 ? "rel.ripple_good" : "rel.ripple_bad", city.name, Names.join(same))
                    .withStyle(delta > 0 ? ChatFormatting.GREEN : ChatFormatting.RED));
            }

            if (!against.isEmpty()) {
                player.sendSystemMessage(Lang.tr(delta > 0 ? "rel.ripple_rival_bad" : "rel.ripple_rival_good", city.name, Names.join(against))
                    .withStyle(ChatFormatting.GRAY));
            }
        }
    }

    // a reputação caiu: os acordos que dependem dela acabam
    static void check(MinecraftServer server, VillageData.Village city, UUID who, Reputation.Rel rel) {
        ServerPlayer player = server.getPlayerList().getPlayer(who);
        if (rel.ally && (rel.war || rel.score < 30)) {
            rel.ally = false;
            if (player != null) {
                player.sendSystemMessage(Lang.tr("rel.ally_lost", city.name).withStyle(ChatFormatting.RED));
            }
        }

        if (rel.trade && (rel.war || rel.score < 0)) {
            rel.trade = false;
            if (player != null) {
                player.sendSystemMessage(Lang.tr("rel.trade_lost", city.name).withStyle(ChatFormatting.RED));
            }
        }
    }

    // notícias

    // guarda a notícia e, se for importante, avisa quem conhece alguma das cidades
    static void news(MinecraftServer server, String key, boolean loud, List<UUID> cities, String... args) {
        Data data = Data.get(server);
        data.news.add(0, new News(day(server), key, List.of(args), cities));
        while (data.news.size() > NEWS) {
            data.news.remove(data.news.size() - 1);
        }

        data.setDirty();
        if (loud) {
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                if (cities.stream().anyMatch(id -> knows(server, p.getUUID(), id))) {
                    p.sendSystemMessage(Lang.tr("rel.news", Lang.tr("news." + key, (Object[])args)).withStyle(ChatFormatting.YELLOW));
                }
            }
        }
    }

    private static boolean knows(MinecraftServer server, UUID player, UUID city) {
        Map<UUID, Reputation.Rel> m = Reputation.Data.get(server).cities.get(city);
        return m != null && m.containsKey(player);
    }

    // dia a dia

    @SubscribeEvent
    public void onTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (server.getTickCount() % 20 != 13) {
            return;
        }

        Civilization.guard("relations", () -> {
            Data data = Data.get(server);
            long day = day(server);
            if (data.day < 0L || data.day > day) {
                data.day = day;
                VillageData.get(server).villages.forEach(v -> meet(server, v));
                data.setDirty();
            }

            // depois de muitos dias pulados, conta no máximo três
            if (day - data.day > 3L) {
                data.day = day - 3L;
            }

            while (data.day < day) {
                data.day++;
                this.newDay(server, data, data.day);
            }

            this.battles(server, data, day);
        });
    }

    void newDay(MinecraftServer server, Data data, long day) {
        VillageData villages = VillageData.get(server);
        for (VillageData.Village v : villages.villages) {
            meet(server, v);
        }

        data.bonds.keySet().removeIf(p -> villages.byId(p.a) == null || villages.byId(p.b) == null);
        data.orders.keySet().removeIf(id -> villages.byId(id) == null);
        Random random = new Random(server.overworld().getRandom().nextLong());
        for (Map.Entry<Pair, Bond> e : new ArrayList<>(data.bonds.entrySet())) {
            VillageData.Village a = villages.byId(e.getKey().a);
            VillageData.Village b = villages.byId(e.getKey().b);
            this.advance(server, random, a, b, e.getValue(), day);
        }

        this.tributes(server, villages);
        data.setDirty();
    }

    private void advance(MinecraftServer server, Random random, VillageData.Village a, VillageData.Village b, Bond bond, long day) {
        List<UUID> both = List.of(a.id, b.id);
        if (bond.state == WAR) {
            if (bond.fought != day && random.nextInt(100) < 60) {
                // batalha longe dos olhos do jogador
                boolean first = strength(server, a, b) + random.nextInt(14) >= strength(server, b, a) + random.nextInt(14);
                this.won(server, first ? a : b, first ? b : a, bond, day);
            } else if (day - bond.since >= WAR_DAYS) {
                this.peace(server, a, b, bond, day, "peace_tired");
            }

            return;
        }

        // anda aos poucos na direção do humor entre elas, que muda a cada 25 dias em média; negociar aproxima
        if (random.nextInt(25) == 0) {
            bond.mood = mood(random, a, b);
        }

        int drift = random.nextInt(5) - 2 + Math.max(-4, Math.min(4, (bond.mood + (bond.state == TRADE ? 10 : 0) - bond.score) / 6));
        int luck = random.nextInt(100);
        if (luck < 5) {
            drift -= 12 + random.nextInt(6);
            boolean first = random.nextBoolean();
            this.pilfer(first ? b : a, first ? a : b);
            news(server, "theft", false, both, first ? a.name : b.name, first ? b.name : a.name);
        } else if (luck < 10) {
            drift -= 10;
            news(server, "border", false, both, a.name, b.name);
        } else if (luck < 16) {
            drift += 10;
            news(server, random.nextBoolean() ? "party" : "help", false, both, a.name, b.name);
        } else if (luck < 19) {
            drift += 14;
            news(server, "wedding", false, both, a.name, b.name);
        }

        bond.score = Math.max(-100, Math.min(100, bond.score + drift));
        if (bond.state == ALLY && bond.score < 40) {
            this.set(bond, bond.score >= 0 ? TRADE : NONE, day);
            news(server, "ally_end", true, both, a.name, b.name);
        } else if (bond.state == TRADE && bond.score < 0) {
            this.set(bond, NONE, day);
            news(server, "trade_end", false, both, a.name, b.name);
        } else if (bond.state == NONE && bond.score >= 20 && random.nextInt(100) < 35) {
            this.set(bond, TRADE, day);
            news(server, "trade", true, both, a.name, b.name);
        } else if (bond.state == TRADE && bond.score >= 60 && random.nextInt(100) < 25) {
            this.set(bond, ALLY, day);
            news(server, "ally", true, both, a.name, b.name);
        } else if (bond.state == NONE && bond.score <= -60 && day >= bond.truce && a.residents.size() >= 3 && b.residents.size() >= 3
            && Rules.raiding(server) && random.nextInt(100) < 30) {
            this.declare(server, a, b, bond, day);
        }
    }

    private void set(Bond bond, int state, long day) {
        bond.state = state;
        bond.since = day;
        bond.pointsA = 0;
        bond.pointsB = 0;
        bond.left = 0L;
    }

    // um roubo entre cidades: uma pilha pequena muda de armazém
    private void pilfer(VillageData.Village from, VillageData.Village to) {
        for (int i = 0; i < from.storage.getContainerSize(); i++) {
            ItemStack s = from.storage.getItem(i);
            if (!s.isEmpty()) {
                Storage.insert(to.storage, from.storage.removeItem(i, Math.min(16, s.getCount())));
                return;
            }
        }
    }

    // força pras contas: guardas, gente, nível, aliadas e jogadores aliados
    private static int strength(MinecraftServer server, VillageData.Village v, VillageData.Village foe) {
        int n = GuardWork.guards(v) * 3 + v.residents.size() / 2 + Math.max(1, Levels.of(v, Levels.HALL)) * 2;
        for (VillageData.Village ally : with(server, v, ALLY)) {
            n += ally.id.equals(foe.id) ? 0 : 2 + GuardWork.guards(ally);
        }

        for (Reputation.Rel rel : Reputation.Data.get(server).cities.getOrDefault(v.id, Map.of()).values()) {
            n += rel.ally ? 3 : 0;
        }

        return n;
    }

    private void declare(MinecraftServer server, VillageData.Village a, VillageData.Village b, Bond bond, long day) {
        this.set(bond, WAR, day);
        bond.score = Math.min(bond.score, -60);
        news(server, "war", true, List.of(a.id, b.id), a.name, b.name);
        // as aliadas de cada lado passam a ver mal o outro
        for (VillageData.Village[] side : new VillageData.Village[][]{{a, b}, {b, a}}) {
            for (VillageData.Village ally : with(server, side[0], ALLY)) {
                Bond other = between(server, ally.id, side[1].id);
                if (other != null && other.state != WAR) {
                    other.score = Math.max(-100, other.score - 20);
                }
            }
        }

        // e o aliado de uma delas vira problema pra outra
        for (VillageData.Village[] side : new VillageData.Village[][]{{a, b}, {b, a}}) {
            new HashMap<>(Reputation.Data.get(server).cities.getOrDefault(side[0].id, Map.of())).forEach((who, rel) -> {
                if (rel.ally) {
                    Reputation.change(server, side[1], who, -10, true);
                    ServerPlayer p = server.getPlayerList().getPlayer(who);
                    if (p != null) {
                        p.sendSystemMessage(Lang.tr("rel.ally_at_war", side[0].name, side[1].name).withStyle(ChatFormatting.GOLD));
                    }
                }
            });
        }
    }

    // `winner` venceu uma batalha contra `loser`
    private void won(MinecraftServer server, VillageData.Village winner, VillageData.Village loser, Bond bond, long day) {
        bond.fought = day;
        int points;
        if (Pair.of(winner.id, loser.id).a.equals(winner.id)) {
            points = bond.pointsA += 3;
        } else {
            points = bond.pointsB += 3;
        }

        news(server, "battle", false, List.of(winner.id, loser.id), winner.name, loser.name);
        if (points >= WAR_POINTS) {
            // a perdedora paga
            for (int k = 0; k < 3; k++) {
                this.pilfer(loser, winner);
            }

            this.peace(server, winner, loser, bond, day, "peace_won");
        }

        Data.get(server).setDirty();
    }

    private void peace(MinecraftServer server, VillageData.Village a, VillageData.Village b, Bond bond, long day, String key) {
        this.set(bond, NONE, day);
        bond.score = -25;
        bond.mood = Math.max(bond.mood, -20);
        bond.truce = day + TRUCE_DAYS;
        news(server, key, true, List.of(a.id, b.id), a.name, b.name);
        Data.get(server).setDirty();
    }

    // batalha de verdade entre duas cidades terminou (ver Wars.end)
    static void battleEnded(MinecraftServer server, VillageData.Village attacker, VillageData.Village defender, boolean attackerWon) {
        Bond bond = between(server, attacker.id, defender.id);
        if (bond != null && bond.state == WAR) {
            INSTANCE.won(server, attackerWon ? attacker : defender, attackerWon ? defender : attacker, bond, day(server));
        }
    }

    // com um jogador na cidade em guerra, a vizinha ataca de verdade depois de alguns minutos
    private void battles(MinecraftServer server, Data data, long day) {
        if (!Rules.raiding(server)) {
            return;
        }

        VillageData villages = VillageData.get(server);
        for (Map.Entry<Pair, Bond> e : new ArrayList<>(data.bonds.entrySet())) {
            Bond bond = e.getValue();
            if (bond.state != WAR || bond.fought == day) {
                continue;
            }

            VillageData.Village a = villages.byId(e.getKey().a);
            VillageData.Village b = villages.byId(e.getKey().b);
            VillageData.Village home = a == null || b == null ? null : watched(server, a) ? a : watched(server, b) ? b : null;
            if (home == null) {
                continue;
            }

            if (bond.left <= 0L) {
                bond.left = 20L * 60L * (5 + server.overworld().getRandom().nextInt(6));
            }

            bond.left -= 20L;
            data.setDirty();
            if (bond.left <= 0L && Wars.INSTANCE.startBetween(server, home == a ? b : a, home)) {
                bond.fought = day;
            }
        }
    }

    private static boolean watched(MinecraftServer server, VillageData.Village v) {
        ServerLevel level = server.getLevel(v.dimension);
        return level != null && level.isPositionEntityTicking(v.center) && level.getDifficulty() != Difficulty.PEACEFUL
            && !Invasions.INSTANCE.active(v) && level.players().stream().anyMatch(p -> !p.isSpectator() && p.blockPosition().closerThan(v.center, 80));
    }

    // cidades que se renderam a um jogador mandam tributo por alguns dias
    private void tributes(MinecraftServer server, VillageData villages) {
        Reputation.Data data = Reputation.Data.get(server);
        data.cities.forEach((id, players) -> players.forEach((who, rel) -> {
            if (rel.tribute <= 0) {
                return;
            }

            VillageData.Village city = villages.byId(id);
            VillageData.Village home = city == null || rel.war ? null : Wars.home(server, who, city);
            if (home == null) {
                rel.tribute = 0;
                return;
            }

            rel.tribute--;
            int lv = Math.max(1, Levels.of(city, Levels.HALL));
            Storage.insert(home.storage, new ItemStack(Items.EMERALD, 1 + lv));
            Storage.insert(home.storage, new ItemStack(Items.IRON_INGOT, 2 + lv));
            villages.setDirty();
            ServerPlayer p = server.getPlayerList().getPlayer(who);
            if (p != null) {
                p.sendSystemMessage(Lang.tr("rel.tribute", city.name, 1 + lv, 2 + lv, home.name, rel.tribute).withStyle(ChatFormatting.GREEN));
            }
        }));
        data.setDirty();
    }

    // encomendas

    private static final Object[][] WANTS = {
        {Items.WHEAT, 32}, {Items.CARROT, 32}, {Items.POTATO, 32}, {Items.BREAD, 12}, {Items.COOKED_BEEF, 10}, {Items.OAK_LOG, 32},
        {Items.COBBLESTONE, 64}, {Items.COAL, 24}, {Items.LEATHER, 10}, {Items.WHITE_WOOL, 16}, {Items.IRON_INGOT, 10}, {Items.GLASS, 24}, {Items.BRICKS, 16}
    };
    private static final Object[][] WAR_WANTS = {
        {Items.ARROW, 48}, {Items.IRON_INGOT, 16}, {Items.BREAD, 20}, {Items.LEATHER, 14}, {Items.IRON_SWORD, 2}, {Items.SHIELD, 2}
    };

    // a encomenda de hoje da cidade (sorteia outra quando a antiga vence)
    static Order order(MinecraftServer server, VillageData.Village v) {
        Data data = Data.get(server);
        Order o = data.orders.get(v.id);
        long day = day(server);
        if (o == null || day > o.until || o.until - day > ORDER_DAYS) {
            Random random = new Random(v.id.getLeastSignificantBits() ^ day * 7919L);
            boolean war = !with(server, v, WAR).isEmpty();
            Object[][] list = war ? WAR_WANTS : WANTS;
            Object[] pick = list[random.nextInt(list.length)];
            o = new Order();
            o.item = (Item)pick[0];
            o.count = (Integer)pick[1];
            o.pay = Math.max(3, Market.worth(o.item, o.count) + 1 + random.nextInt(3));
            o.points = war ? 8 : 6;
            o.until = day + ORDER_DAYS - 1;
            data.orders.put(v.id, o);
            data.setDirty();
        }

        return o;
    }

    private static int count(ServerPlayer player, Item item) {
        return Storage.count(player.getInventory(), s -> fits(s, item));
    }

    // arma gasta ou encantada não entra na encomenda (nem o jogador perde a dele sem querer)
    private static boolean fits(ItemStack s, Item item) {
        return s.is(item) && !s.isDamaged() && !s.isEnchanted();
    }

    private static boolean inside(ServerPlayer player, VillageData.Village v) {
        return v.dimension == player.level().dimension() && v.center.closerThan(player.blockPosition(), Config.CITY_RADIUS.get());
    }

    private static boolean pay(ServerPlayer player, VillageData.Village city, int emeralds) {
        if (Storage.count(player.getInventory(), s -> s.is(Items.EMERALD)) < emeralds) {
            VillageManager.tell(player, Lang.tr("rel.poor", emeralds), ChatFormatting.RED);
            return false;
        }

        player.getInventory().clearOrCountMatchingItems(s -> s.is(Items.EMERALD), emeralds, player.inventoryMenu.getCraftSlots());
        player.inventoryMenu.broadcastChanges();
        Storage.insert(city.storage, new ItemStack(Items.EMERALD, emeralds));
        VillageData.get(player.server).setDirty();
        return true;
    }

    private static boolean no(ServerPlayer player, String key, Object... args) {
        VillageManager.tell(player, Lang.tr(key, args), ChatFormatting.RED);
        return false;
    }

    // diplomacia do jogador

    boolean act(ServerPlayer player, VillageData.Village city, String what) {
        MinecraftServer server = player.server;
        Reputation.Rel rel = Reputation.of(server, city, player.getUUID());
        if (rel == null || CityProtection.allowed(server, player, city)) {
            return false;
        } else if (rel.war && !what.equals("mediate")) {
            return no(player, "rel.no_war", city.name);
        }

        boolean ok = switch (what) {
            case "gift" -> this.gift(player, city, rel);
            case "order" -> this.deliver(player, city, rel);
            case "trade" -> this.trade(player, city, rel);
            case "ally" -> this.ally(player, city, rel);
            case "mediate" -> this.mediate(player, city, rel);
            default -> false;
        };
        Reputation.Data.get(server).setDirty();
        return ok;
    }

    private boolean gift(ServerPlayer player, VillageData.Village city, Reputation.Rel rel) {
        if (rel.gift == day(player.server) + 1L) {
            return no(player, "rel.gift_today", city.name);
        } else if (!pay(player, city, GIFT)) {
            return false;
        }

        rel.gift = day(player.server) + 1L;
        Reputation.change(player.server, city, player.getUUID(), GIFT_POINTS);
        VillageManager.tell(player, Lang.tr("rel.gift_done", city.name, GIFT), ChatFormatting.GREEN);
        return true;
    }

    private boolean deliver(ServerPlayer player, VillageData.Village city, Reputation.Rel rel) {
        Order o = order(player.server, city);
        if (o.done) {
            return no(player, "rel.order_done", city.name);
        } else if (!inside(player, city)) {
            return no(player, "rel.order_far", city.name);
        } else if (count(player, o.item) < o.count) {
            return no(player, "rel.order_missing", o.count, new ItemStack(o.item).getHoverName());
        }

        player.getInventory().clearOrCountMatchingItems(s -> fits(s, o.item), o.count, player.inventoryMenu.getCraftSlots());
        o.done = true;
        Data.get(player.server).setDirty();
        for (int left = o.count; left > 0;) {
            int n = Math.min(left, o.item.getDefaultMaxStackSize());
            Storage.insert(city.storage, new ItemStack(o.item, n));
            left -= n;
        }

        net.neoforged.neoforge.items.ItemHandlerHelper.giveItemToPlayer(player, new ItemStack(Items.EMERALD, o.pay));
        VillageData.get(player.server).setDirty();
        VillageManager.tell(player, Lang.tr("rel.order_thanks", city.name, o.pay), ChatFormatting.GREEN);
        deed(player.server, city, player.getUUID(), o.points);
        return true;
    }

    private boolean trade(ServerPlayer player, VillageData.Village city, Reputation.Rel rel) {
        MinecraftServer server = player.server;
        if (rel.trade) {
            rel.trade = false;
            rel.ally = false;
            VillageManager.tell(player, Lang.tr("rel.trade_broken", city.name), ChatFormatting.GOLD);
            deed(server, city, player.getUUID(), -10);
            return true;
        }

        VillageData.Village home = Wars.home(server, player.getUUID(), city);
        if (home == null || home.warehouse == null) {
            return no(player, "rel.need_warehouse");
        } else if (rel.score < Reputation.LIKED) {
            return no(player, "rel.trade_low", city.name, Reputation.LIKED);
        }

        rel.trade = true;
        VillageManager.tell(player, Lang.tr("rel.trade_done", city.name, home.name), ChatFormatting.GREEN);
        news(server, "player_trade", false, List.of(city.id), home.name, city.name);
        return true;
    }

    private boolean ally(ServerPlayer player, VillageData.Village city, Reputation.Rel rel) {
        MinecraftServer server = player.server;
        UUID me = player.getUUID();
        if (rel.ally) {
            rel.ally = false;
            VillageManager.tell(player, Lang.tr("rel.ally_broken", city.name), ChatFormatting.GOLD);
            deed(server, city, me, -20);
            return true;
        }

        VillageData.Village home = Wars.home(server, me, city);
        if (home == null) {
            return no(player, "war.need_village");
        } else if (!rel.trade || rel.score < Reputation.FRIEND) {
            return no(player, "rel.ally_low", city.name, Reputation.FRIEND);
        }

        for (VillageData.Village foe : with(server, city, WAR)) {
            Reputation.Rel other = Reputation.of(server, foe, me);
            if (other != null && other.ally) {
                return no(player, "rel.ally_of_enemy", city.name, foe.name);
            }
        }

        if (!pay(player, city, ALLY_COST)) {
            return false;
        }

        rel.ally = true;
        VillageManager.tell(player, Lang.tr("rel.ally_done", city.name, home.name), ChatFormatting.GREEN);
        news(server, "player_ally", true, List.of(city.id), home.name, city.name);
        for (VillageData.Village foe : with(server, city, WAR)) {
            Reputation.change(server, foe, me, -15);
        }

        return true;
    }

    private boolean mediate(ServerPlayer player, VillageData.Village city, Reputation.Rel rel) {
        MinecraftServer server = player.server;
        for (VillageData.Village foe : with(server, city, WAR)) {
            Reputation.Rel other = Reputation.of(server, foe, player.getUUID());
            if (rel.war || rel.score < Reputation.LIKED || other == null || other.war || other.score < Reputation.LIKED) {
                return no(player, "rel.mediate_low", city.name, foe.name, Reputation.LIKED);
            } else if (!pay(player, city, MEDIATE_COST)) {
                return false;
            }

            this.peace(server, city, foe, between(server, city.id, foe.id), day(server), "peace_mediated");
            Wars.INSTANCE.callOff(server, city, foe);
            Reputation.change(server, city, player.getUUID(), 8);
            Reputation.change(server, foe, player.getUUID(), 8);
            return true;
        }

        return no(player, "rel.mediate_none", city.name);
    }

    // tela

    // o que a tela mostra de cada cidade além da reputação
    static void describe(ServerPlayer player, VillageData.Village v, Reputation.Rel rel, CompoundTag c) {
        MinecraftServer server = player.server;
        meet(server, v);
        c.putBoolean("trade", rel.trade);
        c.putBoolean("ally", rel.ally);
        c.putBoolean("gifted", rel.gift == day(server) + 1L);
        c.putBoolean("proof", rel.proof);
        c.putInt("tribute", rel.tribute);
        c.putInt("owed", rel.owed.values().stream().mapToInt(Integer::intValue).sum());
        c.putBoolean("here", inside(player, v));
        Order o = order(server, v);
        c.putString("orderItem", BuiltInRegistries.ITEM.getKey(o.item).toString());
        c.putInt("orderCount", o.count);
        c.putInt("orderPay", o.pay);
        c.putInt("orderPoints", o.points);
        c.putInt("orderHave", count(player, o.item));
        c.putInt("orderDays", (int)(o.until - day(server) + 1L));
        c.putBoolean("orderDone", o.done);
        ListTag near = new ListTag();
        VillageData villages = VillageData.get(server);
        boolean canMediate = false;
        for (Map.Entry<Pair, Bond> e : Data.get(server).bonds.entrySet()) {
            VillageData.Village other = e.getKey().has(v.id) ? villages.byId(e.getKey().other(v.id)) : null;
            if (other == null) {
                continue;
            }

            Bond bond = e.getValue();
            CompoundTag n = new CompoundTag();
            n.putString("name", other.name);
            n.putInt("score", bond.score);
            n.putString("state", name(bond.state));
            boolean first = e.getKey().a.equals(v.id);
            n.putInt("ours", first ? bond.pointsA : bond.pointsB);
            n.putInt("theirs", first ? bond.pointsB : bond.pointsA);
            near.add(n);
            canMediate |= bond.state == WAR;
        }

        near.sort(Comparator.comparingInt((Tag t) -> -Math.abs(((CompoundTag)t).getInt("score")) - (((CompoundTag)t).getString("state").equals("war") ? 1000 : 0)));
        c.put("near", near);
        c.putBoolean("nearWar", canMediate);
    }

    static ListTag newsFor(ServerPlayer player) {
        ListTag out = new ListTag();
        long day = day(player.server);
        for (News n : Data.get(player.server).news) {
            if (n.cities.stream().anyMatch(id -> knows(player.server, player.getUUID(), id))) {
                CompoundTag c = new CompoundTag();
                c.putInt("ago", (int)Math.max(0L, day - n.day));
                c.putString("key", n.key);
                ListTag args = new ListTag();
                n.args.forEach(a -> args.add(StringTag.valueOf(a)));
                c.put("args", args);
                out.add(c);
            }
        }

        return out;
    }

    static MutableComponent text(CompoundTag news) {
        return Lang.tr("news." + news.getString("key"), news.getList("args", 8).stream().map(Tag::getAsString).toArray());
    }

    // comandos

    @SubscribeEvent
    public void onCommands(RegisterCommandsEvent event) {
        var reputation = Commands.literal("reputation");
        for (String what : List.of("gift", "order", "trade", "ally", "mediate")) {
            reputation.then(Commands.literal(what).then(Commands.argument("id", StringArgumentType.word()).executes(c -> {
                ServerPlayer player = c.getSource().getPlayerOrException();
                VillageData.Village v = Reputation.byArg(c.getSource(), StringArgumentType.getString(c, "id"));
                boolean ok = v != null && this.act(player, v, what);
                Reputation.open(player);
                return ok ? 1 : 0;
            })));
        }

        event.getDispatcher().register(Commands.literal("civilization").then(reputation));
        event.getDispatcher().register(Commands.literal("city").then(Commands.literal("relations")
            .executes(c -> Reputation.open(c.getSource().getPlayerOrException()))));

        // op, pra testar: muda o laço entre as duas cidades mais perto, passa um dia, ou começa uma batalha entre elas
        event.getDispatcher().register(Commands.literal("civilization").then(Commands.literal("relations").requires(s -> s.hasPermission(2))
            .then(Commands.literal("day").executes(c -> {
                MinecraftServer server = c.getSource().getServer();
                this.newDay(server, Data.get(server), day(server));
                c.getSource().sendSuccess(() -> Lang.tr("rel.op_day"), true);
                return 1;
            }))
            .then(Commands.literal("bond").then(Commands.argument("value", IntegerArgumentType.integer(-100, 100)).executes(c -> {
                ServerPlayer player = c.getSource().getPlayerOrException();
                return this.force(player, IntegerArgumentType.getInteger(c, "value"), false);
            })))
            .then(Commands.literal("battle").executes(c -> this.force(c.getSource().getPlayerOrException(), -80, true)))));
    }

    private int force(ServerPlayer player, int score, boolean battle) {
        MinecraftServer server = player.server;
        VillageData.Village here = Reputation.here(player);
        VillageData.Village other = here == null ? null : VillageData.get(server).villages.stream()
            .filter(o -> o != here && o.auto && o.dimension == here.dimension && o.center.closerThan(here.center, REACH))
            .min(Comparator.comparingDouble(o -> o.center.distSqr(here.center))).orElse(null);
        if (other == null) {
            VillageManager.tell(player, Lang.tr("rel.op_none"), ChatFormatting.RED);
            return 0;
        }

        meet(server, here);
        Bond bond = Data.get(server).bonds.computeIfAbsent(Pair.of(here.id, other.id), p -> new Bond());
        bond.score = score;
        long day = day(server);
        if (score <= -60) {
            if (bond.state != WAR) {
                this.declare(server, here, other, bond, day);
            }
        } else {
            this.set(bond, score >= 60 ? ALLY : (score >= 20 ? TRADE : NONE), day);
        }

        Data.get(server).setDirty();
        VillageManager.tell(player, Lang.tr("rel.op_bond", here.name, other.name, Lang.tr("rel.state." + name(bond.state)), bond.score), ChatFormatting.GRAY);
        if (battle && Wars.INSTANCE.startBetween(server, other, here)) {
            bond.fought = day;
        }

        return 1;
    }

    // dados salvos

    static final class Data extends SavedData {
        final Map<Pair, Bond> bonds = new LinkedHashMap<>();
        final Map<UUID, Order> orders = new HashMap<>();
        final List<News> news = new ArrayList<>();
        long day = -1L;

        static Data get(MinecraftServer server) {
            return server.overworld().getDataStorage().computeIfAbsent(new Factory<>(Data::new, Data::load), "civilization_relacoes");
        }

        static Data load(CompoundTag tag, Provider registries) {
            Data data = new Data();
            data.day = tag.getLong("day");
            for (Tag t : tag.getList("bonds", Tag.TAG_COMPOUND)) {
                CompoundTag c = (CompoundTag)t;
                Bond b = new Bond();
                b.score = c.getInt("score");
                b.mood = c.getInt("mood");
                b.state = c.getInt("state");
                b.since = c.getLong("since");
                b.truce = c.getLong("truce");
                b.pointsA = c.getInt("pointsA");
                b.pointsB = c.getInt("pointsB");
                b.fought = c.getLong("fought");
                b.left = c.getLong("left");
                data.bonds.put(new Pair(c.getUUID("a"), c.getUUID("b")), b);
            }

            for (Tag t : tag.getList("orders", Tag.TAG_COMPOUND)) {
                CompoundTag c = (CompoundTag)t;
                Order o = new Order();
                o.item = BuiltInRegistries.ITEM.get(ResourceLocation.parse(c.getString("item")));
                o.count = c.getInt("count");
                o.pay = c.getInt("pay");
                o.points = c.getInt("points");
                o.until = c.getLong("until");
                o.done = c.getBoolean("done");
                if (o.item != Items.AIR) {
                    data.orders.put(c.getUUID("city"), o);
                }
            }

            for (Tag t : tag.getList("news", Tag.TAG_COMPOUND)) {
                CompoundTag c = (CompoundTag)t;
                data.news.add(new News(c.getLong("day"), c.getString("key"), c.getList("args", 8).stream().map(Tag::getAsString).toList(),
                    c.getList("cities", Tag.TAG_INT_ARRAY).stream().map(net.minecraft.nbt.NbtUtils::loadUUID).toList()));
            }

            return data;
        }

        @Override
        public CompoundTag save(CompoundTag tag, Provider registries) {
            tag.putLong("day", this.day);
            ListTag list = new ListTag();
            this.bonds.forEach((p, b) -> {
                CompoundTag c = new CompoundTag();
                c.putUUID("a", p.a);
                c.putUUID("b", p.b);
                c.putInt("score", b.score);
                c.putInt("mood", b.mood);
                c.putInt("state", b.state);
                c.putLong("since", b.since);
                c.putLong("truce", b.truce);
                c.putInt("pointsA", b.pointsA);
                c.putInt("pointsB", b.pointsB);
                c.putLong("fought", b.fought);
                c.putLong("left", b.left);
                list.add(c);
            });
            tag.put("bonds", list);
            ListTag wanted = new ListTag();
            this.orders.forEach((id, o) -> {
                CompoundTag c = new CompoundTag();
                c.putUUID("city", id);
                c.putString("item", BuiltInRegistries.ITEM.getKey(o.item).toString());
                c.putInt("count", o.count);
                c.putInt("pay", o.pay);
                c.putInt("points", o.points);
                c.putLong("until", o.until);
                c.putBoolean("done", o.done);
                wanted.add(c);
            });
            tag.put("orders", wanted);
            ListTag told = new ListTag();
            for (News n : this.news) {
                CompoundTag c = new CompoundTag();
                c.putLong("day", n.day);
                c.putString("key", n.key);
                ListTag args = new ListTag();
                n.args.forEach(a -> args.add(StringTag.valueOf(a)));
                c.put("args", args);
                ListTag cities = new ListTag();
                n.cities.forEach(id -> cities.add(net.minecraft.nbt.NbtUtils.createUUID(id)));
                c.put("cities", cities);
                told.add(c);
            }

            tag.put("news", told);
            return tag;
        }
    }
}
