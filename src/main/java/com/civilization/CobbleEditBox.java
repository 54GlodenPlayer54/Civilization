package com.civilization;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.WidgetSprites;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/** Campo de texto com o sprite vanilla, mas com a área de clique cobrindo a moldura inteira. */
final class CobbleEditBox extends EditBox {
    private static final WidgetSprites FIELD = new WidgetSprites(
        ResourceLocation.withDefaultNamespace("widget/text_field"),
        ResourceLocation.withDefaultNamespace("widget/text_field_highlighted")
    );
    private final int frameX;
    private final int frameY;
    private final int frameW;
    private final int frameH;

    CobbleEditBox(Font font, int x, int y, int w, int h, Component message) {
        super(font, x + 4, y + (h - 8) / 2, w - 8, 8, message);
        this.setBordered(false);
        this.frameX = x;
        this.frameY = y;
        this.frameW = w;
        this.frameH = h;
    }

    @Override
    public void renderWidget(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        if (this.isVisible()) {
            g.blitSprite(FIELD.get(this.isActive(), this.isFocused()), this.frameX, this.frameY, this.frameW, this.frameH);
            super.renderWidget(g, mouseX, mouseY, partialTick);
        }
    }

    private boolean inside(double x, double y) {
        return x >= this.frameX && x < this.frameX + this.frameW && y >= this.frameY && y < this.frameY + this.frameH;
    }

    @Override
    protected boolean clicked(double x, double y) {
        return this.active && this.visible && this.inside(x, y);
    }

    @Override
    public boolean isMouseOver(double x, double y) {
        return this.active && this.visible && this.inside(x, y);
    }
}
