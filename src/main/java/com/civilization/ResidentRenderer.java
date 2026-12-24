package com.civilization;

import net.minecraft.client.model.HumanoidArmorModel;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.resources.ResourceLocation;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;

/** Desenha o morador com o modelo de jogador do vanilla (braço largo ou fino homem ou mulher). */
final class ResidentRenderer extends HumanoidMobRenderer<ResidentEntity, PlayerModel<ResidentEntity>> {
    private final PlayerModel<ResidentEntity> wide;
    private final PlayerModel<ResidentEntity> slim;

    // modelo de jogador com as animações do morador: comer, conversar gesticulando e acenar
    static final class ResidentModel extends PlayerModel<ResidentEntity> {
        ResidentModel(net.minecraft.client.model.geom.ModelPart root, boolean slim) {
            super(root, slim);
        }

        @Override
        public void setupAnim(ResidentEntity e, float swing, float swingAmount, float age, float headYaw, float headPitch) {
            if (e.hasPose(net.minecraft.world.entity.Pose.SLEEPING)) {
                // deitado: corpo reto, sem andar nem virar a cabeça
                super.setupAnim(e, 0.0F, 0.0F, age, 0.0F, 0.0F);
                return;
            }

            // carinho no Pokémon: agachado, para alcançar
            this.crouching = e.action() == ResidentEntity.PETTING;
            super.setupAnim(e, swing, swingAmount, age, headYaw, headPitch);
            boolean left = e.getMainArm() == net.minecraft.world.entity.HumanoidArm.LEFT;
            net.minecraft.client.model.geom.ModelPart hand = left ? this.leftArm : this.rightArm;
            net.minecraft.client.model.geom.ModelPart other = left ? this.rightArm : this.leftArm;
            float side = left ? -1.0F : 1.0F;
            switch (e.action()) {
                case ResidentEntity.EATING -> {
                    // mão na boca, subindo e descendo como o jogador comendo
                    hand.xRot = -1.45F + net.minecraft.util.Mth.sin(age * 1.6F) * 0.12F;
                    hand.yRot = -0.45F * side;
                    hand.zRot = 0.0F;
                    this.head.xRot = 0.15F + net.minecraft.util.Mth.sin(age * 1.6F) * 0.06F;
                }
                case ResidentEntity.TALKING -> {
                    // gesticulando devagar com as duas mãos
                    hand.xRot = -0.55F + net.minecraft.util.Mth.sin(age * 0.25F) * 0.25F;
                    hand.zRot = -0.15F * side;
                    other.xRot = -0.35F + net.minecraft.util.Mth.cos(age * 0.21F) * 0.2F;
                    other.zRot = 0.1F * side;
                }
                case ResidentEntity.WAVING -> {
                    // braço levantado, mão balançando
                    hand.xRot = -0.2F;
                    hand.yRot = 0.0F;
                    hand.zRot = (2.55F + net.minecraft.util.Mth.sin(age * 0.7F) * 0.35F) * side;
                }
                case ResidentEntity.BEGGING -> {
                    // as duas mãos juntas e estendidas, a cabeça um pouco baixa
                    hand.xRot = -1.0F + net.minecraft.util.Mth.sin(age * 0.12F) * 0.08F;
                    hand.yRot = -0.35F * side;
                    hand.zRot = 0.0F;
                    other.xRot = hand.xRot;
                    other.yRot = 0.35F * side;
                    other.zRot = 0.0F;
                    this.head.xRot += 0.15F;
                }
                case ResidentEntity.HUGGING -> {
                    // braços em volta do outro, balançando de leve
                    float sway = net.minecraft.util.Mth.sin(age * 0.18F) * 0.05F;
                    hand.xRot = -1.35F + sway;
                    hand.yRot = -0.5F * side;
                    hand.zRot = 0.0F;
                    other.xRot = -1.1F - sway;
                    other.yRot = 0.5F * side;
                    other.zRot = 0.0F;
                    this.head.xRot = 0.25F;
                    this.head.zRot = 0.3F * side;
                }
                case ResidentEntity.SHAKING_HANDS -> {
                    hand.xRot = -1.05F + net.minecraft.util.Mth.sin(age * 0.9F) * 0.16F;
                    hand.yRot = -0.15F * side;
                    hand.zRot = 0.0F;
                }
                case ResidentEntity.HIGH_FIVE -> {
                    hand.xRot = -2.35F + net.minecraft.util.Mth.sin(age * 0.45F) * 0.2F;
                    hand.yRot = -0.1F * side;
                    hand.zRot = 0.0F;
                    this.head.xRot -= 0.15F;
                }
                case ResidentEntity.LAUGHING -> {
                    // mãos na barriga, sacudindo de rir
                    float shake = net.minecraft.util.Mth.sin(age * 1.3F);
                    hand.xRot = -0.75F + shake * 0.06F;
                    hand.yRot = -0.65F * side;
                    hand.zRot = 0.0F;
                    other.xRot = hand.xRot;
                    other.yRot = 0.65F * side;
                    other.zRot = 0.0F;
                    this.head.xRot = -0.3F + shake * 0.1F;
                    this.body.xRot += 0.04F * shake;
                }
                case ResidentEntity.DANCING -> {
                    float beat = net.minecraft.util.Mth.sin(age * 0.4F);
                    hand.xRot = -1.7F + beat * 1.0F;
                    hand.zRot = 0.35F * side;
                    other.xRot = -1.7F - beat * 1.0F;
                    other.zRot = -0.35F * side;
                    this.head.zRot = beat * 0.2F;
                    this.rightLeg.xRot = Math.max(0.0F, beat) * -0.6F;
                    this.leftLeg.xRot = Math.max(0.0F, -beat) * -0.6F;
                }
                case ResidentEntity.CLAPPING -> {
                    float clap = Math.abs(net.minecraft.util.Mth.sin(age * 0.55F));
                    hand.xRot = -1.25F;
                    hand.yRot = (-0.62F + clap * 0.45F) * side;
                    hand.zRot = 0.0F;
                    other.xRot = -1.25F;
                    other.yRot = (0.62F - clap * 0.45F) * side;
                    other.zRot = 0.0F;
                }
                case ResidentEntity.CHEERING -> {
                    float pump = net.minecraft.util.Mth.sin(age * 0.6F) * 0.35F;
                    hand.xRot = -2.85F + pump;
                    hand.zRot = 0.25F * side;
                    other.xRot = -2.85F - pump;
                    other.zRot = -0.25F * side;
                    this.head.xRot = -0.25F;
                }
                case ResidentEntity.PETTING -> {
                    // mão passando na cabeça do Pokémon
                    hand.xRot = -1.0F + net.minecraft.util.Mth.sin(age * 0.3F) * 0.12F;
                    hand.yRot = (-0.15F + net.minecraft.util.Mth.cos(age * 0.3F) * 0.3F) * side;
                    hand.zRot = 0.0F;
                }
                case ResidentEntity.POINTING -> {
                    // comandando a batalha
                    hand.xRot = -1.5F + this.head.xRot * 0.5F;
                    hand.yRot = this.head.yRot;
                    hand.zRot = 0.0F;
                    other.xRot = 0.1F;
                    other.zRot = -0.45F * side;
                }
                case ResidentEntity.CRYING -> {
                    // mãos no rosto
                    float sob = net.minecraft.util.Mth.sin(age * 0.8F) * 0.06F;
                    hand.xRot = -1.95F + sob;
                    hand.yRot = -0.55F * side;
                    hand.zRot = 0.0F;
                    other.xRot = -1.95F + sob;
                    other.yRot = 0.55F * side;
                    other.zRot = 0.0F;
                    this.head.xRot = 0.4F + sob;
                }
                default -> {
                }
            }

            if (e.action() != ResidentEntity.HUGGING && e.action() != ResidentEntity.DANCING) {
                this.head.zRot = 0.0F;
            }

            this.leftSleeve.copyFrom(this.leftArm);
            this.rightSleeve.copyFrom(this.rightArm);
            this.hat.copyFrom(this.head);
            this.jacket.copyFrom(this.body);
            this.leftPants.copyFrom(this.leftLeg);
            this.rightPants.copyFrom(this.rightLeg);
        }
    }

    ResidentRenderer(EntityRendererProvider.Context context) {
        super(context, new ResidentModel(context.bakeLayer(ModelLayers.PLAYER), false), 0.5F);
        this.wide = this.model;
        this.slim = new ResidentModel(context.bakeLayer(ModelLayers.PLAYER_SLIM), true);
        this.addLayer(
            new HumanoidArmorLayer<>(
                this,
                new HumanoidArmorModel<>(context.bakeLayer(ModelLayers.PLAYER_INNER_ARMOR)),
                new HumanoidArmorModel<>(context.bakeLayer(ModelLayers.PLAYER_OUTER_ARMOR)),
                context.getModelManager()
            )
        );
        this.addLayer(new TabardLayer(this));
    }

    @Override
    public void render(ResidentEntity entity, float yaw, float partialTicks, PoseStack pose, MultiBufferSource buffers, int light) {
        this.model = Looks.slim(skin(entity)) ? this.slim : this.wide;
        super.render(entity, yaw, partialTicks, pose, buffers, light);
    }

    /**
     * Deitado no chão (sem cama): o vanilla já recuou o corpo como se a entidade estivesse na cabeceira; aqui o centro
     * do corpo volta para o meio dela, um pouco acima do piso.
     */
    @Override
    protected void setupRotations(ResidentEntity entity, PoseStack pose, float age, float bodyYaw, float partialTicks, float scale) {
        if (entity.hasPose(net.minecraft.world.entity.Pose.SLEEPING) && entity.getSleepingPos().isEmpty()) {
            net.minecraft.core.Direction head = entity.getBedOrientation();
            float forward = entity.getEyeHeight(net.minecraft.world.entity.Pose.STANDING) - 0.1F - (entity.isBaby() ? 0.45F : 0.9F);
            pose.translate(head.getStepX() * forward, 0.125F, head.getStepZ() * forward);
        }

        super.setupRotations(entity, pose, age, bodyYaw, partialTicks, scale);
    }

    private static String skin(ResidentEntity entity) {
        return entity.skin().isEmpty() ? Looks.byKey(entity.skinKey()) : entity.skin();
    }

    @Override
    public ResourceLocation getTextureLocation(ResidentEntity entity) {
        ResourceLocation custom = ResourceLocation.tryParse(skin(entity));
        return custom != null ? custom : ResourceLocation.parse(Looks.byKey(entity.skinKey()));
    }

    // sobreveste do guerreiro na cor do clã: a textura "_tabardo" só tem o pano, em tons claros
    private static final class TabardLayer extends RenderLayer<ResidentEntity, PlayerModel<ResidentEntity>> {
        TabardLayer(RenderLayerParent<ResidentEntity, PlayerModel<ResidentEntity>> parent) {
            super(parent);
        }

        @Override
        public void render(PoseStack pose, MultiBufferSource buffers, int light, ResidentEntity entity, float swing, float swingAmount, float partialTicks,
            float age, float headYaw, float headPitch) {
            if (entity.tabard() >= 0 && !entity.isInvisible() && entity.skin().contains("/" + Looks.WARRIOR + "/")) {
                ResourceLocation cloth = ResourceLocation.parse(entity.skin().replace(".png", "_tabardo.png"));
                renderColoredCutoutModel(this.getParentModel(), cloth, pose, buffers, light, entity, 0xFF000000 | entity.tabard());
            }
        }
    }
}
