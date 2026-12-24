package com.civilization;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.Util;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource.BufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Matrix4f;

/**
 * Ícone da coroa enquanto a vila espera um prefeito (ver MayorCall): um aviso no canto da tela com a tecla que abre a
 * escolha, e uma coroa flutuando em cima da City Hall, visível através das paredes.
 */
final class MayorIcon {
    static final ResourceLocation CROWN = ResourceLocation.fromNamespaceAndPath(Civilization.ID, "textures/gui/coroa.png");
    // altura do aviso na tela: abaixo dos ícones de efeitos de poção
    private static final int HUD_Y = 56;
    private static BlockPos hall;
    private static String village = "";

    static void init(IEventBus bus) {
        bus.addListener(
            RegisterGuiLayersEvent.class,
            e -> e.registerAboveAll(ResourceLocation.fromNamespaceAndPath(Civilization.ID, "prefeito"), MayorIcon::renderHud)
        );
        NeoForge.EVENT_BUS.addListener(RenderLevelStageEvent.class, MayorIcon::renderWorld);
        NeoForge.EVENT_BUS.addListener(LoggingOut.class, e -> hall = null);
    }

    static void set(CompoundTag tag) {
        hall = tag.contains("pos") ? BlockPos.of(tag.getLong("pos")) : null;
        village = tag.getString("name");
    }

    // altura (em blocos) ocupada pela coroa em cima deste bloco, pros ícones de pedido ficarem acima dela
    static double above(BlockPos pos, double distance) {
        return pos.equals(hall) ? 0.3 + 0.8 * Math.max(1.0, distance / 7.0) : 0.0;
    }

    // tecla do aviso: abre a City Hall já na escolha do prefeito
    static void choose() {
        if (hall != null) {
            PanelScreen.send("village choose_mayor " + hall.getX() + " " + hall.getY() + " " + hall.getZ());
        }
    }

    // coroa em pixels de tela, com um leve balanço
    static void draw(GuiGraphics g, int x, int y) {
        g.blit(CROWN, x, y, 0.0F, 0.0F, 16, 16, 16, 16);
    }

    private static float bob() {
        return (float)Math.sin(Util.getMillis() / 350.0);
    }

    private static void renderHud(GuiGraphics g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        if (hall == null || mc.options.hideGui || mc.player == null || mc.screen instanceof PanelScreen || mc.getDebugOverlay().showDebugScreen()) {
            return;
        }

        Font font = mc.font;
        Component title = Lang.tr("gui.mayor_icon.title");
        Component hint = Lang.tr("gui.mayor_icon.key", ClientKeys.CHOOSE_MAYOR.getTranslatedKeyMessage(), village);
        String line = font.width(hint) <= 150 ? hint.getString() : font.plainSubstrByWidth(hint.getString(), 144) + "...";
        int w = 28 + Math.max(font.width(title), font.width(line)) + 6;
        int x = g.guiWidth() - w - 4;
        Skin.window(g, x, HUD_Y, w, 28);
        draw(g, x + 7, HUD_Y + 6 + Math.round(bob()));
        g.drawString(font, title, x + 28, HUD_Y + 6, Skin.GOLD, false);
        g.drawString(font, line, x + 28, HUD_Y + 16, Skin.LABEL, false);
    }

    private static void renderWorld(RenderLevelStageEvent event) {
        Minecraft mc = Minecraft.getInstance();
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES || hall == null || mc.options.hideGui) {
            return;
        }

        Vec3 cam = event.getCamera().getPosition();
        Vec3 at = new Vec3(hall.getX() + 0.5, hall.getY() + 1.75 + 0.08 * bob(), hall.getZ() + 0.5);
        // de longe a coroa cresce para continuar fácil de ver
        float size = (float)Math.max(1.0, cam.distanceTo(at) / 7.0);
        PoseStack pose = event.getPoseStack();
        BufferSource buffers = mc.renderBuffers().bufferSource();
        buffers.endBatch();
        // textSeeThrough não desliga o teste de profundidade sozinho: sem isto a coroa some atrás das paredes
        RenderSystem.disableDepthTest();
        pose.pushPose();
        pose.translate(at.x - cam.x, at.y - cam.y, at.z - cam.z);
        pose.mulPose(event.getCamera().rotation());
        pose.scale(size, size, size);
        Matrix4f m = pose.last().pose();
        VertexConsumer quad = buffers.getBuffer(RenderType.textSeeThrough(CROWN));
        quad.addVertex(m, -0.4F, 0.8F, 0.0F).setColor(-1).setUv(0.0F, 0.0F).setLight(LightTexture.FULL_BRIGHT);
        quad.addVertex(m, -0.4F, 0.0F, 0.0F).setColor(-1).setUv(0.0F, 1.0F).setLight(LightTexture.FULL_BRIGHT);
        quad.addVertex(m, 0.4F, 0.0F, 0.0F).setColor(-1).setUv(1.0F, 1.0F).setLight(LightTexture.FULL_BRIGHT);
        quad.addVertex(m, 0.4F, 0.8F, 0.0F).setColor(-1).setUv(1.0F, 0.0F).setLight(LightTexture.FULL_BRIGHT);
        pose.scale(0.025F, -0.025F, 0.025F);
        Component title = Lang.tr("gui.mayor_icon.title");
        mc.font.drawInBatch(title, -mc.font.width(title) / 2.0F, 2.0F, 0xFFFFD54A, false, pose.last().pose(), buffers,
            Font.DisplayMode.SEE_THROUGH, 0x60000000, LightTexture.FULL_BRIGHT);
        buffers.endBatch();
        pose.popPose();
        RenderSystem.enableDepthTest();
    }
}
