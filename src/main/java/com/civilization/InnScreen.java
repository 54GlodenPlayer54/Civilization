package com.civilization;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Estalagem: candidatos do dia com os atributos e o preço; contratar entrega os recursos do inventário do jogador. */
final class InnScreen extends PanelScreen {
    private static final int W = 330;
    private static final int H = 234;
    private static final int ROW = 30;
    private static final ItemStack[] ICONS = {
        new ItemStack(Items.BREAD), new ItemStack(Items.OAK_LOG), new ItemStack(Items.COBBLESTONE), new ItemStack(Items.EMERALD)
    };
    private final CompoundTag data;
    private final ListTag candidates;
    private int selected;

    InnScreen(CompoundTag data) {
        super(Lang.tr("gui.inn.title"));
        this.data = data;
        this.candidates = data.getList("candidates", 10);
        this.selected = this.candidates.isEmpty() ? -1 : 0;
    }

    @Override
    int panelWidth() {
        return W;
    }

    @Override
    int panelHeight() {
        return H;
    }

    private int listX() {
        return this.left() + 6;
    }

    private int listY() {
        return this.top() + 34;
    }

    private int detailX() {
        return this.left() + 164;
    }

    private CompoundTag candidate(int i) {
        return i >= 0 && i < this.candidates.size() ? this.candidates.getCompound(i) : null;
    }

    private boolean canPay(CompoundTag c) {
        if (this.minecraft.player.isCreative()) {
            return true;
        }

        int[] price = c.getIntArray("price");
        for (int k = 0; k < price.length; k++) {
            if (Inn.count(this.minecraft.player.getInventory(), k) < price[k]) {
                return false;
            }
        }

        return true;
    }

    @Override
    protected void init() {
        BlockPos pos = BlockPos.of(this.data.getLong("pos"));
        String args = pos.getX() + " " + pos.getY() + " " + pos.getZ();
        CompoundTag c = this.candidate(this.selected);
        if (c != null) {
            int index = this.selected;
            Button hire = this.primary(Lang.tr("button.inn_hire"), this.detailX() + 4, this.footY(), 90, 20,
                () -> send("village inn " + args + " hire " + index));
            boolean pay = this.canPay(c);
            hire.active = this.data.getBoolean("owner") && pay;
            hire.setTooltip(Tooltip.create(!this.data.getBoolean("owner") ? Lang.tr("msg.inn_owner")
                : (pay ? Lang.tr("gui.inn.hire_hint") : Lang.tr("msg.inn_cant_pay"))));
        }

        this.button(Lang.tr("button.close"), this.left() + W - 68, this.footY(), 60, 20, this::onClose);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        int x = (int)mx - this.listX() - 2;
        int y = (int)my - this.listY() - 2;
        if (button == 0 && x >= 0 && x < 150 && y >= 0) {
            int i = y / ROW;
            if (i < this.candidates.size() && i != this.selected) {
                this.selected = i;
                this.minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
                this.rebuildWidgets();
                return true;
            }
        }

        return super.mouseClicked(mx, my, button);
    }

    @Override
    public void renderBackground(GuiGraphics g, int mx, int my, float pt) {
        super.renderBackground(g, mx, my, pt);
        Skin.inset(g, this.listX(), this.listY(), 154, 154);
        Skin.panel(g, this.detailX(), this.listY(), 160, 154);
    }

    private static CompoundTag face(CompoundTag c) {
        CompoundTag f = new CompoundTag();
        f.putString("name", c.getString("name"));
        f.putBoolean("female", c.getBoolean("female"));
        f.putString("skin", c.getString("skin"));
        return f;
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        super.render(g, mx, my, pt);
        int cx = this.left() + W / 2;
        long next = this.data.getLong("nextIn");
        Component head = this.data.contains("keeper")
            ? Lang.tr("gui.inn.keeper", this.data.getString("keeper"), this.data.getInt("discount"))
            : Lang.tr("gui.inn.no_keeper");
        Skin.centered(g, this.font, this.fit(head.getString(), W - 16), cx, this.top() + 22, Skin.GOOD);
        // lista de candidatos
        if (this.candidates.isEmpty()) {
            Skin.centered(g, this.font, Lang.tr("gui.inn.empty"), this.listX() + 77, this.listY() + 70, Skin.MUTED);
        }

        for (int i = 0; i < this.candidates.size(); i++) {
            CompoundTag c = this.candidates.getCompound(i);
            int x = this.listX() + 2;
            int y = this.listY() + 2 + i * ROW;
            if (i == this.selected) {
                Skin.selected(g, x, y, 150, ROW);
            } else {
                boolean hover = mx >= x && mx < x + 150 && my >= y && my < y + ROW;
                Skin.row(g, x, y, 150, ROW, i % 2 == 1, hover);
            }

            ResidentFaces.framed(g, face(c), x + 3, y + 3, 22);
            Skin.text(g, this.font, this.fit(c.getString("name"), 118), x + 30, y + 5, Skin.TITLE);
            Skin.text(g, this.font, Lang.tr("gui.inn.total", c.getInt("total")), x + 30, y + 16, this.canPay(c) ? Skin.GOOD : Skin.MUTED);
        }

        Skin.text(g, this.font, Lang.tr("gui.inn.next", next / 1000L, next % 1000L * 60 / 1000L), this.listX() + 2, this.listY() + 156, Skin.MUTED);
        int beds = this.data.getInt("freeBeds");
        Skin.text(g, this.font, this.fit(Lang.tr(beds > 0 ? "gui.inn.beds" : "gui.inn.no_beds", beds).getString(), 150), this.listX() + 2, this.listY() + 165,
            beds > 0 ? Skin.MUTED : Skin.BAD);

        CompoundTag c = this.candidate(this.selected);
        if (c == null) {
            return;
        }

        int x = this.detailX() + 4;
        int y = this.listY() + 4;
        ResidentFaces.framed(g, face(c), x, y, 24);
        Skin.text(g, this.font, this.fit(c.getString("name"), 124), x + 30, y + 2, Skin.TITLE);
        String sub = Lang.tr(c.getBoolean("female") ? "gui.inn.female" : "gui.inn.male").getString();
        if (this.data.getBoolean("cobblemon") && !c.getString("speciesName").isEmpty()) {
            sub = sub + " · " + c.getString("speciesName");
        }

        Personality nature = c.contains("personality") ? Personality.read(c.getString("personality"), net.minecraft.Util.NIL_UUID) : null;
        if (nature != null) {
            sub = sub + " · " + nature.title(c.getBoolean("female")).getString();
        }

        Skin.text(g, this.font, this.fit(sub, 124), x + 30, y + 13, Skin.MUTED);
        int[] attrs = c.getIntArray("attrs");
        int ay = y + 30;
        for (int i = 0; i < attrs.length && i < Social.ATTRS.length; i++) {
            int v = attrs[i];
            Skin.text(g, this.font, this.fit(Social.attrName(i).getString(), 66), x, ay + i * 11, Skin.LABEL);
            Skin.bar(g, x + 68, ay + i * 11, 64, 8, v / 20.0F, v >= 15 ? Skin.BAR_GOOD : (v >= 8 ? Skin.BAR_MEDIUM : Skin.BAR_BAD));
            Skin.text(g, this.font, String.valueOf(v), x + 138, ay + i * 11, v >= 15 ? Skin.GOOD : Skin.LABEL);
        }

        int py = ay + attrs.length * 11 + 4;
        Skin.text(g, this.font, Lang.tr("gui.inn.price"), x, py, Skin.TITLE);
        int[] price = c.getIntArray("price");
        int px = x;
        ItemStack hovered = ItemStack.EMPTY;
        int hoverKind = -1;
        for (int k = 0; k < price.length; k++) {
            if (price[k] <= 0) {
                continue;
            }

            int have = Inn.count(this.minecraft.player.getInventory(), k);
            g.renderItem(ICONS[k], px, py + 10);
            String n = String.valueOf(price[k]);
            Skin.text(g, this.font, n, px + 17, py + 15, have >= price[k] || this.minecraft.player.isCreative() ? Skin.GOOD : Skin.BAD);
            if (mx >= px && mx < px + 16 && my >= py + 10 && my < py + 26) {
                hovered = ICONS[k];
                hoverKind = k;
            }

            px += 22 + this.font.width(n);
        }

        if (nature != null && mx >= x && mx < x + 154 && my >= y && my < y + 24) {
            g.renderTooltip(this.font, this.font.split(nature.description(), 180), mx, my);
        }

        if (hoverKind >= 0) {
            g.renderTooltip(this.font, Lang.tr("gui.inn.kind." + Inn.PRICE_KINDS[hoverKind], Inn.count(this.minecraft.player.getInventory(), hoverKind)), mx, my);
        }
    }
}
