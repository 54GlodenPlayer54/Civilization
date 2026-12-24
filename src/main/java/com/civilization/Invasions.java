package com.civilization;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup.Provider;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.BossEvent;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.raid.Raider;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedData.Factory;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Invasões de monstros nas cidades (modo vanilla; com o Cobblemon só se invasionsWithCobblemon estiver ligado).
 *
 * De tempos em tempos (invasionMinMinutes a invasionMaxMinutes, contados só com um defensor por perto), à noite,
 * uma horda aparece na borda da cidade e vai atrás dos moradores. Quanto maior o nível da Prefeitura, mais
 * monstros e mais fortes. Se todos morrerem, a cidade ganha uma recompensa no armazém; se a horda sobreviver
 * até o fim do tempo, leva algumas pilhas do armazém e vai embora.
 *
 * Gamerule civilizationInvasions liga/desliga por mundo. Comando /civilization invasion [stop|info].
 */
final class Invasions {
    static final Invasions INSTANCE = new Invasions();
    static final String TAG = "civilization_invasor";
    private static final int STEP = 20;
    private static final int WARNING_TICKS = 20 * 15;
    private static final double DEFENDER_RANGE = 160.0;
    private final Map<UUID, ServerBossEvent> bars = new HashMap<>();

    private Invasions() {
    }

    static boolean isInvader(Entity e, VillageData.Village village) {
        return village.id.toString().equals(e.getPersistentData().getString(TAG));
    }

    // a vila está sendo atacada: horda de monstros ou guerreiros de uma cidade inimiga (ver Wars)
    boolean active(VillageData.Village village) {
        MinecraftServer server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
        if (server == null) {
            return false;
        }

        Invasion inv = Data.get(server).active.get(village.id);
        return inv != null && inv.spawned || Wars.fighting(village);
    }

    private static boolean enabled(MinecraftServer server) {
        return Rules.invasions(server) && (!Compat.cobblemon() || Config.INVASIONS_WITH_COBBLEMON.get());
    }

    // agenda

    @SubscribeEvent
    public void onServerTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (server.getTickCount() % STEP != 0) {
            return;
        }

        Civilization.guard("invasions", () -> this.tick(server));
    }

    private void tick(MinecraftServer server) {
        Data data = Data.get(server);
        VillageData villages = VillageData.get(server);
        Set<UUID> alive = new HashSet<>();
        for (VillageData.Village village : villages.villages) {
            alive.add(village.id);
            ServerLevel level = server.getLevel(village.dimension);
            if (level == null) {
                continue;
            }

            Invasion inv = data.active.get(village.id);
            if (inv != null) {
                if (!Rules.invasions(server)) {
                    this.end(server, level, data, village, inv, Lang.tr("invasion.cancelled", village.name), false);
                } else {
                    this.update(server, level, data, village, inv);
                }

                continue;
            }

            if (!enabled(server) || level.getDifficulty() == Difficulty.PEACEFUL || village.residents.size() < Config.INVASION_MIN_RESIDENTS.get()
                || !level.isPositionEntityTicking(village.center) || defenders(server, level, village).isEmpty() || Wars.fighting(village)) {
                continue;
            }

            long left = data.next.computeIfAbsent(village.id, id -> nextDelay(level.getRandom())) - STEP;
            if (left <= 0 && night(level)) {
                this.start(server, level, data, village, false);
            } else {
                data.next.put(village.id, Math.max(0L, left));
            }

            data.setDirty();
        }

        // cidades apagadas
        if (data.active.keySet().removeIf(id -> !alive.contains(id)) | data.next.keySet().removeIf(id -> !alive.contains(id))) {
            data.setDirty();
        }

        this.bars.entrySet().removeIf(e -> {
            if (!data.active.containsKey(e.getKey())) {
                e.getValue().removeAllPlayers();
                return true;
            }

            return false;
        });
    }

    private static long nextDelay(RandomSource random) {
        int min = Config.INVASION_MIN_MINUTES.get();
        int max = Math.max(min, Config.INVASION_MAX_MINUTES.get());
        return 20L * 60L * (min + random.nextInt(max - min + 1));
    }

    private static boolean night(ServerLevel level) {
        long t = level.getDayTime() % 24000L;
        return t >= 13000L && t < 22500L;
    }

    // dono, clã do dono e jogadores permitidos que estão perto da cidade
    private static List<ServerPlayer> defenders(MinecraftServer server, ServerLevel level, VillageData.Village village) {
        List<ServerPlayer> out = new ArrayList<>();
        for (ServerPlayer p : level.players()) {
            if (!p.isSpectator() && p.blockPosition().closerThan(village.center, DEFENDER_RANGE) && CityProtection.allowed(server, p, village)) {
                out.add(p);
            }
        }

        return out;
    }

    // quem recebe os avisos: todo mundo perto da cidade e o dono/clã onde estiverem
    private static Set<ServerPlayer> audience(MinecraftServer server, ServerLevel level, VillageData.Village village) {
        Set<ServerPlayer> out = new LinkedHashSet<>();
        for (ServerPlayer p : level.players()) {
            if (p.blockPosition().closerThan(village.center, DEFENDER_RANGE)) {
                out.add(p);
            }
        }

        ClanData.Clan clan = ClanData.get(server).of(village.owner);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p.getUUID().equals(village.owner) || clan != null && clan.members.contains(p.getUUID())) {
                out.add(p);
            }
        }

        return out;
    }

    // invasão

    private void start(MinecraftServer server, ServerLevel level, Data data, VillageData.Village village, boolean forced) {
        Invasion inv = new Invasion();
        inv.warning = forced ? 20 * 5 : WARNING_TICKS;
        inv.timer = 20 * 60 * Config.INVASION_MINUTES.get();
        data.active.put(village.id, inv);
        data.next.remove(village.id);
        data.setDirty();
        for (ServerPlayer p : audience(server, level, village)) {
            p.connection.send(new ClientboundSetTitleTextPacket(Lang.tr("invasion.title").withStyle(ChatFormatting.DARK_RED)));
            p.connection.send(new ClientboundSetSubtitleTextPacket(Lang.tr("invasion.subtitle", village.name).withStyle(ChatFormatting.RED)));
            p.sendSystemMessage(Lang.tr("invasion.warning", village.name, inv.warning / 20).withStyle(ChatFormatting.RED));
            p.playNotifySound(SoundEvents.RAID_HORN.value(), SoundSource.HOSTILE, 64.0F, 1.0F);
        }
    }

    private void update(MinecraftServer server, ServerLevel level, Data data, VillageData.Village village, Invasion inv) {
        if (!level.isPositionEntityTicking(village.center)) {
            return;
        }

        data.setDirty();
        if (!inv.spawned) {
            inv.warning -= STEP;
            if (inv.warning <= 0) {
                this.spawnWave(level, village, inv);
                inv.spawned = true;
                if (inv.mobs.isEmpty()) {
                    this.end(server, level, data, village, inv, Lang.tr("invasion.cancelled", village.name), false);
                } else {
                    Allies.INSTANCE.call(level, village, null);
                }
            }

            return;
        }

        inv.timer -= STEP;
        List<Mob> mobs = new ArrayList<>();
        inv.mobs.removeIf(id -> {
            Entity e = level.getEntity(id);
            if (e instanceof Mob mob && mob.isAlive()) {
                mobs.add(mob);
                return false;
            }

            return true;
        });
        for (Mob mob : mobs) {
            if (mob.getTarget() == null && !mob.blockPosition().closerThan(village.center, 10.0) && mob.getNavigation().isDone()) {
                mob.getNavigation().moveTo(village.center.getX() + 0.5, village.center.getY(), village.center.getZ() + 0.5, 1.0);
            }
        }

        this.bar(server, level, village, inv, mobs.size());
        if (mobs.isEmpty()) {
            this.win(server, level, data, village, inv);
        } else if (inv.timer <= 0) {
            this.lose(server, level, data, village, inv, mobs);
        } else if (inv.timer == 20 * 60) {
            for (ServerPlayer p : audience(server, level, village)) {
                p.sendSystemMessage(Lang.tr("invasion.one_minute", village.name).withStyle(ChatFormatting.GOLD));
            }
        }
    }

    private void bar(MinecraftServer server, ServerLevel level, VillageData.Village village, Invasion inv, int left) {
        ServerBossEvent bar = this.bars.computeIfAbsent(
            village.id, id -> new ServerBossEvent(Lang.tr("invasion.bar", village.name), BossEvent.BossBarColor.RED, BossEvent.BossBarOverlay.NOTCHED_10)
        );
        bar.setProgress(inv.total <= 0 ? 0.0F : Math.max(0.0F, Math.min(1.0F, left / (float)inv.total)));
        bar.setName(Lang.tr("invasion.bar_left", village.name, left));
        Set<ServerPlayer> want = new HashSet<>();
        for (ServerPlayer p : level.players()) {
            if (p.blockPosition().closerThan(village.center, DEFENDER_RANGE)) {
                want.add(p);
            }
        }

        for (ServerPlayer p : new ArrayList<>(bar.getPlayers())) {
            if (!want.contains(p)) {
                bar.removePlayer(p);
            }
        }

        want.forEach(bar::addPlayer);
    }

    private static int hallLevel(VillageData.Village village) {
        return Math.max(1, Math.min(Levels.MAX, Levels.of(village, Levels.HALL)));
    }

    private void spawnWave(ServerLevel level, VillageData.Village village, Invasion inv) {
        RandomSource random = level.getRandom();
        int lv = hallLevel(village);
        int count = Math.max(2, Math.min(20, 2 + village.residents.size() / 3 + (lv - 1) * 2));
        List<EntityType<? extends Mob>> pool = new ArrayList<>();
        Collections.addAll(pool, EntityType.ZOMBIE, EntityType.ZOMBIE, EntityType.ZOMBIE, EntityType.SKELETON, EntityType.SKELETON, EntityType.SPIDER);
        if (lv >= 2) {
            Collections.addAll(pool, EntityType.ZOMBIE_VILLAGER, EntityType.HUSK, EntityType.SPIDER);
        }

        if (lv >= 3) {
            Collections.addAll(pool, EntityType.PILLAGER, EntityType.PILLAGER, EntityType.VINDICATOR);
        }

        if (lv >= 4) {
            Collections.addAll(pool, EntityType.WITCH, EntityType.STRAY, EntityType.VINDICATOR);
        }

        int radius = Math.max(16, (int)(Config.CITY_RADIUS.get() * 0.55));
        double side = random.nextDouble() * Math.PI * 2.0;
        int groups = 1 + random.nextInt(Math.min(3, lv));
        for (int i = 0; i < count; i++) {
            EntityType<? extends Mob> type = lv >= 5 && i == 0 ? EntityType.RAVAGER : pool.get(random.nextInt(pool.size()));
            double angle = side + (i % groups) * (Math.PI * 2.0 / groups) + (random.nextDouble() - 0.5) * 0.5;
            BlockPos pos = this.spot(level, village, angle, radius, random);
            if (pos == null) {
                continue;
            }

            Mob mob = type.create(level);
            if (mob == null) {
                continue;
            }

            mob.moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, random.nextFloat() * 360.0F, 0.0F);
            mob.finalizeSpawn(level, level.getCurrentDifficultyAt(pos), MobSpawnType.MOB_SUMMONED, null);
            mob.setPersistenceRequired();
            mob.getPersistentData().putString(TAG, village.id.toString());
            if (mob instanceof Raider raider) {
                raider.setCanJoinRaid(false);
                raider.setPatrolLeader(false);
            }

            // mortos-vivos não queimam no sol durante a invasão
            if (mob.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD).isEmpty() && mob.isInvertedHealAndHarm()) {
                mob.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, new ItemStack(Items.LEATHER_HELMET));
                mob.setDropChance(net.minecraft.world.entity.EquipmentSlot.HEAD, 0.0F);
            }

            inv.mobs.add(mob.getUUID());
            if (!level.addFreshEntity(mob)) {
                inv.mobs.remove(mob.getUUID());
            }
        }

        inv.total = inv.mobs.size();
    }

    private BlockPos spot(ServerLevel level, VillageData.Village village, double angle, int radius, RandomSource random) {
        for (int tries = 0; tries < 12; tries++) {
            int r = Math.max(8, radius - tries * 3 + random.nextInt(7) - 3);
            double a = angle + (random.nextDouble() - 0.5) * 0.4 * (1 + tries / 4);
            int x = village.center.getX() + (int)Math.round(Math.cos(a) * r);
            int z = village.center.getZ() + (int)Math.round(Math.sin(a) * r);
            BlockPos column = new BlockPos(x, village.center.getY(), z);
            if (!level.isPositionEntityTicking(column)) {
                continue;
            }

            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            BlockPos pos = new BlockPos(x, y, z);
            if (Math.abs(y - village.center.getY()) > 24 || !level.getFluidState(pos.below()).isEmpty() || !level.getBlockState(pos.below()).isSolid()) {
                continue;
            }

            if (level.noCollision(EntityType.ZOMBIE.getSpawnAABB(x + 0.5, y, z + 0.5))) {
                return pos;
            }
        }

        return null;
    }

    private void win(MinecraftServer server, ServerLevel level, Data data, VillageData.Village village, Invasion inv) {
        int lv = hallLevel(village);
        List<ItemStack> reward = new ArrayList<>();
        reward.add(new ItemStack(Items.EMERALD, Math.max(1, inv.total / 2) + lv));
        reward.add(new ItemStack(Items.IRON_INGOT, Math.max(1, inv.total / 3)));
        if (lv >= 3) {
            reward.add(new ItemStack(Items.ARROW, 16));
        }

        MutableComponent list = Component.empty();
        boolean first = true;
        for (ItemStack stack : reward) {
            list.append(first ? "" : ", ").append(stack.getCount() + "x ").append(stack.getHoverName());
            first = false;
            Storage.insert(village.storage, stack.copy());
        }

        VillageData.get(server).setDirty();
        this.end(server, level, data, village, inv, Lang.tr("invasion.won", village.name, list), true);
    }

    private void lose(MinecraftServer server, ServerLevel level, Data data, VillageData.Village village, Invasion inv, List<Mob> mobs) {
        List<Integer> filled = new ArrayList<>();
        for (int i = 0; i < village.storage.getContainerSize(); i++) {
            if (!village.storage.getItem(i).isEmpty()) {
                filled.add(i);
            }
        }

        Collections.shuffle(filled, new java.util.Random(level.getRandom().nextLong()));
        MutableComponent list = Component.empty();
        int n = Math.min(filled.size(), Config.INVASION_STOLEN_STACKS.get());
        for (int k = 0; k < n; k++) {
            ItemStack taken = village.storage.removeItemNoUpdate(filled.get(k));
            list.append(k == 0 ? "" : ", ").append(taken.getCount() + "x ").append(taken.getHoverName());
        }

        village.storage.setChanged();
        VillageData.get(server).setDirty();
        for (Mob mob : mobs) {
            level.sendParticles(ParticleTypes.POOF, mob.getX(), mob.getY() + 0.5, mob.getZ(), 8, 0.3, 0.5, 0.3, 0.02);
            mob.discard();
        }

        this.end(server, level, data, village, inv,
            n == 0 ? Lang.tr("invasion.lost_nothing", village.name) : Lang.tr("invasion.lost", village.name, list), false);
    }

    private void end(MinecraftServer server, ServerLevel level, Data data, VillageData.Village village, Invasion inv, MutableComponent text, boolean good) {
        for (UUID id : inv.mobs) {
            Entity e = level.getEntity(id);
            if (e != null && e.isAlive()) {
                e.discard();
            }
        }

        for (ServerPlayer p : audience(server, level, village)) {
            p.sendSystemMessage(text.copy().withStyle(good ? ChatFormatting.GREEN : ChatFormatting.GOLD));
            if (good) {
                p.playNotifySound(SoundEvents.PLAYER_LEVELUP, SoundSource.PLAYERS, 1.0F, 1.0F);
            }
        }

        data.active.remove(village.id);
        data.next.put(village.id, nextDelay(level.getRandom()));
        data.setDirty();
        ServerBossEvent bar = this.bars.remove(village.id);
        if (bar != null) {
            bar.removeAllPlayers();
        }
    }

    // eventos

    // os objetivos (atacar moradores) não são salvos com o monstro: põe de novo toda vez que ele entra no mundo
    @SubscribeEvent
    public void onJoin(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide() || !(event.getEntity() instanceof Mob mob) || !mob.getPersistentData().contains(TAG)) {
            return;
        }

        MinecraftServer server = event.getLevel().getServer();
        Data data = Data.get(server);
        boolean ours = false;
        try {
            Invasion inv = data.active.get(UUID.fromString(mob.getPersistentData().getString(TAG)));
            ours = inv != null && inv.mobs.contains(mob.getUUID());
        } catch (IllegalArgumentException ignored) {
        }

        if (!ours) {
            event.setCanceled(true);
            return;
        }

        mob.targetSelector.addGoal(2, new NearestAttackableTargetGoal<>(mob, ResidentEntity.class, false));
    }

    @SubscribeEvent
    public void onServerStopping(ServerStoppingEvent event) {
        this.bars.values().forEach(ServerBossEvent::removeAllPlayers);
        this.bars.clear();
    }

    @SubscribeEvent
    public void onCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(
            Commands.literal("civilization").then(
                Commands.literal("invasion")
                    .requires(s -> s.hasPermission(2))
                    .executes(c -> this.command(c.getSource(), "start"))
                    .then(Commands.literal("stop").executes(c -> this.command(c.getSource(), "stop")))
                    .then(Commands.literal("info").executes(c -> this.command(c.getSource(), "info")))
            )
        );
    }

    private int command(CommandSourceStack source, String what) throws CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        VillageData.Village village = CityProtection.cityAt(player.level(), player.blockPosition());
        if (village == null) {
            source.sendFailure(Lang.tr("city.not_in_city"));
            return 0;
        }

        MinecraftServer server = source.getServer();
        ServerLevel level = server.getLevel(village.dimension);
        Data data = Data.get(server);
        Invasion inv = data.active.get(village.id);
        switch (what) {
            case "stop" -> {
                if (inv == null) {
                    source.sendFailure(Lang.tr("invasion.none"));
                    return 0;
                }

                this.end(server, level, data, village, inv, Lang.tr("invasion.cancelled", village.name), false);
                return 1;
            }
            case "info" -> {
                if (inv != null) {
                    source.sendSystemMessage(Lang.tr("invasion.info_active", village.name, inv.mobs.size(), Math.max(0, inv.timer / 1200)));
                } else {
                    Long next = data.next.get(village.id);
                    source.sendSystemMessage(Lang.tr("invasion.info_next", village.name, next == null ? "?" : String.valueOf(next / 1200L),
                        Component.literal(enabled(server) ? "on" : "off")));
                }

                return 1;
            }
            default -> {
                if (inv != null) {
                    source.sendFailure(Lang.tr("invasion.already"));
                    return 0;
                }

                this.start(server, level, data, village, true);
                return 1;
            }
        }
    }

    // dados salvos

    static final class Invasion {
        final Set<UUID> mobs = new LinkedHashSet<>();
        boolean spawned;
        int warning;
        int timer;
        int total;
    }

    static final class Data extends SavedData {
        final Map<UUID, Invasion> active = new HashMap<>();
        final Map<UUID, Long> next = new HashMap<>();

        static Data get(MinecraftServer server) {
            return server.overworld().getDataStorage().computeIfAbsent(new Factory<>(Data::new, Data::load), "civilization_invasoes");
        }

        private static Data load(CompoundTag tag, Provider registries) {
            Data data = new Data();
            for (Tag t : tag.getList("active", Tag.TAG_COMPOUND)) {
                CompoundTag c = (CompoundTag)t;
                Invasion inv = new Invasion();
                inv.spawned = c.getBoolean("spawned");
                inv.warning = c.getInt("warning");
                inv.timer = c.getInt("timer");
                inv.total = c.getInt("total");
                for (Tag m : c.getList("mobs", Tag.TAG_INT_ARRAY)) {
                    inv.mobs.add(NbtUtils.loadUUID(m));
                }

                data.active.put(c.getUUID("village"), inv);
            }

            CompoundTag next = tag.getCompound("next");
            for (String key : next.getAllKeys()) {
                try {
                    data.next.put(UUID.fromString(key), next.getLong(key));
                } catch (IllegalArgumentException ignored) {
                }
            }

            return data;
        }

        @Override
        public CompoundTag save(CompoundTag tag, Provider registries) {
            ListTag list = new ListTag();
            this.active.forEach((id, inv) -> {
                CompoundTag c = new CompoundTag();
                c.putUUID("village", id);
                c.putBoolean("spawned", inv.spawned);
                c.putInt("warning", inv.warning);
                c.putInt("timer", inv.timer);
                c.putInt("total", inv.total);
                ListTag mobs = new ListTag();
                inv.mobs.forEach(m -> mobs.add(NbtUtils.createUUID(m)));
                c.put("mobs", mobs);
                list.add(c);
            });
            tag.put("active", list);
            CompoundTag next = new CompoundTag();
            this.next.forEach((id, t) -> next.putLong(id.toString(), t));
            tag.put("next", next);
            return tag;
        }
    }
}
