package com.civilization;

import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.resources.ResourceLocation;

final class CartRenderer extends MobRenderer<CartEntity, CartModel> {
    private final CartModel[] models = new CartModel[CartModel.LEVELS];
    private final ResourceLocation[] textures = new ResourceLocation[CartModel.LEVELS];

    CartRenderer(EntityRendererProvider.Context ctx) {
        super(ctx, new CartModel(ctx.bakeLayer(CartModel.layer(1)), 1), 0.9F);
        for (int i = 0; i < CartModel.LEVELS; i++) {
            this.models[i] = i == 0 ? this.model : new CartModel(ctx.bakeLayer(CartModel.layer(i + 1)), i + 1);
            this.textures[i] = ResourceLocation.fromNamespaceAndPath("civilization", "textures/entity/carroca_nv" + (i + 1) + ".png");
        }
    }

    @Override
    public void render(CartEntity cart, float yaw, float partialTick, PoseStack pose, MultiBufferSource buffers, int light) {
        this.model = this.models[cart.cartLevel() - 1];
        super.render(cart, yaw, partialTick, pose, buffers, light);
    }

    @Override
    public ResourceLocation getTextureLocation(CartEntity cart) {
        return this.textures[cart.cartLevel() - 1];
    }

    @Override
    protected boolean shouldShowName(CartEntity cart) {
        return cart.hasCustomName() && super.shouldShowName(cart);
    }
}
