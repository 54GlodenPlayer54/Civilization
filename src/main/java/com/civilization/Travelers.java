package com.civilization;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Viajantes e mendigos: de tempos em tempos alguém chega procurando um lugar para morar. Senta na Praça (sem ela,
 * fica perto da City Hall) e pede comida. Quem recebe comida vira morador na hora; quem não recebe vai embora
 * depois de dois dias. O corpo é o mesmo dos moradores, mas eles ficam em Village.guests até serem recebidos.
 * Nas cidades de NPC os próprios moradores dividem a comida do armazém com eles.
 */
final class Travelers {
    static final Travelers INSTANCE = new Travelers();
    private static final long DAY = 24000L;
    private static final long STAY = 2L * DAY;
    private static final long EAT = 32L;
    // um pedido no chat por jogador a cada 2 minutos
    private static final long ASK_EVERY = 20L * 120L;
    private final Map<UUID, Long> lastAsk = new HashMap<>();

    // quem espera na vila: os dados dele já são os de um morador (nome, atributos, corpo)
    static final class Guest {
        VillageData.Resident who;
        // mendigo (roupa gasta e tigela) ou viajante (mochila de couro e bota)
        boolean beggar;
        // tempo do jogo em que desiste e vai embora
        long until;
        // não salvo: onde está, comendo, indo embora, sem corpo há quantos segundos
        BlockPos seat;
        BlockPos spot;
        boolean inside;
        ItemStack eating = ItemStack.EMPTY;
        long eatUntil;
        UUID feeder;
        long lookUntil;
        int gone;
        boolean leaving;
    }

    private Travelers() {
    }

    // salvar

    static CompoundTag save(VillageData.Village village) {
        CompoundTag tag = new CompoundTag();
        tag.putLong("next", village.guestAt);
        ListTag list = new ListTag();
        for (Guest g : village.guests) {
            CompoundTag t = new CompoundTag();
            t.putString("first", g.who.first);
            t.putString("last", g.who.last);
            t.putBoolean("female", g.who.female);
            t.putString("look", g.who.look);
            t.putString("species", g.who.species == null ? "" : g.who.species);
            t.putIntArray("attrs", g.who.attrs);
            t.putString("personality", g.who.personality.name());
            t.putUUID("rid", g.who.id);
            if (g.who.entityId != null) {
                t.putUUID("entity", g.who.entityId);
            }

            t.putBoolean("beggar", g.beggar);
            t.putLong("until", g.until);
            list.add(t);
        }

        tag.put("list", list);
        return tag;
    }

    static void load(VillageData.Village village, CompoundTag tag) {
        village.guestAt = tag.getLong("next");
        for (Tag raw : tag.getList("list", 10)) {
            CompoundTag t = (CompoundTag)raw;
            Guest g = new Guest();
            g.who = new VillageData.Resident();
            g.who.first = t.getString("first");
            g.who.last = t.getString("last");
            g.who.female = t.getBoolean("female");
            g.who.look = t.getString("look");
            g.who.species = t.getString("species");
            int[] attrs = t.getIntArray("attrs");
            if (attrs.length == Social.ATTRS.length) {
                g.who.attrs = attrs;
            }

            g.who.id = t.getUUID("rid");
            g.who.personality = Personality.read(t.getString("personality"), g.who.id);
            if (t.hasUUID("entity")) {
                g.who.entityId = t.getUUID("entity");
            }

            g.beggar = t.getBoolean("beggar");
            g.until = t.getLong("until");
            village.guests.add(g);
        }
    }

    // quem é

    private static Guest guest(VillageData.Village village, UUID body) {
        return village.guests.stream().filter(g -> body.equals(g.who.entityId)).findFirst().orElse(null);
    }

    // o corpo é de um viajante de alguma vila (senão é um corpo perdido e não entra no mundo)
    static boolean known(VillageData data, Entity body) {
        return data.villages.stream().anyMatch(v -> guest(v, body.getUUID()) != null);
    }

    // quantos cabem na vila: 1 sem praça; com ela, 1 + o nível
    static int room(VillageData.Village village) {
        return Places.ready(village, Job.PRACA) ? 1 + Math.max(1, Levels.of(village, Job.PRACA)) : 1;
    }

    private static MutableComponent title(Guest g) {
        String key = "guest." + (g.beggar ? "beggar" : "traveler") + (g.who.female ? ".female" : ".male");
        return Lang.tr(key, g.who.fullName()).withStyle(g.beggar ? ChatFormatting.GRAY : ChatFormatting.DARK_AQUA);
    }

    static void icons(ServerLevel level, VillageData.Village village, Consumer<RequestIcons.Need> out) {
        for (Guest g : village.guests) {
            Entity body = VillageManager.entity(level, g.who.entityId);
            if (body != null && !g.leaving && g.eating.isEmpty()) {
                out.accept(RequestIcons.Need.over(body, "food", Items.BREAD, Lang.tr("need.guest_food"), "traveler", RequestIcons.DECISION, g.who.fullName()));
            }
        }
    }

    // chegar e ir embora

    private static long interval(VillageData.Village village) {
        int plaza = Places.ready(village, Job.PRACA) ? Math.max(1, Levels.of(village, Job.PRACA)) : 0;
        return (long)(DAY * Config.TRAVELER_DAYS.get() * (1.0 - 0.1 * plaza));
    }

    private static boolean full(VillageData.Village village) {
        return village.auto && village.residents.size() >= Config.NPC_CITY_MAX_RESIDENTS.get();
    }

    private static void arrivals(MinecraftServer server, VillageData data, VillageData.Village village, ServerLevel level, long now) {
        if (!village.firstBuilt || village.residents.isEmpty()) {
            return;
        }

        if (village.guestAt == 0L || village.guestAt - now > interval(village) * 2) {
            village.guestAt = now + interval(village) / 2;
            data.setDirty();
            return;
        }

        long time = level.getDayTime() % DAY;
        if (now < village.guestAt || time > 10000L || village.guests.size() >= room(village) || full(village) || Invasions.INSTANCE.active(village)
            || level.getNearestPlayer(village.center.getX(), village.center.getY(), village.center.getZ(), 96.0, false) == null) {
            return;
        }

        if (arrive(server, level, data, village)) {
            village.guestAt = now + interval(village);
            data.setDirty();
        }
    }

    // Faz alguém chegar agora, vindo da estrada. Também usado pelo comando de op
    static boolean arrive(MinecraftServer server, ServerLevel level, VillageData data, VillageData.Village village) {
        Random random = new Random(level.getRandom().nextLong());
        BlockPos at = Merchants.entry(level, data, village, random);
        if (at == null) {
            return false;
        }

        Guest g = new Guest();
        g.who = VillageManager.makeResident(random, village, random.nextBoolean());
        g.beggar = random.nextInt(5) < 2;
        g.until = level.getGameTime() + STAY;
        if (!spawn(level, village, g, at)) {
            return false;
        }

        village.guests.add(g);
        data.setDirty();
        VillageManager.tellAll(server, village, Lang.tr(g.beggar ? "msg.beggar_arrived" : "msg.traveler_arrived", g.who.fullName(), village.name), ChatFormatting.GOLD);
        return true;
    }

    private static boolean spawn(ServerLevel level, VillageData.Village village, Guest g, BlockPos at) {
        ResidentEntity body = Registry.RESIDENT.get().create(level);
        if (body == null) {
            return false;
        }

        body.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0.0F, 0.0F);
        Walking.calm(body, Stats.speed(g.who) * 0.85);
        body.setCustomName(title(g));
        body.setLook(ResidentEntity.skinKey(g.who.fullName(), g.who.female), Looks.of(village, g.who));
        body.getPersistentData().putString("civilization_morador", village.id.toString());
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            body.setDropChance(slot, 0.0F);
        }

        dress(body, g);
        g.who.entityId = body.getUUID();
        // já na lista antes de entrar no mundo: corpo sem dono é recusado (VillageManager.onJoin)
        boolean listed = village.guests.contains(g);
        if (!listed) {
            village.guests.add(g);
        }

        boolean added = level.addFreshEntity(body);
        if (!listed) {
            village.guests.remove(g);
        }

        return added;
    }

    // roupa e objeto na mão: tigela para o mendigo; cajado e bota para o viajante
    private static void dress(ResidentEntity body, Guest g) {
        ItemStack hand = new ItemStack(g.beggar ? Items.BOWL : Items.STICK);
        if (!ItemStack.isSameItem(body.getMainHandItem(), hand)) {
            body.setItemSlot(EquipmentSlot.MAINHAND, hand);
        }

        if (body.getItemBySlot(EquipmentSlot.FEET).isEmpty() && !g.beggar) {
            body.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.LEATHER_BOOTS));
        }
    }

    private static void remove(ServerLevel level, VillageData data, VillageData.Village village, Guest g) {
        Entity body = VillageManager.entity(level, g.who.entityId);
        village.guests.remove(g);
        if (body != null) {
            Places.stand(body);
            body.discard();
        }

        data.setDirty();
    }

    // a vila foi desfeita: todos vão embora
    static void dismiss(ServerLevel level, VillageData.Village village) {
        for (Guest g : new ArrayList<>(village.guests)) {
            remove(level, VillageData.get(level.getServer()), village, g);
        }
    }

    static boolean died(MinecraftServer server, VillageData data, VillageData.Village village, Entity body) {
        Guest g = guest(village, body.getUUID());
        if (g == null) {
            return false;
        }

        village.guests.remove(g);
        data.setDirty();
        VillageManager.tellAll(server, village, Lang.tr("msg.guest_died", g.who.fullName()), ChatFormatting.RED);
        return true;
    }

    // uma vez por segundo

    static void second(MinecraftServer server, VillageData data, VillageData.Village village, ServerLevel level) {
        if (!level.isPositionEntityTicking(village.center)) {
            return;
        }

        long now = level.getGameTime();
        if (Config.TRAVELERS.get()) {
            arrivals(server, data, village, level, now);
        }

        for (Guest g : new ArrayList<>(village.guests)) {
            Entity e = VillageManager.entity(level, g.who.entityId);
            if (!(e instanceof ResidentEntity body) || !body.isAlive()) {
                if (++g.gone >= 4) {
                    g.gone = 0;
                    BlockPos at = Spots.find(level, village, waitAt(village), 1, 8, new Random(level.getRandom().nextLong()), true);
                    if (at != null) {
                        spawn(level, village, g, at);
                        data.setDirty();
                    }
                }

                continue;
            }

            g.gone = 0;
            Civilization.guard("a traveler", () -> step(server, data, village, level, g, body, now));
        }
    }

    private static BlockPos waitAt(VillageData.Village village) {
        for (Job job : new Job[]{Job.PRACA, Job.PARQUE, Job.MERCADO}) {
            if (Places.ready(village, job)) {
                return village.works.get(job);
            }
        }

        return village.center;
    }

    private static Job waitIn(VillageData.Village village) {
        for (Job job : new Job[]{Job.PRACA, Job.PARQUE, Job.MERCADO}) {
            if (Places.ready(village, job)) {
                return job;
            }
        }

        return null;
    }

    private static void step(MinecraftServer server, VillageData data, VillageData.Village village, ServerLevel level, Guest g, ResidentEntity body, long now) {
        Walking.calm(body, Stats.speed(g.who) * 0.85);
        if (!title(g).equals(body.getCustomName())) {
            body.setCustomName(title(g));
        }

        if (now < g.eatUntil) {
            Sleep.wake(body);
            return;
        }

        if (g.leaving) {
            if (!Walking.walking(body) || now > g.until + 1200L) {
                remove(level, data, village, g);
            }

            return;
        }

        Random random = new Random(level.getRandom().nextLong());
        boolean shelter = VillageLife.night(level) || Sleep.bedtime(level, village, g.who) || Invasions.INSTANCE.active(village) || Dangers.near(level, body);
        if (now >= g.until && !shelter) {
            leave(server, village, level, g, body, now, random);
            return;
        }

        if (village.auto && !full(village) && !shelter && g.until - now < STAY - DAY / 4 && random.nextInt(60) == 0 && share(server, village, level, g, body, now)) {
            data.setDirty();
            return;
        }

        if (shelter != g.inside) {
            g.inside = shelter;
            g.spot = null;
            g.seat = null;
        }

        if (shelter) {
            // à noite ou com perigo: dentro da Estalagem, da Taverna ou da City Hall, dormindo no chão
            BlockPos roof = Inn.ready(server, village) ? village.works.get(Job.ESTALAJADEIRO)
                : Places.ready(village, Job.TAVERNA) ? village.works.get(Job.TAVERNA) : village.center;
            if (Sleep.step(level, village, g.who, body, roof)) {
                return;
            }

            if (g.spot == null) {
                g.spot = Spots.indoor(level, village, roof, random);
            }
        } else {
            Sleep.wake(body);
            Job place = waitIn(village);
            if (g.seat == null) {
                g.seat = Places.seated(body);
            }

            if (g.seat == null && place != null) {
                g.seat = Places.freeSeat(level, village, place, g.who.id, random);
            }

            if (g.seat != null) {
                if (Places.sit(level, body, g.seat)) {
                    ask(level, village, g, body, now);
                    return;
                }

                g.seat = null;
            }

            if (g.spot == null || random.nextInt(90) == 0) {
                g.spot = Spots.find(level, village, waitAt(village), 2, 8, random, true);
            }
        }

        if (g.spot != null && body.blockPosition().distManhattan(g.spot) > 1) {
            Walking.go(body, g.spot, null);
        } else if (!shelter) {
            ask(level, village, g, body, now);
        }
    }

    private static void leave(MinecraftServer server, VillageData.Village village, ServerLevel level, Guest g, ResidentEntity body, long now, Random random) {
        g.leaving = true;
        g.until = now;
        g.seat = null;
        BlockPos out = Merchants.entry(level, VillageData.get(server), village, random);
        Places.stand(body);
        if (out != null) {
            Walking.go(body, out, null);
        }

        VillageManager.tellAll(server, village, Lang.tr("msg.guest_left", g.who.fullName(), village.name), ChatFormatting.GRAY);
    }

    // jogador perto: olha para ele e, de vez em quando, pede comida no chat
    private static void ask(ServerLevel level, VillageData.Village village, Guest g, ResidentEntity body, long now) {
        Player near = level.getNearestPlayer(body, 8.0);
        if (!(near instanceof ServerPlayer player) || player.isSpectator()) {
            return;
        }

        body.getLookControl().setLookAt(player, 30.0F, 30.0F);
        g.lookUntil = now + 30;
        Long last = INSTANCE.lastAsk.get(player.getUUID());
        if (last == null || now - last >= ASK_EVERY || now < last) {
            INSTANCE.lastAsk.put(player.getUUID(), now);
            VillageManager.whisper(player, g.who, Lang.tr((g.beggar ? "say.beggar_" : "say.traveler_") + (1 + level.getRandom().nextInt(3)), village.name));
        }
    }

    // cidade de NPC: um morador com comida na mochila vai até o viajante e divide com ele
    private static boolean share(MinecraftServer server, VillageData.Village village, ServerLevel level, Guest g, ResidentEntity body, long now) {
        VillageData.Resident giver = null;
        double best = 48.0 * 48.0;
        for (VillageData.Resident r : village.residents) {
            if (!Errands.active(r) && !r.child() && Storage.count(r.items, s -> Errands.edible(r, s)) > 1
                && VillageManager.entity(level, r.entityId) instanceof Mob m && m.distanceToSqr(body) < best) {
                best = m.distanceToSqr(body);
                giver = r;
            }
        }

        if (giver != null) {
            Errands.go(giver, Errands.Kind.GUEST, body.blockPosition());
        }

        return false;
    }

    // o morador chegou perto do viajante: entrega uma comida da própria mochila
    static void feed(ServerLevel level, VillageData.Village village, VillageData.Resident res, Mob mob) {
        long now = level.getGameTime();
        for (Guest g : village.guests) {
            if (now >= g.eatUntil && !g.leaving && !full(village) && VillageManager.entity(level, g.who.entityId) instanceof ResidentEntity body
                && body.distanceToSqr(mob) < 49.0) {
                ItemStack food = Storage.takeOne(List.of(res.items), s -> Errands.edible(res, s));
                if (!food.isEmpty()) {
                    mob.getLookControl().setLookAt(body, 30.0F, 30.0F);
                    eat(level, g, body, food, null, now);
                }

                return;
            }
        }
    }

    // dar comida

    // Clique no viajante. true = era um deles (com comida na mão, ele come e vira morador)
    static boolean interact(ServerPlayer player, VillageData.Village village, Entity target) {
        Guest g = guest(village, target.getUUID());
        if (g == null || !(target instanceof ResidentEntity body)) {
            return false;
        }

        ServerLevel level = player.serverLevel();
        long now = level.getGameTime();
        if (now < g.eatUntil || g.leaving) {
            return true;
        }

        ItemStack hand = player.getMainHandItem();
        if (VillageLife.nutrition(hand) <= 0) {
            g.lookUntil = now + 60;
            body.getLookControl().setLookAt(player, 30.0F, 30.0F);
            VillageManager.whisper(player, g.who, Lang.tr(hand.isEmpty() ? "say.guest_hungry" : "say.guest_not_food", village.name));
            player.displayClientMessage(Lang.tr("msg.guest_hint").withStyle(ChatFormatting.GOLD), true);
            return true;
        }

        if (full(village)) {
            VillageManager.whisper(player, g.who, Lang.tr("say.guest_full", village.name));
            return true;
        }

        ItemStack food = hand.copyWithCount(1);
        hand.consume(1, player);
        eat(level, g, body, food, player.getUUID(), now);
        return true;
    }

    private static void eat(ServerLevel level, Guest g, ResidentEntity body, ItemStack food, UUID feeder, long now) {
        g.eating = food;
        g.eatUntil = now + EAT;
        g.feeder = feeder;
        Walking.stop(body);
        body.setItemSlot(EquipmentSlot.MAINHAND, food.copy());
        level.sendParticles(ParticleTypes.HEART, body.getX(), body.getEyeY() + 0.6, body.getZ(), 5, 0.3, 0.2, 0.3, 0.0);
    }

    // terminou de comer: passa a ser morador, com o mesmo corpo
    private static void join(MinecraftServer server, VillageData data, VillageData.Village village, ServerLevel level, Guest g, ResidentEntity body) {
        village.guests.remove(g);
        VillageData.Resident who = g.who;
        who.hunger = Math.min(20, 8 + VillageLife.nutrition(g.eating));
        if (!g.beggar) {
            // o que o viajante trazia fica com ele
            who.items.setItem(VillageManager.equipmentSlot(EquipmentSlot.FEET), new ItemStack(Items.LEATHER_BOOTS));
            who.items.setItem(VillageManager.equipmentSlot(EquipmentSlot.CHEST), new ItemStack(Items.LEATHER_CHESTPLATE));
        }

        Places.stand(body);
        VillageManager.adopt(server, village, who, body);
        level.sendParticles(ParticleTypes.HAPPY_VILLAGER, body.getX(), body.getY() + 1.2, body.getZ(), 12, 0.4, 0.6, 0.4, 0.0);
        level.playSound(null, body.blockPosition(), SoundEvents.PLAYER_LEVELUP, SoundSource.NEUTRAL, 0.5F, 1.4F);
        VillageManager.tellAll(server, village, Lang.tr("msg.guest_joined", who.fullName(), village.name), ChatFormatting.GREEN);
        ServerPlayer friend = g.feeder == null ? null : server.getPlayerList().getPlayer(g.feeder);
        if (friend != null) {
            VillageManager.whisper(friend, who, Lang.tr("say.guest_thanks", village.name));
        }

        data.setDirty();
    }

    // animação

    @SubscribeEvent
    public void onTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        VillageData data = VillageData.get(server);
        for (VillageData.Village village : data.villages) {
            if (village.guests.isEmpty()) {
                continue;
            }

            ServerLevel level = server.getLevel(village.dimension);
            if (level == null) {
                continue;
            }

            long now = level.getGameTime();
            for (Guest g : new ArrayList<>(village.guests)) {
                if (!(VillageManager.entity(level, g.who.entityId) instanceof ResidentEntity body) || !body.isAlive()) {
                    continue;
                }

                if (!g.eating.isEmpty()) {
                    body.setAction(ResidentEntity.EATING);
                    if (now % 4 == 0) {
                        level.sendParticles(new ItemParticleOption(ParticleTypes.ITEM, g.eating), body.getX(), body.getEyeY() - 0.15, body.getZ(), 3, 0.15, 0.05, 0.15, 0.05);
                        body.playSound(SoundEvents.GENERIC_EAT, 0.5F, 0.9F + body.getRandom().nextFloat() * 0.2F);
                    }

                    if (now >= g.eatUntil) {
                        body.setAction(ResidentEntity.IDLE);
                        join(server, data, village, level, g, body);
                    }

                    continue;
                }

                body.setAction(now < g.lookUntil ? ResidentEntity.BEGGING : ResidentEntity.IDLE);
            }
        }
    }

    // comando

    @SubscribeEvent
    public void onCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(
            net.minecraft.commands.Commands.literal("civilization").then(
                net.minecraft.commands.Commands.literal("traveler")
                    .requires(s -> s.hasPermission(2))
                    .executes(c -> {
                        BlockPos at = BlockPos.containing(c.getSource().getPosition());
                        VillageData data = VillageData.get(c.getSource().getServer());
                        VillageData.Village v = data.near(c.getSource().getLevel(), at, 96);
                        if (v == null || !arrive(c.getSource().getServer(), c.getSource().getLevel(), data, v)) {
                            c.getSource().sendFailure(Lang.tr(v == null ? "msg.merchant_no_city" : "msg.guest_no_path"));
                            return 0;
                        }

                        return 1;
                    })
            )
        );
    }
}
