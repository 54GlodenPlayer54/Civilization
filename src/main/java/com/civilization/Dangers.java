package com.civilization;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.Spider;
import net.minecraft.world.phys.AABB;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.MobSpawnEvent;

/**
 * Monstros comuns contra os moradores: zumbis, esqueletos, aranhas e outros hostis passam a caçar moradores
 * (os creepers não, pra não explodir as casas; os neutros como enderman e piglin zumbi também não).
 * Os moradores que veem um monstro perto correm para casa (VillageManager.stay) e chamam os guardas (GuardWork.alarm).
 */
final class Dangers {
    static final Dangers INSTANCE = new Dangers();
    // distância em que o morador percebe o monstro e foge
    private static final double SEE = 10.0;

    private Dangers() {
    }

    static boolean hunts(Mob mob) {
        return mob instanceof Monster && !(mob instanceof Creeper) && !(mob instanceof NeutralMob);
    }

    @SubscribeEvent
    public void onJoin(EntityJoinLevelEvent event) {
        if (!event.getLevel().isClientSide() && event.getEntity() instanceof Mob mob && hunts(mob) && Config.MOBS_ATTACK_RESIDENTS.get()
            && !mob.getPersistentData().contains(Invasions.TAG)) {
            // mesma prioridade do alvo "jogador" dos monstros vanilla: quem estiver mais perto apanha
            // e a aranha, como com o jogador, não caça no claro
            mob.targetSelector.addGoal(3, new NearestAttackableTargetGoal<>(mob, ResidentEntity.class, true) {
                @Override
                public boolean canUse() {
                    return !(this.mob instanceof Spider && this.mob.getLightLevelDependentMagicValue() >= 0.5F) && super.canUse();
                }
            });
        }
    }

    // monstros não nascem sozinhos dentro das construções das vilas (casas, minas...); em volta delas nascem normalmente
    @SubscribeEvent
    public void onNaturalSpawn(MobSpawnEvent.PositionCheck event) {
        if (event.getSpawnType() != MobSpawnType.NATURAL || event.getEntity().getType().getCategory() != MobCategory.MONSTER) {
            return;
        }

        ServerLevel level = event.getLevel().getLevel();
        BlockPos pos = BlockPos.containing(event.getX(), event.getY(), event.getZ());
        for (VillageData.Village village : VillageData.get(level.getServer()).villages) {
            if (village.dimension == level.dimension() && village.center.closerThan(pos, 200.0) && village.buildings.stream().anyMatch(b -> b.contains(pos))) {
                event.setResult(MobSpawnEvent.PositionCheck.Result.FAIL);
                return;
            }
        }
    }

    // o corajoso não foge: bate no monstro que chegar perto
    static void fightBack(ServerLevel level, Mob body) {
        for (Monster m : level.getEntitiesOfClass(Monster.class, body.getBoundingBox().inflate(1.8, 1.0, 1.8),
            m -> m.isAlive() && !(m instanceof NeutralMob) && !(m instanceof Creeper) && body.hasLineOfSight(m))) {
            body.getLookControl().setLookAt(m, 60.0F, 60.0F);
            body.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
            body.doHurtTarget(m);
            return;
        }
    }

    // há monstro perto do morador (ou mirando nele)?
    static boolean near(ServerLevel level, LivingEntity body) {
        AABB box = body.getBoundingBox().inflate(SEE, 4.0, SEE);
        return !level.getEntitiesOfClass(Monster.class, box, m -> m.isAlive() && !(m instanceof NeutralMob)
            && (m.getTarget() == body || m.distanceToSqr(body) < 36.0 || m instanceof Creeper)).isEmpty();
    }
}
