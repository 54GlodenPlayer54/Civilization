package com.civilization;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Ladrões: de tempos em tempos, à noite, um grupo pequeno entra escondido numa vila de jogador (com alguém da vila
 * por perto). Vão até o armazém, roubam algumas pilhas e fogem pela borda da cidade. No caminho atacam moradores
 * que estejam sozinhos (sem guarda nem jogador perto). Qualquer jogador, mesmo de fora, pode derrotar um deles e ficar com
 * o saque (0.40.0). Quem perde a luta pra um guarda ou jogador da vila se rende
 * e vai pra uma cela do Quartel (ver Prison); sem cela livre, luta até morrer.
 *
 * O corpo é o mesmo dos moradores (ResidentEntity). Os ladrões não são salvos: se o mundo fechar, somem.
 */
final class Thieves {
    static final Thieves INSTANCE = new Thieves();
    static final String TAG = "civilization_ladrao";
    private static final int STEP = 4;
    // desiste e foge depois de 5 minutos
    private static final long GIVE_UP = 20L * 60L * 5L;
    // quanto tempo corre com o saque até sumir
    private static final long CHASE = 20L * 90L;
    // vira alvo de guarda quem estiver a até 10 blocos de um morador vendo
    private static final double SEEN = 10.0;

    enum State { SNEAK, KILL, STEAL, FLEE, ARRESTED }

    static final class Thief {
        UUID body;
        UUID village;
        String name;
        boolean female;
        State state = State.SNEAK;
        BlockPos exit;
        long since;
        long stateSince;
        UUID victim;
        // cidade de NPC inimiga que mandou o ladrão, ou null
        UUID sender;
        // assaltante de caravana: a presa é o caravaneiro
        boolean ambush;
        // mata no máximo um morador por roubo
        int kills;
        int cooldown;
        boolean seen;
        final List<ItemStack> loot = new ArrayList<>();
        // fuga: onde estava, há quanto tempo não sai do lugar e até quando procura a porta
        BlockPos last;
        int stuck;
        int doorway;
        // jogadores de fora já avisados de que ele carrega um saque
        final java.util.Set<UUID> told = new java.util.HashSet<>();
        // preso: cela para onde vai e o guarda que leva (id fixo do morador, pode ser null)
        UUID captor;
    }

    private final Map<UUID, Thief> active = new HashMap<>();

    private Thieves() {
    }

    static boolean isThief(Entity e) {
        return e.getPersistentData().contains(TAG);
    }

    // ladrão desta vila que ainda não se rendeu (os guardas atacam)
    static boolean hostile(Entity e, VillageData.Village village) {
        Thief t = INSTANCE.active.get(e.getUUID());
        return t != null && t.village.equals(village.id) && t.state != State.ARRESTED;
    }

    // Ladrão solto (de qualquer vila): qualquer jogador pode atacar. Preso, não
    static boolean free(Entity e) {
        Thief t = INSTANCE.active.get(e.getUUID());
        return t != null && t.state != State.ARRESTED;
    }

    // ladrão desta vila que está à vista: atacando, roubando, fugindo ou visto por um morador
    static boolean exposed(Entity e, VillageData.Village village) {
        Thief t = INSTANCE.active.get(e.getUUID());
        return t != null && t.village.equals(village.id) && t.state != State.ARRESTED && (t.seen || t.state != State.SNEAK);
    }

    static int count(VillageData.Village village) {
        int n = 0;
        for (Thief t : INSTANCE.active.values()) {
            if (t.village.equals(village.id) && t.state != State.ARRESTED) {
                n++;
            }
        }
        return n;
    }

    // agenda

    @SubscribeEvent
    public void onServerTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (server.getTickCount() % STEP != 1) {
            return;
        }

        Civilization.guard("thieves", () -> {
            VillageData data = VillageData.get(server);
            if (server.getTickCount() % 20 == 1) {
                for (VillageData.Village village : data.villages) {
                    this.schedule(server, data, village);
                }
            }

            for (Thief t : new ArrayList<>(this.active.values())) {
                this.update(server, data, t);
            }
        });
    }

    private void schedule(MinecraftServer server, VillageData data, VillageData.Village village) {
        ServerLevel level = server.getLevel(village.dimension);
        if (level == null || village.auto || !Config.THIEVES.get() || village.warehouse == null
            || level.getDifficulty() == net.minecraft.world.Difficulty.PEACEFUL
            || village.residents.size() < Config.THIEF_MIN_RESIDENTS.get() || !level.isPositionEntityTicking(village.center)
            || count(village) > 0 || Invasions.INSTANCE.active(village) || !someoneNear(server, level, village)) {
            return;
        }

        long now = level.getGameTime();
        if (village.prison.thievesAt <= 0) {
            village.prison.thievesAt = now + delay(level.getRandom());
            data.setDirty();
            return;
        }

        if (now >= village.prison.thievesAt && night(level)) {
            // cidades que odeiam o dono mandam ladrões mais vezes
            long next = delay(level.getRandom());
            village.prison.thievesAt = now + (rival(server, village) == null ? next : next * 2 / 3);
            data.setDirty();
            this.start(level, village, false);
        }
    }

    private static long delay(RandomSource random) {
        int min = Config.THIEF_MIN_MINUTES.get();
        int max = Math.max(min, Config.THIEF_MAX_MINUTES.get());
        return 20L * 60L * (min + random.nextInt(max - min + 1));
    }

    private static boolean night(ServerLevel level) {
        long t = level.getDayTime() % 24000L;
        return t >= 13000L && t < 22500L;
    }

    private static boolean someoneNear(MinecraftServer server, ServerLevel level, VillageData.Village village) {
        for (ServerPlayer p : level.players()) {
            if (!p.isSpectator() && p.blockPosition().closerThan(village.center, 160) && CityProtection.belongs(p, village)) {
                return true;
            }
        }
        return false;
    }

    // Começa um roubo (agenda ou comando de op). Devolve quantos ladrões entraram
    int start(ServerLevel level, VillageData.Village village, boolean forced) {
        RandomSource random = level.getRandom();
        int n = Math.min(3, 1 + village.residents.size() / 8);
        double side = random.nextDouble() * Math.PI * 2.0;
        BlockPos gate = Entrances.gate(level, village, true);
        VillageData.Village rival = rival(level.getServer(), village);
        UUID sender = rival != null && random.nextInt(100) < 70 ? rival.id : null;
        int made = 0;
        for (int i = 0; i < n; i++) {
            BlockPos at = gate != null && random.nextBoolean() ? gate : spot(level, village, side + (random.nextDouble() - 0.5) * 0.6);
            if (at == null) {
                continue;
            }
            Thief t = this.spawn(level, village, at);
            if (t != null) {
                t.sender = sender;
                made++;
            }
        }
        return made;
    }

    // a cidade de NPC que está de mal com o dono da vila e pode mandar ladrões: a que mais o odeia
    private static VillageData.Village rival(MinecraftServer server, VillageData.Village village) {
        VillageData.Village worst = null;
        int low = Reputation.DISLIKED;
        for (VillageData.Village v : VillageData.get(server).villages) {
            Reputation.Rel rel = v.auto && v.dimension == village.dimension ? Reputation.of(server, v, village.owner) : null;
            if (rel != null && rel.score <= low && !v.residents.isEmpty()) {
                low = rel.score;
                worst = v;
            }
        }
        return worst;
    }

    // Dois salteadores atacam um caravaneiro perto da vila (ver Caravans). Devolve quantos vieram
    int ambush(ServerLevel level, VillageData.Village village, ResidentEntity prey) {
        int made = 0;
        for (int i = 0; i < 2; i++) {
            BlockPos at = Spots.find(level, village, prey.blockPosition(), 7, 14, new java.util.Random(level.getRandom().nextLong()), false);
            Thief t = at == null ? null : this.spawn(level, village, at);
            if (t != null) {
                t.ambush = true;
                t.seen = true;
                t.victim = prey.getUUID();
                t.state = State.KILL;
                if (level.getEntity(t.body) instanceof ResidentEntity body) {
                    body.setLook(ResidentEntity.skinKey(t.name, t.female), Looks.foe(level, Looks.BANDIT, t.female));
                    body.setCustomName(Lang.tr("thief.bandit", t.name).withStyle(ChatFormatting.RED));
                }
                made++;
            }
        }
        return made;
    }

    // o salteador pegou a carga da caravana e foge com ela
    boolean plunder(ServerLevel level, Entity killer, List<ItemStack> cargo) {
        Thief t = this.active.get(killer.getUUID());
        if (t == null || t.state == State.ARRESTED) {
            return false;
        }
        t.loot.addAll(cargo);
        t.kills++;
        t.victim = null;
        this.set(t, State.FLEE, level.getGameTime());
        return true;
    }

    private static BlockPos spot(ServerLevel level, VillageData.Village village, double angle) {
        int radius = Math.max(20, (int)(Config.CITY_RADIUS.get() * 0.6));
        RandomSource random = level.getRandom();
        for (int tries = 0; tries < 14; tries++) {
            int r = Math.max(10, radius - tries * 3);
            double a = angle + (random.nextDouble() - 0.5) * 0.5 * (1 + tries / 4);
            int x = village.center.getX() + (int)Math.round(Math.cos(a) * r);
            int z = village.center.getZ() + (int)Math.round(Math.sin(a) * r);
            if (!level.isPositionEntityTicking(new BlockPos(x, village.center.getY(), z))) {
                continue;
            }
            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            BlockPos pos = new BlockPos(x, y, z);
            if (Math.abs(y - village.center.getY()) > 24 || !level.getFluidState(pos.below()).isEmpty() || !level.getBlockState(pos.below()).isSolid()) {
                continue;
            }
            if (village.buildings.stream().anyMatch(b -> x >= b.min().getX() - 1 && x <= b.max().getX() + 1 && z >= b.min().getZ() - 1 && z <= b.max().getZ() + 1)) {
                continue;
            }
            if (level.noCollision(EntityType.ZOMBIE.getSpawnAABB(x + 0.5, y, z + 0.5))) {
                return pos;
            }
        }
        return null;
    }

    private Thief spawn(ServerLevel level, VillageData.Village village, BlockPos at) {
        ResidentEntity body = Registry.RESIDENT.get().create(level);
        if (body == null) {
            return null;
        }

        // nome de verdade, que nenhum outro ladrão solto ou preso aqui esteja usando
        java.util.Random random = new java.util.Random(level.getRandom().nextLong());
        boolean woman = random.nextInt(Looks.count(Looks.THIEF, false) + Looks.count(Looks.THIEF, true)) < Looks.count(Looks.THIEF, true);
        VillageData.Resident who = VillageManager.makeResident(random, village, woman);
        for (int tries = 0; tries < 10 && this.nameTaken(village, who.fullName()); tries++) {
            who = VillageManager.makeResident(random, village, woman);
        }
        Thief t = new Thief();
        t.body = body.getUUID();
        t.village = village.id;
        t.name = who.fullName();
        t.female = who.female;
        t.exit = at;
        t.since = level.getGameTime();
        t.stateSince = t.since;
        body.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, level.getRandom().nextFloat() * 360.0F, 0.0F);
        body.setCustomName(Names.show(t.name).withStyle(ChatFormatting.DARK_GRAY));
        body.setLook(ResidentEntity.skinKey(t.name, t.female), Looks.foe(level, Looks.THIEF, t.female));
        body.getPersistentData().putString(TAG, village.id.toString());
        for (EquipmentSlot slot : EquipmentSlot.values()) {
            body.setDropChance(slot, 0.0F);
        }
        // a proteção da roupa de couro, sem esconder a skin
        ResidentEntity.armor(body, 5.0);
        body.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(level.getRandom().nextInt(3) == 0 ? Items.IRON_SWORD : Items.STONE_SWORD));
        var dmg = body.getAttribute(Attributes.ATTACK_DAMAGE);
        if (dmg != null) {
            dmg.setBaseValue(2.0);
        }
        Walking.calm(body, Walking.PERSON_SPEED * 1.05);
        this.active.put(t.body, t);
        if (!level.addFreshEntity(body)) {
            this.active.remove(t.body);
            return null;
        }
        return t;
    }

    private boolean nameTaken(VillageData.Village village, String name) {
        return this.active.values().stream().anyMatch(t -> t.name.equals(name)) || village.prison.list.stream().anyMatch(p -> p.name.equals(name));
    }

    // cada ladrão

    private void update(MinecraftServer server, VillageData data, Thief t) {
        VillageData.Village village = data.villages.stream().filter(v -> v.id.equals(t.village)).findFirst().orElse(null);
        ServerLevel level = village == null ? null : server.getLevel(village.dimension);
        Entity e = level == null ? null : level.getEntity(t.body);
        if (village == null || !(e instanceof ResidentEntity body) || !body.isAlive()) {
            if (e != null && village == null) {
                e.discard();
            }
            if (level == null || e == null) {
                this.active.remove(t.body);
                if (village != null && t.state == State.FLEE) {
                    // correu para longe, onde não há ninguém
                    this.gone(server, village, t);
                }
            }
            return;
        }

        long now = level.getGameTime();
        if (t.cooldown > 0) {
            t.cooldown -= STEP;
        }

        if (t.state == State.ARRESTED) {
            this.toCell(level, village, t, body);
            return;
        }

        if (!t.seen && now % 20 < STEP) {
            this.watch(level, village, t, body);
        }

        // apanhou de alguém: revida (se não estiver fugindo com o saque)
        LivingEntity attacker = body.getLastHurtByMob();
        if (attacker != null && attacker.isAlive() && body.tickCount - body.getLastHurtByMobTimestamp() < 60
            && attacker.distanceToSqr(body) < 64.0 && t.state != State.FLEE) {
            this.fight(level, t, body, attacker);
            if (body.getHealth() < body.getMaxHealth() * 0.45F) {
                this.flee(level, village, t, now);
            }
            return;
        }

        if (now - t.since > GIVE_UP && t.state != State.FLEE) {
            this.flee(level, village, t, now);
        }

        switch (t.state) {
            case SNEAK -> {
                body.setShiftKeyDown(true);
                if (now % 20 < STEP && t.kills == 0) {
                    LivingEntity victim = this.lonely(level, village, body);
                    if (victim != null) {
                        t.victim = victim.getUUID();
                        this.set(t, State.KILL, now);
                        return;
                    }
                }
                BlockPos goal = village.warehouse;
                if (goal == null) {
                    // o armazém foi tirado no meio do roubo
                    this.set(t, State.FLEE, now);
                    return;
                }
                if (body.blockPosition().closerThan(goal, 3.5)) {
                    this.set(t, State.STEAL, now);
                    body.getNavigation().stop();
                } else if (body.getNavigation().isDone() || now % 40 < STEP) {
                    body.getNavigation().moveTo(goal.getX() + 0.5, goal.getY(), goal.getZ() + 0.5, 0.9);
                }
            }
            case KILL -> {
                body.setShiftKeyDown(false);
                Entity v = t.victim == null ? null : level.getEntity(t.victim);
                if (!(v instanceof ResidentEntity victim) || !victim.isAlive() || now - t.stateSince > 20L * 40L) {
                    if (v instanceof ResidentEntity dead && !dead.isAlive()) {
                        t.kills++;
                        VillageManager.tellAll(server, village, Lang.tr("thief.killed", t.name, dead.getName()), ChatFormatting.DARK_RED);
                    }
                    t.victim = null;
                    // salteador de caravana não entra na vila
                    this.set(t, t.loot.isEmpty() && !t.ambush ? State.SNEAK : State.FLEE, now);
                    return;
                }
                this.fight(level, t, body, victim);
            }
            case STEAL -> {
                body.setShiftKeyDown(true);
                body.getNavigation().stop();
                if (now - t.stateSince >= 40) {
                    this.steal(level, village, t);
                    this.flee(level, village, t, now);
                }
            }
            case FLEE -> {
                body.setShiftKeyDown(false);
                int radius = Config.CITY_RADIUS.get();
                if (!t.loot.isEmpty()) {
                    this.hunted(level, village, t, body);
                }
                // com saque ele corre bem além da cidade: dá tempo de alguém de fora alcançar
                boolean carrying = !t.loot.isEmpty() && now - t.stateSince < CHASE;
                // na beirada do que o servidor simula ele pararia no lugar: ali não há ninguém, então escapou
                boolean edge = !body.blockPosition().closerThan(village.center, radius * 0.5) && !level.isPositionEntityTicking(this.outside(village, t, body));
                if (edge || now - t.stateSince > CHASE * 2L || !body.blockPosition().closerThan(village.center, radius + (carrying ? 70 : 6)) || !carrying && body.blockPosition().closerThan(t.exit, 2.0)
                    && !body.blockPosition().closerThan(village.center, radius * 0.5)) {
                    this.escape(server, level, village, t, body);
                } else if (this.trapped(level, village, t, body)) {
                    // achando a saída de um prédio
                } else if (body.getNavigation().isDone() || now % 40 < STEP) {
                    BlockPos out = this.outside(village, t, body);
                    body.getNavigation().moveTo(out.getX() + 0.5, out.getY(), out.getZ() + 0.5, 1.3);
                }
            }
            default -> {
            }
        }
    }

    private void set(Thief t, State state, long now) {
        t.state = state;
        t.stateSince = now;
    }

    private void flee(ServerLevel level, VillageData.Village village, Thief t, long now) {
        if (t.state != State.FLEE) {
            this.set(t, State.FLEE, now);
        }
    }

    /**
     * Preso dentro de um prédio (o caminho reto pra fora da cidade dá numa parede): vai pro lado de fora dele abrindo as
     * portas; se nem assim sair em 10 segundos, tenta outro lado.
     */
    private boolean trapped(ServerLevel level, VillageData.Village village, Thief t, ResidentEntity body) {
        BlockPos at = body.blockPosition();
        if (t.last == null || !t.last.closerThan(at, 2.0)) {
            t.last = at;
            t.stuck = 0;
        } else {
            t.stuck += STEP;
        }

        if (t.doorway > 0) {
            t.doorway -= STEP;
            if (t.stuck > 200) {
                // este lado não deu: solta e tenta outro
                t.doorway = 0;
                t.stuck = 0;
                Walking.stop(body);
            } else if (t.doorway <= 0 || !Walking.walking(body) && t.stuck < 40) {
                t.doorway = 0;
                Walking.stop(body);
            }

            return t.doorway > 0;
        } else if (t.stuck >= 40) {
            BlockPos out = Spots.find(level, village, at, 6, 16, new java.util.Random(level.getRandom().nextLong()), true);
            if (out != null) {
                body.getNavigation().stop();
                Walking.go(body, out, null);
                t.doorway = 300;
                return true;
            }
        }

        return false;
    }

    // fora da cidade, na direção de onde veio (ou do lado oposto à City Hall)
    private BlockPos outside(VillageData.Village village, Thief t, ResidentEntity body) {
        double dx = body.getX() - village.center.getX();
        double dz = body.getZ() - village.center.getZ();
        double len = Math.max(1.0, Math.sqrt(dx * dx + dz * dz));
        int r = Config.CITY_RADIUS.get() + (t.loot.isEmpty() ? 12 : 76);
        int step = Math.min(24, (int)(r - len) + 2);
        return BlockPos.containing(body.getX() + dx / len * step, body.getY(), body.getZ() + dz / len * step);
    }

    // morador sozinho perto do ladrão: sem guarda a 20 blocos e sem jogador a 16
    private LivingEntity lonely(ServerLevel level, VillageData.Village village, ResidentEntity thief) {
        for (VillageData.Resident r : village.residents) {
            if (r.job == Job.GUARDA || Prison.jailed(village, r) || !(VillageManager.entity(level, r.entityId) instanceof ResidentEntity body)
                || body.distanceToSqr(thief) > 100.0) {
                continue;
            }
            boolean safe = false;
            for (VillageData.Resident g : village.residents) {
                if (g.job == Job.GUARDA && VillageManager.entity(level, g.entityId) instanceof ResidentEntity gb && gb.distanceToSqr(body) < 400.0) {
                    safe = true;
                    break;
                }
            }
            for (ServerPlayer p : level.players()) {
                if (!p.isSpectator() && p.distanceToSqr(body) < 256.0) {
                    safe = true;
                    break;
                }
            }
            if (!safe) {
                return body;
            }
        }
        return null;
    }

    // um morador que vê o ladrão de perto grita: os guardas passam a ver o ladrão
    private void watch(ServerLevel level, VillageData.Village village, Thief t, ResidentEntity thief) {
        for (VillageData.Resident r : village.residents) {
            if (VillageManager.entity(level, r.entityId) instanceof ResidentEntity body && body.distanceToSqr(thief) < SEEN * SEEN
                && body.hasLineOfSight(thief)) {
                t.seen = true;
                thief.setCustomName(Lang.tr("thief.name", t.name).withStyle(ChatFormatting.RED));
                VillageManager.tellAll(level.getServer(), village, Lang.tr("thief.spotted", body.getName(), t.name, village.name), ChatFormatting.RED);
                return;
            }
        }
    }

    private void fight(ServerLevel level, Thief t, ResidentEntity body, LivingEntity target) {
        body.setShiftKeyDown(false);
        body.getLookControl().setLookAt(target, 30.0F, 30.0F);
        if (body.distanceToSqr(target) > 4.0) {
            if (body.getNavigation().isDone() || level.getGameTime() % 12 < STEP) {
                body.getNavigation().moveTo(target, 1.25);
            }
        } else {
            body.getNavigation().stop();
            if (t.cooldown <= 0 && body.hasLineOfSight(target)) {
                body.swing(InteractionHand.MAIN_HAND);
                body.doHurtTarget(target);
                t.cooldown = 20;
            }
        }
    }

    // pega até 3 pilhas do armazém, as mais valiosas primeiro
    private void steal(ServerLevel level, VillageData.Village village, Thief t) {
        List<Container> chests = Storage.warehouse(level, village);
        int stacks = 3;
        for (int pass = 0; pass < 2 && stacks > 0; pass++) {
            for (Container c : chests) {
                for (int i = 0; i < c.getContainerSize() && stacks > 0; i++) {
                    ItemStack st = c.getItem(i);
                    if (st.isEmpty() || pass == 0 && !valuable(st)) {
                        continue;
                    }
                    // leva no máximo meia pilha de cada vez
                    t.loot.add(c.removeItem(i, Math.max(1, Math.min(st.getCount(), st.getMaxStackSize() / 2))));
                    c.setChanged();
                    stacks--;
                }
            }
        }
        if (!t.loot.isEmpty()) {
            VillageManager.tellAll(level.getServer(), village, Lang.tr("thief.stole", t.name, village.name, lootText(t.loot)), ChatFormatting.RED);
        }
    }

    private static VillageData data(MinecraftServer server) {
        return VillageData.get(server);
    }

    private static boolean valuable(ItemStack st) {
        return st.is(Items.EMERALD) || st.is(Items.DIAMOND) || st.is(Items.GOLD_INGOT) || st.is(Items.IRON_INGOT)
            || st.is(net.neoforged.neoforge.common.Tags.Items.INGOTS) || st.is(net.neoforged.neoforge.common.Tags.Items.GEMS)
            || st.has(net.minecraft.core.component.DataComponents.FOOD);
    }

    private static MutableComponent lootText(List<ItemStack> loot) {
        MutableComponent out = Component.empty();
        for (int i = 0; i < loot.size(); i++) {
            if (i > 0) {
                out.append(", ");
            }
            out.append(loot.get(i).getCount() + "x ").append(loot.get(i).getHoverName());
        }
        return out;
    }

    private void escape(MinecraftServer server, ServerLevel level, VillageData.Village village, Thief t, ResidentEntity body) {
        this.active.remove(t.body);
        level.sendParticles(ParticleTypes.POOF, body.getX(), body.getY() + 1.0, body.getZ(), 10, 0.3, 0.5, 0.3, 0.02);
        body.discard();
        this.gone(server, village, t);
    }

    // fugindo com o saque ele brilha, e quem não é da vila e está por perto fica sabendo que pode tomar dele
    private void hunted(ServerLevel level, VillageData.Village village, Thief t, ResidentEntity body) {
        body.setGlowingTag(true);
        for (ServerPlayer p : level.players()) {
            if (!p.isSpectator() && !CityProtection.belongs(p, village) && p.distanceToSqr(body) < 96.0 * 96.0 && t.told.add(p.getUUID())) {
                p.sendSystemMessage(Lang.tr("thief.hunt", t.name, village.name, lootText(t.loot)).withStyle(ChatFormatting.GOLD));
            }
        }
    }

    // escapou de vez
    private void gone(MinecraftServer server, VillageData.Village village, Thief t) {
        if (!t.loot.isEmpty()) {
            VillageManager.tellAll(server, village, Lang.tr("thief.escaped", t.name, lootText(t.loot)), ChatFormatting.GOLD);
            VillageData.Village sender = t.sender == null ? null : data(server).byId(t.sender);
            if (sender != null) {
                // o saque aparece no armazém de quem mandou
                t.loot.forEach(s -> Storage.insert(sender.storage, s));
                VillageManager.tellAll(server, village, Lang.tr("thief.trail", t.name, sender.name), ChatFormatting.GOLD);
            }
        }
    }

    // rendição e cela

    /**
     * Guarda ou jogador da vila deixa o ladrão com pouca vida: ele se rende e vai pra uma cela livre, devolvendo o
     * que roubou. Sem cela, o golpe segue normalmente.
     */
    @SubscribeEvent(priority = EventPriority.LOW)
    public void onDamage(LivingIncomingDamageEvent event) {
        if (event.isCanceled() || !(event.getEntity() instanceof ResidentEntity body) || !(body.level() instanceof ServerLevel level)) {
            return;
        }

        Thief t = this.active.get(body.getUUID());
        if (t == null) {
            return;
        }
        if (t.state == State.ARRESTED) {
            event.setCanceled(true);
            return;
        }

        VillageData data = VillageData.get(level.getServer());
        VillageData.Village village = data.villages.stream().filter(v -> v.id.equals(t.village)).findFirst().orElse(null);
        if (village == null || body.getHealth() - event.getAmount() > body.getMaxHealth() * 0.3F) {
            return;
        }

        Entity src = event.getSource().getEntity();
        VillageData.Resident captor = null;
        boolean ours = false;
        if (src instanceof ResidentEntity guard) {
            for (VillageData.Resident r : village.residents) {
                if (r.job == Job.GUARDA && guard.getUUID().equals(r.entityId)) {
                    captor = r;
                    ours = true;
                }
            }
        } else if (src instanceof ServerPlayer player) {
            ours = CityProtection.belongs(player, village);
        }

        if (!ours || !Prison.hasFreeCell(level, village)) {
            return;
        }

        event.setCanceled(true);
        body.setHealth(Math.max(2.0F, body.getHealth()));
        t.state = State.ARRESTED;
        t.captor = captor == null ? null : captor.id;
        body.setShiftKeyDown(false);
        body.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
        body.setCustomName(Lang.tr("prison.name", t.name).withStyle(ChatFormatting.GRAY));
        // devolve o saque
        List<Container> chests = Storage.warehouse(level, village);
        for (ItemStack st : t.loot) {
            if (chests.isEmpty()) {
                net.minecraft.world.level.block.Block.popResource(level, body.blockPosition(), st);
            } else {
                Storage.insert(chests, st);
                if (!st.isEmpty()) {
                    net.minecraft.world.level.block.Block.popResource(level, body.blockPosition(), st);
                }
            }
        }
        boolean hadLoot = !t.loot.isEmpty();
        t.loot.clear();
        for (VillageData.Resident r : village.residents) {
            if (body.getUUID().equals(r.guardTarget)) {
                r.guardTarget = null;
                r.alerted = false;
            }
        }
        Component who = captor != null ? Names.show(captor.fullName()) : src.getName();
        VillageManager.tellAll(level.getServer(), village, Lang.tr(hadLoot ? "thief.caught_loot" : "thief.caught", who, t.name), ChatFormatting.GREEN);
    }

    // preso: anda até o Quartel (o guarda que pegou vai junto) e entra na cela
    private void toCell(ServerLevel level, VillageData.Village village, Thief t, ResidentEntity body) {
        List<BlockPos> cells = Prison.cells(level, village);
        BlockPos pivot = village.works.get(Job.GUARDA);
        if (cells.isEmpty() || pivot == null) {
            return;
        }

        long now = level.getGameTime();
        BlockPos goal = pivot;
        boolean near = body.blockPosition().closerThan(goal, 4.0);
        boolean late = now - t.stateSince > 20L * 90L;
        if (near || late) {
            this.active.remove(t.body);
            if (!Prison.jailThief(level, village, t.name, t.female, body)) {
                // a cela encheu no caminho: é expulso
                level.sendParticles(ParticleTypes.POOF, body.getX(), body.getY() + 1.0, body.getZ(), 10, 0.3, 0.5, 0.3, 0.02);
                body.discard();
            } else {
                VillageManager.tellAll(level.getServer(), village, Lang.tr("thief.jailed", t.name, Config.PRISON_DAYS.get()), ChatFormatting.GREEN);
                VillageData.Village sender = t.sender == null ? null : data(level.getServer()).byId(t.sender);
                Reputation.Rel rel = sender == null ? null : Reputation.of(level.getServer(), sender, village.owner);
                if (rel != null) {
                    // confessou: com a prova, a cidade aceita a paz pela metade do preço
                    rel.proof = true;
                    Reputation.Data.get(level.getServer()).setDirty();
                    Relations.news(level.getServer(), "confession", false, List.of(sender.id), t.name, sender.name, village.name);
                    VillageManager.tellAll(level.getServer(), village, Lang.tr("thief.confessed", t.name, sender.name), ChatFormatting.GOLD);
                }
            }
            return;
        }

        if (body.getNavigation().isDone() || now % 40 < STEP) {
            body.getNavigation().moveTo(goal.getX() + 0.5, goal.getY(), goal.getZ() + 0.5, 1.15);
        }

        if (t.captor != null) {
            for (VillageData.Resident r : village.residents) {
                if (r.id.equals(t.captor) && r.guardTarget == null && r.escortOf == null) {
                    // o guarda acompanha o preso
                    r.guardPost = body.blockPosition();
                    r.guardPostUntil = now + 40L;
                    r.zoneSpot = r.guardPost;
                }
            }
        }
    }

    @SubscribeEvent
    public void onDeath(LivingDeathEvent event) {
        Thief t = this.active.remove(event.getEntity().getUUID());
        if (t == null || !(event.getEntity().level() instanceof ServerLevel level)) {
            return;
        }
        for (ItemStack st : t.loot) {
            net.minecraft.world.level.block.Block.popResource(level, event.getEntity().blockPosition(), st);
        }
        VillageData.Village village = VillageData.get(level.getServer()).villages.stream().filter(v -> v.id.equals(t.village)).findFirst().orElse(null);
        if (village != null && !t.loot.isEmpty() && event.getSource().getEntity() instanceof ServerPlayer hunter && !CityProtection.belongs(hunter, village)) {
            // alguém de fora derrotou o ladrão: o saque é de quem pegar
            VillageManager.tellAll(level.getServer(), village, Lang.tr("thief.hunted_by", hunter.getDisplayName(), t.name, village.name), ChatFormatting.GOLD);
            hunter.sendSystemMessage(Lang.tr("thief.hunt_won", t.name, village.name, lootText(t.loot)).withStyle(ChatFormatting.GREEN));
        } else if (village != null) {
            VillageManager.tellAll(level.getServer(), village, Lang.tr("thief.dead", t.name, t.loot.isEmpty() ? Component.empty() : Lang.tr("thief.dead_loot")), ChatFormatting.GOLD);
        }
    }

    static boolean orphan(Entity e) {
        return isThief(e) && !e.getPersistentData().contains(Prison.TAG) && !INSTANCE.active.containsKey(e.getUUID());
    }

    // ladrão que não está mais na lista (mundo recarregado): não volta
    @SubscribeEvent
    public void onJoin(EntityJoinLevelEvent event) {
        if (!event.getLevel().isClientSide() && event.getEntity().getPersistentData().contains(TAG)
            && !event.getEntity().getPersistentData().contains(Prison.TAG) && !this.active.containsKey(event.getEntity().getUUID())) {
            event.setCanceled(true);
        }
    }

    // op: /civilization thieves faz um grupo de ladrões entrar na cidade mais perto agora
    @SubscribeEvent
    public void onCommands(net.neoforged.neoforge.event.RegisterCommandsEvent event) {
        event.getDispatcher().register(
            net.minecraft.commands.Commands.literal("civilization").then(
                net.minecraft.commands.Commands.literal("thieves")
                    .requires(s -> s.hasPermission(2))
                    .executes(c -> {
                        BlockPos at = BlockPos.containing(c.getSource().getPosition());
                        VillageData.Village v = VillageData.get(c.getSource().getServer()).near(c.getSource().getLevel(), at, 96);
                        int n = v == null ? 0 : this.start(c.getSource().getLevel(), v, true);
                        if (n == 0) {
                            c.getSource().sendFailure(Lang.tr(v == null ? "msg.merchant_no_city" : "thief.no_spot"));
                            return 0;
                        }
                        c.getSource().sendSuccess(() -> Lang.tr("thief.forced", n), true);
                        return n;
                    })
            )
        );
    }
}
