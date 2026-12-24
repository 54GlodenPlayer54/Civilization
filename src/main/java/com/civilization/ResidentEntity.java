package com.civilization;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

/**
 * Corpo do morador no mundo. Os dados de verdade (nome, profissão, inventário, fome...) ficam no
 * VillageData; a entidade só guarda o que o cliente precisa pra desenhar o morador.
 *
 * O movimento é todo do Walking/Pathfinder do mod (pelo MoveControl); o comportamento vanilla só cuida de
 * boiar e de olhar em volta.
 */
public class ResidentEntity extends PathfinderMob implements net.minecraft.world.item.trading.Merchant {
    // nome e sexo, pra achar a skin quando SKIN está vazia
    static final EntityDataAccessor<String> SKIN_KEY = SynchedEntityData.defineId(ResidentEntity.class, EntityDataSerializers.STRING);
    // textura da skin (64x64, ver Looks), vazia = a do nome que está na chave
    static final EntityDataAccessor<String> SKIN = SynchedEntityData.defineId(ResidentEntity.class, EntityDataSerializers.STRING);
    // Animação atual (ver ResidentModel): 0 nada, 1 comendo, 2 conversando, 3 acenando... (as constantes abaixo)
    static final EntityDataAccessor<Integer> ACTION = SynchedEntityData.defineId(ResidentEntity.class, EntityDataSerializers.INT);
    // criança (filho de um casal): corpo menor até crescer (ver Family)
    static final EntityDataAccessor<Boolean> BABY = SynchedEntityData.defineId(ResidentEntity.class, EntityDataSerializers.BOOLEAN);
    // cor (RGB) da sobreveste do guerreiro, -1 = nenhuma
    static final EntityDataAccessor<Integer> TABARD = SynchedEntityData.defineId(ResidentEntity.class, EntityDataSerializers.INT);
    static final int IDLE = 0;
    static final int EATING = 1;
    static final int TALKING = 2;
    static final int WAVING = 3;
    // viajante com fome: mãos estendidas pedindo comida (ver Travelers)
    static final int BEGGING = 4;
    // gestos das conversas e brincadeiras (ver Talk, Life.pose e, com o Cobblemon, Bonding e Duels)
    static final int HUGGING = 5;
    static final int SHAKING_HANDS = 6;
    static final int HIGH_FIVE = 7;
    static final int LAUGHING = 8;
    static final int DANCING = 9;
    static final int CLAPPING = 10;
    static final int CHEERING = 11;
    static final int PETTING = 12;
    static final int POINTING = 13;
    static final int CRYING = 14;

    public ResidentEntity(EntityType<? extends PathfinderMob> type, Level level) {
        super(type, level);
        this.setPersistenceRequired();
        this.setCustomNameVisible(true);
    }

    static AttributeSupplier.Builder createAttributes() {
        return Mob.createMobAttributes()
            .add(Attributes.MAX_HEALTH, 20.0)
            .add(Attributes.MOVEMENT_SPEED, 0.23)
            .add(Attributes.FOLLOW_RANGE, 32.0)
            .add(Attributes.ATTACK_DAMAGE, 1.0);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(SKIN_KEY, "");
        builder.define(SKIN, "");
        builder.define(ACTION, IDLE);
        builder.define(BABY, false);
        builder.define(TABARD, -1);
    }

    @Override
    public boolean isBaby() {
        return this.entityData.get(BABY);
    }

    @Override
    public void setBaby(boolean baby) {
        if (this.entityData.get(BABY) != baby) {
            this.entityData.set(BABY, baby);
            this.refreshDimensions();
        }
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (BABY.equals(key)) {
            this.refreshDimensions();
        }
    }

    // sono (ver Sleep) ----------

    // dormindo, o comportamento vanilla para: não olha em volta nem boia
    @Override
    protected boolean isImmobile() {
        return super.isImmobile() || this.hasPose(net.minecraft.world.entity.Pose.SLEEPING);
    }

    // Deitado no chão: a cabeça fica pro lado do giro. Na cama vale o lado dela
    @Override
    public net.minecraft.core.Direction getBedOrientation() {
        return this.getSleepingPos().isEmpty() ? net.minecraft.core.Direction.fromYRot(this.getYRot()) : super.getBedOrientation();
    }

    @Override
    public boolean isPushable() {
        return super.isPushable() && !this.hasPose(net.minecraft.world.entity.Pose.SLEEPING);
    }

    // o tamanho vanilla de quem dorme (0,2 bloco) é pequeno demais pra clicar
    @Override
    protected net.minecraft.world.phys.AABB makeBoundingBox() {
        return this.hasPose(net.minecraft.world.entity.Pose.SLEEPING)
            ? net.minecraft.world.entity.EntityDimensions.fixed(0.6F, 0.4F).makeBoundingBox(this.position())
            : super.makeBoundingBox();
    }

    int tabard() {
        return this.entityData.get(TABARD);
    }

    void setTabard(int color) {
        this.entityData.set(TABARD, color);
    }

    // proteção sem peça de armadura, pra quem tem a roupa desenhada na skin
    static void armor(ResidentEntity body, double points) {
        var armor = body.getAttribute(Attributes.ARMOR);
        if (armor != null) {
            armor.setBaseValue(points);
        }
    }

    // olhar de quem está com alguém ----------

    private net.minecraft.world.phys.Vec3 attend;
    private int attendUntil;

    // fica virado pra este ponto: vence a mania vanilla de olhar pro jogador que passa
    void attend(net.minecraft.world.phys.Vec3 eyes) {
        this.attend = eyes;
        this.attendUntil = this.tickCount + 4;
        this.getLookControl().setLookAt(eyes.x, eyes.y, eyes.z, 30.0F, 30.0F);
    }

    void attend(net.minecraft.world.entity.Entity other) {
        this.attend(other.getEyePosition());
    }

    @Override
    protected void customServerAiStep() {
        super.customServerAiStep();
        if (this.attend != null) {
            if (this.tickCount > this.attendUntil) {
                this.attend = null;
            } else {
                this.getLookControl().setLookAt(this.attend.x, this.attend.y, this.attend.z, 30.0F, 30.0F);
            }
        }
    }

    // nos gestos o corpo inteiro acompanha a cabeça
    @Override
    protected float tickHeadTurn(float yaw, float step) {
        if (this.action() >= HUGGING && this.action() != CRYING) {
            this.yBodyRot = net.minecraft.util.Mth.approachDegrees(this.yBodyRot, this.yHeadRot, 25.0F);
            return step;
        }

        return super.tickHeadTurn(yaw, step);
    }

    int action() {
        return this.entityData.get(ACTION);
    }

    void setAction(int action) {
        if (this.entityData.get(ACTION) != action) {
            this.entityData.set(ACTION, action);
        }
    }

    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.goalSelector.addGoal(8, new LookAtPlayerGoal(this, Player.class, 8.0F));
        this.goalSelector.addGoal(9, new RandomLookAroundGoal(this));
    }

    // nome completo e sexo juntos (ver Looks.byKey)
    static String skinKey(String fullName, boolean female) {
        return "civilization:" + fullName + (female ? ":f" : ":m");
    }

    void setLook(String skinKey, String skin) {
        if (!skinKey.equals(this.entityData.get(SKIN_KEY))) {
            this.entityData.set(SKIN_KEY, skinKey);
        }

        String value = skin == null ? "" : skin;
        if (!value.equals(this.entityData.get(SKIN))) {
            this.entityData.set(SKIN, value);
        }
    }

    String skinKey() {
        return this.entityData.get(SKIN_KEY);
    }

    String skin() {
        return this.entityData.get(SKIN);
    }

    // feirante: tela de troca (as ofertas e o estoque são do Market) ----------

    private Player customer;
    private Market.Stall stall;

    void openStall(net.minecraft.server.level.ServerPlayer player, Market.Stall stall, net.minecraft.network.chat.Component title) {
        this.stall = stall;
        this.setTradingPlayer(player);
        this.openTradingScreen(player, title, 0);
    }

    @Override
    public void setTradingPlayer(Player player) {
        if (player == null && this.customer != null) {
            Market.closed(this, this.customer);
        }

        this.customer = player;
    }

    @Override
    public Player getTradingPlayer() {
        return this.customer;
    }

    @Override
    public net.minecraft.world.item.trading.MerchantOffers getOffers() {
        return this.stall == null ? new net.minecraft.world.item.trading.MerchantOffers() : this.stall.offers();
    }

    @Override
    public void overrideOffers(net.minecraft.world.item.trading.MerchantOffers offers) {
    }

    @Override
    public void notifyTrade(net.minecraft.world.item.trading.MerchantOffer offer) {
        offer.increaseUses();
        if (this.stall != null && this.level() instanceof net.minecraft.server.level.ServerLevel server) {
            Market.traded(server, this.stall, offer, this.customer);
            this.playSound(this.getNotifyTradeSound(), 0.6F, 1.0F);
        }
    }

    @Override
    public void notifyTradeUpdated(net.minecraft.world.item.ItemStack stack) {
    }

    @Override
    public int getVillagerXp() {
        return 0;
    }

    @Override
    public void overrideXp(int xp) {
    }

    @Override
    public boolean showProgressBar() {
        return false;
    }

    @Override
    public net.minecraft.sounds.SoundEvent getNotifyTradeSound() {
        return net.minecraft.sounds.SoundEvents.EXPERIENCE_ORB_PICKUP;
    }

    @Override
    public boolean isClientSide() {
        return this.level().isClientSide;
    }

    @Override
    public boolean removeWhenFarAway(double distance) {
        return false;
    }

    @Override
    public boolean requiresCustomPersistence() {
        return true;
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putString("SkinKey", this.skinKey());
        tag.putString("Skin", this.skin());
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        this.setLook(tag.getString("SkinKey"), tag.getString("Skin"));
    }
}
