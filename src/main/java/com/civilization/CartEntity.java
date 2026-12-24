package com.civilization;

import java.util.UUID;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.Containers;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Carroça (0.26.0), 4 níveis:
 * 1 = carrinho de mão (9 espaços, 1 pessoa, devagar), 2 = carroça (18 espaços), 3 = carroça reforçada (27 espaços, 2 pessoas),
 * 4 = carroção coberto (54 espaços, 2 pessoas, a mais rápida).
 * Clique = subir (quem vai na frente guia com W/S e o mouse); agachado + clique = abrir a carga.
 * Três golpes seguidos de um jogador desmontam a carroça (volta o item e cai a carga).
 * A carroça do vendedor ambulante é trancada: segue o vendedor e some quando ele vai embora.
 */
final class CartEntity extends PathfinderMob {
    private static final EntityDataAccessor<Integer> LEVEL = SynchedEntityData.defineId(CartEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> LOCKED = SynchedEntityData.defineId(CartEntity.class, EntityDataSerializers.BOOLEAN);
    final SimpleContainer cargo = new SimpleContainer(54);
    // quem a carroça segue (vendedor ambulante)
    private UUID leader;
    private int hits;
    private long lastHit;

    CartEntity(EntityType<? extends PathfinderMob> type, Level level) {
        super(type, level);
        this.setPersistenceRequired();
    }

    static AttributeSupplier.Builder createAttributes() {
        return PathfinderMob.createMobAttributes()
            .add(Attributes.MAX_HEALTH, 40.0)
            .add(Attributes.MOVEMENT_SPEED, 0.15)
            .add(Attributes.STEP_HEIGHT, 1.0)
            .add(Attributes.KNOCKBACK_RESISTANCE, 1.0);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(LEVEL, 1);
        builder.define(LOCKED, false);
    }

    int cartLevel() {
        return Math.max(1, Math.min(4, this.entityData.get(LEVEL)));
    }

    void setCartLevel(int level) {
        this.entityData.set(LEVEL, Math.max(1, Math.min(4, level)));
        this.refreshDimensions();
        this.getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(speedFor(this.cartLevel()));
    }

    static double speedFor(int level) {
        return switch (level) {
            case 1 -> 0.13;
            case 2 -> 0.18;
            case 3 -> 0.21;
            default -> 0.25;
        };
    }

    boolean locked() {
        return this.entityData.get(LOCKED);
    }

    void lock(UUID leader) {
        this.entityData.set(LOCKED, true);
        this.leader = leader;
    }

    // caravana assaltada: a carroça fica aberta para quem chegar
    void unlock() {
        this.entityData.set(LOCKED, false);
        this.leader = null;
    }

    int slots() {
        return switch (this.cartLevel()) {
            case 1 -> 9;
            case 2 -> 18;
            case 3 -> 27;
            default -> 54;
        };
    }

    int seats() {
        return this.cartLevel() >= 3 ? 2 : 1;
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (LEVEL.equals(key)) {
            this.refreshDimensions();
        }
    }

    @Override
    public EntityDimensions getDefaultDimensions(Pose pose) {
        return switch (this.cartLevel()) {
            case 1 -> EntityDimensions.scalable(1.2F, 0.9F);
            case 2 -> EntityDimensions.scalable(1.6F, 1.1F);
            case 3 -> EntityDimensions.scalable(1.6F, 1.3F);
            default -> EntityDimensions.scalable(1.8F, 1.9F);
        };
    }

    // os varais e a lona passam da caixa de colisão: sem isto a carroça some na beira da tela
    @Override
    public AABB getBoundingBoxForCulling() {
        return this.getBoundingBox().inflate(1.5, 0.8, 1.5);
    }

    // montar e guiar ----------

    @Override
    protected InteractionResult mobInteract(Player player, InteractionHand hand) {
        if (this.locked()) {
            return InteractionResult.PASS;
        }

        if (player.isSecondaryUseActive()) {
            if (!this.level().isClientSide) {
                int rows = this.slots() / 9;
                MenuType<?> type = switch (rows) {
                    case 1 -> MenuType.GENERIC_9x1;
                    case 2 -> MenuType.GENERIC_9x2;
                    case 3 -> MenuType.GENERIC_9x3;
                    default -> MenuType.GENERIC_9x6;
                };
                SimpleContainer view = new SimpleContainer(this.slots()) {
                    @Override
                    public ItemStack getItem(int slot) {
                        return CartEntity.this.cargo.getItem(slot);
                    }

                    @Override
                    public void setItem(int slot, ItemStack stack) {
                        CartEntity.this.cargo.setItem(slot, stack);
                    }

                    @Override
                    public ItemStack removeItem(int slot, int amount) {
                        return CartEntity.this.cargo.removeItem(slot, amount);
                    }

                    @Override
                    public ItemStack removeItemNoUpdate(int slot) {
                        return CartEntity.this.cargo.removeItemNoUpdate(slot);
                    }

                    @Override
                    public boolean isEmpty() {
                        for (int i = 0; i < this.getContainerSize(); i++) {
                            if (!this.getItem(i).isEmpty()) {
                                return false;
                            }
                        }

                        return true;
                    }

                    @Override
                    public boolean stillValid(Player p) {
                        return CartEntity.this.isAlive() && p.distanceToSqr(CartEntity.this) < 64.0;
                    }
                };
                player.openMenu(new SimpleMenuProvider((id, inv, p) -> new ChestMenu(type, id, inv, view, rows), this.getDisplayName()));
            }

            return InteractionResult.sidedSuccess(this.level().isClientSide);
        }

        if (this.getPassengers().size() < this.seats() && !player.isPassenger()) {
            if (!this.level().isClientSide) {
                player.startRiding(this);
            }

            return InteractionResult.sidedSuccess(this.level().isClientSide);
        }

        return InteractionResult.PASS;
    }

    @Override
    protected boolean canAddPassenger(Entity passenger) {
        return this.getPassengers().size() < this.seats();
    }

    @Override
    public LivingEntity getControllingPassenger() {
        return !this.locked() && this.getFirstPassenger() instanceof Player p ? p : null;
    }

    @Override
    protected void tickRidden(Player player, Vec3 input) {
        super.tickRidden(player, input);
        // vira devagar para onde o jogador olha
        float diff = net.minecraft.util.Mth.wrapDegrees(player.getYRot() - this.getYRot());
        float turn = net.minecraft.util.Mth.clamp(diff, -6.0F, 6.0F);
        this.setYRot(this.getYRot() + turn);
        this.yRotO = this.getYRot();
        this.yBodyRot = this.getYRot();
        this.yHeadRot = this.getYRot();
    }

    @Override
    protected Vec3 getRiddenInput(Player player, Vec3 input) {
        float forward = player.zza;
        if (forward < 0.0F) {
            forward *= 0.35F;
        }

        return new Vec3(0.0, 0.0, forward);
    }

    @Override
    protected float getRiddenSpeed(Player player) {
        return (float)this.getAttributeValue(Attributes.MOVEMENT_SPEED);
    }

    @Override
    protected Vec3 getPassengerAttachmentPoint(Entity passenger, EntityDimensions dims, float scale) {
        int index = Math.max(0, this.getPassengers().indexOf(passenger));
        // altura e lugar dos bancos do modelo (CartShapes)
        double y = switch (this.cartLevel()) {
            case 1 -> 11.0 / 16.0;
            case 4 -> 15.0 / 16.0;
            default -> 20.0 / 16.0;
        };
        double z = switch (this.cartLevel()) {
            case 1 -> -0.06;
            case 2 -> 0.5;
            case 3 -> index == 0 ? 0.5 : -0.31;
            default -> index == 0 ? 0.62 : -0.19;
        };
        return new Vec3(0.0, y, z).yRot(-this.getYRot() * ((float)Math.PI / 180.0F));
    }

    @Override
    public Vec3 getDismountLocationForPassenger(LivingEntity passenger) {
        Vec3 side = new Vec3(this.getBbWidth() * 0.5 + 0.6, 0.0, 0.0).yRot(-this.getYRot() * ((float)Math.PI / 180.0F));
        return this.position().add(side);
    }

    // comportamento ----------

    @Override
    public void tick() {
        super.tick();
        if (!this.level().isClientSide && this.locked()) {
            Entity lead = this.leader == null ? null : ((ServerLevel)this.level()).getEntity(this.leader);
            if (lead != null && lead.isAlive() && Caravans.isCaravan(this) && this.distanceToSqr(lead) > 9.0 && this.distanceToSqr(lead) <= 1600.0) {
                this.getNavigation().moveTo(lead, 1.3);
            } else if (lead == null || !lead.isAlive()) {
                if (this.tickCount > 100) {
                    this.discard();
                }
            } else if (this.distanceToSqr(lead) > 400.0) {
                this.getNavigation().moveTo(lead, 1.4);
            } else if (this.distanceToSqr(lead) > 16.0) {
                this.getNavigation().moveTo(lead, 1.1);
            } else {
                this.getNavigation().stop();
            }
        }
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (this.level().isClientSide || this.locked() || this.isRemoved()) {
            return false;
        }

        if (source.getEntity() instanceof Player player) {
            long now = this.level().getGameTime();
            this.hits = now - this.lastHit < 40 ? this.hits + 1 : 1;
            this.lastHit = now;
            this.playSound(SoundEvents.WOOD_HIT, 1.0F, 1.0F);
            if (this.hits >= 3 || player.getAbilities().instabuild) {
                this.breakApart(!player.getAbilities().instabuild);
            }

            return true;
        }

        // fogo, queda, monstros: a carroça não quebra sozinha
        return false;
    }

    private void breakApart(boolean dropItem) {
        this.ejectPassengers();
        if (dropItem) {
            this.spawnAtLocation(new ItemStack(Registry.CARTS.get(this.cartLevel() - 1).get()));
        }

        Containers.dropContents(this.level(), this.blockPosition(), this.cargo);
        this.playSound(SoundEvents.WOOD_BREAK, 1.0F, 0.8F);
        this.discard();
    }

    @Override
    public boolean isPushable() {
        return false;
    }

    @Override
    public boolean canBeLeashed() {
        return false;
    }

    @Override
    public boolean causeFallDamage(float distance, float multiplier, DamageSource source) {
        return false;
    }

    @Override
    public boolean removeWhenFarAway(double distance) {
        return false;
    }

    @Override
    protected SoundEvent getAmbientSound() {
        return null;
    }

    @Override
    protected SoundEvent getHurtSound(DamageSource source) {
        return SoundEvents.WOOD_HIT;
    }

    @Override
    protected SoundEvent getDeathSound() {
        return SoundEvents.WOOD_BREAK;
    }

    @Override
    public ItemStack getPickResult() {
        return new ItemStack(Registry.CARTS.get(this.cartLevel() - 1).get());
    }

    @Override
    protected Component getTypeName() {
        return Component.translatable("item.civilization." + Registry.cartId(this.cartLevel()));
    }

    // salvar ----------

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putInt("CartLevel", this.cartLevel());
        tag.putBoolean("Locked", this.locked());
        if (this.leader != null) {
            tag.putUUID("Leader", this.leader);
        }

        HolderLookup.Provider access = this.registryAccess();
        NonNullList<ItemStack> items = NonNullList.withSize(this.cargo.getContainerSize(), ItemStack.EMPTY);
        for (int i = 0; i < items.size(); i++) {
            items.set(i, this.cargo.getItem(i));
        }

        tag.put("Cargo", ContainerHelper.saveAllItems(new CompoundTag(), items, access));
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        this.setCartLevel(tag.getInt("CartLevel"));
        this.entityData.set(LOCKED, tag.getBoolean("Locked"));
        if (tag.hasUUID("Leader")) {
            this.leader = tag.getUUID("Leader");
        }

        NonNullList<ItemStack> items = NonNullList.withSize(this.cargo.getContainerSize(), ItemStack.EMPTY);
        ContainerHelper.loadAllItems(tag.getCompound("Cargo"), items, this.registryAccess());
        for (int i = 0; i < items.size(); i++) {
            this.cargo.setItem(i, items.get(i));
        }
    }
}
