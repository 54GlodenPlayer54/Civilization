package com.civilization;

import net.minecraft.client.model.HierarchicalModel;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

/**
 * Modelo da carroça, um por nível (as caixas ficam em CartShapes):
 * 1 = carrinho de mão, 2 = carroça de fazenda, 3 = reforçada, 4 = coberta.
 */
final class CartModel extends HierarchicalModel<CartEntity> {
    static final int LEVELS = 4;
    private final ModelPart root;
    private final ModelPart[] front;
    private final ModelPart[] back;
    private final ModelPart lamp;
    private final float frontRadius = 6.0F;
    private final float backRadius;

    CartModel(ModelPart root, int level) {
        this.root = root;
        this.front = level == 1 ? new ModelPart[0] : wheels(root, "front");
        this.back = wheels(root, "back");
        this.lamp = level == 4 ? root.getChild("lamp") : null;
        this.backRadius = level == 4 ? 8.0F : 7.0F;
    }

    static ModelLayerLocation layer(int level) {
        return new ModelLayerLocation(ResourceLocation.fromNamespaceAndPath("civilization", "carroca_nv" + level), "main");
    }

    private static ModelPart[] wheels(ModelPart root, String axle) {
        return new ModelPart[]{root.getChild("wheel_" + axle + "_l"), root.getChild("wheel_" + axle + "_r")};
    }

    @Override
    public ModelPart root() {
        return this.root;
    }

    @Override
    public void setupAnim(CartEntity cart, float limbSwing, float limbSwingAmount, float age, float yaw, float pitch) {
        // limbSwing anda 4 por bloco: a roda gira a distância andada dividida pelo raio (em pixels)
        float pixels = limbSwing * 4.0F;
        for (ModelPart wheel : this.front) {
            wheel.xRot = pixels / this.frontRadius;
        }

        for (ModelPart wheel : this.back) {
            wheel.xRot = pixels / this.backRadius;
        }

        if (this.lamp != null) {
            float sway = 0.03F + 0.16F * Math.min(1.0F, limbSwingAmount);
            this.lamp.xRot = Mth.sin(age * 0.17F) * sway;
            this.lamp.zRot = Mth.cos(age * 0.13F) * sway * 0.6F;
        }
    }
}
