package com.civilization;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Guardas da cidade.
 *
 * Ronda (a cada segundo, pelo VillageLife): circuito pela borda da cidade, casas e locais de trabalho.
 * Escolta (Village.escort): os guardas (menos um, se houver 2 ou mais) seguem o líder e o protegem.
 * Combate (a cada 4 ticks, aqui): atacam monstros perto deles dentro da cidade, os invasores da invasão da
 * cidade (em qualquer ponto da cidade) e jogadores marcados como inimigos (ver CityProtection.enemy).
 *
 * O Quartel tem 1 guarda por nível: o primeiro é contratado como nas outras profissões e os outros são
 * recrutados entre os moradores sem emprego.
 */
final class GuardWork {
    static final GuardWork INSTANCE = new GuardWork();
    private static final int STEP = 4;
    private static final double SIGHT = 16.0;
    private static final double REACH_SQR = 6.0;

    private GuardWork() {
    }

    // patrulha e recrutamento

    /**
     * Um segundo de trabalho do guarda que não está lutando nem escoltando: faz a ronda da cidade, passando em
     * ordem (em volta da prefeitura) pela borda da cidade, casas, locais de trabalho e armazém. Na invasão,
     * fica perto das casas onde os moradores se escondem.
     */
    static void patrol(ServerLevel level, VillageData.Village village, VillageData.Resident res, Mob mob) {
        wearArmor(res);
        if (res.guardTarget != null || res.escortOf != null) {
            return;
        }

        long now = level.getGameTime();
        if (res.guardPost == null || now >= res.guardPostUntil) {
            boolean invaded = Invasions.INSTANCE.active(village);
            List<BlockPos> route = route(village, invaded);
            Random random = new Random(level.getRandom().nextLong());
            if (res.patrolIndex < 0) {
                // cada guarda começa a ronda num ponto diferente
                res.patrolIndex = random.nextInt(route.size());
            }

            BlockPos spot = null;
            for (int tries = 0; tries < 3 && spot == null; tries++) {
                res.patrolIndex = (res.patrolIndex + 1) % route.size();
                spot = Spots.find(level, village, route.get(res.patrolIndex), 1, 6, random, false);
            }

            if (spot != null) {
                res.guardPost = spot;
            } else if (res.guardPost == null) {
                res.guardPost = village.center;
            }

            res.guardPostUntil = now + 20L * (invaded ? 12 + random.nextInt(8) : 5 + random.nextInt(6));
        }

        res.zoneSpot = res.guardPost;
    }

    // pontos da ronda em volta da prefeitura (ordenados pelo ângulo, para fazer um circuito)
    private static List<BlockPos> route(VillageData.Village village, boolean invaded) {
        List<BlockPos> points = new ArrayList<>();
        BlockPos c = village.center;
        if (invaded) {
            // invasão: protege as casas (os moradores se escondem nelas)
            for (VillageData.Resident r : village.residents) {
                if (r.job != Job.GUARDA && r.home != null && !points.contains(r.home)) {
                    points.add(r.home);
                }
            }
        } else {
            points.addAll(village.works.values());
            village.houses.forEach(h -> points.add(h.pos));
            if (village.warehouse != null) {
                points.add(village.warehouse);
            }

            // borda da cidade: 8 pontos num círculo em volta da prefeitura
            int ring = Math.max(16, Math.min(40, Config.CITY_RADIUS.get() / 2));
            for (int i = 0; i < 8; i++) {
                double a = Math.PI * 2 * i / 8;
                points.add(c.offset((int)Math.round(Math.cos(a) * ring), 0, (int)Math.round(Math.sin(a) * ring)));
            }
        }

        if (points.isEmpty()) {
            points.add(c);
        }

        points.sort(java.util.Comparator.comparingDouble(p -> Math.atan2(p.getZ() - c.getZ(), p.getX() - c.getX())));
        return points;
    }

    // põe no corpo do guarda as peças de armadura que estiverem no inventário dele (as melhores)
    private static void wearArmor(VillageData.Resident res) {
        boolean changed = false;
        for (int i = 0; i < 36; i++) {
            ItemStack stack = res.items.getItem(i);
            if (stack.getItem() instanceof ArmorItem armor) {
                int slot = switch (armor.getEquipmentSlot()) {
                    case FEET -> 36;
                    case LEGS -> 37;
                    case CHEST -> 38;
                    case HEAD -> 39;
                    default -> -1;
                };
                if (slot < 0) {
                    continue;
                }

                ItemStack worn = res.items.getItem(slot);
                if (worn.isEmpty() || worn.getItem() instanceof ArmorItem old && old.getDefense() < armor.getDefense()) {
                    res.items.setItem(slot, stack);
                    res.items.setItem(i, worn);
                    changed = true;
                }
            }
        }

        if (changed) {
            res.items.setChanged();
        }
    }

    static int guards(VillageData.Village village) {
        int count = 0;
        for (VillageData.Resident r : village.residents) {
            if (r.job == Job.GUARDA) {
                count++;
            }
        }

        return count;
    }

    // recruta moradores sem emprego até ter 1 guarda por nível do Quartel (o primeiro é contratado pelo jogador)
    static void recruit(MinecraftServer server, VillageData data, VillageData.Village village) {
        if (!village.works.containsKey(Job.GUARDA) || VillageManager.waiting(server, village, Registry.WORK_BLOCKS.get(Job.GUARDA).get())) {
            return;
        }

        int have = guards(village);
        if (have == 0 || have >= Math.max(1, Levels.of(village, Job.GUARDA))) {
            return;
        }

        for (int i = 0; i < village.residents.size(); i++) {
            VillageData.Resident r = village.residents.get(i);
            if (r.job == Job.NONE && !r.child() && village.mayor != i && !village.isBuilder(i)) {
                r.job = Job.GUARDA;
                VillageManager.starterKit(r, Job.GUARDA);
                data.setDirty();
                ServerPlayer owner = CityProtection.contact(server, village);
                if (owner != null) {
                    VillageManager.say(owner, r, Lang.tr("say.joined_guard"));
                }

                return;
            }
        }
    }

    // combate

    @SubscribeEvent
    public void onServerTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (server.getTickCount() % STEP != 0) {
            return;
        }

        VillageData data = VillageData.get(server);
        for (VillageData.Village village : data.villages) {
            ServerLevel level = server.getLevel(village.dimension);
            if (level == null) {
                continue;
            }

            long now = level.getGameTime();
            village.enemies.values().removeIf(until -> until < now || until > now + 20L * 600L);
            boolean invaded = Invasions.INSTANCE.active(village);
            boolean second = server.getTickCount() % 20 == 0;
            int guardLevel = Math.max(1, Levels.of(village, Job.GUARDA));
            ServerPlayer leader = invaded ? null : leader(server, village, level, second);
            if (second) {
                Civilization.guard("guard alarm", () -> alarm(level, village));
            }

            int guardsSeen = 0;
            int total = guards(village);
            // cópia: um guarda pode matar um morador (o psicopata desmascarado), que sai da lista no meio da volta
            for (VillageData.Resident res : new ArrayList<>(village.residents)) {
                if (second) {
                    toughness(level, res, guardLevel);
                }

                if (res.job != Job.GUARDA) {
                    if (res.guardTarget != null) {
                        res.guardTarget = null;
                    }

                    continue;
                }

                // escolta: com 2 ou mais guardas, o primeiro fica na cidade e os outros acompanham o líder
                boolean escorts = leader != null && (total < 2 || guardsSeen > 0);
                guardsSeen++;
                UUID escortOf = escorts ? leader.getUUID() : null;
                if (!java.util.Objects.equals(escortOf, res.escortOf)) {
                    res.escortOf = escortOf;
                    res.guardPost = null;
                    res.zoneSpot = null;
                }

                if (!(VillageManager.entity(level, res.entityId) instanceof ResidentEntity guard) || !guard.isAlive()) {
                    res.guardTarget = null;
                    continue;
                }

                if (second) {
                    retreat(res, guard, invaded || escorts, now);
                }

                if (res.retreat) {
                    res.guardTarget = null;
                    res.zoneSpot = null;
                    continue;
                }

                if (server.getTickCount() % 20 == 0) {
                    wearArmor(res);
                }

                Civilization.guard("guard", () -> this.fight(level, village, res, guard, invaded, escorts ? leader : null));
            }
        }
    }

    // jogador escoltado pelos guardas da cidade, se ele estiver online, no mesmo mundo e ainda puder dar ordens
    private static ServerPlayer leader(MinecraftServer server, VillageData.Village village, ServerLevel level, boolean check) {
        if (village.escort == null) {
            return null;
        }

        ServerPlayer player = server.getPlayerList().getPlayer(village.escort);
        if (player == null || player.level() != level || !player.isAlive() || player.isSpectator()) {
            return null;
        }

        if (check && !commands(player, village)) {
            // perdeu o cargo no clã: os guardas voltam para a ronda
            village.escort = null;
            VillageData.get(server).setDirty();
            return null;
        }

        return player;
    }

    // pode dar ordens aos guardas: quem governa a vila ou administra o clã
    static boolean commands(ServerPlayer player, VillageData.Village village) {
        return CityProtection.runs(player, village) || CityProtection.manages(player.server, player, village);
    }

    // ordem do jogador para os guardas da cidade: escoltá-lo ou voltar à ronda
    static boolean order(ServerPlayer player, VillageData.Village village, boolean escort) {
        if (!commands(player, village)) {
            VillageManager.tell(player, Lang.tr("msg.guards_no_perm"), net.minecraft.ChatFormatting.RED);
            return false;
        }

        if (escort && guards(village) == 0) {
            VillageManager.tell(player, Lang.tr("msg.guards_none", village.name), net.minecraft.ChatFormatting.RED);
            return false;
        }

        village.escort = escort ? player.getUUID() : null;
        VillageData.get(player.server).setDirty();
        VillageManager.tell(player, Lang.tr(escort ? "msg.guards_escort" : "msg.guards_patrol", village.name),
            escort ? net.minecraft.ChatFormatting.GREEN : net.minecraft.ChatFormatting.YELLOW);
        return true;
    }

    // Guardas têm mais vida: 20 + 4 por nível do Quartel. Os outros moradores voltam a 20
    // Com menos de 50% da vida recua (menos na invasão e na escolta) e só volta com 85%. Quem leva para casa é o Sleep
    private static void retreat(VillageData.Resident res, ResidentEntity guard, boolean mustFight, long now) {
        float health = guard.getHealth() / guard.getMaxHealth();
        if (mustFight || health >= 0.85F) {
            res.retreat = false;
        } else if (health < 0.5F && now >= res.awakeUntil && !res.retreat) {
            res.retreat = true;
            guard.getNavigation().stop();
        }
    }

    private static void toughness(ServerLevel level, VillageData.Resident res, int guardLevel) {
        if (VillageManager.entity(level, res.entityId) instanceof ResidentEntity body) {
            var attr = body.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
            // vida: defesa do morador + bônus do Quartel para guardas
            double want = Stats.health(res) + (res.job == Job.GUARDA ? 4.0 * guardLevel : 0.0);
            if (attr != null && attr.getBaseValue() != want) {
                attr.setBaseValue(want);
                if (body.getHealth() > body.getMaxHealth()) {
                    body.setHealth(body.getMaxHealth());
                }
            }

            var dmg = body.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE);
            if (dmg != null && dmg.getBaseValue() != Stats.attack(res)) {
                dmg.setBaseValue(Stats.attack(res));
            }
        }
    }

    private void fight(ServerLevel level, VillageData.Village village, VillageData.Resident res, ResidentEntity guard, boolean invaded, ServerPlayer leader) {
        if (res.guardCooldown > 0) {
            res.guardCooldown -= STEP;
        }

        LivingEntity target = res.guardTarget == null ? null : level.getEntity(res.guardTarget) instanceof LivingEntity l ? l : null;
        double keep = invaded || res.alerted ? Config.CITY_RADIUS.get() * 2.0 : SIGHT + 8.0;
        if (target != null && !this.valid(level, village, guard, target, keep, invaded, leader)) {
            target = null;
        }

        if (target == null) {
            res.alerted = false;
            target = this.find(level, village, res, guard, invaded, leader);
        }

        if (target == null) {
            if (res.guardTarget != null) {
                res.guardTarget = null;
                guard.getNavigation().stop();
            }

            if (leader != null) {
                this.follow(level, res, guard, leader);
            }

            return;
        }

        if (res.guardTarget == null || !res.guardTarget.equals(target.getUUID())) {
            res.guardTarget = target.getUUID();
            res.zoneSpot = null;
            Walking.stop(guard);
        }

        guard.getLookControl().setLookAt(target, 30.0F, 30.0F);
        double dist = guard.distanceToSqr(target);
        if (dist > REACH_SQR) {
            if (guard.getNavigation().isDone() || level.getGameTime() % 12L < STEP) {
                guard.getNavigation().moveTo(target, Stats.guardRun(res));
            }
        } else {
            guard.getNavigation().stop();
            if (res.guardCooldown <= 0 && guard.hasLineOfSight(target)) {
                this.strike(level, village, res, guard, target);
            }
        }
    }

    // escolta: anda atrás do líder; se ficar para trás, corre até alcançar
    private void follow(ServerLevel level, VillageData.Resident res, ResidentEntity guard, ServerPlayer leader) {
        double d = guard.distanceToSqr(leader);
        if (d > 12.0 * 12.0) {
            // ficou para trás: corre pelo caminho do mod, que abre porta, escala e nada
            Walking.chase(level, guard, leader, d > 24.0 * 24.0 ? Math.max(1.6, Stats.guardRun(res)) : Stats.guardRun(res));
        } else if (d > 4.5 * 4.5) {
            Walking.stop(guard);
            if (guard.getNavigation().isDone() || level.getGameTime() % 12L < STEP) {
                guard.getNavigation().moveTo(leader, 1.1);
            }
        } else {
            Walking.stop(guard);
            guard.getNavigation().stop();
            if (level.getGameTime() % 40L < STEP) {
                guard.getLookControl().setLookAt(leader, 30.0F, 30.0F);
            }
        }
    }

    private void strike(ServerLevel level, VillageData.Village village, VillageData.Resident res, ResidentEntity guard, LivingEntity target) {
        ItemStack weapon = res.hand();
        if (guard.getMainHandItem() != weapon) {
            guard.setItemSlot(EquipmentSlot.MAINHAND, weapon);
        }

        guard.swing(InteractionHand.MAIN_HAND);
        boolean hit = guard.doHurtTarget(target);
        int lv = Math.max(1, Levels.of(village, Job.GUARDA));
        res.guardCooldown = Stats.guardCooldown(res, 20 - 2 * (lv - 1));
        if (hit && !weapon.isEmpty() && weapon.isDamageableItem()) {
            weapon.hurtAndBreak(1, level, guard, item -> {});
            res.items.setChanged();
        }
    }

    private LivingEntity find(ServerLevel level, VillageData.Village village, VillageData.Resident res, ResidentEntity guard, boolean invaded, ServerPlayer leader) {
        double sight = Stats.sight(res, SIGHT);
        double range = invaded ? Config.CITY_RADIUS.get() : sight;
        AABB box = invaded ? new AABB(village.center).inflate(range, 24.0, range)
            : (leader != null ? leader.getBoundingBox().inflate(sight, 6.0, sight) : guard.getBoundingBox().inflate(sight, 6.0, sight));
        LivingEntity best = null;
        double bestDist = Double.MAX_VALUE;
        for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, box, e -> e != guard && e.isAlive())) {
            if (!this.valid(level, village, guard, e, invaded ? range * 2.0 : sight * 2.0, invaded, leader)) {
                continue;
            }

            double d = guard.distanceToSqr(e);
            // primeiro quem está atacando um morador (ou o líder escoltado), depois os invasores, depois o mais perto
            if (e instanceof Mob m && m.getTarget() != null && (m.getTarget() == leader
                || m.getTarget() instanceof ResidentEntity && !isGuard(m.getTarget(), village))) {
                d *= 0.1;
            } else if (Invasions.isInvader(e, village) || Wars.warrior(e, village)) {
                d *= 0.25;
            }

            if (d < bestDist) {
                bestDist = d;
                best = e;
            }
        }

        return best;
    }

    private boolean valid(ServerLevel level, VillageData.Village village, ResidentEntity guard, LivingEntity e, double range, boolean invaded, ServerPlayer leader) {
        if (!e.isAlive() || e.level() != level || e.isInvisible() || guard.distanceToSqr(e) > range * range
            || e instanceof ResidentEntity && !Thieves.hostile(e, village) && !Psycho.wanted(village, e) && !Wars.foe(level, village, e, leader)) {
            return false;
        }

        // ladrão da vila (0.37.0): o guarda ataca quando vê; perto da rendição ele vai preso (ver Thieves)
        if (Thieves.hostile(e, village)) {
            return leader == null ? e.blockPosition().closerThan(village.center, Config.CITY_RADIUS.get() + 8) : e.distanceToSqr(leader) <= 20.0 * 20.0;
        }

        if (leader != null) {
            // escolta: protege o líder onde ele estiver
            if (e == leader || e.distanceToSqr(leader) > 20.0 * 20.0) {
                return false;
            }

            if (e instanceof ResidentEntity) {
                // gente de uma cidade em luta com o líder (ver Wars.foe)
                return true;
            }

            long now = level.getGameTime();
            boolean hitLeader = leader.getLastHurtByMob() == e && leader.tickCount - leader.getLastHurtByMobTimestamp() < 100;
            boolean leaderHit = leader.getLastHurtMob() == e && leader.tickCount - leader.getLastHurtMobTimestamp() < 100;
            if (e instanceof ServerPlayer player) {
                if (player.isCreative() || player.isSpectator() || sameSide(level, village, player)) {
                    return false;
                }

                Long until = village.enemies.get(player.getUUID());
                return hitLeader || leaderHit && level.getServer().isPvpAllowed() || until != null && until >= now;
            }

            if (e instanceof Mob m && m.getTarget() == leader || hitLeader) {
                return true;
            }

            if (e instanceof Enemy) {
                double near = e instanceof Creeper ? 6.0 : SIGHT;
                return leaderHit || guard.distanceToSqr(e) <= near * near;
            }

            return false;
        }

        int radius = Config.CITY_RADIUS.get();
        if (!e.blockPosition().closerThan(village.center, radius + 8)) {
            return false;
        }

        if (e instanceof ResidentEntity) {
            // só chega aqui o psicopata desmascarado, um guerreiro inimigo ou um guarda de fora que ataca alguém daqui
            return true;
        }

        if (e instanceof ServerPlayer player) {
            Long until = village.enemies.get(player.getUUID());
            return until != null && until >= level.getGameTime() && !player.isCreative() && !player.isSpectator();
        }

        if (Invasions.isInvader(e, village)) {
            return true;
        }

        // quem está atacando um morador: sempre
        if (e instanceof Mob m && m.getTarget() instanceof ResidentEntity) {
            return true;
        }

        // monstros comuns: só os que estão perto do guarda (creepers só se já estiverem perto, para não explodir na cidade de longe)
        if (e instanceof Enemy) {
            double near = e instanceof Creeper ? 6.0 : (range > SIGHT + 8.0 ? range : SIGHT);
            return guard.distanceToSqr(e) <= near * near;
        }

        return false;
    }

    // dono da cidade, gente do clã dele ou jogador permitido: nunca é alvo da escolta
    private static boolean sameSide(ServerLevel level, VillageData.Village village, ServerPlayer player) {
        return CityProtection.allowed(level.getServer(), player, village);
    }

    // dano e pedidos de ajuda

    /**
     * Atributos no combate (força = dano dado, defesa = dano recebido) e pedido de ajuda: quando um morador
     * (ou o líder escoltado) apanha, até 2 guardas perto vão atrás de quem bateu.
     */
    @SubscribeEvent
    public void onDamage(net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent event) {
        LivingEntity victim = event.getEntity();
        if (!(victim.level() instanceof ServerLevel level) || event.isCanceled()) {
            return;
        }

        VillageData data = VillageData.get(level.getServer());
        if (event.getSource().getEntity() instanceof ResidentEntity attacker) {
            VillageData.Resident r = resident(data, attacker);
            if (r != null && r.job == Job.GUARDA) {
                event.setAmount(event.getAmount() * Stats.guardDamage(r));
            }
        }

        if (!(event.getSource().getEntity() instanceof LivingEntity attacker) || attacker == victim
            || attacker instanceof ResidentEntity && !Thieves.isThief(attacker) && !Wars.outsider(attacker, victim)) {
            return;
        }

        if (victim instanceof ResidentEntity body) {
            VillageData.Resident r = resident(data, body);
            if (r != null && r.job == Job.GUARDA) {
                event.setAmount(event.getAmount() * Stats.guardTaken(r));
            }

            VillageData.Village village = villageOf(data, body);
            if (village != null) {
                this.callHelp(level, village, body, attacker, false);
            }
        } else if (victim instanceof ServerPlayer player) {
            for (VillageData.Village village : data.villages) {
                if (player.getUUID().equals(village.escort) && village.dimension == level.dimension()) {
                    this.callHelp(level, village, player, attacker, true);
                }
            }
        }
    }

    /**
     * Ronda atenta: a cada segundo procura na cidade monstros atacando ou chegando perto (8 blocos) de um morador
     * que não é guarda, e manda o guarda livre mais perto atrás de cada um.
     */
    private static void alarm(ServerLevel level, VillageData.Village village) {
        List<ResidentEntity> people = new ArrayList<>();
        List<VillageData.Resident> free = new ArrayList<>();
        java.util.Set<UUID> chased = new java.util.HashSet<>();
        for (VillageData.Resident r : village.residents) {
            if (!(VillageManager.entity(level, r.entityId) instanceof ResidentEntity body)) {
                continue;
            }

            if (r.job != Job.GUARDA) {
                people.add(body);
            } else if (r.escortOf == null && !r.retreat) {
                if (r.guardTarget == null) {
                    free.add(r);
                } else {
                    chased.add(r.guardTarget);
                }
            }
        }

        if (free.isEmpty() || people.isEmpty()) {
            return;
        }

        int radius = Config.CITY_RADIUS.get();
        AABB box = new AABB(village.center).inflate(radius, 24.0, radius);
        for (Mob m : level.getEntitiesOfClass(Mob.class, box, m -> m.isAlive() && (m instanceof Enemy || Thieves.exposed(m, village) || Wars.warrior(m, village)) && !chased.contains(m.getUUID()))) {
            boolean threat = m.getTarget() instanceof ResidentEntity t && people.contains(t) || Thieves.exposed(m, village) || Wars.warrior(m, village);
            if (!threat && !(m instanceof Creeper)) {
                for (ResidentEntity p : people) {
                    // quem dorme dentro de casa só corre perigo se o monstro já o viu
                    if (!Sleep.asleep(p) && p.distanceToSqr(m) < 64.0) {
                        threat = true;
                        break;
                    }
                }
            }

            if (!threat) {
                continue;
            }

            VillageData.Resident best = null;
            double bestDist = (radius * 2.0) * (radius * 2.0);
            for (VillageData.Resident r : free) {
                double d = VillageManager.entity(level, r.entityId).distanceToSqr(m);
                if (d < bestDist) {
                    bestDist = d;
                    best = r;
                }
            }

            if (best == null) {
                return;
            }

            free.remove(best);
            best.guardTarget = m.getUUID();
            best.alerted = true;
            best.zoneSpot = null;
            if (VillageManager.entity(level, best.entityId) instanceof Mob g) {
                Walking.stop(g);
            }

            if (free.isEmpty()) {
                return;
            }
        }
    }

    void callHelp(ServerLevel level, VillageData.Village village, LivingEntity victim, LivingEntity attacker, boolean leader) {
        List<VillageData.Resident> helpers = new ArrayList<>();
        for (VillageData.Resident r : village.residents) {
            if (r.job == Job.GUARDA && !r.retreat && (leader ? r.escortOf != null : r.escortOf == null) && (r.guardTarget == null || r.alerted)
                && VillageManager.entity(level, r.entityId) instanceof ResidentEntity g && g != victim && g.distanceToSqr(victim) < 48.0 * 48.0) {
                helpers.add(r);
            }
        }

        helpers.sort(java.util.Comparator.comparingDouble(r -> VillageManager.entity(level, r.entityId).distanceToSqr(victim)));
        for (int i = 0; i < helpers.size() && i < 2; i++) {
            VillageData.Resident r = helpers.get(i);
            if (r.guardTarget == null) {
                r.guardTarget = attacker.getUUID();
                r.alerted = true;
                r.zoneSpot = null;
                if (VillageManager.entity(level, r.entityId) instanceof Mob m) {
                    Walking.stop(m);
                }
            }
        }
    }

    private static VillageData.Village villageOf(VillageData data, Entity body) {
        for (VillageData.Village v : data.villages) {
            for (VillageData.Resident r : v.residents) {
                if (body.getUUID().equals(r.entityId)) {
                    return v;
                }
            }
        }

        return null;
    }

    private static VillageData.Resident resident(VillageData data, Entity body) {
        for (VillageData.Village v : data.villages) {
            for (VillageData.Resident r : v.residents) {
                if (body.getUUID().equals(r.entityId)) {
                    return r;
                }
            }
        }

        return null;
    }

    // resumo de combate do guarda para a aba Atributos (dano, vida, golpes, visão e dano recebido)
    static net.minecraft.nbt.CompoundTag combat(ServerLevel level, VillageData.Village village, VillageData.Resident res) {
        double[] weapon = {0.0};
        res.hand().getOrDefault(net.minecraft.core.component.DataComponents.ATTRIBUTE_MODIFIERS, net.minecraft.world.item.component.ItemAttributeModifiers.EMPTY)
            .forEach(EquipmentSlot.MAINHAND, (attr, mod) -> {
                if (attr.is(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE)) {
                    weapon[0] += mod.amount();
                }
            });
        int lv = Math.max(1, Levels.of(village, Job.GUARDA));
        net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
        tag.putFloat("damage", (float)((Stats.attack(res) + weapon[0]) * Stats.guardDamage(res)));
        tag.putFloat("health", (float)(Stats.health(res) + 4.0 * lv));
        tag.putFloat("every", Stats.guardCooldown(res, 20 - 2 * (lv - 1)) / 20.0F);
        tag.putFloat("sight", (float)Stats.sight(res, SIGHT));
        tag.putInt("taken", Math.round(100 * Stats.guardTaken(res)));
        return tag;
    }

    static boolean fighting(VillageData.Resident res) {
        return res.guardTarget != null;
    }

    static UUID target(VillageData.Resident res) {
        return res.guardTarget;
    }

    static boolean isGuard(Entity e, VillageData.Village village) {
        for (VillageData.Resident r : village.residents) {
            if (r.job == Job.GUARDA && e.getUUID().equals(r.entityId)) {
                return true;
            }
        }

        return false;
    }
}
