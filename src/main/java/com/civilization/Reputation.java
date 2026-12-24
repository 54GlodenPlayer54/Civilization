package com.civilization;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup.Provider;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.TieredItem;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedData.Factory;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.common.Tags;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerContainerEvent;
import net.neoforged.neoforge.event.entity.player.TradeWithVillagerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Reputação de cada jogador em cada cidade de NPC que ele visitou (0.39.0), de -100 a 100, começando em 0.
 *
 * Cai com roubo dos baús e do armazém (com testemunha, a perda toda e os guardas atrás; sem ninguém ver, um terço),
 * com ataques e mortes de moradores. Sobe com compras no Mercado e do mascate e matando monstros dentro da cidade (até
 * DAY_GAIN por dia), e volta aos poucos quando negativa.
 *
 * Até DISLIKED os moradores não conversam nem vendem; até ENEMY os guardas atacam quando veem e a cidade manda
 * guerreiros à vila do jogador; em WAR_AT ela declara guerra (ver Wars). O que ele faz à vista de todos repercute nas
 * cidades amigas e inimigas dela, e devolver o que roubou apaga metade da raiva (0.40.0, ver Relations). Roubar e atacar dependem da gamerule
 * civilizationVillageRaiding.
 */
final class Reputation {
    static final Reputation INSTANCE = new Reputation();
    static final int FRIEND = 60;
    static final int LIKED = 20;
    static final int DISLIKED = -20;
    static final int ENEMY = -50;
    static final int WAR_AT = -80;
    private static final int DAY_GAIN = 6;
    // distância em que um morador acordado, com a visão livre, vê um roubo (menor com o jogador agachado)
    private static final double SEE = 14.0;
    private static final double SEE_SNEAK = 6.0;

    static final class Rel {
        int score;
        // hora do mundo (dayTime) da última visita
        long seen;
        int stolen;
        int kills;
        long day;
        int gained;
        boolean war;
        // guerra: pontos do jogador e ataques que a cidade venceu
        int ours;
        int theirs;
        // tempo de jogo (ticks) até o próximo ataque à vila do jogador; 0 = ainda não marcado
        long left;
        // sem ataques até este tempo do jogo (depois de uma rendição ou acordo)
        long truce;
        // acordo comercial (caravanas) e aliança (reforços) com a vila do jogador (ver Relations)
        boolean trade;
        boolean ally;
        // dia (+1) do último presente e da última caravana
        long gift;
        long caravan;
        // um ladrão mandado por esta cidade foi preso na vila do jogador: a paz sai pela metade
        boolean proof;
        // dias de tributo que ela ainda paga depois de se render
        int tribute;
        // o que o jogador levou e não devolveu, e quanto isso custou de reputação
        final Map<String, Integer> owed = new HashMap<>();
        int grudge;
    }

    // baú aberto por quem não é da cidade: o que tinha dentro e com o jogador, pra saber o que foi levado
    private record Session(UUID village, AbstractContainerMenu menu, Map<Item, Integer> inside, Map<Item, Integer> carried, int[] charged, Map<Item, Integer> taken) {
    }

    private record Touch(UUID village, long time) {
    }

    private final Map<UUID, Touch> touched = new HashMap<>();
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Map<UUID, Long> lastHit = new HashMap<>();
    private final Map<UUID, Long> lastRefusal = new HashMap<>();

    private Reputation() {
    }

    // consultas

    static Rel of(MinecraftServer server, VillageData.Village village, UUID player) {
        return Data.get(server).cities.getOrDefault(village.id, Map.of()).get(player);
    }

    static Rel make(MinecraftServer server, VillageData.Village village, UUID player) {
        Data data = Data.get(server);
        data.setDirty();
        return data.cities.computeIfAbsent(village.id, k -> new HashMap<>()).computeIfAbsent(player, k -> {
            Rel rel = new Rel();
            rel.day = server.overworld().getDayTime() / 24000L;
            return rel;
        });
    }

    static int score(ServerPlayer player, VillageData.Village village) {
        Rel rel = village.auto ? of(player.server, village, player.getUUID()) : null;
        return rel == null ? 0 : rel.score;
    }

    // ninguém da cidade conversa nem negocia com ele
    static boolean angry(ServerPlayer player, VillageData.Village village) {
        return village.auto && score(player, village) <= DISLIKED && !CityProtection.allowed(player.server, player, village);
    }

    static boolean enemy(ServerPlayer player, VillageData.Village village) {
        Rel rel = village.auto ? of(player.server, village, player.getUUID()) : null;
        return rel != null && (rel.war || rel.score <= ENEMY) && !CityProtection.allowed(player.server, player, village);
    }

    static String level(Rel rel) {
        if (rel.war) {
            return "war";
        } else if (rel.score <= ENEMY) {
            return "enemy";
        } else if (rel.score <= DISLIKED) {
            return "disliked";
        } else if (rel.score >= FRIEND) {
            return "friend";
        }

        return rel.score >= LIKED ? "liked" : "neutral";
    }

    private static ChatFormatting color(String level) {
        return switch (level) {
            case "war", "enemy" -> ChatFormatting.RED;
            case "disliked" -> ChatFormatting.GOLD;
            case "liked", "friend" -> ChatFormatting.GREEN;
            default -> ChatFormatting.GRAY;
        };
    }

    // o morador desta cidade que tem este corpo, ou null
    static VillageData.Resident resident(VillageData.Village village, Entity body) {
        for (VillageData.Resident r : village.residents) {
            if (body.getUUID().equals(r.entityId)) {
                return r;
            }
        }

        return null;
    }

    // a cidade de quem este corpo é morador (pela marca que todo morador tem), ou null
    static VillageData.Village cityOf(MinecraftServer server, Entity body) {
        String id = body instanceof ResidentEntity ? body.getPersistentData().getString("civilization_morador") : "";
        if (id.isEmpty()) {
            return null;
        }

        try {
            return VillageData.get(server).byId(UUID.fromString(id));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // permissão para saquear e atacar

    // quem não é da cidade de NPC pode abrir este baú pra roubar?
    static boolean loots(ServerPlayer player, VillageData.Village village, BlockPos pos) {
        return village != null && village.auto && Rules.raiding(player.server) && !CityProtection.can(player.server, player, village, CityProtection.USE)
            && (player.level().getBlockEntity(pos) instanceof Container || pos.equals(village.warehouse));
    }

    // quem não é da cidade de NPC pode bater neste morador?
    static boolean attacks(ServerPlayer player, Entity target) {
        if (!(target instanceof ResidentEntity) || !Rules.raiding(player.server) || !Config.RESIDENTS_CAN_DIE.get()) {
            return false;
        }

        VillageData.Village village = cityOf(player.server, target);
        return village != null && village.auto && resident(village, target) != null;
    }

    // clicou num baú da cidade: a próxima tela aberta neste instante é vigiada
    void touch(ServerPlayer player, VillageData.Village village) {
        this.touched.put(player.getUUID(), new Touch(village.id, player.serverLevel().getGameTime()));
    }

    // mudar

    // muda a reputação e avisa
    static void change(MinecraftServer server, VillageData.Village village, UUID who, int delta) {
        change(server, village, who, delta, false);
    }

    // quieto = repercussão do que ele fez em outra cidade: só avisa se mudar de nível
    static void change(MinecraftServer server, VillageData.Village village, UUID who, int delta, boolean quiet) {
        if (!village.auto || delta == 0) {
            return;
        }

        Rel rel = make(server, village, who);
        String before = level(rel);
        int old = rel.score;
        rel.score = Math.max(-100, Math.min(100, rel.score + delta));
        ServerPlayer player = server.getPlayerList().getPlayer(who);
        if (rel.score == old) {
            return;
        }

        Relations.check(server, village, who, rel);

        if (!rel.war && rel.score <= WAR_AT && Wars.home(server, who, village) != null) {
            Wars.declare(server, village, who, true);
            return;
        }

        if (player == null) {
            return;
        }

        String after = level(rel);
        int moved = rel.score - old;
        if (!quiet) {
            player.displayClientMessage(
                Lang.tr("rep.changed", village.name, (moved > 0 ? "+" : "") + moved, rel.score, Lang.tr("rep.level." + after))
                    .withStyle(moved > 0 ? ChatFormatting.GREEN : ChatFormatting.RED), true);
        }

        if (!before.equals(after)) {
            player.sendSystemMessage(Lang.tr("rep.now." + after, village.name).withStyle(color(after)));
        }
    }

    // ganho do dia a dia (compras, monstros mortos), com limite por dia de jogo
    private static void gain(ServerPlayer player, VillageData.Village village, int points) {
        Rel rel = make(player.server, village, player.getUUID());
        newDay(player.serverLevel(), rel);
        int n = Math.min(points, DAY_GAIN - rel.gained);
        if (n > 0 && !rel.war) {
            rel.gained += n;
            change(player.server, village, player.getUUID(), n);
        }
    }

    // virou o dia: zera o limite de ganho e a raiva passa um pouco
    private static void newDay(ServerLevel level, Rel rel) {
        long day = level.getServer().overworld().getDayTime() / 24000L;
        if (rel.day != day) {
            long days = Math.max(0L, Math.min(30L, day - rel.day));
            if (rel.score < 0 && !rel.war) {
                rel.score = (int)Math.min(0L, rel.score + days * 2L);
            }

            rel.day = day;
            rel.gained = 0;
        }
    }

    // a cada segundo

    @SubscribeEvent
    public void onTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (server.getTickCount() % 5 == 2 && !this.sessions.isEmpty()) {
            Civilization.guard("theft", () -> {
                for (Map.Entry<UUID, Session> e : new ArrayList<>(this.sessions.entrySet())) {
                    ServerPlayer player = server.getPlayerList().getPlayer(e.getKey());
                    if (player == null || player.containerMenu != e.getValue().menu) {
                        this.sessions.remove(e.getKey());
                    } else {
                        this.inspect(player, e.getValue());
                    }
                }
            });
        }

        if (server.getTickCount() % 20 == 9) {
            Civilization.guard("reputation", () -> this.second(server));
        }
    }

    private void second(MinecraftServer server) {
        VillageData villages = VillageData.get(server);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            VillageData.Village village = villages.near(player.level(), player.blockPosition(), Math.max(72, Config.CITY_RADIUS.get()));
            if (village == null || !village.auto || player.isSpectator() || CityProtection.allowed(server, player, village)) {
                continue;
            }

            if (village.center.closerThan(player.blockPosition(), 72)) {
                make(server, village, player.getUUID()).seen = Math.max(1L, server.overworld().getDayTime());
            }

            if (enemy(player, village)) {
                // reconhecido: os guardas atacam assim que veem
                CityProtection.enemy(player, village);
            }
        }

        if (server.getTickCount() % 1200 == 9) {
            Data data = Data.get(server);
            data.cities.keySet().removeIf(id -> villages.byId(id) == null);
            data.cities.values().forEach(m -> m.values().forEach(rel -> newDay(server.overworld(), rel)));
            data.setDirty();
        }
    }

    @SubscribeEvent
    public void onStopped(ServerStoppedEvent event) {
        this.touched.clear();
        this.sessions.clear();
        this.lastHit.clear();
        this.lastRefusal.clear();
    }

    // roubo

    @SubscribeEvent
    public void onOpen(PlayerContainerEvent.Open event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            this.sessions.remove(player.getUUID());
            Touch touch = this.touched.remove(player.getUUID());
            if (touch != null && player.serverLevel().getGameTime() - touch.time <= 2L) {
                this.sessions.put(player.getUUID(),
                    new Session(touch.village, event.getContainer(), inside(event.getContainer()), carried(player, event.getContainer()), new int[2], new LinkedHashMap<>()));
            }
        }
    }

    @SubscribeEvent
    public void onClose(PlayerContainerEvent.Close event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            Session s = this.sessions.remove(player.getUUID());
            if (s != null && s.menu == event.getContainer()) {
                Civilization.guard("theft", () -> {
                    this.inspect(player, s);
                    this.settle(player, s);
                });
            }
        }
    }

    private static Map<Item, Integer> inside(AbstractContainerMenu menu) {
        Map<Item, Integer> out = new HashMap<>();
        for (Slot slot : menu.slots) {
            if (!(slot.container instanceof Inventory) && slot.hasItem()) {
                out.merge(slot.getItem().getItem(), slot.getItem().getCount(), Integer::sum);
            }
        }

        return out;
    }

    private static Map<Item, Integer> carried(ServerPlayer player, AbstractContainerMenu menu) {
        Map<Item, Integer> out = new HashMap<>();
        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            if (!inv.getItem(i).isEmpty()) {
                out.merge(inv.getItem(i).getItem(), inv.getItem(i).getCount(), Integer::sum);
            }
        }

        return out;
    }

    // compara o baú com o que tinha: o que sumiu dele e está com o jogador foi roubado
    private void inspect(ServerPlayer player, Session s) {
        VillageData.Village village = VillageData.get(player.server).byId(s.village);
        if (village == null) {
            return;
        }

        Map<Item, Integer> now = inside(s.menu);
        Map<Item, Integer> bag = carried(player, s.menu);
        ItemStack hand = s.menu.getCarried();
        double value = 0.0;
        List<Component> news = new ArrayList<>();
        for (Map.Entry<Item, Integer> e : s.inside.entrySet()) {
            Item item = e.getKey();
            // na mão (no cursor) ainda não conta: dá pra olhar e devolver
            int gone = e.getValue() - now.getOrDefault(item, 0) - (hand.is(item) ? hand.getCount() : 0);
            // os moradores também mexem no armazém: só conta o que foi parar com o jogador
            int took = Math.min(gone, bag.getOrDefault(item, 0) - s.carried.getOrDefault(item, 0));
            int most = Math.max(took, s.taken.getOrDefault(item, 0));
            if (most > 0) {
                value += most * value(item);
                if (most > s.taken.getOrDefault(item, 0)) {
                    news.add(Component.literal(most - s.taken.getOrDefault(item, 0) + "x ").append(new ItemStack(item).getHoverName()));
                    s.taken.put(item, most);
                }
            }
        }

        if (news.isEmpty()) {
            return;
        }

        int total = Math.min(25, 4 + (int)Math.round(value * 1.5));
        int due = total - s.charged[0];
        s.charged[0] = total;
        Rel rel = make(player.server, village, player.getUUID());
        rel.stolen += news.size();
        ServerLevel level = player.serverLevel();
        ResidentEntity witness = this.witness(level, village, player);
        if (witness == null) {
            // sem testemunha: vão dar falta depois, sem certeza de quem foi
            int part = due / 3;
            if (s.charged[1] == 0) {
                player.sendSystemMessage(Lang.tr("rep.theft_unseen", village.name).withStyle(ChatFormatting.GRAY));
                part = Math.max(1, part);
            }

            s.charged[1] = 1;
            rel.grudge += part;
            change(player.server, village, player.getUUID(), -part);
            return;
        }

        VillageData.Resident who = resident(village, witness);
        if (who != null && level.getGameTime() - this.lastRefusal.getOrDefault(player.getUUID(), -1000L) > 60L) {
            this.lastRefusal.put(player.getUUID(), level.getGameTime());
            VillageManager.whisper(player, who, line("thief", player));
        }

        rage(level, village, witness);
        CityProtection.enemy(player, village);
        GuardWork.INSTANCE.callHelp(level, village, witness, player, false);
        rel.grudge += Math.max(1, due);
        Relations.deed(player.server, village, player.getUUID(), -Math.max(1, due));
    }

    // o baú fechou: anota o que ele levou de fato, ou recebe de volta o que ele tinha roubado antes
    private void settle(ServerPlayer player, Session s) {
        VillageData.Village village = VillageData.get(player.server).byId(s.village);
        Rel rel = village == null ? null : of(player.server, village, player.getUUID());
        if (rel == null) {
            return;
        }

        Map<Item, Integer> now = inside(s.menu);
        Map<Item, Integer> bag = carried(player, s.menu);
        java.util.Set<Item> items = new java.util.HashSet<>(s.inside.keySet());
        items.addAll(now.keySet());
        int before = rel.owed.values().stream().mapToInt(Integer::intValue).sum();
        int returned = 0;
        for (Item item : items) {
            String key = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item).toString();
            int gone = s.inside.getOrDefault(item, 0) - now.getOrDefault(item, 0);
            int got = bag.getOrDefault(item, 0) - s.carried.getOrDefault(item, 0);
            if (gone > 0 && got > 0) {
                rel.owed.merge(key, Math.min(gone, got), Integer::sum);
            } else if (gone < 0 && got < 0 && rel.owed.containsKey(key)) {
                int back = Math.min(rel.owed.get(key), Math.min(-gone, -got));
                returned += back;
                if (back == rel.owed.get(key)) {
                    rel.owed.remove(key);
                } else {
                    rel.owed.merge(key, -back, Integer::sum);
                }
            }
        }

        Data.get(player.server).setDirty();
        if (returned > 0 && !rel.war) {
            // devolver apaga metade da raiva que o roubo causou
            int share = rel.grudge * returned / Math.max(1, before);
            rel.grudge -= share;
            player.sendSystemMessage(Lang.tr(rel.owed.isEmpty() ? "rep.returned_all" : "rep.returned", village.name).withStyle(ChatFormatting.GREEN));
            change(player.server, village, player.getUUID(), share / 2);
        }
    }

    // quanto cada unidade pesa na reputação
    private static double value(Item item) {
        ItemStack stack = new ItemStack(item);
        if (stack.is(Items.NETHERITE_INGOT) || stack.is(Items.ENCHANTED_GOLDEN_APPLE) || stack.is(Items.NETHER_STAR)) {
            return 15.0;
        } else if (stack.is(Items.DIAMOND) || stack.is(Items.GOLDEN_APPLE) || stack.is(Tags.Items.STORAGE_BLOCKS)) {
            return 5.0;
        } else if (stack.is(Items.EMERALD)) {
            return 2.0;
        } else if (item instanceof ArmorItem || item instanceof TieredItem || stack.isEnchantable() || stack.is(Items.ENCHANTED_BOOK)) {
            return 3.0;
        } else if (stack.is(Tags.Items.INGOTS) || stack.is(Tags.Items.GEMS)) {
            return 0.8;
        }

        return stack.has(DataComponents.FOOD) ? 0.2 : 0.1;
    }

    // morador acordado que está vendo o jogador, o mais perto
    private ResidentEntity witness(ServerLevel level, VillageData.Village village, ServerPlayer player) {
        if (player.isInvisible()) {
            return null;
        }

        double range = player.isCrouching() ? SEE_SNEAK : SEE;
        ResidentEntity best = null;
        double bestDist = range * range;
        for (VillageData.Resident r : village.residents) {
            if (VillageManager.entity(level, r.entityId) instanceof ResidentEntity body && body.isAlive() && !Sleep.asleep(body)
                && body.distanceToSqr(player) < bestDist && body.hasLineOfSight(player)) {
                bestDist = body.distanceToSqr(player);
                best = body;
            }
        }

        return best;
    }

    private static void rage(ServerLevel level, VillageData.Village village, LivingEntity center) {
        for (VillageData.Resident r : village.residents) {
            if (VillageManager.entity(level, r.entityId) instanceof ResidentEntity body && body.distanceToSqr(center) < 400.0 && !Sleep.asleep(body)) {
                level.sendParticles(ParticleTypes.ANGRY_VILLAGER, body.getX(), body.getEyeY() + 0.5, body.getZ(), 3, 0.3, 0.2, 0.3, 0.0);
            }
        }
    }

    // falas

    private static MutableComponent line(String kind, ServerPlayer player) {
        return Lang.tr("say.rep_" + kind + "_" + (1 + player.getRandom().nextInt(3)), player.getDisplayName());
    }

    // morador com raiva: responde atravessado em vez de conversar ou vender
    static boolean refuses(ServerPlayer player, VillageData.Village village, VillageData.Resident res) {
        if (!angry(player, village)) {
            return false;
        }

        long now = player.serverLevel().getGameTime();
        if (now - INSTANCE.lastRefusal.getOrDefault(player.getUUID(), -1000L) > 30L) {
            INSTANCE.lastRefusal.put(player.getUUID(), now);
            VillageManager.whisper(player, res, line(enemy(player, village) ? "enemy" : "angry", player));
        }

        return true;
    }

    // o jogador é inimigo, está perto e o morador o vê: foge para casa
    static boolean menacing(ServerLevel level, VillageData.Village village, LivingEntity body) {
        if (!village.auto || village.enemies.isEmpty()) {
            return false;
        }

        long now = level.getGameTime();
        for (ServerPlayer p : level.players()) {
            Long until = village.enemies.get(p.getUUID());
            if (until != null && until >= now && !p.isSpectator() && !p.isCreative() && p.distanceToSqr(body) < 100.0 && body.hasLineOfSight(p)) {
                return true;
            }
        }

        return false;
    }

    // ataques e mortes

    @SubscribeEvent
    public void onHurt(LivingDamageEvent.Post event) {
        if (!(event.getSource().getEntity() instanceof ServerPlayer player) || !(event.getEntity() instanceof ResidentEntity body) || event.getNewDamage() <= 0.0F
            || player.isCreative() && player.hasPermissions(2)) {
            return;
        }

        VillageData.Village village = cityOf(player.server, body);
        VillageData.Resident res = village == null || !village.auto ? null : resident(village, body);
        if (res == null || res.exposed || CityProtection.allowed(player.server, player, village)) {
            return;
        }

        boolean defending = player.getUUID().equals(res.guardTarget);
        CityProtection.enemy(player, village);
        long now = player.serverLevel().getGameTime();
        if (defending || now - this.lastHit.getOrDefault(player.getUUID(), -1000L) < 20L) {
            return;
        }

        this.lastHit.put(player.getUUID(), now);
        rage(player.serverLevel(), village, body);
        Relations.deed(player.server, village, player.getUUID(), -4);
    }

    // antes do VillageManager tirar o morador da lista
    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onDeath(LivingDeathEvent event) {
        if (event.isCanceled() || !(event.getEntity().level() instanceof ServerLevel level)) {
            return;
        }

        MinecraftServer server = level.getServer();
        Entity killer = event.getSource().getEntity();
        if (event.getEntity() instanceof Enemy && killer instanceof ServerPlayer player) {
            VillageData.Village village = CityProtection.cityAt(level, event.getEntity().blockPosition());
            if (village != null && village.auto && !CityProtection.allowed(server, player, village)) {
                gain(player, village, 1);
            }

            return;
        }

        VillageData.Village village = cityOf(server, event.getEntity());
        VillageData.Resident res = village == null || !village.auto ? null : resident(village, event.getEntity());
        if (res == null || res.exposed) {
            return;
        }

        UUID blame = null;
        if (killer instanceof ServerPlayer player) {
            blame = CityProtection.allowed(server, player, village) || player.isCreative() && player.hasPermissions(2) ? null : player.getUUID();
        } else if (killer instanceof ResidentEntity guard) {
            // guarda da vila do jogador, na escolta: quem responde é o jogador escoltado
            VillageData.Village home = cityOf(server, guard);
            VillageData.Resident g = home == null || home == village ? null : resident(home, guard);
            blame = g == null ? null : (g.escortOf != null ? g.escortOf : (home.auto ? null : home.owner));
        }

        if (blame == null) {
            return;
        }

        boolean leader = res.id.equals(village.owner);
        boolean guard = res.job == Job.GUARDA;
        make(server, village, blame).kills++;
        rage(level, village, event.getEntity());
        Relations.deed(server, village, blame, leader ? -40 : (res.child() ? -35 : (guard ? -10 : -25)));
        if (leader || guard) {
            Wars.score(server, village, blame, leader ? 5 : 2);
        }
    }

    @SubscribeEvent
    public void onTrade(TradeWithVillagerEvent event) {
        // o mascate que está na cidade; o feirante avisa pelo Market.traded
        if (event.getEntity() instanceof ServerPlayer player && event.getAbstractVillager().getPersistentData().contains(Merchants.TAG)) {
            VillageData.Village village = CityProtection.cityAt(player.level(), event.getAbstractVillager().blockPosition());
            if (village != null) {
                traded(player, village);
            }

            // e a cidade de onde ele veio também gosta do negócio
            String from = event.getAbstractVillager().getPersistentData().getString(Merchants.ORIGIN);
            VillageData.Village origin = from.isEmpty() ? null : VillageData.get(player.server).byId(UUID.fromString(from));
            if (origin != null && origin != village) {
                traded(player, origin);
            }
        }
    }

    static void traded(Player buyer, VillageData.Village village) {
        if (buyer instanceof ServerPlayer player && village.auto && !CityProtection.allowed(player.server, player, village)) {
            gain(player, village, 1);
        }
    }

    // quanto o preço melhora pra ele nesta cidade: amizade e acordo comercial (0 a 0,4)
    static float bonus(MinecraftServer server, VillageData.Village village, UUID who) {
        Rel rel = village.auto && who != null ? of(server, village, who) : null;
        if (rel == null || rel.war) {
            return 0.0F;
        }

        return (rel.score >= FRIEND ? 0.25F : rel.score >= LIKED ? 0.1F : 0.0F) + (rel.trade ? 0.15F : 0.0F);
    }

    // paz

    // esmeraldas que a cidade pede para esquecer tudo
    static int cost(Rel rel) {
        int full = rel.score >= 0 && !rel.war ? 0 : Math.max(4, (int)Math.ceil(-rel.score * 0.4)) + (rel.war ? 10 : 0);
        return rel.proof ? (full + 1) / 2 : full;
    }

    private static int emeralds(ServerPlayer player) {
        return Storage.count(player.getInventory(), s -> s.is(Items.EMERALD));
    }

    private int peace(ServerPlayer player, VillageData.Village village) {
        Rel rel = of(player.server, village, player.getUUID());
        int cost = rel == null ? 0 : cost(rel);
        if (cost == 0) {
            VillageManager.tell(player, Lang.tr("rep.peace_unneeded", village.name), ChatFormatting.GRAY);
            return 0;
        } else if (emeralds(player) < cost) {
            VillageManager.tell(player, Lang.tr("rep.peace_poor", village.name, cost), ChatFormatting.RED);
            return 0;
        }

        player.getInventory().clearOrCountMatchingItems(s -> s.is(Items.EMERALD), cost, player.inventoryMenu.getCraftSlots());
        player.inventoryMenu.broadcastChanges();
        Storage.insert(village.storage, new ItemStack(Items.EMERALD, Math.min(64, cost)));
        VillageData.get(player.server).setDirty();
        boolean war = rel.war;
        rel.score = Math.max(rel.score, -10);
        rel.proof = false;
        rel.owed.clear();
        rel.grudge = 0;
        Wars.finish(player.server, village, player.getUUID(), rel);
        VillageManager.tell(player, Lang.tr(war ? "rep.peace_war" : "rep.peace_paid", village.name, cost), ChatFormatting.GREEN);
        return 1;
    }

    // tela e comandos

    static int open(ServerPlayer player) {
        MinecraftServer server = player.server;
        CompoundTag tag = new CompoundTag();
        VillageData.Village home = Wars.home(server, player.getUUID(), null);
        if (home != null) {
            tag.putLong("home", home.center.asLong());
            tag.putString("homeName", home.name);
            tag.putBoolean("runs", CityProtection.runs(player, home));
        }

        tag.putInt("emeralds", emeralds(player));
        tag.putBoolean("raiding", Rules.raiding(server));
        long day = server.overworld().getDayTime();
        ListTag list = new ListTag();
        for (VillageData.Village v : VillageData.get(server).villages) {
            Rel rel = v.auto ? of(server, v, player.getUUID()) : null;
            // cidade que só ouviu falar dele aparece quando já é um perigo
            if (rel == null || rel.seen == 0L && rel.stolen == 0 && rel.kills == 0 && !rel.war && rel.score > ENEMY) {
                continue;
            }

            CompoundTag c = new CompoundTag();
            Relations.describe(player, v, rel, c);
            c.putString("id", v.id.toString());
            c.putString("name", v.name);
            ClanData.Clan clan = ClanData.get(server).of(v.owner);
            c.putString("clan", clan == null ? "" : clan.name);
            c.putString("leader", v.residents.isEmpty() ? "" : Clans.plainName(server, v.owner));
            c.putInt("people", v.residents.size());
            c.putInt("guards", GuardWork.guards(v));
            c.putInt("score", rel.score);
            c.putString("level", level(rel));
            c.putBoolean("war", rel.war);
            c.putInt("ours", rel.ours);
            c.putInt("theirs", rel.theirs);
            c.putInt("stolen", rel.stolen);
            c.putInt("kills", rel.kills);
            c.putInt("cost", cost(rel));
            c.putInt("x", v.center.getX());
            c.putInt("z", v.center.getZ());
            c.putInt("dist", v.dimension == player.level().dimension() ? (int)Math.sqrt(v.center.distSqr(player.blockPosition())) : -1);
            c.putInt("days", (int)Math.max(0L, (day - rel.seen) / 24000L));
            c.putBoolean("member", CityProtection.allowed(server, player, v));
            list.add(c);
        }

        // quem pede atenção primeiro: guerra, depois as piores reputações
        list.sort(java.util.Comparator.comparingInt((Tag t) -> ((CompoundTag)t).getBoolean("war") ? -1000 : ((CompoundTag)t).getInt("score")));
        tag.put("cities", list);
        tag.put("news", Relations.newsFor(player));
        ScreenPayload.send(player, "reputation", tag);
        return 1;
    }

    static VillageData.Village byArg(CommandSourceStack source, String id) {
        try {
            VillageData.Village v = VillageData.get(source.getServer()).byId(UUID.fromString(id));
            return v != null && v.auto ? v : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // cidade de NPC onde o jogador está, pros comandos de teste
    static VillageData.Village here(ServerPlayer player) {
        return VillageData.get(player.server).villages.stream().filter(v -> v.auto && v.dimension == player.level().dimension())
            .min(java.util.Comparator.comparingDouble(v -> v.center.distSqr(player.blockPosition()))).orElse(null);
    }

    @SubscribeEvent
    public void onCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("city").then(Commands.literal("reputation").executes(c -> open(c.getSource().getPlayerOrException()))));
        event.getDispatcher().register(Commands.literal("civilization")
            .then(Commands.literal("reputation")
                .then(Commands.literal("open").executes(c -> open(c.getSource().getPlayerOrException())))
                .then(Commands.literal("peace").then(Commands.argument("id", StringArgumentType.word()).executes(c -> {
                    ServerPlayer player = c.getSource().getPlayerOrException();
                    VillageData.Village v = byArg(c.getSource(), StringArgumentType.getString(c, "id"));
                    int ok = v == null ? 0 : this.peace(player, v);
                    open(player);
                    return ok;
                })))
                .then(Commands.literal("war").then(Commands.argument("id", StringArgumentType.word()).executes(c -> {
                    ServerPlayer player = c.getSource().getPlayerOrException();
                    VillageData.Village v = byArg(c.getSource(), StringArgumentType.getString(c, "id"));
                    boolean ok = v != null && Wars.declareBy(player, v);
                    open(player);
                    return ok ? 1 : 0;
                }))))
            .then(Commands.literal("reputation")
                .then(Commands.argument("value", IntegerArgumentType.integer(-100, 100)).requires(s -> s.hasPermission(2)).executes(c -> {
                    ServerPlayer player = c.getSource().getPlayerOrException();
                    VillageData.Village v = here(player);
                    if (v == null) {
                        c.getSource().sendFailure(Lang.tr("rep.no_city"));
                        return 0;
                    }

                    Rel rel = make(player.server, v, player.getUUID());
                    int want = IntegerArgumentType.getInteger(c, "value");
                    if (rel.war && want > WAR_AT) {
                        Wars.finish(player.server, v, player.getUUID(), rel);
                    }

                    change(player.server, v, player.getUUID(), want - rel.score);
                    c.getSource().sendSuccess(() -> Lang.tr("rep.set", v.name, rel.score), true);
                    return 1;
                }))));
    }

    // dados salvos

    static final class Data extends SavedData {
        // cidade -> jogador -> relação
        final Map<UUID, Map<UUID, Rel>> cities = new HashMap<>();

        static Data get(MinecraftServer server) {
            return server.overworld().getDataStorage().computeIfAbsent(new Factory<>(Data::new, Data::load), "civilization_reputacao");
        }

        private static Data load(CompoundTag tag, Provider registries) {
            Data data = new Data();
            for (Tag t : tag.getList("list", Tag.TAG_COMPOUND)) {
                CompoundTag c = (CompoundTag)t;
                Rel rel = new Rel();
                rel.score = c.getInt("score");
                rel.seen = c.getLong("seen");
                rel.stolen = c.getInt("stolen");
                rel.kills = c.getInt("kills");
                rel.day = c.getLong("day");
                rel.gained = c.getInt("gained");
                rel.war = c.getBoolean("war");
                rel.ours = c.getInt("ours");
                rel.theirs = c.getInt("theirs");
                rel.left = c.getLong("left");
                rel.truce = c.getLong("truce");
                rel.trade = c.getBoolean("trade");
                rel.ally = c.getBoolean("ally");
                rel.gift = c.getLong("gift");
                rel.caravan = c.getLong("caravan");
                rel.proof = c.getBoolean("proof");
                rel.tribute = c.getInt("tribute");
                rel.grudge = c.getInt("grudge");
                CompoundTag owed = c.getCompound("owed");
                owed.getAllKeys().forEach(k -> rel.owed.put(k, owed.getInt(k)));
                data.cities.computeIfAbsent(c.getUUID("city"), k -> new HashMap<>()).put(c.getUUID("player"), rel);
            }

            return data;
        }

        @Override
        public CompoundTag save(CompoundTag tag, Provider registries) {
            ListTag list = new ListTag();
            this.cities.forEach((city, players) -> players.forEach((player, rel) -> {
                CompoundTag c = new CompoundTag();
                c.putUUID("city", city);
                c.putUUID("player", player);
                c.putInt("score", rel.score);
                c.putLong("seen", rel.seen);
                c.putInt("stolen", rel.stolen);
                c.putInt("kills", rel.kills);
                c.putLong("day", rel.day);
                c.putInt("gained", rel.gained);
                c.putBoolean("war", rel.war);
                c.putInt("ours", rel.ours);
                c.putInt("theirs", rel.theirs);
                c.putLong("left", rel.left);
                c.putLong("truce", rel.truce);
                c.putBoolean("trade", rel.trade);
                c.putBoolean("ally", rel.ally);
                c.putLong("gift", rel.gift);
                c.putLong("caravan", rel.caravan);
                c.putBoolean("proof", rel.proof);
                c.putInt("tribute", rel.tribute);
                c.putInt("grudge", rel.grudge);
                CompoundTag owed = new CompoundTag();
                rel.owed.forEach(owed::putInt);
                c.put("owed", owed);
                list.add(c);
            }));
            tag.put("list", list);
            return tag;
        }
    }
}
