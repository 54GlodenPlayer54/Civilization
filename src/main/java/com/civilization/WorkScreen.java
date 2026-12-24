package com.civilization;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

/**
 * Tela de um local de trabalho (Fazenda, Madeireira, Pedreira...): mostra quem trabalha ali e deixa
 * colocar, trocar ou dispensar o trabalhador.
 */
final class WorkScreen extends PanelScreen {
    private static final int VISIBLE = 4;
    private static final int ROW_H = 22;

    private final CompoundTag data;
    private final Job job;
    private final CompoundTag worker;
    private final ListTag free = new ListTag();
    private int scroll;
    // slot da semente/muda de referência (Fazenda, Madeireira, Pomar de Apricorn)
    private final boolean refSlot;
    // quartel: ordens dos guardas (ronda ou escolta)
    private final boolean guards;
    private final ItemStack reference;
    private boolean picking;
    private static final int REF_H = 26;
    private static final int PICK_MAX = 9;

    WorkScreen(CompoundTag data) {
        super(Component.empty());
        this.data = data;
        this.job = Job.byName(data.getString("job"));
        int workerIndex = data.getInt("worker");
        CompoundTag found = null;
        ListTag all = data.getList("residents", 10);
        for (int i = 0; i < all.size(); i++) {
            CompoundTag r = all.getCompound(i);
            if (r.getInt("index") == workerIndex) {
                found = r;
            } else {
                this.free.add(r);
            }
        }

        this.worker = found;
        this.refSlot = data.getBoolean("refSlot");
        this.guards = data.getBoolean("guards");
        net.minecraft.resources.ResourceLocation key = net.minecraft.resources.ResourceLocation.tryParse(data.getString("reference"));
        net.minecraft.world.item.Item item = key == null || data.getString("reference").isEmpty()
            ? net.minecraft.world.item.Items.AIR
            : net.minecraft.core.registries.BuiltInRegistries.ITEM.get(key);
        this.reference = new ItemStack(item);
    }

    private int refY() {
        return this.top() + 82;
    }

    // sementes/mudas que servem de referência, tiradas do inventário do jogador (uma de cada tipo)
    private java.util.List<ItemStack> candidates() {
        java.util.List<ItemStack> out = new java.util.ArrayList<>();
        if (this.minecraft == null || this.minecraft.player == null) {
            return out;
        }
        var inv = this.minecraft.player.getInventory();
        for (int i = 0; i < inv.getContainerSize() && out.size() < PICK_MAX; i++) {
            ItemStack st = inv.getItem(i);
            if (!st.isEmpty() && Reference.accepts(this.job, st) && out.stream().noneMatch(o -> o.is(st.getItem()))) {
                out.add(new ItemStack(st.getItem()));
            }
        }
        return out;
    }

    private String refHint() {
        return switch (this.job) {
            case FAZENDEIRO -> "seed";
            case APRICORN -> "apricorn";
            default -> "sapling";
        };
    }

    private boolean in(double mx, double my, int x, int y) {
        return mx >= x && mx < x + 18 && my >= y && my < y + 18;
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (this.refSlot && button == 0) {
            int x = this.left() + 10;
            int y = this.refY();
            if (this.in(mx, my, x, y)) {
                this.picking = !this.picking;
                this.rebuildWidgets();
                return true;
            }
            if (this.picking) {
                java.util.List<ItemStack> list = this.candidates();
                for (int i = 0; i < list.size(); i++) {
                    if (this.in(mx, my, x + 26 + i * 18, y)) {
                        BlockPos pos = BlockPos.of(this.data.getLong("pos"));
                        send("village reference " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + " " + this.job.name() + " "
                            + net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(list.get(i).getItem()));
                        this.picking = false;
                        return true;
                    }
                }
            }
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public Component getTitle() {
        return this.minecraft == null || this.minecraft.level == null
            ? Component.empty()
            : Lang.read(this.data.getString("place"), this.minecraft.level.registryAccess())
                .copy()
                .append(" · ")
                .append(Lang.tr("gui.level_short", Math.max(1, this.data.getInt("level"))));
    }

    @Override
    int panelWidth() {
        return 240;
    }

    @Override
    int panelHeight() {
        return 214 + (this.refSlot || this.guards ? REF_H : 0);
    }

    private int listY() {
        return this.top() + 92 + (this.refSlot || this.guards ? REF_H : 0);
    }

    private String args() {
        BlockPos pos = BlockPos.of(this.data.getLong("pos"));
        return pos.getX() + " " + pos.getY() + " " + pos.getZ() + " " + this.job.name() + " ";
    }

    private int maxScroll() {
        return Math.max(0, this.free.size() - VISIBLE);
    }

    @Override
    protected void init() {
        boolean owner = this.data.getBoolean("owner");
        String args = this.args();
        int right = this.left() + this.panelWidth() - 8;
        if (this.worker != null) {
            Button inv = this.button(Lang.tr("button.inventory"), right - 136, this.top() + 54, 66, 20, () -> send("village work " + args + "inventory"));
            inv.active = this.data.getBoolean("items");
            Button fire = this.danger(Lang.tr("button.fire"), right - 66, this.top() + 54, 66, 20, () -> send("village work " + args + "fire"));
            fire.active = owner;
        }

        if (this.refSlot && !this.picking && !this.reference.isEmpty()) {
            BlockPos pos = BlockPos.of(this.data.getLong("pos"));
            Button clear = this.button(Lang.tr("button.ref_clear"), right - 50, this.refY() - 1, 50, 20,
                () -> send("village reference " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + " " + this.job.name() + " none"));
            clear.active = this.data.getBoolean("items");
        }

        if (this.guards) {
            boolean can = this.data.getBoolean("canOrder");
            boolean mine = this.data.getBoolean("escortMe");
            boolean escorting = this.data.contains("escort");
            BlockPos pos = BlockPos.of(this.data.getLong("pos"));
            String cmd = "village guards " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + " ";
            Button patrol = this.button(Lang.tr("button.guards_patrol"), right - 120, this.refY() - 1, 48, 20, () -> send(cmd + "patrol"));
            patrol.active = can && escorting;
            patrol.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Lang.tr("tooltip.guards_patrol")));
            Button escort = this.primary(Lang.tr("button.guards_escort"), right - 70, this.refY() - 1, 70, 20, () -> send(cmd + "escort"));
            escort.active = can && !mine && this.data.getInt("guardCount") > 0;
            escort.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Lang.tr("tooltip.guards_escort")));
        }

        boolean bar = this.free.size() > VISIBLE;
        int bx = right - 56 - (bar ? 8 : 0);
        for (int i = 0; i < VISIBLE && this.scroll + i < this.free.size(); i++) {
            int index = this.free.getCompound(this.scroll + i).getInt("index");
            Component label = Lang.tr(this.worker == null ? "button.assign" : "button.swap");
            Button b = this.primary(label, bx, this.listY() + i * ROW_H + 1, 54, 20, () -> send("village work " + args + "hire " + index));
            b.active = owner;
        }

        if (this.worker == null && this.free.isEmpty()) {
            Button call;
            if (this.job == Job.ESTALAJADEIRO) {
                call = this.primary(Lang.tr("button.newcomer"), this.left() + 40, this.listY() + 30, this.panelWidth() - 80, 20,
                    () -> send("village work " + args + "newcomer"));
                call.active = owner;
            } else if (this.data.contains("inn")) {
                BlockPos inn = BlockPos.of(this.data.getLong("inn"));
                call = this.primary(Lang.tr("button.hire_at_inn"), this.left() + 40, this.listY() + 30, this.panelWidth() - 80, 20,
                    () -> send("village inn " + inn.getX() + " " + inn.getY() + " " + inn.getZ() + " open"));
                call.active = owner;
            } else {
                call = this.button(Lang.tr("button.hire_at_inn"), this.left() + 40, this.listY() + 30, this.panelWidth() - 80, 20, () -> {});
                call.active = false;
                call.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Lang.tr("msg.build_inn_first")));
            }
        }

        if (this.data.getBoolean("stall")) {
            BlockPos pos = BlockPos.of(this.data.getLong("pos"));
            this.primary(Lang.tr("button.market"), right - 146, this.footY(), 82, 20, () -> send("village market " + pos.getX() + " " + pos.getY() + " " + pos.getZ()));
        }

        if (this.guards) {
            // prisão do Quartel (0.37.0)
            BlockPos at = BlockPos.of(this.data.getLong("pos"));
            Button prison = this.button(Lang.tr("button.prison", this.data.getInt("prisoners"), this.data.getInt("cells")), right - 140, this.footY(), 76, 20,
                () -> send("prison open " + at.getX() + " " + at.getY() + " " + at.getZ()));
            prison.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Lang.tr("tooltip.prison")));
            Button rep = this.button(Lang.tr("button.reputation"), right - 216, this.footY(), 74, 20, () -> send("reputation open"));
            rep.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Lang.tr("tooltip.reputation")));
        }

        this.button(Lang.tr("button.close"), right - 60, this.footY(), 60, 20, this::onClose);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double dx, double dy) {
        int next = Math.max(0, Math.min(this.scroll - (int)Math.signum(dy), this.maxScroll()));
        if (next != this.scroll) {
            this.scroll = next;
            this.rebuildWidgets();
        }

        return true;
    }

    @Override
    public void renderBackground(GuiGraphics g, int mx, int my, float pt) {
        super.renderBackground(g, mx, my, pt);
        Skin.panel(g, this.left() + 6, this.top() + 22, this.panelWidth() - 12, 56);
        Skin.inset(g, this.left() + 6, this.listY() - 2, this.panelWidth() - 12, VISIBLE * ROW_H + 3);
        if (this.refSlot) {
            Skin.slot(g, this.left() + 10, this.refY());
            if (this.picking) {
                for (int i = 0; i < Math.max(1, this.candidates().size()); i++) {
                    Skin.slot(g, this.left() + 36 + i * 18, this.refY());
                }
            }
        }
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        super.render(g, mx, my, pt);
        var access = this.minecraft.level.registryAccess();
        int x = this.left() + 10;
        int y = this.top() + 26;
        if (this.worker != null) {
            ResidentFaces.framed(g, this.worker, x, y, 32);
            Skin.text(g, this.font, this.fit(this.worker.getString("name"), 180), x + 38, y + 2, Skin.TITLE);
            Skin.text(g, this.font, this.job.title(this.worker.getBoolean("female")), x + 38, y + 13, Skin.GOOD);
            ItemStack tool = this.worker.contains("tool") ? ItemStack.parseOptional(access, this.worker.getCompound("tool")) : ItemStack.EMPTY;
            if (!tool.isEmpty()) {
                g.renderItem(tool, x + 38 + this.font.width(this.job.title(this.worker.getBoolean("female"))) + 4, y + 9);
            }
        } else {
            Skin.slot(g, x, y + 7);
            Skin.text(g, this.font, Lang.tr("gui.work.nobody"), x + 26, y + 6, Skin.LABEL);
            if (this.data.contains("toolName")) {
                Component tool = Lang.read(this.data.getString("toolName"), access);
                Skin.text(g, this.font, this.fit(Lang.tr("gui.work.tool", tool).getString(), 190), x + 26, y + 17, Skin.MUTED);
            }
        }

        if (this.refSlot) {
            int rx = this.left() + 10;
            int ry = this.refY();
            if (!this.reference.isEmpty()) {
                g.renderItem(this.reference, rx + 1, ry + 1);
            }
            if (this.picking) {
                java.util.List<ItemStack> list = this.candidates();
                if (list.isEmpty()) {
                    Skin.text(g, this.font, this.fit(Lang.tr("gui.work.ref_none_" + this.refHint()).getString(), 180), rx + 48, ry + 5, Skin.BAD);
                }
                for (int i = 0; i < list.size(); i++) {
                    int cx = rx + 26 + i * 18;
                    g.renderItem(list.get(i), cx + 1, ry + 1);
                    if (this.in(mx, my, cx, ry)) {
                        g.fill(cx + 1, ry + 1, cx + 17, ry + 17, 0x80FFFFFF);
                        g.renderTooltip(this.font, list.get(i), mx, my);
                    }
                }
            } else {
                Skin.text(g, this.font, Lang.tr("gui.work.ref_" + this.refHint()), rx + 24, ry, Skin.LABEL);
                Component name = this.reference.isEmpty() ? Lang.tr("gui.work.ref_any") : this.reference.getHoverName();
                Skin.text(g, this.font, this.fit(name.getString(), 130), rx + 24, ry + 10, this.reference.isEmpty() ? Skin.MUTED : Skin.GOOD);
                if (this.in(mx, my, rx, ry)) {
                    g.fill(rx + 1, ry + 1, rx + 17, ry + 17, 0x80FFFFFF);
                    g.renderTooltip(this.font, Lang.tr("gui.work.ref_click"), mx, my);
                }
            }
        }

        if (this.guards) {
            int gx = this.left() + 10;
            int gy = this.refY();
            int count = this.data.getInt("guardCount");
            Skin.text(g, this.font, this.fit(Lang.tr("gui.work.guards", count).getString(), 104), gx, gy, Skin.LABEL);
            Component state = this.data.contains("escort")
                ? Lang.tr("gui.work.guards_escort", this.data.getString("escort"))
                : Lang.tr("gui.work.guards_patrol");
            String line = this.fit(state.getString(), 104);
            Skin.text(g, this.font, line, gx, gy + 10, this.data.contains("escort") ? Skin.GOOD : Skin.MUTED);
            if (!line.equals(state.getString()) && mx >= gx && mx < gx + 104 && my >= gy && my < gy + 20) {
                g.renderTooltip(this.font, state, mx, my);
            }
        }

        Skin.text(g, this.font, Lang.tr(this.worker == null ? "gui.work.free" : "gui.work.swap"), this.left() + 8, this.listY() - 12, Skin.LABEL);
        boolean bar = this.free.size() > VISIBLE;
        int rowW = this.panelWidth() - 14 - (bar ? 8 : 0);
        for (int i = 0; i < VISIBLE && this.scroll + i < this.free.size(); i++) {
            CompoundTag r = this.free.getCompound(this.scroll + i);
            int ry = this.listY() + i * ROW_H;
            Skin.row(g, this.left() + 7, ry, rowW, ROW_H, i % 2 == 1, false);
            ResidentFaces.framed(g, r, this.left() + 10, ry + 2, 16);
            Skin.text(g, this.font, this.fit(r.getString("name"), rowW - 90), this.left() + 32, ry + 3, Skin.TITLE);
            Component sub = r.getBoolean("home") ? Lang.read(r.getString("role"), access) : Lang.tr("gui.hall.home_none");
            Skin.text(g, this.font, this.fit(sub.getString(), rowW - 90), this.left() + 32, ry + 12, r.getBoolean("home") ? Skin.MUTED : Skin.BAD);
        }

        if (this.free.isEmpty()) {
            Skin.centered(
                g,
                this.font,
                Lang.tr(this.worker == null ? (this.job == Job.ESTALAJADEIRO ? "gui.work.none_free_call" : "gui.work.none_free_inn") : "gui.work.none_free"),
                this.left() + this.panelWidth() / 2,
                this.listY() + 12,
                Skin.MUTED
            );
        }

        if (bar) {
            Skin.scrollbar(g, this.left() + this.panelWidth() - 13, this.listY(), VISIBLE * ROW_H - 1, this.scroll, VISIBLE, this.free.size());
        }

        if (!this.guards) {
            // no Quartel os botões Reputação e Prisão ocupam o rodapé
            Skin.text(g, this.font, this.fit(this.data.getString("village"), this.data.getBoolean("stall") ? 76 : 150), this.left() + 8, this.top() + this.panelHeight() - 22, Skin.MUTED);
        }
    }
}
