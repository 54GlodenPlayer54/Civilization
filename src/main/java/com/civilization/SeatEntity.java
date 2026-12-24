package com.civilization;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Assento invisível em cima de um degrau (banco ou cadeira). O morador vai montado nele, então o jogo já desenha
 * a pose de sentado e o corpo não cai nem é empurrado. Some sozinho quando fica vazio ou o degrau é quebrado.
 * O giro do assento é o lado para onde quem senta olha.
 */
public class SeatEntity extends Entity {
    private int empty;

    public SeatEntity(EntityType<? extends SeatEntity> type, Level level) {
        super(type, level);
        this.noPhysics = true;
        this.setNoGravity(true);
    }

    void place(BlockPos stair, Direction looks) {
        this.moveTo(stair.getX() + 0.5 + looks.getStepX() * 0.12, stair.getY(), stair.getZ() + 0.5 + looks.getStepZ() * 0.12, looks.toYRot(), 0.0F);
    }

    @Override
    public void tick() {
        if (!this.level().isClientSide) {
            this.empty = this.isVehicle() ? 0 : this.empty + 1;
            if (this.empty > 5 || !Places.chair(this.level().getBlockState(this.blockPosition()))) {
                this.ejectPassengers();
                this.discard();
            }
        }
    }

    @Override
    protected void positionRider(Entity rider, MoveFunction move) {
        // o quadril do modelo fica a 0,7 bloco dos pés (0,35 na criança) e o assento a 0,5 do chão
        boolean child = rider instanceof LivingEntity body && body.isBaby();
        move.accept(rider, this.getX(), this.getY() + (child ? 0.2 : -0.1), this.getZ());
        if (rider instanceof LivingEntity body) {
            body.setYRot(this.getYRot());
            body.setYBodyRot(this.getYRot());
            body.yBodyRotO = this.getYRot();
        }
    }

    @Override
    public Vec3 getDismountLocationForPassenger(LivingEntity rider) {
        Direction looks = Direction.fromYRot(this.getYRot());
        BlockPos front = this.level() instanceof net.minecraft.server.level.ServerLevel level ? Places.approach(level, this.blockPosition(), looks) : null;
        if (front == null) {
            front = this.blockPosition().relative(looks);
        }

        return new Vec3(front.getX() + 0.5, front.getY(), front.getZ() + 0.5);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
    }

    @Override
    public boolean isPickable() {
        return false;
    }

    @Override
    public boolean isAttackable() {
        return false;
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        return false;
    }

    @Override
    public boolean ignoreExplosion(net.minecraft.world.level.Explosion explosion) {
        return true;
    }
}
