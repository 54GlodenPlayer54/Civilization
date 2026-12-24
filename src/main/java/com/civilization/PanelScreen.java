package com.civilization;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

abstract class PanelScreen extends Screen {
    PanelScreen(Component text) {
        super(text);
    }

    abstract int panelWidth();

    abstract int panelHeight();

    int left() {
        return (this.width - this.panelWidth()) / 2;
    }

    int top() {
        return Math.max(1, (this.height - this.panelHeight()) / 2);
    }

    int footY() {
        return this.top() + this.panelHeight() - 28;
    }

    static void send(String text) {
        Minecraft.getInstance().player.connection.sendCommand("civilization " + text);
    }

    static String quote(String text) {
        return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    Button button(Component text, int n, int count, int index, int total, Runnable runnable) {
        return this.addRenderableWidget(new CobbleButton(n, count, index, total, text, Skin.Kind.NORMAL, runnable));
    }

    Button button(String text, int n, int count, int index, int total, Runnable runnable) {
        return this.button(Component.literal(text), n, count, index, total, runnable);
    }

    Button primary(Component text, int n, int count, int index, int total, Runnable runnable) {
        return this.addRenderableWidget(new CobbleButton(n, count, index, total, text, Skin.Kind.PRIMARY, runnable));
    }

    Button danger(Component text, int n, int count, int index, int total, Runnable runnable) {
        return this.addRenderableWidget(new CobbleButton(n, count, index, total, text, Skin.Kind.DANGER, runnable));
    }

    EditBox field(int n, int count, int index, int total, Component text) {
        return this.addRenderableWidget(new CobbleEditBox(this.font, n, count, index, total, text));
    }

    // Corta o texto que não cabe. Nome de morador ou de cidade de NPC vira o do idioma do jogo
    String fit(String text, int n) {
        String line = Names.text(text);
        return this.font.width(line) <= n ? line : this.font.plainSubstrByWidth(line, n - this.font.width("...")) + "...";
    }

    @Override
    public boolean keyPressed(int n, int count, int index) {
        if (!(this.getFocused() instanceof EditBox) && this.minecraft.options.keyInventory.matches(n, count)) {
            this.onClose();
            return true;
        } else {
            return super.keyPressed(n, count, index);
        }
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int n, int count, float amount) {
        int left = this.left();
        int top = this.top();
        int panelWidth = this.panelWidth();
        int panelHeight = this.panelHeight();
        if (this.minecraft != null && this.minecraft.level != null) {
            this.renderTransparentBackground(graphics);
        } else {
            super.renderBackground(graphics, n, count, amount);
        }

        Skin.area(left, left + panelWidth);
        Skin.window(graphics, left, top, panelWidth, panelHeight);
        Skin.centered(graphics, this.font, this.getTitle(), left + panelWidth / 2, top + 6, Skin.TITLE);
        graphics.fill(left + 7, top + 16, left + panelWidth - 7, top + 17, Skin.SHADE);
        graphics.fill(left + 7, top + 17, left + panelWidth - 7, top + 18, Skin.LIGHT);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
