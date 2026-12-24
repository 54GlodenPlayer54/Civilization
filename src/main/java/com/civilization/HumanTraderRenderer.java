package com.civilization;

import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.npc.WanderingTrader;
import com.mojang.blaze3d.vertex.PoseStack;

/** O mascate (e qualquer vendedor ambulante) aparece como humano, com o modelo de jogador, em vez de villager. */
final class HumanTraderRenderer extends HumanoidMobRenderer<WanderingTrader, PlayerModel<WanderingTrader>> {
    private final PlayerModel<WanderingTrader> wide;
    private final PlayerModel<WanderingTrader> slim;

    HumanTraderRenderer(EntityRendererProvider.Context context) {
        super(context, new PlayerModel<>(context.bakeLayer(ModelLayers.PLAYER), false), 0.5F);
        this.wide = this.model;
        this.slim = new PlayerModel<>(context.bakeLayer(ModelLayers.PLAYER_SLIM), true);
    }

    // sexo e nome vêm do próprio nome do mascate ("merchant.name.female", nome); sem ele, sempre os mesmos para o mesmo vendedor
    private static String skin(WanderingTrader trader) {
        int id = trader.getUUID().hashCode();
        if (trader.getCustomName() != null && trader.getCustomName().getContents() instanceof TranslatableContents name
            && name.getKey().contains("merchant.name") && name.getArgs().length > 0) {
            return Looks.byName(Names.original(name.getArgs()[0]), name.getKey().endsWith(".female"), id);
        }

        return Looks.byName(trader.getUUID().toString(), (id & 1) == 0, id >> 1);
    }

    @Override
    public void render(WanderingTrader trader, float yaw, float partialTicks, PoseStack pose, MultiBufferSource buffers, int light) {
        this.model = Looks.slim(skin(trader)) ? this.slim : this.wide;
        super.render(trader, yaw, partialTicks, pose, buffers, light);
    }

    @Override
    public ResourceLocation getTextureLocation(WanderingTrader trader) {
        return ResourceLocation.parse(skin(trader));
    }
}
