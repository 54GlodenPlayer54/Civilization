package com.civilization;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.WidgetSprites;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

/** Botão com o sprite vanilla; os tipos PRIMARY e DANGER ganham um leve tom verde ou vermelho. */
final class CobbleButton extends Button {
    private static final WidgetSprites BUTTON = new WidgetSprites(
        ResourceLocation.withDefaultNamespace("widget/button"),
        ResourceLocation.withDefaultNamespace("widget/button_disabled"),
        ResourceLocation.withDefaultNamespace("widget/button_highlighted")
    );
    private final Skin.Kind kind;

    CobbleButton(int x, int y, int w, int h, Component message, Skin.Kind kind, Runnable action) {
        super(x, y, w, h, message, b -> action.run(), DEFAULT_NARRATION);
        this.kind = kind;
    }

    @Override
    protected void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        boolean tinted = this.active && this.kind != Skin.Kind.NORMAL;
        g.setColor(tinted ? this.kind.red : 1.0F, tinted ? this.kind.green : 1.0F, tinted ? this.kind.blue : 1.0F, this.alpha);
        RenderSystem.enableBlend();
        RenderSystem.enableDepthTest();
        g.blitSprite(BUTTON.get(this.active, this.isHoveredOrFocused()), this.getX(), this.getY(), this.getWidth(), this.getHeight());
        g.setColor(1.0F, 1.0F, 1.0F, 1.0F);
        int color = this.active ? 0xFFFFFF : 0xA0A0A0;
        this.renderString(g, mc.font, color | Mth.ceil(this.alpha * 255.0F) << 24);
    }
}
