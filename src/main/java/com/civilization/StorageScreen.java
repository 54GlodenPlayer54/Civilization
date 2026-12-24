package com.civilization;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;

final class StorageScreen extends AbstractContainerScreen<StorageMenu> {
    StorageScreen(StorageMenu storageMenu, Inventory inventory, Component text) {
        super(storageMenu, inventory, text);
        this.imageWidth = 176;
        this.imageHeight = 226;
        this.titleLabelX = 8;
        this.titleLabelY = 7;
        this.inventoryLabelX = 8;
        this.inventoryLabelY = 133;
    }

    @Override
    public void render(GuiGraphics graphics, int n, int count, float amount) {
        super.render(graphics, n, count, amount);
        this.renderTooltip(graphics, n, count);
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float amount, int n, int count) {
        Skin.window(graphics, this.leftPos, this.topPos, this.imageWidth, this.imageHeight);

        for (Slot slot : this.menu.slots) {
            Skin.slot(graphics, this.leftPos + slot.x - 1, this.topPos + slot.y - 1);
        }
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int n, int count) {
        Skin.area(0, this.imageWidth);
        graphics.drawString(this.font, this.title, this.titleLabelX, this.titleLabelY, Skin.LABEL, false);
        graphics.drawString(this.font, this.playerInventoryTitle, this.inventoryLabelX, this.inventoryLabelY, Skin.LABEL, false);
    }
}
