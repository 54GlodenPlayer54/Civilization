package com.civilization;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;

final class FoundScreen extends PanelScreen {
    private final BlockPos pos;
    private String name;

    FoundScreen(CompoundTag tag) {
        super(Lang.tr("gui.found_village"));
        this.pos = BlockPos.of(tag.getLong("pos"));
        this.name = Lang.tr("gui.default_village", tag.getString("player")).getString();
    }

    @Override
    int panelWidth() {
        return 200;
    }

    @Override
    int panelHeight() {
        return 96;
    }

    @Override
    protected void init() {
        EditBox field = this.field(this.left() + 10, this.top() + 34, 180, 18, Lang.tr("gui.village_name"));
        field.setMaxLength(32);
        field.setValue(this.name);
        field.setResponder(name -> this.name = name);
        this.setInitialFocus(field);
        this.primary(Lang.tr("button.found"), this.left() + 10, this.footY(), 110, 20, this::found);
        this.button(Lang.tr("button.later"), this.left() + 124, this.footY(), 66, 20, this::onClose);
    }

    private void found() {
        this.onClose();
        send("village found " + this.pos.getX() + " " + this.pos.getY() + " " + this.pos.getZ() + " " + quote(this.name));
    }

    @Override
    public boolean keyPressed(int n, int count, int index) {
        if (n != 257 && n != 335) {
            return super.keyPressed(n, count, index);
        } else {
            this.found();
            return true;
        }
    }

    @Override
    public void render(GuiGraphics graphics, int n, int count, float amount) {
        super.render(graphics, n, count, amount);
        Skin.text(graphics, this.font, Lang.tr("gui.village_name"), this.left() + 10, this.top() + 23, 14737632);
    }
}
