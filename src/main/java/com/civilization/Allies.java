package com.civilization;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Reforços (0.40.0): quando uma vila é atacada por guerreiros ou por uma invasão, as cidades aliadas mandam guerreiros que
 * lutam ao lado dos guardas e vão embora quando acaba. Como os outros guerreiros, não são salvos.
 */
final class Allies {
    static final Allies INSTANCE = new Allies();
    static final String TAG = "civilization_aliado";
    private static final int STEP = 4;
    private static final int EACH = 2;
    private static final int MAX = 6;

    private static final class Ally {
        UUID body;
        UUID village;
        UUID city;
        UUID target;
        BlockPos from;
        int cooldown;
        int idle;
        int age;
    }

    private final Map<UUID, Ally> active = new HashMap<>();

    private Allies() {
    }

    // este corpo é reforço que defende a vila?
    static boolean of(Entity e, VillageData.Village village) {
        return village.id.toString().equals(e.getPersistentData().getString(TAG));
    }

    static int count(VillageData.Village village) {
        return (int)INSTANCE.active.values().stream().filter(a -> a.village.equals(village.id)).count();
    }

    // as cidades aliadas da vila, menos a que está atacando
    static List<VillageData.Village> friends(MinecraftServer server, VillageData.Village village, UUID attacker) {
        List<VillageData.Village> out = new ArrayList<>();
        if (village.auto) {
            out.addAll(Relations.with(server, village, Relations.ALLY));
        } else {
            for (VillageData.Village v : VillageData.get(server).villages) {
                Reputation.Rel rel = v.auto && v.dimension == village.dimension ? Reputation.of(server, v, village.owner) : null;
                if (rel != null && rel.ally) {
                    out.add(v);
                }
            }
        }

        out.removeIf(v -> v.id.equals(attacker) || v.residents.size() < 3);
        return out;
    }

    void call(ServerLevel level, VillageData.Village village, UUID attacker) {
        int left = MAX - count(village);
        for (VillageData.Village city : friends(level.getServer(), village, attacker)) {
            int made = 0;
            for (int i = 0; i < EACH && left > 0; i++) {
                if (this.spawn(level, village, city)) {
                    made++;
                    left--;
                }
            }

            if (made > 0) {
                MutableComponent text = Lang.tr("ally.arrived", city.name, village.name, made).withStyle(ChatFormatting.AQUA);
                for (ServerPlayer p : level.players()) {
                    if (p.blockPosition().closerThan(village.center, 160)) {
                        p.sendSystemMessage(text);
                    }
                }
            }
        }
    }

    private boolean spawn(ServerLevel level, VillageData.Village village, VillageData.Village city) {
        double side = Math.atan2(city.center.getZ() - village.center.getZ(), city.center.getX() - village.center.getX());
        BlockPos at = Wars.spot(level, village, side + (level.getRandom().nextDouble() - 0.5) * 0.6);
        ResidentEntity body = at == null ? null : Registry.RESIDENT.get().create(level);
        if (body == null) {
            return false;
        }

        VillageData.Resident who = VillageManager.makeResident(new Random(level.getRandom().nextLong()), city, level.getRandom().nextInt(3) == 0);
        ClanData.Clan clan = ClanData.get(level.getServer()).of(city.owner);
        MutableComponent name = Lang.tr("ally.name", city.name).withStyle(ChatFormatting.AQUA);
        body.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, level.getRandom().nextFloat() * 360.0F, 0.0F);
        body.setCustomName(clan == null ? name : Clans.prefix(clan).append(name));
        body.setLook(ResidentEntity.skinKey(who.fullName(), who.female), Looks.choose(city, who.first, who.female, List.of()));
        body.getPersistentData().putString(TAG, village.id.toString());
        Wars.equip(body, clan, Math.max(1, Levels.of(city, Job.GUARDA)), level.getRandom());
        Walking.calm(body, Walking.PERSON_SPEED * 1.15);
        Ally a = new Ally();
        a.body = body.getUUID();
        a.village = village.id;
        a.city = city.id;
        a.from = at;
        this.active.put(a.body, a);
        if (!level.addFreshEntity(body)) {
            this.active.remove(a.body);
            return false;
        }

        return true;
    }

    @SubscribeEvent
    public void onTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (server.getTickCount() % STEP == 3 && !this.active.isEmpty()) {
            Civilization.guard("allies", () -> {
                for (Ally a : new ArrayList<>(this.active.values())) {
                    this.update(server, a);
                }
            });
        }
    }

    private void update(MinecraftServer server, Ally a) {
        VillageData.Village village = VillageData.get(server).byId(a.village);
        ServerLevel level = village == null ? null : server.getLevel(village.dimension);
        if (level == null) {
            this.active.remove(a.body);
            return;
        } else if (!level.isPositionEntityTicking(village.center)) {
            return;
        }

        a.age += STEP;
        if (!(level.getEntity(a.body) instanceof ResidentEntity body) || !body.isAlive()) {
            a.idle += STEP;
            if (a.idle > 400) {
                this.active.remove(a.body);
            }

            return;
        }

        if (a.cooldown > 0) {
            a.cooldown -= STEP;
        }

        long now = level.getGameTime();
        LivingEntity target = a.target != null && level.getEntity(a.target) instanceof LivingEntity l && l.isAlive() && l.distanceToSqr(body) < 40.0 * 40.0 ? l : null;
        if (target == null || now % 20 < STEP) {
            target = this.find(level, village, body);
        }

        a.target = target == null ? null : target.getUUID();
        if (target != null) {
            a.idle = 0;
            body.getLookControl().setLookAt(target, 30.0F, 30.0F);
            if (body.distanceToSqr(target) > 5.0) {
                if (body.getNavigation().isDone() || now % 12 < STEP) {
                    body.getNavigation().moveTo(target, 1.3);
                }
            } else {
                body.getNavigation().stop();
                if (a.cooldown <= 0 && body.hasLineOfSight(target)) {
                    body.swing(InteractionHand.MAIN_HAND);
                    body.doHurtTarget(target);
                    a.cooldown = 24;
                }
            }

            return;
        }

        a.idle += STEP;
        boolean over = !Invasions.INSTANCE.active(village) && a.idle > 60 || a.age > 20 * 60 * 10;
        BlockPos goal = over ? a.from : village.center;
        if (over && (body.blockPosition().closerThan(a.from, 3.0) || a.idle > 20 * 45)) {
            level.sendParticles(ParticleTypes.POOF, body.getX(), body.getY() + 1.0, body.getZ(), 10, 0.3, 0.5, 0.3, 0.02);
            this.active.remove(a.body);
            body.discard();
        } else if ((over || !body.blockPosition().closerThan(goal, 8.0)) && (body.getNavigation().isDone() || now % 40 < STEP)) {
            body.getNavigation().moveTo(goal.getX() + 0.5, goal.getY(), goal.getZ() + 0.5, 1.15);
        }
    }

    private LivingEntity find(ServerLevel level, VillageData.Village village, ResidentEntity body) {
        LivingEntity best = null;
        double bestDist = Double.MAX_VALUE;
        AABB box = body.getBoundingBox().inflate(32.0, 8.0, 32.0);
        for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, box, LivingEntity::isAlive)) {
            if ((Wars.warrior(e, village) || Invasions.isInvader(e, village) || Thieves.exposed(e, village)) && e.distanceToSqr(body) < bestDist) {
                bestDist = e.distanceToSqr(body);
                best = e;
            }
        }

        return best;
    }

    @SubscribeEvent
    public void onDeath(LivingDeathEvent event) {
        Ally a = event.getEntity().level() instanceof ServerLevel ? this.active.remove(event.getEntity().getUUID()) : null;
        if (a != null && event.getSource().getEntity() instanceof ServerPlayer player) {
            VillageData.Village city = VillageData.get(player.server).byId(a.city);
            if (city != null) {
                Relations.deed(player.server, city, player.getUUID(), -25);
            }
        }
    }

    static boolean orphan(Entity e) {
        return e.getPersistentData().contains(TAG) && !INSTANCE.active.containsKey(e.getUUID());
    }

    /**
     * Corpos que só existem durante um roubo, uma batalha ou uma caravana: se o grupo já acabou enquanto este estava parado
     * num canto do mundo sem ninguém, ele some assim que volta a andar.
     */
    @SubscribeEvent
    public void onEntityTick(net.neoforged.neoforge.event.tick.EntityTickEvent.Post event) {
        Entity e = event.getEntity();
        if ((e instanceof ResidentEntity || e instanceof CartEntity) && e.tickCount % 40 == 0 && !e.level().isClientSide() && e.isAlive()
            && (Thieves.orphan(e) || Wars.orphan(e) || Caravans.orphan(e) || orphan(e))) {
            e.discard();
        }
    }

    @SubscribeEvent
    public void onJoin(EntityJoinLevelEvent event) {
        if (!event.getLevel().isClientSide() && orphan(event.getEntity())) {
            event.setCanceled(true);
        }
    }

    @SubscribeEvent
    public void onStopped(ServerStoppedEvent event) {
        this.active.clear();
    }
}
