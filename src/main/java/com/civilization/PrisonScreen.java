package com.civilization;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;

/** Prisão do Quartel: quem está em cada cela, por quê, quanto falta e o botão de soltar. */
final class PrisonScreen extends PanelScreen {
    private static final int W = 260;
    private static final int H = 236;
    private static final int ROW = 26;
    private static final int ROWS = 5;
    private final CompoundTag data;
    private final ListTag prisoners;

    PrisonScreen(CompoundTag data) {
        super(Lang.tr("gui.prison.title"));
        this.data = data;
        this.prisoners = data.getList("prisoners", 10);
    }

    @Override
    int panelWidth() {
        return W;
    }

    @Override
    int panelHeight() {
        return H;
    }

    private int listY() {
        return this.top() + 36;
    }

    @Override
    protected void init() {
        BlockPos pos = BlockPos.of(this.data.getLong("pos"));
        String args = pos.getX() + " " + pos.getY() + " " + pos.getZ();
        boolean manage = this.data.getBoolean("manage");
        for (int i = 0; i < this.prisoners.size() && i < ROWS; i++) {
            CompoundTag p = this.prisoners.getCompound(i);
            String id = p.getString("id");
            Button free = this.danger(Lang.tr("button.prison_release"), this.left() + W - 62, this.listY() + i * ROW + 3, 52, 20,
                () -> send("prison release " + args + " " + id));
            free.active = manage;
            free.setTooltip(Tooltip.create(Lang.tr(manage ? (p.getBoolean("resident") ? "tooltip.prison_release_resident" : "tooltip.prison_release_thief")
                : "prison.no_perm")));
        }

        this.button(Lang.tr("button.close"), this.left() + W - 68, this.footY(), 60, 20, this::onClose);
    }

    @Override
    public void renderBackground(GuiGraphics g, int mx, int my, float pt) {
        super.renderBackground(g, mx, my, pt);
        Skin.inset(g, this.left() + 6, this.listY() - 2, W - 12, ROWS * ROW + 3);
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        super.render(g, mx, my, pt);
        var access = this.minecraft.level.registryAccess();
        int capacity = this.data.getInt("capacity");
        Skin.text(g, this.font, this.fit(Lang.tr("gui.prison.cells", this.prisoners.size(), capacity).getString(), W - 16), this.left() + 8, this.top() + 22,
            capacity == 0 ? Skin.BAD : Skin.LABEL);
        if (this.prisoners.isEmpty()) {
            Skin.centered(g, this.font, Lang.tr(capacity == 0 ? "gui.prison.no_cells" : "gui.prison.empty"), this.left() + W / 2, this.listY() + 50, Skin.MUTED);
        }

        Component tip = null;
        for (int i = 0; i < this.prisoners.size() && i < ROWS; i++) {
            CompoundTag p = this.prisoners.getCompound(i);
            int x = this.left() + 7;
            int y = this.listY() + i * ROW;
            Skin.row(g, x, y, W - 14, ROW, i % 2 == 1, false);
            ResidentFaces.framed(g, p, x + 3, y + 3, 20);
            Skin.text(g, this.font, this.fit(p.getString("name"), W - 100), x + 28, y + 3, Skin.TITLE);
            Component crime = Lang.read(p.getString("crime"), access);
            long left = p.getLong("left");
            Component when = left < 0 ? Lang.tr("gui.prison.until_released")
                : Lang.tr("gui.prison.days_left", String.format(java.util.Locale.ROOT, "%.1f", left / 24000.0));
            Component line = crime.copy().append(" · ").append(when);
            String fitted = this.fit(line.getString(), W - 100);
            Skin.text(g, this.font, fitted, x + 28, y + 14, p.getBoolean("resident") ? Skin.BAD : Skin.MUTED);
            if (!fitted.equals(line.getString()) && mx >= x && mx < x + W - 70 && my >= y && my < y + ROW) {
                tip = line;
            }
        }

        if (this.prisoners.size() > ROWS) {
            Skin.text(g, this.font, Lang.tr("gui.prison.more", this.prisoners.size() - ROWS), this.left() + 8, this.listY() + ROWS * ROW + 4, Skin.MUTED);
        }

        if (this.data.getBoolean("oldCells") && capacity > 0) {
            Skin.wrapped(g, this.font, Lang.tr("gui.prison.old_cells"), this.left() + 8, this.footY() - 22, W - 16, Skin.MUTED, false);
        }

        Skin.text(g, this.font, this.fit(this.data.getString("village"), 150), this.left() + 8, this.footY() + 6, Skin.MUTED);
        if (tip != null) {
            g.renderTooltip(this.font, this.font.split(tip, 220), mx, my);
        }
    }
}
