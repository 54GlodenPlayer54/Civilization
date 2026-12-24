package com.civilization;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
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
import net.minecraft.world.Container;
import net.minecraft.world.Difficulty;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Guerra entre uma cidade de NPC e a vila de um jogador (0.39.0).
 *
 * Quem é inimigo de uma cidade (ver Reputation) recebe na própria vila, de tempos em tempos e só com alguém da vila por
 * perto, um grupo de guerreiros dela. Eles vêm do lado da cidade, lutam com guardas e jogadores, matam poucos moradores
 * (Config.WAR_MAX_VICTIMS), saqueiam o armazém e voltam. Mortos todos, a vila venceu o ataque.
 *
 * Guerra declarada (pela cidade em Reputation.WAR_AT ou pelo jogador): os ataques são mais seguidos e maiores. Vencer um
 * ataque vale 4 pontos, matar um guarda da cidade 2 e o líder 5; com WIN pontos a cidade se rende e paga. Se a cidade
 * vencer LOSSES ataques, ela se dá por vingada. O jogador também pode pagar pela paz.
 *
 * Cidades de NPC em guerra entre si também se atacam assim quando há um jogador por perto (0.40.0, startBetween): o grupo só
 * mexe com o jogador que bater nele, e quem ajuda a defender ganha a amizade da cidade. Aliadas mandam reforços (ver Allies).
 *
 * O corpo dos guerreiros é o ResidentEntity, como os ladrões: não são salvos. Se o mundo fechar no meio, o ataque volta depois.
 */
final class Wars {
    static final Wars INSTANCE = new Wars();
    static final String TAG = "civilization_guerreiro";
    static final int WIN = 10;
    static final int LOSSES = 3;
    private static final int STEP = 4;
    private static final int BATTLE_TICKS = 20 * 60 * 6;
    private static final int WARNING_TICKS = 20 * 15;
    private static final long TRUCE = 24000L * 5;
    private static final int TRIBUTE_DAYS = 5;

    private static final class Warrior {
        UUID body;
        BlockPos from;
        UUID target;
        int cooldown;
        int missing;
        final List<ItemStack> loot = new ArrayList<>();
    }

    private static final class Battle {
        UUID city;
        // o jogador em guerra com a cidade; null = batalha entre duas cidades de NPC
        UUID player;
        UUID home;
        String name;
        final List<Warrior> warriors = new ArrayList<>();
        int total;
        boolean spawned;
        int warning = WARNING_TICKS;
        int timer = BATTLE_TICKS;
        int victims;
        int looting;
        // voltando para casa (com o saque, sem tempo ou chamados de volta pela paz)
        boolean retreat;
        boolean looted;
        // quantos voltaram vivos, e se foi a paz que os chamou de volta
        int escaped;
        boolean peace;
        int retreatTicks;
        ServerBossEvent bar;
    }

    // uma batalha por vila atacada
    private final Map<UUID, Battle> battles = new HashMap<>();

    private Wars() {
    }

    // consultas

    // a vila está sob ataque agora (moradores se escondem, guardas defendem)
    static boolean fighting(VillageData.Village village) {
        Battle b = INSTANCE.battles.get(village.id);
        return b != null && b.spawned && !b.retreat;
    }

    static boolean warrior(Entity e, VillageData.Village village) {
        return village.id.toString().equals(e.getPersistentData().getString(TAG));
    }

    static boolean isWarrior(Entity e) {
        return e.getPersistentData().contains(TAG);
    }

    // A vila do jogador: a que ele fundou; sem ela, uma em que ele manda pelo clã. Mais perto da cidade primeiro
    static VillageData.Village home(MinecraftServer server, UUID who, VillageData.Village city) {
        VillageData.Village best = null;
        double bestScore = Double.MAX_VALUE;
        ServerPlayer player = server.getPlayerList().getPlayer(who);
        for (VillageData.Village v : VillageData.get(server).villages) {
            boolean own = v.owner.equals(who);
            if (v.auto || !own && (player == null || !CityProtection.runs(player, v))) {
                continue;
            }

            double score = own ? 0.0 : 1.0E15;
            if (city != null) {
                score += v.dimension == city.dimension ? v.center.distSqr(city.center) : 1.0E14;
            }

            if (score < bestScore) {
                bestScore = score;
                best = v;
            }
        }

        return best;
    }

    // jogador e cidade estão em guerra declarada?
    static boolean atWar(MinecraftServer server, VillageData.Village city, UUID who) {
        Reputation.Rel rel = who == null ? null : Reputation.of(server, city, who);
        return rel != null && rel.war;
    }

    /**
     * Este corpo humano é inimigo dos guardas da vila? Guerreiros que a atacam; morador de outra cidade que está atacando
     * alguém daqui; e, na escolta, quem ataca o jogador escoltado ou os guardas de uma cidade em guerra com ele.
     */
    static boolean foe(ServerLevel level, VillageData.Village village, LivingEntity e, ServerPlayer leader) {
        if (!(e instanceof ResidentEntity)) {
            return false;
        } else if (warrior(e, village)) {
            return true;
        }

        String of = e.getPersistentData().getString("civilization_morador");
        if (of.isEmpty() || of.equals(village.id.toString())) {
            return false;
        }

        VillageData.Village other = Reputation.cityOf(level.getServer(), e);
        VillageData.Resident r = other == null ? null : Reputation.resident(other, e);
        if (r == null) {
            return false;
        }

        if (r.guardTarget != null && (leader != null && r.guardTarget.equals(leader.getUUID())
            || village.residents.stream().anyMatch(own -> r.guardTarget.equals(own.entityId)))) {
            return true;
        }

        return leader != null && r.job == Job.GUARDA && other.auto && atWar(level.getServer(), other, leader.getUUID());
    }

    // o golpe veio de gente de fora: guerreiro, ou guarda de outra cidade
    static boolean outsider(Entity attacker, Entity victim) {
        String a = attacker.getPersistentData().getString("civilization_morador");
        return isWarrior(attacker) || !a.isEmpty() && !a.equals(victim.getPersistentData().getString("civilization_morador"));
    }

    // começo e fim da guerra

    // quem ouve as notícias da guerra: o jogador e a gente da vila dele
    private static Set<ServerPlayer> audience(MinecraftServer server, UUID who, VillageData.Village home) {
        Set<ServerPlayer> out = new HashSet<>();
        if (home != null) {
            out.addAll(CityProtection.people(server, home));
        }

        if (who == null) {
            ServerLevel level = home == null ? null : server.getLevel(home.dimension);
            if (level != null) {
                level.players().stream().filter(p -> p.blockPosition().closerThan(home.center, 160)).forEach(out::add);
            }

            return out;
        }

        ServerPlayer player = server.getPlayerList().getPlayer(who);
        if (player != null) {
            out.add(player);
        }

        return out;
    }

    private static void title(Set<ServerPlayer> people, Component title, Component sub) {
        for (ServerPlayer p : people) {
            p.connection.send(new ClientboundSetSubtitleTextPacket(sub.copy().withStyle(ChatFormatting.RED)));
            p.connection.send(new ClientboundSetTitleTextPacket(title.copy().withStyle(ChatFormatting.DARK_RED)));
            p.playNotifySound(SoundEvents.RAID_HORN.value(), SoundSource.HOSTILE, 64.0F, 1.0F);
        }
    }

    static void declare(MinecraftServer server, VillageData.Village city, UUID who, boolean byCity) {
        Reputation.Rel rel = Reputation.of(server, city, who);
        if (rel == null || rel.war) {
            return;
        }

        rel.war = true;
        rel.score = Math.min(rel.score, Reputation.WAR_AT);
        rel.ours = 0;
        rel.theirs = 0;
        rel.truce = 0L;
        rel.left = 0L;
        rel.tribute = 0;
        Reputation.Data.get(server).setDirty();
        Relations.check(server, city, who, rel);
        VillageData.Village home = home(server, who, city);
        Set<ServerPlayer> people = audience(server, who, home);
        Relations.news(server, "player_war", false, List.of(city.id), byCity || home == null ? city.name : home.name, byCity && home != null ? home.name : city.name);
        if (!byCity) {
            // quem começa a guerra irrita as aliadas e parceiras da cidade
            Relations.ripple(server, city, who, -45);
        }

        title(people, Lang.tr("war.title"), Lang.tr("war.subtitle", city.name, home == null ? "" : home.name));
        people.forEach(p -> p.sendSystemMessage(
            Lang.tr(byCity ? "war.declared_by_city" : "war.declared_by_you", city.name, home == null ? "" : home.name, WIN).withStyle(ChatFormatting.RED)));
    }

    // botão Declarar guerra
    static boolean declareBy(ServerPlayer player, VillageData.Village city) {
        VillageData.Village home = home(player.server, player.getUUID(), city);
        Reputation.Rel rel = Reputation.of(player.server, city, player.getUUID());
        if (rel == null || rel.war || CityProtection.allowed(player.server, player, city)) {
            return false;
        } else if (home == null) {
            VillageManager.tell(player, Lang.tr("war.need_village"), ChatFormatting.RED);
            return false;
        } else if (!Rules.raiding(player.server)) {
            VillageManager.tell(player, Lang.tr("war.disabled"), ChatFormatting.RED);
            return false;
        }

        declare(player.server, city, player.getUUID(), false);
        return true;
    }

    // acabou a hostilidade: guardas largam a luta e o grupo a caminho volta
    static void finish(MinecraftServer server, VillageData.Village city, UUID who, Reputation.Rel rel) {
        rel.war = false;
        rel.ours = 0;
        rel.theirs = 0;
        rel.left = 0L;
        rel.truce = server.overworld().getGameTime() + TRUCE;
        Reputation.Data.get(server).setDirty();
        city.enemies.remove(who);
        calm(city);
        VillageData.Village home = home(server, who, city);
        if (home != null) {
            calm(home);
            Battle b = INSTANCE.battles.get(home.id);
            if (b != null && b.city.equals(city.id)) {
                b.retreat = true;
                b.peace = true;
                if (!b.spawned) {
                    INSTANCE.battles.remove(home.id);
                }
            }
        }
    }

    private static void calm(VillageData.Village v) {
        v.residents.forEach(r -> {
            r.guardTarget = null;
            r.alerted = false;
        });
    }

    // pontos do jogador na guerra; com WIN a cidade se rende
    static void score(MinecraftServer server, VillageData.Village city, UUID who, int points) {
        Reputation.Rel rel = Reputation.of(server, city, who);
        if (rel == null || !rel.war) {
            return;
        }

        rel.ours = Math.min(WIN, rel.ours + points);
        Reputation.Data.get(server).setDirty();
        if (rel.ours >= WIN) {
            surrender(server, city, who, rel);
            return;
        }

        audience(server, who, null).forEach(p -> p.sendSystemMessage(Lang.tr("war.points", city.name, rel.ours, WIN).withStyle(ChatFormatting.GOLD)));
    }

    // a cidade se rende e manda o tributo para o armazém da vila do jogador
    private static void surrender(MinecraftServer server, VillageData.Village city, UUID who, Reputation.Rel rel) {
        VillageData.Village home = home(server, who, city);
        int lv = Math.max(1, Levels.of(city, Levels.HALL));
        ItemStack[] tribute = {new ItemStack(Items.EMERALD, 8 + 4 * lv), new ItemStack(Items.IRON_INGOT, 12 + 4 * lv), new ItemStack(Items.GOLD_INGOT, 4 + 2 * lv)};
        MutableComponent list = Component.empty();
        ServerPlayer player = server.getPlayerList().getPlayer(who);
        for (int i = 0; i < tribute.length; i++) {
            list.append(i == 0 ? "" : ", ").append(tribute[i].getCount() + "x ").append(tribute[i].getHoverName());
            if (home != null) {
                Storage.insert(home.storage, tribute[i]);
            }

            if (!tribute[i].isEmpty() && player != null) {
                net.neoforged.neoforge.items.ItemHandlerHelper.giveItemToPlayer(player, tribute[i]);
            }
        }

        rel.score = -40;
        finish(server, city, who, rel);
        rel.tribute = home == null || city.residents.isEmpty() ? 0 : TRIBUTE_DAYS;
        Relations.news(server, "player_won", false, List.of(city.id), home == null ? "" : home.name, city.name);
        VillageData.get(server).setDirty();
        for (ServerPlayer p : audience(server, who, home)) {
            p.connection.send(new ClientboundSetSubtitleTextPacket(Component.literal(city.name).withStyle(ChatFormatting.GOLD)));
            p.connection.send(new ClientboundSetTitleTextPacket(Lang.tr("war.won_title").withStyle(ChatFormatting.GREEN)));
            p.playNotifySound(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, SoundSource.PLAYERS, 1.0F, 1.0F);
            p.sendSystemMessage(Lang.tr("war.won", city.name, list).withStyle(ChatFormatting.GREEN));
        }
    }

    // agenda

    @SubscribeEvent
    public void onTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (server.getTickCount() % 20 == 6) {
            Civilization.guard("war schedule", () -> this.schedule(server));
        }

        if (server.getTickCount() % STEP == 2) {
            for (Battle b : new ArrayList<>(this.battles.values())) {
                Civilization.guard("war battle", () -> this.update(server, b));
            }
        }
    }

    private static long delay(RandomSource random, boolean war) {
        int min = Config.WAR_MIN_MINUTES.get();
        int max = Math.max(min, Config.WAR_MAX_MINUTES.get());
        long t = 20L * 60L * min + random.nextInt(20 * 60 * (max - min) + 1);
        return war ? t * 3 / 5 : t;
    }

    private void schedule(MinecraftServer server) {
        Reputation.Data data = Reputation.Data.get(server);
        VillageData villages = VillageData.get(server);
        for (Map.Entry<UUID, Map<UUID, Reputation.Rel>> c : data.cities.entrySet()) {
            VillageData.Village city = villages.byId(c.getKey());
            for (Map.Entry<UUID, Reputation.Rel> e : new ArrayList<>(c.getValue().entrySet())) {
                Reputation.Rel rel = e.getValue();
                if (city == null || !rel.war && rel.score > Reputation.ENEMY) {
                    continue;
                }

                if (rel.war && city.residents.isEmpty()) {
                    // não sobrou ninguém para lutar
                    surrender(server, city, e.getKey(), rel);
                    continue;
                }

                VillageData.Village home = home(server, e.getKey(), city);
                ServerLevel level = home == null ? null : server.getLevel(home.dimension);
                if (level == null || !Rules.raiding(server) || rel.truce > server.overworld().getGameTime() || this.battles.containsKey(home.id)
                    || Invasions.INSTANCE.active(home) || level.getDifficulty() == Difficulty.PEACEFUL || city.residents.size() < 3
                    || !level.isPositionEntityTicking(home.center) || !someoneNear(level, home)) {
                    continue;
                }

                if (rel.left <= 0L) {
                    rel.left = delay(level.getRandom(), rel.war);
                }

                rel.left -= 20L;
                data.setDirty();
                if (rel.left <= 0L) {
                    this.start(server, city, e.getKey(), home);
                }
            }
        }
    }

    private static boolean someoneNear(ServerLevel level, VillageData.Village home) {
        return level.players().stream().anyMatch(p -> !p.isSpectator() && p.blockPosition().closerThan(home.center, 160) && CityProtection.belongs(p, home));
    }

    private void start(MinecraftServer server, VillageData.Village city, UUID who, VillageData.Village home) {
        Battle b = new Battle();
        b.city = city.id;
        b.player = who;
        b.home = home.id;
        b.name = city.name;
        this.battles.put(home.id, b);
        Set<ServerPlayer> people = audience(server, who, home);
        title(people, Lang.tr("war.attack_title"), Lang.tr("war.attack_subtitle", city.name, home.name));
        people.forEach(p -> p.sendSystemMessage(Lang.tr("war.attack_warning", city.name, home.name, WARNING_TICKS / 20).withStyle(ChatFormatting.RED)));
    }

    // batalha entre duas cidades de NPC em guerra, na que tem um jogador por perto
    boolean startBetween(MinecraftServer server, VillageData.Village attacker, VillageData.Village defender) {
        if (this.battles.containsKey(defender.id) || Invasions.INSTANCE.active(defender) || attacker.residents.size() < 3 || defender.residents.isEmpty()) {
            return false;
        }

        this.start(server, attacker, null, defender);
        return true;
    }

    // paz entre as duas: o grupo que estiver atacando volta
    void callOff(MinecraftServer server, VillageData.Village a, VillageData.Village b) {
        for (Battle battle : new ArrayList<>(this.battles.values())) {
            if (battle.player == null && (battle.city.equals(a.id) && battle.home.equals(b.id) || battle.city.equals(b.id) && battle.home.equals(a.id))) {
                battle.retreat = true;
                battle.peace = true;
                if (!battle.spawned) {
                    this.battles.remove(battle.home);
                }

                calm(battle.home.equals(a.id) ? a : b);
            }
        }
    }

    // guerreiros

    private void spawn(ServerLevel level, VillageData.Village city, VillageData.Village home, Battle b) {
        RandomSource random = level.getRandom();
        boolean war = atWar(level.getServer(), city, b.player);
        int count = Math.max(2, Math.min(Config.WAR_MAX_WARRIORS.get(), GuardWork.guards(city) + city.residents.size() / 4 + (war ? 2 : 0)
            // as aliadas da cidade mandam gente junto
            + Math.min(2, Relations.with(level.getServer(), city, Relations.ALLY).size())));
        // do lado de onde fica a cidade
        double side = city.dimension == home.dimension
            ? Math.atan2(city.center.getZ() - home.center.getZ(), city.center.getX() - home.center.getX()) : random.nextDouble() * Math.PI * 2.0;
        ClanData.Clan clan = ClanData.get(level.getServer()).of(city.owner);
        int lv = Math.max(1, Levels.of(city, Job.GUARDA));
        for (int i = 0; i < count; i++) {
            BlockPos at = spot(level, home, side + (random.nextDouble() - 0.5) * 0.5);
            ResidentEntity body = at == null ? null : Registry.RESIDENT.get().create(level);
            if (body == null) {
                continue;
            }

            VillageData.Resident who = VillageManager.makeResident(new java.util.Random(random.nextLong()), home, random.nextInt(3) == 0);
            Warrior w = new Warrior();
            w.body = body.getUUID();
            w.from = at;
            body.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, random.nextFloat() * 360.0F, 0.0F);
            MutableComponent name = Lang.tr("war.warrior", city.name).withStyle(ChatFormatting.RED);
            body.setCustomName(clan == null ? name : Clans.prefix(clan).append(name));
            body.setLook(ResidentEntity.skinKey(who.fullName(), who.female), Looks.foe(level, Looks.WARRIOR, who.female));
            body.getPersistentData().putString(TAG, home.id.toString());
            equip(body, clan, lv, random);
            uniform(body, clan, lv);
            Walking.calm(body, Walking.PERSON_SPEED * 1.1);
            b.warriors.add(w);
            if (!level.addFreshEntity(body)) {
                b.warriors.remove(w);
            }
        }

        b.total = b.warriors.size();
    }

    // túnica da cor do clã; espada, capacete e vida conforme o nível do Quartel da cidade
    static void equip(ResidentEntity body, ClanData.Clan clan, int lv, RandomSource random) {
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            body.setDropChance(slot, 0.0F);
        }

        int color = color(clan);
        body.setItemSlot(EquipmentSlot.CHEST, dyed(Items.LEATHER_CHESTPLATE, color));
        body.setItemSlot(EquipmentSlot.LEGS, dyed(Items.LEATHER_LEGGINGS, color));
        body.setItemSlot(EquipmentSlot.FEET, new ItemStack(lv >= 4 ? Items.IRON_BOOTS : Items.LEATHER_BOOTS));
        body.setItemSlot(EquipmentSlot.HEAD, new ItemStack(lv >= 4 ? Items.IRON_HELMET : (lv >= 2 ? Items.CHAINMAIL_HELMET : Items.LEATHER_HELMET)));
        body.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(random.nextInt(5) < lv ? Items.IRON_SWORD : (random.nextBoolean() ? Items.STONE_AXE : Items.STONE_SWORD)));
        var health = body.getAttribute(Attributes.MAX_HEALTH);
        if (health != null) {
            health.setBaseValue(18.0 + 2.0 * lv);
            body.setHealth(body.getMaxHealth());
        }

        // o golpe de um ResidentEntity já soma a arma
        var damage = body.getAttribute(Attributes.ATTACK_DAMAGE);
        if (damage != null) {
            damage.setBaseValue(1.0);
        }
    }

    private static int color(ClanData.Clan clan) {
        DyeColor dye = clan == null ? null : DyeColor.byName(clan.color, null);
        ChatFormatting format = clan == null ? null : ChatFormatting.getByName(clan.color);
        return dye != null ? dye.getTextureDiffuseColor() & 0xFFFFFF : (format != null && format.getColor() != null ? format.getColor() : 0x8B1A1A);
    }

    // o invasor usa a skin de guerreiro: a armadura vira só proteção e a cor do clã vai para a sobreveste (ver ResidentRenderer)
    private static void uniform(ResidentEntity body, ClanData.Clan clan, int lv) {
        for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
            body.setItemSlot(slot, ItemStack.EMPTY);
        }

        ResidentEntity.armor(body, lv >= 4 ? 9.0 : (lv >= 2 ? 8.0 : 7.0));
        body.setTabard(color(clan));
    }

    static ItemStack dyed(Item item, int color) {
        ItemStack stack = new ItemStack(item);
        stack.set(DataComponents.DYED_COLOR, new DyedItemColor(color, false));
        return stack;
    }

    static BlockPos spot(ServerLevel level, VillageData.Village home, double angle) {
        int radius = Math.max(20, (int)(Config.CITY_RADIUS.get() * 0.6));
        RandomSource random = level.getRandom();
        for (int tries = 0; tries < 24; tries++) {
            int r = Math.max(12, radius - tries * 2);
            double a = angle + (random.nextDouble() - 0.5) * 0.4 * (1 + tries / 4);
            int x = home.center.getX() + (int)Math.round(Math.cos(a) * r);
            int z = home.center.getZ() + (int)Math.round(Math.sin(a) * r);
            if (!level.isPositionEntityTicking(new BlockPos(x, home.center.getY(), z))) {
                continue;
            }

            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            BlockPos pos = new BlockPos(x, y, z);
            // em cima de um telhado não dá para descer
            if (home.buildings.stream().anyMatch(b -> x >= b.min().getX() - 1 && x <= b.max().getX() + 1 && z >= b.min().getZ() - 1 && z <= b.max().getZ() + 1)) {
                continue;
            }

            if (Math.abs(y - home.center.getY()) <= 24 && level.getFluidState(pos.below()).isEmpty() && level.getBlockState(pos.below()).isSolid()
                && level.noCollision(EntityType.ZOMBIE.getSpawnAABB(x + 0.5, y, z + 0.5))) {
                return pos;
            }
        }

        return null;
    }

    // batalha

    private void update(MinecraftServer server, Battle b) {
        VillageData data = VillageData.get(server);
        VillageData.Village home = data.byId(b.home);
        VillageData.Village city = data.byId(b.city);
        ServerLevel level = home == null ? null : server.getLevel(home.dimension);
        if (level == null || city == null) {
            this.discard(level, b);
            return;
        }

        if (!level.isPositionEntityTicking(home.center)) {
            // todo mundo saiu de perto: a batalha espera
            return;
        }

        if (!b.spawned) {
            b.warning -= STEP;
            if (b.warning <= 0) {
                this.spawn(level, city, home, b);
                b.spawned = true;
                if (b.warriors.isEmpty()) {
                    this.discard(level, b);
                } else {
                    Allies.INSTANCE.call(level, home, city.id);
                }
            }

            return;
        }

        b.timer -= STEP;
        if (b.timer <= 0) {
            b.retreat = true;
        }

        if (b.retreat) {
            b.retreatTicks += STEP;
        }

        for (Warrior w : new ArrayList<>(b.warriors)) {
            if (!(level.getEntity(w.body) instanceof ResidentEntity body) || !body.isAlive()) {
                // fora da área carregada por muito tempo: foi embora
                w.missing += STEP;
                if (w.missing > 400) {
                    b.warriors.remove(w);
                    b.escaped++;
                }

                continue;
            }

            w.missing = 0;
            this.act(level, home, b, w, body);
        }

        this.bar(level, home, b);
        if (b.warriors.isEmpty()) {
            this.end(server, level, city, home, b);
        }
    }

    private void act(ServerLevel level, VillageData.Village home, Battle b, Warrior w, ResidentEntity body) {
        long now = level.getGameTime();
        if (w.cooldown > 0) {
            w.cooldown -= STEP;
        }

        if (b.retreat) {
            double far = Config.CITY_RADIUS.get() * 0.55;
            if (!body.blockPosition().closerThan(home.center, far) || body.blockPosition().closerThan(w.from, 3.0) || b.retreatTicks > 20 * 60) {
                level.sendParticles(ParticleTypes.POOF, body.getX(), body.getY() + 1.0, body.getZ(), 10, 0.3, 0.5, 0.3, 0.02);
                b.warriors.remove(w);
                b.escaped++;
                // o saque vai para o armazém da cidade deles (dá para ir lá buscar)
                VillageData.Village city = VillageData.get(level.getServer()).byId(b.city);
                if (city != null) {
                    w.loot.forEach(s -> Storage.insert(city.storage, s));
                }

                body.discard();
            } else if (body.getNavigation().isDone() || now % 40 < STEP) {
                body.getNavigation().moveTo(w.from.getX() + 0.5, w.from.getY(), w.from.getZ() + 0.5, 1.3);
            }

            return;
        }

        LivingEntity target = w.target != null && level.getEntity(w.target) instanceof LivingEntity l ? l : null;
        if (target != null && target.isDeadOrDying()) {
            target = null;
        }

        if (target == null || now % 20 < STEP || !this.targets(home, b, body, target, 24.0)) {
            target = this.find(level, home, b, body);
        }

        w.target = target == null ? null : target.getUUID();
        if (target != null) {
            b.looting = 0;
            this.fight(level, w, body, target);
            return;
        }

        BlockPos goal = home.warehouse != null ? home.warehouse : home.center;
        if (body.blockPosition().closerThan(goal, 4.5)) {
            body.getNavigation().stop();
            // ninguém defende: em 5 segundos levam o que der
            b.looting += STEP;
            if (b.looting >= 100) {
                this.loot(level, home, b);
                b.retreat = true;
            }
        } else if (body.getNavigation().isDone() || now % 40 < STEP) {
            body.getNavigation().moveTo(goal.getX() + 0.5, goal.getY(), goal.getZ() + 0.5, 1.15);
        }
    }

    private boolean targets(VillageData.Village home, Battle b, ResidentEntity body, LivingEntity e, double range) {
        if (!e.isAlive() || e.level() != body.level() || e.distanceToSqr(body) > range * range || e.isInvisible()) {
            return false;
        } else if (e instanceof ServerPlayer p) {
            return !p.isCreative() && !p.isSpectator() && (p.getUUID().equals(b.player) || CityProtection.belongs(p, home) || p == body.getLastHurtByMob());
        } else if (Allies.of(e, home)) {
            return true;
        } else if (e == body.getLastHurtByMob() && !isWarrior(e)) {
            return body.tickCount - body.getLastHurtByMobTimestamp() < 200;
        }

        VillageData.Resident r = e instanceof ResidentEntity ? Reputation.resident(home, e) : null;
        return r != null && (r.job == Job.GUARDA || b.victims < Config.WAR_MAX_VICTIMS.get() && !r.child() && !Prison.jailed(home, r) && !Sleep.asleep(e));
    }

    // primeiro quem bateu nele e os guardas, depois jogadores da vila, por último moradores bem perto
    private LivingEntity find(ServerLevel level, VillageData.Village home, Battle b, ResidentEntity body) {
        LivingEntity best = null;
        double bestDist = Double.MAX_VALUE;
        for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, body.getBoundingBox().inflate(18.0, 6.0, 18.0), e -> e != body)) {
            if (!this.targets(home, b, body, e, 18.0)) {
                continue;
            }

            double d = e.distanceToSqr(body);
            boolean civil = e instanceof ResidentEntity && !GuardWork.isGuard(e, home);
            if (civil && (d > 81.0 || !body.hasLineOfSight(e))) {
                continue;
            }

            d *= e == body.getLastHurtByMob() ? 0.2 : (civil ? 6.0 : 1.0);
            if (d < bestDist) {
                bestDist = d;
                best = e;
            }
        }

        return best;
    }

    private void fight(ServerLevel level, Warrior w, ResidentEntity body, LivingEntity target) {
        body.getLookControl().setLookAt(target, 30.0F, 30.0F);
        if (body.distanceToSqr(target) > 5.0) {
            if (body.getNavigation().isDone() || level.getGameTime() % 12 < STEP) {
                body.getNavigation().moveTo(target, 1.25);
            }
        } else {
            body.getNavigation().stop();
            if (w.cooldown <= 0 && body.hasLineOfSight(target)) {
                body.swing(InteractionHand.MAIN_HAND);
                body.doHurtTarget(target);
                w.cooldown = 24;
            }
        }
    }

    // leva algumas pilhas do armazém; quem matar o guerreiro na volta recupera
    private void loot(ServerLevel level, VillageData.Village home, Battle b) {
        List<Container> chests = Storage.warehouse(level, home);
        int stacks = Config.WAR_STOLEN_STACKS.get();
        MutableComponent list = Component.empty();
        boolean any = false;
        List<int[]> filled = new ArrayList<>();
        for (int c = 0; c < chests.size(); c++) {
            for (int i = 0; i < chests.get(c).getContainerSize(); i++) {
                if (!chests.get(c).getItem(i).isEmpty()) {
                    filled.add(new int[]{c, i});
                }
            }
        }

        java.util.Collections.shuffle(filled, new java.util.Random(level.getRandom().nextLong()));
        for (int k = 0; k < Math.min(stacks, filled.size()); k++) {
            Container chest = chests.get(filled.get(k)[0]);
            ItemStack taken = chest.removeItem(filled.get(k)[1], 64);
            chest.setChanged();
            list.append(any ? ", " : "").append(taken.getCount() + "x ").append(taken.getHoverName());
            any = true;
            b.warriors.get(k % b.warriors.size()).loot.add(taken);
        }

        b.looted = true;
        VillageData.get(level.getServer()).setDirty();
        MutableComponent text = any ? Lang.tr("war.looted", b.name, home.name, list) : Lang.tr("war.looted_nothing", b.name, home.name);
        audience(level.getServer(), b.player, home).forEach(p -> p.sendSystemMessage(text.copy().withStyle(ChatFormatting.GOLD)));
    }

    private void bar(ServerLevel level, VillageData.Village home, Battle b) {
        if (b.bar == null) {
            b.bar = new ServerBossEvent(Component.empty(), BossEvent.BossBarColor.RED, BossEvent.BossBarOverlay.NOTCHED_10);
        }

        b.bar.setName(Lang.tr(b.retreat ? "war.bar_retreat" : "war.bar", b.name, b.warriors.size()));
        b.bar.setProgress(b.total == 0 ? 0.0F : Math.min(1.0F, b.warriors.size() / (float)b.total));
        for (ServerPlayer p : new ArrayList<>(b.bar.getPlayers())) {
            if (p.level() != level || !p.blockPosition().closerThan(home.center, 160)) {
                b.bar.removePlayer(p);
            }
        }

        level.players().stream().filter(p -> p.blockPosition().closerThan(home.center, 160)).forEach(b.bar::addPlayer);
    }

    // todos morreram ou foram embora
    private void end(MinecraftServer server, ServerLevel level, VillageData.Village city, VillageData.Village home, Battle b) {
        this.discard(level, b);
        if (b.player == null) {
            this.endBetween(server, city, home, b);
            return;
        }

        Reputation.Rel rel = Reputation.of(server, city, b.player);
        if (rel == null) {
            return;
        }

        rel.left = 0L;
        Reputation.Data.get(server).setDirty();
        Set<ServerPlayer> people = audience(server, b.player, home);
        if (b.looted && b.escaped > 0) {
            // a cidade conseguiu o que queria
            if (rel.war) {
                rel.theirs++;
                if (rel.theirs >= LOSSES) {
                    rel.score = -40;
                    finish(server, city, b.player, rel);
                    people.forEach(p -> p.sendSystemMessage(Lang.tr("war.lost", city.name, home.name).withStyle(ChatFormatting.GOLD)));
                } else {
                    people.forEach(p -> p.sendSystemMessage(Lang.tr("war.lost_battle", city.name, rel.theirs, LOSSES).withStyle(ChatFormatting.GOLD)));
                }
            } else {
                Reputation.change(server, city, b.player, 10);
            }
        } else if (b.escaped == 0 && !b.peace) {
            people.forEach(p -> {
                p.sendSystemMessage(Lang.tr("war.repelled", home.name, city.name).withStyle(ChatFormatting.GREEN));
                p.playNotifySound(SoundEvents.PLAYER_LEVELUP, SoundSource.PLAYERS, 1.0F, 1.0F);
            });
            if (rel.war) {
                score(server, city, b.player, 4);
            } else {
                // perdeu os guerreiros: fica com mais raiva ainda (pode virar guerra)
                Reputation.change(server, city, b.player, -10);
            }
        } else {
            people.forEach(p -> p.sendSystemMessage(Lang.tr("war.withdrew", city.name, home.name).withStyle(ChatFormatting.GRAY)));
        }
    }

    private void endBetween(MinecraftServer server, VillageData.Village city, VillageData.Village home, Battle b) {
        boolean won = b.looted && b.escaped > 0;
        if (!b.peace) {
            audience(server, null, home).forEach(p -> p.sendSystemMessage(
                (won ? Lang.tr("war.between_lost", city.name, home.name) : Lang.tr("war.repelled", home.name, city.name)).withStyle(won ? ChatFormatting.GOLD : ChatFormatting.GREEN)));
            Relations.battleEnded(server, city, home, won);
        }
    }

    private void discard(ServerLevel level, Battle b) {
        this.battles.remove(b.home);
        if (b.bar != null) {
            b.bar.removeAllPlayers();
        }

        if (level != null) {
            for (Warrior w : b.warriors) {
                Entity e = level.getEntity(w.body);
                if (e != null) {
                    e.discard();
                }
            }
        }
    }

    // eventos

    @SubscribeEvent(priority = EventPriority.HIGH)
    public void onDeath(LivingDeathEvent event) {
        if (!(event.getEntity().level() instanceof ServerLevel level)) {
            return;
        }

        if (event.getSource().getEntity() != null && isWarrior(event.getSource().getEntity())) {
            // conta as vítimas antes do VillageManager tirar o morador da lista
            for (Battle b : this.battles.values()) {
                VillageData.Village home = VillageData.get(level.getServer()).byId(b.home);
                VillageData.Resident r = home == null ? null : Reputation.resident(home, event.getEntity());
                if (r != null && r.job != Job.GUARDA) {
                    b.victims++;
                }
            }
        }

        if (!isWarrior(event.getEntity())) {
            return;
        }

        for (Battle b : this.battles.values()) {
            for (Warrior w : new ArrayList<>(b.warriors)) {
                if (w.body.equals(event.getEntity().getUUID())) {
                    w.loot.forEach(s -> Block.popResource(level, event.getEntity().blockPosition(), s));
                    b.warriors.remove(w);
                    if (b.player == null && event.getSource().getEntity() instanceof ServerPlayer hero) {
                        // o jogador lutou por uma das cidades: uma agradece, a outra não esquece
                        VillageData.Village home = VillageData.get(level.getServer()).byId(b.home);
                        VillageData.Village city = VillageData.get(level.getServer()).byId(b.city);
                        if (home != null && city != null) {
                            Reputation.change(level.getServer(), city, hero.getUUID(), -4, true);
                            Reputation.change(level.getServer(), home, hero.getUUID(), 5);
                        }
                    }

                    return;
                }
            }
        }
    }

    static boolean orphan(Entity e) {
        return isWarrior(e) && INSTANCE.battles.values().stream().noneMatch(b -> b.warriors.stream().anyMatch(w -> w.body.equals(e.getUUID())));
    }

    // guerreiro que ficou salvo num chunk e não está mais em batalha: não volta
    @SubscribeEvent
    public void onJoin(EntityJoinLevelEvent event) {
        if (!event.getLevel().isClientSide() && isWarrior(event.getEntity())
            && this.battles.values().stream().noneMatch(b -> b.warriors.stream().anyMatch(w -> w.body.equals(event.getEntity().getUUID())))) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public void onStopped(ServerStoppedEvent event) {
        this.battles.clear();
    }

    // op: /civilization war attack manda agora os guerreiros da cidade que mais odeia o jogador; stop desfaz o ataque
    @SubscribeEvent
    public void onCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("civilization").then(Commands.literal("war").requires(s -> s.hasPermission(2))
            .then(Commands.literal("attack").executes(c -> {
                ServerPlayer player = c.getSource().getPlayerOrException();
                VillageData.Village worst = null;
                int low = 1;
                for (VillageData.Village v : VillageData.get(player.server).villages) {
                    Reputation.Rel rel = v.auto ? Reputation.of(player.server, v, player.getUUID()) : null;
                    int s = rel == null ? 1 : (rel.war ? -1000 : rel.score);
                    if (s < low) {
                        low = s;
                        worst = v;
                    }
                }

                VillageData.Village home = home(player.server, player.getUUID(), worst);
                if (worst == null || home == null || this.battles.containsKey(home.id)) {
                    c.getSource().sendFailure(Lang.tr(home == null ? "war.need_village" : (worst == null ? "war.no_enemy" : "war.already")));
                    return 0;
                }

                this.start(player.server, worst, player.getUUID(), home);
                return 1;
            }))
            .then(Commands.literal("stop").executes(c -> {
                int n = this.battles.size();
                for (Battle b : new ArrayList<>(this.battles.values())) {
                    VillageData.Village home = VillageData.get(c.getSource().getServer()).byId(b.home);
                    this.discard(home == null ? null : c.getSource().getServer().getLevel(home.dimension), b);
                }

                return n;
            }))));
    }
}
