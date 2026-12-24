package com.civilization;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

/** Lista de materiais de uma obra, com troca entre as obras da vila e filtro do que falta. */
final class MaterialsScreen extends PanelScreen {
    private static final int ROW = 18;
    private static final int W = 320;
    private static boolean onlyMissing;
    private final CompoundTag data;
    private final ListTag all;
    private final ListTag sites;
    private final int index;
    // blocos básicos que a Oficina usa para fazer o que falta (vazio = nada a fabricar)
    private final ListTag basics;
    private ListTag entries;
    private int scroll;
    private boolean dragging;

    MaterialsScreen(CompoundTag tag) {
        super(Lang.tr("gui.materials"));
        this.data = tag;
        this.all = tag.getList("entries", 10);
        this.sites = tag.getList("sites", 8);
        this.index = tag.getInt("index");
        this.basics = tag.getList("basics", 10);
        this.filter();
    }

    private void filter() {
        if (!onlyMissing) {
            this.entries = this.all;
            return;
        }

        this.entries = new ListTag();
        for (int i = 0; i < this.all.size(); i++) {
            if (this.all.getCompound(i).getInt("missing") > 0) {
                this.entries.add(this.all.getCompound(i));
            }
        }
    }

    private int missingCount() {
        int n = 0;
        for (int i = 0; i < this.all.size(); i++) {
            if (this.all.getCompound(i).getInt("missing") > 0) {
                n++;
            }
        }

        return n;
    }

    private int visible() {
        return Math.max(1, Math.min(Math.max(1, this.entries.size()), Math.min(9, (this.height - 100 - this.adminRow() - (this.basics == null || this.basics.isEmpty() ? 0 : 22)) / ROW)));
    }

    private int maxScroll() {
        return Math.max(0, this.entries.size() - this.visible());
    }

    @Override
    int panelWidth() {
        return W;
    }

    @Override
    int panelHeight() {
        return 96 + this.adminRow() + this.extra() + this.visible() * ROW;
    }

    private int extra() {
        return this.basics.isEmpty() ? 0 : 22;
    }

    // linha do botão "Construir agora", que só o admin vê
    private int adminRow() {
        return this.data.getBoolean("admin") ? 22 : 0;
    }

    private int listY() {
        return this.top() + 60 + this.extra();
    }

    private static ItemStack stack(CompoundTag t) {
        return new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(t.getString("item"))));
    }

    @Override
    protected void init() {
        this.scroll = Math.max(0, Math.min(this.scroll, this.maxScroll()));
        int fy = this.footY();
        int x = this.left() + 8;
        if (this.sites.size() > 1) {
            int n = this.sites.size();
            Button prev = this.button("◀", x, this.top() + 21, 20, 16, () -> send("build materials " + ((this.index - 1 + n) % n)));
            prev.setTooltip(Tooltip.create(Lang.tr("gui.materials.prev_site")));
            Button next = this.button("▶", this.left() + W - 28, this.top() + 21, 20, 16, () -> send("build materials " + ((this.index + 1) % n)));
            next.setTooltip(Tooltip.create(Lang.tr("gui.materials.next_site")));
        }

        if (this.data.contains("hut")) {
            BlockPos hut = BlockPos.of(this.data.getLong("hut"));
            Button back = this.button(Lang.tr("button.back_to_hut"), x, fy, 64, 20, () -> send("hut open " + hut.getX() + " " + hut.getY() + " " + hut.getZ()));
            back.setTooltip(Tooltip.create(Lang.tr("gui.materials.back_hint")));
        }

        Button f = this.button(Lang.tr(onlyMissing ? "button.show_all" : "button.only_missing"), x + 68, fy, 96, 20, () -> {
            onlyMissing = !onlyMissing;
            this.filter();
            this.scroll = 0;
            this.rebuildWidgets();
        });
        f.setTooltip(Tooltip.create(Lang.tr("gui.materials.filter_hint")));
        if (this.minecraft.player.isCreative()) {
            boolean free = this.data.getBoolean("free");
            Button b = this.primary(Lang.tr(free ? "button.use_materials" : "button.skip_materials"), x + 168, fy, 84, 20, () -> send("build free " + this.index));
            b.setTooltip(Tooltip.create(Lang.tr(free ? "gui.materials.use_hint" : "gui.materials.skip_hint")));
        }

        if (this.data.getBoolean("admin")) {
            BlockPos chest = BlockPos.of(this.data.getLong("chest"));
            Button now = this.primary(Lang.tr("button.finish_now"), x, fy - 22, W - 16, 20, () -> {
                send("build finish " + chest.getX() + " " + chest.getY() + " " + chest.getZ());
                this.onClose();
            });
            now.setTooltip(Tooltip.create(Lang.tr("gui.hut.finish_now_hint")));
        }

        this.button(Lang.tr("button.close"), this.left() + W - 58, fy, 50, 20, this::onClose);
    }

    private int[] bar() {
        if (this.maxScroll() <= 0) {
            return null;
        }

        return new int[]{this.left() + W - 12, this.listY(), this.visible() * ROW - 1};
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        int[] b = this.bar();
        if (button == 0 && b != null && mx >= b[0] - 2 && mx < b[0] + 6 && my >= b[1] && my < b[1] + b[2]) {
            this.dragging = true;
            this.scroll = Skin.scrollAt(my, b[1], b[2], this.visible(), this.entries.size());
            return true;
        }

        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        int[] b = this.bar();
        if (this.dragging && b != null) {
            this.scroll = Skin.scrollAt(my, b[1], b[2], this.visible(), this.entries.size());
            return true;
        }

        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        this.dragging = false;
        return super.mouseReleased(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double dx, double dy) {
        this.scroll = Math.max(0, Math.min(this.scroll - (int)Math.signum(dy), this.maxScroll()));
        return true;
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        super.render(g, mx, my, pt);
        int cx = this.left() + W / 2;
        String title = Names.plan(this.data.getString("title")).getString();
        if (this.sites.size() > 1) {
            title = Lang.tr("gui.materials.site_of", this.index + 1, this.sites.size(), title).getString();
        }

        Skin.centered(g, this.font, this.fit(title, W - 64), cx, this.top() + 25, Skin.TITLE);
        BlockPos chest = BlockPos.of(this.data.getLong("chest"));
        Skin.centered(g, this.font, Lang.tr("gui.chest_at", chest.toShortString()), cx, this.top() + 39, Skin.MUTED);
        int miss = this.missingCount();
        Component status = this.data.getBoolean("free") ? Lang.tr("gui.hut.free_mode")
            : (miss == 0 ? Lang.tr("gui.materials.complete") : Lang.tr("gui.materials.missing_count", miss, this.all.size()));
        Skin.centered(g, this.font, status, cx, this.top() + 49, miss == 0 ? Skin.GOOD : Skin.BAD);

        // linha da Oficina: o que entregar no armazém para ela fazer as peças marcadas com ⚒
        Component craftTip = null;
        if (!this.basics.isEmpty()) {
            int by = this.top() + 60;
            boolean shop = this.data.getBoolean("workshop");
            Skin.text(g, this.font, Lang.tr(shop ? "gui.materials.workshop" : "gui.materials.no_workshop"), this.left() + 8, by + 5, shop ? Skin.GOLD : Skin.BAD);
            int bx = this.left() + 8 + this.font.width(Lang.tr(shop ? "gui.materials.workshop" : "gui.materials.no_workshop")) + 4;
            for (int i = 0; i < this.basics.size(); i++) {
                CompoundTag t = this.basics.getCompound(i);
                ItemStack s = stack(t);
                String n = t.getInt("have") + "/" + t.getInt("count");
                if (bx + 18 + this.font.width(n) > this.left() + W - 8) {
                    break;
                }

                g.renderItem(s, bx, by + 1);
                Skin.text(g, this.font, n, bx + 17, by + 5, t.getInt("have") >= t.getInt("count") ? Skin.GOOD : Skin.BAD);
                if (mx >= bx && mx < bx + 16 && my >= by + 1 && my < by + 17) {
                    craftTip = Lang.tr("gui.materials.basic_tip", s.getHoverName(), t.getInt("count"), t.getInt("have"));
                }

                bx += 22 + this.font.width(n);
            }
        }

        boolean bar = this.maxScroll() > 0;
        int rw = W - 16 - (bar ? 8 : 0);
        if (this.entries.isEmpty()) {
            Skin.centered(g, this.font, Lang.tr("gui.materials.nothing_missing"), cx, this.listY() + 5, Skin.GOOD);
        }

        ItemStack hovered = ItemStack.EMPTY;
        for (int i = 0; i < this.visible() && this.scroll + i < this.entries.size(); i++) {
            CompoundTag e = this.entries.getCompound(this.scroll + i);
            ItemStack stack = new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(e.getString("item"))));
            int y = this.listY() + i * ROW;
            int total = e.getInt("total");
            int missing = e.getInt("missing");
            Skin.row(g, this.left() + 8, y, rw, 17, i % 2 == 1, false);
            g.renderItem(stack, this.left() + 10, y);
            String count = (total - missing) + "/" + total;
            String name = e.getString("label").isEmpty()
                ? stack.getHoverName().getString()
                : Lang.read(e.getString("label"), this.minecraft.level.registryAccess()).getString();
            int right = this.left() + 8 + rw - 4;
            boolean craft = e.contains("craft") && missing > 0;
            int craftW = 0;
            if (craft) {
                // ⚒ + o bloco básico de que é feito
                ListTag from = e.getList("craft", 10);
                String mark = "⚒";
                craftW = this.font.width(mark) + 2 + from.size() * 17 + 4;
                int cx2 = right - this.font.width(count) - craftW;
                Skin.text(g, this.font, mark, cx2, y + 5, Skin.GOLD);
                for (int k = 0; k < from.size(); k++) {
                    g.renderItem(stack(from.getCompound(k)), cx2 + this.font.width(mark) + 2 + k * 17, y);
                }
            }

            Skin.text(g, this.font, this.fit(name, rw - 34 - this.font.width(count) - craftW), this.left() + 30, y + 5, Skin.TITLE);
            Skin.text(g, this.font, count, right - this.font.width(count), y + 5, missing == 0 ? Skin.GOOD : Skin.BAD);
            if (mx >= this.left() + 8 && mx < this.left() + 8 + rw && my >= y && my < y + 17) {
                hovered = stack;
                if (craft) {
                    MutableComponent from = Component.empty();
                    ListTag list = e.getList("craftFor", 10);
                    for (int k = 0; k < list.size(); k++) {
                        from.append(k == 0 ? "" : ", ").append(list.getCompound(k).getInt("count") + " ").append(stack(list.getCompound(k)).getHoverName());
                    }

                    craftTip = Lang.tr(this.data.getBoolean("workshop") ? "gui.materials.craft_tip" : "gui.materials.craft_tip_no_shop", stack.getHoverName(), missing, from);
                }
            }
        }

        int[] b = this.bar();
        if (b != null) {
            Skin.scrollbar(g, b[0], b[1], b[2], this.scroll, this.visible(), this.entries.size());
        }

        if (craftTip != null) {
            g.renderTooltip(this.font, this.font.split(craftTip, 220), mx, my);
        } else if (!hovered.isEmpty()) {
            g.renderTooltip(this.font, hovered, mx, my);
        }
    }
}
