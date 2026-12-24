package com.civilization;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Container;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Caravanas de comércio (0.40.0). Cada cidade com acordo comercial manda uma por dia à vila do jogador, com alguém por
 * perto: o caravaneiro vai com a carroça até o armazém, leva o que está sobrando (a mesma reserva do Mercado fica) e deixa
 * mercadoria da carga pelo mesmo valor e o resto em esmeraldas. Nunca gasta o que a vila já tinha guardado.
 *
 * Entre cidades de NPC com acordo também passam caravanas, para quem estiver visitando. Matar o caravaneiro deixa a carga na
 * carroça, e as duas cidades não esquecem. Às vezes salteadores atacam a caravana antes dela chegar (ver Thieves.ambush).
 */
final class Caravans {
    static final Caravans INSTANCE = new Caravans();
    static final String TAG = "civilization_caravana";
    private static final String ABANDONED = "civilization_abandonada";
    private static final int STEP = 5;
    // quantas esmeraldas de cada coisa, e quantas coisas, a caravana compra por visita
    private static final int LOTS = 4;
    private static final int KINDS = 3;

    private enum State { COMING, TRADING, LEAVING }

    private static final class Caravan {
        UUID body;
        UUID cart;
        UUID from;
        UUID to;
        // o jogador do acordo; null = entre cidades de NPC
        UUID who;
        State state = State.COMING;
        BlockPos entry;
        int age;
        int ticks;
        boolean ambush;
        boolean attacked;
    }

    private final Map<UUID, Caravan> active = new HashMap<>();
    // último dia em que passou uma caravana entre estas duas cidades de NPC
    private final Map<Relations.Pair, Long> passed = new HashMap<>();

    private Caravans() {
    }

    static boolean isCaravan(Entity e) {
        return e.getPersistentData().contains(TAG);
    }

    // carroça de uma caravana assaltada: qualquer um abre
    static boolean abandoned(Entity e) {
        return e.getPersistentData().contains(ABANDONED);
    }

    // o jogador pode atacar este caravaneiro? (as consequências vêm depois)
    static boolean robs(ServerPlayer player, Entity target) {
        return target instanceof ResidentEntity && isCaravan(target) && Rules.raiding(player.server);
    }

    private static boolean day(ServerLevel level) {
        long t = level.getDayTime() % 24000L;
        return t >= 500L && t < 10000L;
    }

    private boolean busy(VillageData.Village to) {
        return this.active.values().stream().anyMatch(c -> c.to.equals(to.id));
    }

    // agenda

    @SubscribeEvent
    public void onTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (server.getTickCount() % 40 == 11 && Config.CARAVANS.get()) {
            Civilization.guard("caravan schedule", () -> this.schedule(server));
        }

        if (server.getTickCount() % STEP == 4 && !this.active.isEmpty()) {
            for (Caravan c : new ArrayList<>(this.active.values())) {
                Civilization.guard("caravan", () -> this.update(server, c));
            }
        }
    }

    private void schedule(MinecraftServer server) {
        VillageData villages = VillageData.get(server);
        long today = Relations.day(server);
        Reputation.Data data = Reputation.Data.get(server);
        for (Map.Entry<UUID, Map<UUID, Reputation.Rel>> e : data.cities.entrySet()) {
            for (Map.Entry<UUID, Reputation.Rel> r : e.getValue().entrySet()) {
                Reputation.Rel rel = r.getValue();
                VillageData.Village city = !rel.trade || rel.caravan == today + 1L ? null : villages.byId(e.getKey());
                VillageData.Village home = city == null || city.residents.isEmpty() ? null : Wars.home(server, r.getKey(), city);
                ServerLevel level = home == null || home.warehouse == null ? null : server.getLevel(home.dimension);
                if (level == null || !day(level) || !level.isPositionEntityTicking(home.center) || this.busy(home) || Invasions.INSTANCE.active(home)
                    || level.players().stream().noneMatch(p -> !p.isSpectator() && p.blockPosition().closerThan(home.center, 160) && CityProtection.belongs(p, home))) {
                    continue;
                }

                rel.caravan = today + 1L;
                data.setDirty();
                this.send(level, city, home, r.getKey(), level.getDifficulty() != Difficulty.PEACEFUL && Config.THIEVES.get()
                    && level.getRandom().nextInt(100) < Config.CARAVAN_AMBUSH.get());
            }
        }

        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            VillageData.Village to = villages.near(p.level(), p.blockPosition(), 72);
            if (to == null || !to.auto || p.isSpectator() || !day(p.serverLevel()) || this.busy(to) || Invasions.INSTANCE.active(to)) {
                continue;
            }

            List<VillageData.Village> partners = Relations.with(server, to, Relations.TRADE);
            partners.addAll(Relations.with(server, to, Relations.ALLY));
            for (VillageData.Village from : partners) {
                Relations.Pair pair = Relations.Pair.of(from.id, to.id);
                if (this.passed.getOrDefault(pair, -1L) != today) {
                    this.passed.put(pair, today);
                    if (p.getRandom().nextInt(100) < 40 && this.send(p.serverLevel(), from, to, null, false)) {
                        break;
                    }
                }
            }
        }
    }

    // chegada

    boolean send(ServerLevel level, VillageData.Village from, VillageData.Village to, UUID who, boolean ambush) {
        MinecraftServer server = level.getServer();
        Random random = new Random(level.getRandom().nextLong());
        BlockPos at = Merchants.entry(level, VillageData.get(server), to, random);
        ResidentEntity body = at == null ? null : Registry.RESIDENT.get().create(level);
        CartEntity cart = body == null ? null : Registry.CART.get().create(level);
        if (cart == null) {
            return false;
        }

        VillageData.Resident person = VillageManager.makeResident(random, from, random.nextBoolean());
        ClanData.Clan clan = ClanData.get(server).of(from.owner);
        body.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, random.nextFloat() * 360.0F, 0.0F);
        MutableComponent name = Lang.tr(person.female ? "caravan.name.female" : "caravan.name.male", from.name).withStyle(ChatFormatting.GOLD);
        body.setCustomName(clan == null ? name : Clans.prefix(clan).append(name));
        body.setLook(ResidentEntity.skinKey(person.fullName(), person.female), Looks.choose(from, person.first, person.female, List.of()));
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            body.setDropChance(slot, 0.0F);
        }

        // a proteção de um peitoral de couro, sem esconder a skin
        ResidentEntity.armor(body, 3.0);
        var health = body.getAttribute(Attributes.MAX_HEALTH);
        if (health != null) {
            health.setBaseValue(36.0);
            body.setHealth(body.getMaxHealth());
        }

        body.getPersistentData().putString(TAG, from.id.toString());
        Walking.calm(body, Walking.PERSON_SPEED);
        cart.setCartLevel(Math.max(2, Math.min(4, Levels.of(from, Levels.HALL))));
        cart.lock(body.getUUID());
        cart.moveTo(at.getX() + 1.5, at.getY(), at.getZ() + 1.5, body.getYRot(), 0.0F);
        cart.setCustomName(Lang.tr("caravan.cart", from.name));
        cart.getPersistentData().putString(TAG, from.id.toString());
        List<ItemStack> cargo = cargo(level, from, to, who, random);
        for (int i = 0; i < Math.min(cargo.size(), cart.slots()); i++) {
            cart.cargo.setItem(i, cargo.get(i));
        }

        Caravan c = new Caravan();
        c.body = body.getUUID();
        c.cart = cart.getUUID();
        c.from = from.id;
        c.to = to.id;
        c.who = who;
        c.entry = at;
        c.ambush = ambush;
        this.active.put(c.body, c);
        if (!level.addFreshEntity(body)) {
            this.active.remove(c.body);
            return false;
        }

        level.addFreshEntity(cart);
        level.playSound(null, at, SoundEvents.BELL_BLOCK, SoundSource.NEUTRAL, 1.0F, 1.0F);
        this.tell(level, to, Lang.tr("caravan.arriving", from.name, to.name).withStyle(ChatFormatting.GOLD));
        return true;
    }

    // quanto de uma mercadoria sai por esmeralda para esta vila
    private static int lot(MinecraftServer server, VillageData.Village from, UUID who, Item item) {
        return Math.min(64, Math.round(Market.prices().get(item) * (1.0F + Reputation.bonus(server, from, who))));
    }

    // a carga: primeiro o que falta nas obras da vila, depois mercadorias variadas que ela não tem sobrando
    private static List<ItemStack> cargo(ServerLevel level, VillageData.Village from, VillageData.Village to, UUID who, Random random) {
        MinecraftServer server = level.getServer();
        List<Item> pick = new ArrayList<>();
        List<Container> store = VillageLife.warehouse(server, level, to);
        Map<Item, Integer> needs = ConstructionManager.INSTANCE.needs(server, to);
        if (who != null) {
            ConstructionManager.INSTANCE.demand(server, to).keySet().stream().filter(Market.prices()::containsKey).limit(KINDS).forEach(pick::add);
        }

        List<Item> others = new ArrayList<>(Market.prices().keySet());
        others.removeIf(i -> pick.contains(i) || Market.spare(store, needs, to, i) >= Market.prices().get(i));
        Collections.shuffle(others, random);
        for (Item i : others) {
            if (pick.size() > KINDS) {
                break;
            }

            pick.add(i);
        }

        List<ItemStack> out = new ArrayList<>();
        for (Item i : pick) {
            int n = lot(server, from, who, i) * (2 + random.nextInt(LOTS - 1));
            while (n > 0) {
                ItemStack s = new ItemStack(i, Math.min(n, i.getDefaultMaxStackSize()));
                n -= s.getCount();
                out.add(s);
            }
        }

        return out;
    }

    private void tell(ServerLevel level, VillageData.Village to, Component text) {
        for (ServerPlayer p : level.players()) {
            if (CityProtection.belongs(p, to) || p.blockPosition().closerThan(to.center, 120)) {
                p.sendSystemMessage(text);
            }
        }
    }

    // viagem

    private void update(MinecraftServer server, Caravan c) {
        VillageData villages = VillageData.get(server);
        VillageData.Village to = villages.byId(c.to);
        VillageData.Village from = villages.byId(c.from);
        ServerLevel level = to == null ? null : server.getLevel(to.dimension);
        if (level == null || from == null) {
            this.remove(level, c);
            return;
        } else if (!level.isPositionEntityTicking(to.center)) {
            return;
        }

        c.age += STEP;
        c.ticks += STEP;
        if (!(level.getEntity(c.body) instanceof ResidentEntity body) || !body.isAlive()) {
            if (c.ticks > 600) {
                this.remove(level, c);
            }

            return;
        }

        long now = level.getGameTime();
        switch (c.state) {
            case COMING -> {
                c.ticks = Math.min(c.ticks, 20 * 120);
                if (c.ambush && !c.attacked && c.age > 60) {
                    c.attacked = true;
                    if (Thieves.INSTANCE.ambush(level, to, body) > 0) {
                        this.tell(level, to, Lang.tr("caravan.ambush", from.name, body.getBlockX(), body.getBlockZ()).withStyle(ChatFormatting.RED));
                    }
                }

                BlockPos goal = to.warehouse != null ? to.warehouse : to.center;
                // travou no caminho: depois de dois minutos negocia de onde está
                if (body.blockPosition().closerThan(goal, 5.0) || c.age > 20 * 120) {
                    body.getNavigation().stop();
                    c.state = State.TRADING;
                    c.ticks = 0;
                } else if (body.getNavigation().isDone() || now % 40 < STEP) {
                    body.getNavigation().moveTo(goal.getX() + 0.5, goal.getY(), goal.getZ() + 0.5, 1.0);
                }
            }
            case TRADING -> {
                if (c.ticks >= 100) {
                    this.trade(server, level, from, to, c, body);
                    c.state = State.LEAVING;
                    c.ticks = 0;
                }
            }
            case LEAVING -> {
                if (c.ticks > 100 && (body.blockPosition().closerThan(c.entry, 3.0) || c.ticks > 20 * 90)) {
                    level.sendParticles(ParticleTypes.POOF, body.getX(), body.getY() + 1.0, body.getZ(), 10, 0.3, 0.5, 0.3, 0.02);
                    this.remove(level, c);
                } else if (c.ticks > 100 && (body.getNavigation().isDone() || now % 40 < STEP)) {
                    body.getNavigation().moveTo(c.entry.getX() + 0.5, c.entry.getY(), c.entry.getZ() + 0.5, 1.0);
                }
            }
        }
    }

    private void remove(ServerLevel level, Caravan c) {
        this.active.remove(c.body);
        if (level != null) {
            for (UUID id : new UUID[]{c.body, c.cart}) {
                Entity e = level.getEntity(id);
                if (e != null) {
                    e.discard();
                }
            }
        }
    }

    private static CartEntity cart(ServerLevel level, Caravan c) {
        return level.getEntity(c.cart) instanceof CartEntity cart ? cart : null;
    }

    private static MutableComponent list(List<ItemStack> stacks) {
        Map<Item, Integer> sum = new java.util.LinkedHashMap<>();
        stacks.forEach(s -> sum.merge(s.getItem(), s.getCount(), Integer::sum));
        MutableComponent out = Component.empty();
        boolean any = false;
        for (Map.Entry<Item, Integer> e : sum.entrySet()) {
            out.append(any ? ", " : "").append(e.getValue() + "x ").append(new ItemStack(e.getKey()).getHoverName());
            any = true;
        }

        return out;
    }

    // a troca no armazém
    private void trade(MinecraftServer server, ServerLevel level, VillageData.Village from, VillageData.Village to, Caravan c, ResidentEntity body) {
        CartEntity cart = cart(level, c);
        List<Container> store = VillageLife.warehouse(server, level, to);
        if (cart == null || store.isEmpty()) {
            return;
        }

        level.playSound(null, body.blockPosition(), SoundEvents.VILLAGER_WORK_CARTOGRAPHER, SoundSource.NEUTRAL, 1.0F, 1.0F);
        if (c.who == null) {
            // entre cidades de NPC: descarrega tudo
            for (int i = 0; i < cart.cargo.getContainerSize(); i++) {
                Storage.insert(to.storage, cart.cargo.removeItemNoUpdate(i));
            }

            VillageData.get(server).setDirty();
            return;
        }

        // 1) compra o que sobra
        Map<Item, Integer> needs = ConstructionManager.INSTANCE.needs(server, to);
        Map<Item, Integer> prices = Market.prices();
        List<Item> stock = new ArrayList<>(prices.keySet());
        stock.removeIf(i -> Market.spare(store, needs, to, i) < prices.get(i));
        stock.sort(java.util.Comparator.comparingInt((Item i) -> -Market.spare(store, needs, to, i) / prices.get(i)));
        int purse = 0;
        List<ItemStack> sold = new ArrayList<>();
        for (Item i : stock.subList(0, Math.min(KINDS, stock.size()))) {
            int lots = Math.min(LOTS, Market.spare(store, needs, to, i) / prices.get(i));
            int n = Storage.remove(store, Storage.plain(i), lots * prices.get(i));
            purse += n / prices.get(i);
            for (int left = n; left > 0; left -= i.getDefaultMaxStackSize()) {
                ItemStack s = new ItemStack(i, Math.min(left, i.getDefaultMaxStackSize()));
                sold.add(s.copy());
                Storage.insert(from.storage, s);
            }
        }

        if (sold.isEmpty()) {
            this.tell(level, to, Lang.tr("caravan.nothing", from.name, to.name).withStyle(ChatFormatting.GRAY));
            return;
        }

        // 2) paga com a carga, na ordem dela, e o resto em esmeraldas
        List<ItemStack> bought = new ArrayList<>();
        for (int i = 0; i < cart.cargo.getContainerSize() && purse > 0; i++) {
            ItemStack s = cart.cargo.getItem(i);
            Integer base = s.isEmpty() ? null : prices.get(s.getItem());
            if (base == null) {
                continue;
            }

            int lot = lot(server, from, c.who, s.getItem());
            int n = Math.min(s.getCount(), lot * purse);
            purse -= (n + lot - 1) / lot;
            ItemStack taken = cart.cargo.removeItem(i, n);
            bought.add(taken.copy());
            this.store(level, to, store, taken);
        }

        if (purse > 0) {
            this.store(level, to, store, new ItemStack(Items.EMERALD, purse));
        }

        VillageData.get(server).setDirty();
        this.tell(level, to, (bought.isEmpty() ? Lang.tr("caravan.sold", from.name, list(sold), purse)
            : Lang.tr(purse > 0 ? "caravan.traded_more" : "caravan.traded", from.name, list(sold), list(bought), purse)).withStyle(ChatFormatting.GREEN));
        ServerPlayer player = server.getPlayerList().getPlayer(c.who);
        if (player != null) {
            Reputation.traded(player, from);
            if (c.attacked) {
                // chegou inteira apesar dos salteadores
                Reputation.change(server, from, c.who, 4);
            }
        }
    }

    private void store(ServerLevel level, VillageData.Village to, List<Container> store, ItemStack stack) {
        Storage.insert(store, stack);
        if (!stack.isEmpty()) {
            net.minecraft.world.level.block.Block.popResource(level, to.warehouse, stack);
        }
    }

    // assaltos

    @SubscribeEvent
    public void onHurt(LivingDamageEvent.Post event) {
        Caravan c = this.active.get(event.getEntity().getUUID());
        if (c == null || !(event.getSource().getEntity() instanceof ServerPlayer player)) {
            return;
        }

        VillageData.Village to = VillageData.get(player.server).byId(c.to);
        if (to != null && to.auto && !CityProtection.allowed(player.server, player, to)) {
            CityProtection.enemy(player, to);
        }
    }

    @SubscribeEvent(priority = EventPriority.LOW)
    public void onDeath(LivingDeathEvent event) {
        Caravan c = event.isCanceled() || !(event.getEntity().level() instanceof ServerLevel) ? null : this.active.remove(event.getEntity().getUUID());
        if (c == null) {
            return;
        }

        ServerLevel level = (ServerLevel)event.getEntity().level();
        MinecraftServer server = level.getServer();
        VillageData.Village from = VillageData.get(server).byId(c.from);
        VillageData.Village to = VillageData.get(server).byId(c.to);
        CartEntity cart = cart(level, c);
        Entity killer = event.getSource().getEntity();
        if (cart != null) {
            if (killer != null && Thieves.isThief(killer)) {
                List<ItemStack> cargo = new ArrayList<>();
                for (int i = 0; i < cart.cargo.getContainerSize(); i++) {
                    if (!cart.cargo.getItem(i).isEmpty()) {
                        cargo.add(cart.cargo.getItem(i).copy());
                    }
                }

                if (Thieves.INSTANCE.plunder(level, killer, cargo)) {
                    cart.cargo.clearContent();
                }
            }

            cart.getPersistentData().remove(TAG);
            cart.getPersistentData().putBoolean(ABANDONED, true);
            cart.setCustomName(Lang.tr("caravan.abandoned"));
            cart.unlock();
        }

        if (from == null || to == null) {
            return;
        }

        if (killer instanceof ServerPlayer player) {
            Reputation.Rel rel = Reputation.of(server, from, player.getUUID());
            if (rel != null && rel.trade) {
                rel.trade = false;
                rel.ally = false;
                player.sendSystemMessage(Lang.tr("rel.trade_lost", from.name).withStyle(ChatFormatting.RED));
            }

            this.tell(level, to, Lang.tr("caravan.robbed_by", player.getDisplayName(), from.name).withStyle(ChatFormatting.RED));
            Relations.news(server, "caravan_robbed", false, List.of(from.id, to.id), player.getGameProfile().getName(), from.name, to.name);
            Relations.deed(server, from, player.getUUID(), -25);
            if (to.auto) {
                Reputation.change(server, to, player.getUUID(), -12);
            }
        } else {
            this.tell(level, to, Lang.tr("caravan.lost", from.name).withStyle(ChatFormatting.RED));
        }
    }

    static boolean orphan(Entity e) {
        return isCaravan(e) && INSTANCE.active.values().stream().noneMatch(c -> e.getUUID().equals(c.body) || e.getUUID().equals(c.cart));
    }

    // caravana salva num chunk de outra sessão: não volta
    @SubscribeEvent
    public void onJoin(EntityJoinLevelEvent event) {
        Entity e = event.getEntity();
        if (!event.getLevel().isClientSide() && orphan(e)) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public void onStopped(ServerStoppedEvent event) {
        this.active.clear();
        this.passed.clear();
    }

    // op: /civilization caravan [ambush] faz chegar agora uma caravana à vila mais perto
    @SubscribeEvent
    public void onCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("civilization").then(Commands.literal("caravan").requires(s -> s.hasPermission(2))
            .executes(c -> this.force(c.getSource().getPlayerOrException(), false))
            .then(Commands.literal("ambush").executes(c -> this.force(c.getSource().getPlayerOrException(), true)))));
    }

    private int force(ServerPlayer player, boolean ambush) {
        VillageData villages = VillageData.get(player.server);
        VillageData.Village to = villages.near(player.level(), player.blockPosition(), 96);
        VillageData.Village from = null;
        if (to != null) {
            for (VillageData.Village v : villages.villages) {
                Reputation.Rel rel = Reputation.of(player.server, v, player.getUUID());
                boolean pact = !to.auto && rel != null && rel.trade;
                if (v != to && v.auto && v.dimension == to.dimension && (from == null || pact || v.center.distSqr(to.center) < from.center.distSqr(to.center))) {
                    from = v;
                    if (pact) {
                        break;
                    }
                }
            }
        }

        if (from == null || !this.send(player.serverLevel(), from, to, to.auto ? null : player.getUUID(), ambush)) {
            VillageManager.tell(player, Lang.tr("rel.op_none"), ChatFormatting.RED);
            return 0;
        }

        return 1;
    }
}
