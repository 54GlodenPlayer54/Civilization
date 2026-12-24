package com.civilization;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;

/**
 * Cabana do Construtor: todas as obras da vila (quem constrói cada uma e o que falta) e a aba
 * Evoluir, de onde sai a evolução de qualquer construção da vila.
 */
final class HutScreen extends PanelScreen {
    private static final int TAB_SITES = 0;
    private static final int TAB_UPGRADE = 1;
    private static final java.util.Map<Long, Integer> LAST_TAB = new java.util.HashMap<>();
    // construção escolhida e rolagem da aba Evoluir, pra tela reabrir no mesmo lugar depois de cada evolução
    private static final java.util.Map<Long, int[]> LAST_BUILDING = new java.util.HashMap<>();

    private static final int W = 330;
    private static final int H = 236;
    // linha a mais do botão "Construir agora", que só o admin vê
    private static final int ADMIN_ROW = 18;
    private static final int LIST_W = 140;
    private static final int S_ROW = 30;
    private static final int S_VISIBLE = 5;
    private static final int B_ROW = 20;
    private static final int B_VISIBLE = 8;
    private static final int M_ROW = 16;
    private static final int M_VISIBLE = 4;
    private static final int R_ROW = 22;

    private CompoundTag data;
    private ListTag residents;
    private ListTag sites;
    private ListTag buildings;
    private String at;
    private int tab;
    private int site;
    private int building;
    private int listScroll;
    private int mScroll;
    private int rScroll;
    private int ticks;
    private boolean confirmCancel;
    // 0 = nada, 1 = barra da lista da esquerda, 2 = barra dos materiais em falta
    private int dragging;

    HutScreen(CompoundTag tag) {
        super(Component.translatable("block.civilization.casa_do_construtor"));
        this.sites = new ListTag();
        this.buildings = new ListTag();
        this.apply(tag);
        this.tab = LAST_TAB.getOrDefault(tag.getLong("pos"), TAB_SITES);
        int[] last = LAST_BUILDING.get(tag.getLong("pos"));
        if (last != null && this.tab == TAB_UPGRADE) {
            this.building = Math.max(0, Math.min(last[0], this.buildings.size() - 1));
            this.listScroll = Math.max(0, Math.min(last[1], this.maxListScroll()));
        }
    }

    private void apply(CompoundTag tag) {
        this.data = tag;
        this.residents = tag.getList("residents", 10);
        this.sites = tag.getList("sites", 10);
        this.buildings = tag.getList("buildings", 10);
        BlockPos pos = BlockPos.of(tag.getLong("pos"));
        this.at = pos.getX() + " " + pos.getY() + " " + pos.getZ();
        this.site = Math.max(0, Math.min(this.site, this.sites.size() - 1));
        this.building = Math.max(0, Math.min(this.building, this.buildings.size() - 1));
        this.mScroll = Math.max(0, Math.min(this.mScroll, this.missing().size() - M_VISIBLE));
        this.listScroll = Math.max(0, Math.min(this.listScroll, this.maxListScroll()));
        if (this.sites.isEmpty()) {
            this.confirmCancel = false;
        }
    }

    void update(CompoundTag tag) {
        int before = this.sites.size();
        this.apply(tag);
        if (before != this.sites.size()) {
            this.confirmCancel = false;
        }

        this.rebuildWidgets();
    }

    private HutScreen.Mode mode() {
        if (this.data.getInt("builder") < 0) {
            return HutScreen.Mode.NO_BUILDER;
        } else if (this.data.getBoolean("hutWaiting") && this.sites.isEmpty()) {
            return HutScreen.Mode.WAITING_HOUSE;
        }

        return HutScreen.Mode.MAIN;
    }

    private boolean owner() {
        return this.data.getBoolean("owner");
    }

    private CompoundTag current() {
        return this.site >= 0 && this.site < this.sites.size() ? this.sites.getCompound(this.site) : null;
    }

    private ListTag missing() {
        CompoundTag s = this.current();
        return s == null ? new ListTag() : s.getList("missing", 10);
    }

    private int rVisible() {
        return Math.max(1, Math.min(this.residents.size(), (this.height - 110) / R_ROW));
    }

    @Override
    int panelWidth() {
        return W;
    }

    @Override
    int panelHeight() {
        return switch (this.mode()) {
            case NO_BUILDER -> 84 + this.rVisible() * R_ROW;
            case WAITING_HOUSE -> 112;
            case MAIN -> H + (this.data.getBoolean("admin") ? ADMIN_ROW : 0);
        };
    }

    private int listX() {
        return this.left() + 8;
    }

    private int listY() {
        return this.top() + 34;
    }

    private int detailX() {
        return this.left() + 8 + LIST_W + 8;
    }

    private int detailW() {
        return W - 16 - LIST_W - 8;
    }

    private int listRows() {
        return this.tab == TAB_SITES ? S_VISIBLE : B_VISIBLE;
    }

    private int listRow() {
        return this.tab == TAB_SITES ? S_ROW : B_ROW;
    }

    private int listSize() {
        return this.tab == TAB_SITES ? this.sites.size() : this.buildings.size();
    }

    private int maxListScroll() {
        return Math.max(0, this.listSize() - this.listRows());
    }

    private int missingY() {
        return this.top() + 110;
    }

    @Override
    protected void init() {
        boolean own = this.owner();
        int fy = this.footY();
        switch (this.mode()) {
            case NO_BUILDER -> {
                this.rScroll = Math.max(0, Math.min(this.rScroll, this.residents.size() - this.rVisible()));
                for (int i = 0; i < this.rVisible() && this.rScroll + i < this.residents.size(); i++) {
                    int index = this.rScroll + i;
                    Button b = this.button(Lang.tr("button.choose"), this.left() + W - 74, this.top() + 46 + i * R_ROW, 66, 18,
                        () -> send("hut builder " + this.at + " " + index));
                    b.active = own && this.data.getInt("mayor") != index;
                    if (!own) {
                        b.setTooltip(Tooltip.create(Lang.tr("gui.hut.only_owner")));
                    } else if (this.data.getInt("mayor") == index) {
                        b.setTooltip(Tooltip.create(Lang.tr("gui.hut.mayor_busy")));
                    }
                }
            }
            case WAITING_HOUSE -> {
                Button b = this.primary(Lang.tr("button.build_hut_house"), this.left() + 8, fy, 180, 20, () -> send("hut house " + this.at));
                b.active = own;
            }
            case MAIN -> this.initMain(own, fy);
        }

        this.button(Lang.tr("button.close"), this.left() + W - 64, fy, 56, 20, this::onClose);
    }

    private void initMain(boolean own, int fy) {
        String[] keys = {"button.tab_sites", "button.tab_upgrade"};
        for (int t = 0; t < 2; t++) {
            int which = t;
            Button tb = this.button(Lang.tr(keys[t]), this.left() + 8 + t * 74, fy, 70, 20, () -> {
                this.tab = which;
                this.listScroll = 0;
                this.confirmCancel = false;
                LAST_TAB.put(this.data.getLong("pos"), which);
                this.rebuildWidgets();
            });
            tb.active = this.tab != t;
        }

        if (this.tab == TAB_SITES) {
            boolean spare = this.data.getBoolean("spare");
            Button nb = this.primary(Lang.tr("button.new_site"), this.left() + 8 + 2 * 74 + 4, fy, 92, 20, () -> send("build menu"));
            nb.active = own && spare;
            nb.setTooltip(Tooltip.create(!own ? Lang.tr("gui.hut.only_owner") : (spare ? Lang.tr("gui.hut.new_site_hint") : Lang.tr("gui.hut.all_busy"))));
            CompoundTag s = this.current();
            if (s != null) {
                int x = this.detailX();
                int y = this.top() + 188;
                int w = this.detailW();
                int bw = (w - 6) / 3;
                int index = this.site;
                Button mats = this.button(Lang.tr("button.materials_short"), x, y, bw, 18, () -> send("build materials " + index));
                mats.setTooltip(Tooltip.create(Lang.tr("gui.hut.materials_hint")));
                boolean ghost = this.data.getBoolean("ghost");
                Button gb = this.button(Lang.tr(ghost ? "button.ghost_hide_short" : "button.ghost_show_short"), x + bw + 3, y, bw, 18, () -> send("hut ghost " + this.at));
                gb.setTooltip(Tooltip.create(Lang.tr("gui.hut.ghost_hint")));
                Button cancel = this.danger(Lang.tr(this.confirmCancel ? "button.cancel_confirm" : "button.cancel"), x + 2 * (bw + 3), y, w - 2 * (bw + 3), 18, () -> {
                    if (!this.confirmCancel) {
                        this.confirmCancel = true;
                        this.rebuildWidgets();
                    } else {
                        this.confirmCancel = false;
                        send("hut cancel " + this.at + " " + index);
                    }
                });
                cancel.active = own;
                cancel.setTooltip(Tooltip.create(!own ? Lang.tr("gui.hut.only_owner")
                    : Lang.tr(this.confirmCancel ? "gui.hut.cancel_confirm_hint" : "gui.hut.cancel_hint")));
                if (this.data.getBoolean("admin")) {
                    BlockPos chest = BlockPos.of(s.getLong("chest"));
                    Button now = this.primary(Lang.tr("button.finish_now"), x, y + 19, w, 18, () -> {
                        send("build finish " + chest.getX() + " " + chest.getY() + " " + chest.getZ());
                        send("hut refresh " + this.at);
                    });
                    now.setTooltip(Tooltip.create(Lang.tr("gui.hut.finish_now_hint")));
                }
            }
        } else {
            CompoundTag b = this.selectedBuilding();
            if (b != null) {
                int level = b.getInt("level");
                Upgrade u = this.upgradeState(b);
                Component label = u == Upgrade.IN_PROGRESS ? Lang.tr("gui.hut.in_progress_short")
                    : (level <= 0 ? Lang.tr("gui.hut.not_built_short") : (level >= Levels.MAX ? Lang.tr("gui.hut.max_short") : Lang.tr("button.upgrade_to", level + 1)));
                Button ub = this.primary(label, this.detailX(), this.top() + 188, this.detailW(), 18, () -> {
                    BlockPos hall = BlockPos.of(this.data.getLong("hall"));
                    BlockPos pos = BlockPos.of(b.getLong("pos"));
                    send("village upgrade " + hall.getX() + " " + hall.getY() + " " + hall.getZ() + " " + pos.getX() + " " + pos.getY() + " " + pos.getZ());
                });
                ub.active = own && u == Upgrade.READY;
                ub.setTooltip(Tooltip.create(!own ? Lang.tr("gui.hut.only_owner") : this.upgradeText(b, u)));
            }
        }
    }

    // Evoluir ----------

    private enum Upgrade { NOT_BUILT, MAX, NEED_HALL, NEED_HUT, NO_PLAN, BUSY, IN_PROGRESS, READY }

    private CompoundTag selectedBuilding() {
        return this.building >= 0 && this.building < this.buildings.size() ? this.buildings.getCompound(this.building) : null;
    }

    private int levelOf(String key) {
        for (int i = 0; i < this.buildings.size(); i++) {
            CompoundTag b = this.buildings.getCompound(i);
            if (b.getString("key").equals(key)) {
                return b.getInt("level");
            }
        }

        return 0;
    }

    private boolean underConstruction(CompoundTag b) {
        long pos = b.getLong("pos");
        for (int i = 0; i < this.sites.size(); i++) {
            CompoundTag s = this.sites.getCompound(i);
            if (s.contains("block") && s.getLong("block") == pos) {
                return true;
            }
        }

        return false;
    }

    private Upgrade upgradeState(CompoundTag b) {
        String key = b.getString("key");
        int level = b.getInt("level");
        if (this.underConstruction(b)) {
            return Upgrade.IN_PROGRESS;
        } else if (level <= 0) {
            return Upgrade.NOT_BUILT;
        } else if (level >= Levels.MAX) {
            return Upgrade.MAX;
        }

        int target = level + 1;
        int hall = Math.max(1, this.levelOf(Levels.HALL));
        int hut = this.levelOf(Levels.HUT);
        if (!Levels.HALL.equals(key) && target > hall) {
            return Upgrade.NEED_HALL;
        } else if (!Levels.HALL.equals(key) && !Levels.HUT.equals(key) && hut > 0 && target > hut) {
            return Upgrade.NEED_HUT;
        } else if ((b.getInt("plans") & (1 << target)) == 0) {
            return Upgrade.NO_PLAN;
        } else if (this.underConstruction(b)) {
            return Upgrade.IN_PROGRESS;
        } else if (!this.data.getBoolean("spare")) {
            return Upgrade.BUSY;
        }

        return Upgrade.READY;
    }

    private Component upgradeText(CompoundTag b, Upgrade u) {
        int target = b.getInt("level") + 1;
        return switch (u) {
            case NOT_BUILT -> Lang.tr("gui.hall.next_build");
            case MAX -> Lang.tr("gui.hall.next_max");
            case NEED_HALL -> Lang.tr("gui.hall.next_need_hall", target);
            case NEED_HUT -> Lang.tr("gui.hall.next_need_hut", target);
            case NO_PLAN -> Lang.tr("gui.hut.upgrade_no_plan", target);
            case IN_PROGRESS -> Lang.tr("gui.hut.upgrade_in_progress");
            case BUSY -> Lang.tr("gui.hut.all_busy");
            case READY -> Lang.tr("gui.hut.upgrade_ready", target);
        };
    }

    // Entrada ----------

    @Override
    public void tick() {
        super.tick();
        if (this.mode() != HutScreen.Mode.NO_BUILDER && ++this.ticks % 40 == 0) {
            send("hut refresh " + this.at);
        }
    }

    private void playClick() {
        this.minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
    }

    private boolean inList(double mx, double my) {
        return mx >= this.listX() && mx < this.listX() + LIST_W && my >= this.listY() && my < this.listY() + this.listRows() * this.listRow();
    }

    private boolean inMissing(double mx, double my) {
        return mx >= this.detailX() && mx < this.detailX() + this.detailW() && my >= this.missingY() && my < this.missingY() + M_VISIBLE * M_ROW;
    }

    private int[] bar(int which) {
        if (which == 1 && this.maxListScroll() > 0) {
            return new int[]{this.listX() + LIST_W - 4, this.listY(), this.listRows() * this.listRow(), this.listRows(), this.listSize()};
        } else if (which == 2 && this.tab == TAB_SITES && this.missing().size() > M_VISIBLE) {
            return new int[]{this.detailX() + this.detailW() - 4, this.missingY(), M_VISIBLE * M_ROW, M_VISIBLE, this.missing().size()};
        }

        return null;
    }

    private void dragTo(double my) {
        int[] b = this.bar(this.dragging);
        if (b == null) {
            return;
        }

        int value = Skin.scrollAt(my, b[1], b[2], b[3], b[4]);
        if (this.dragging == 1) {
            this.listScroll = value;
        } else {
            this.mScroll = value;
        }
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (this.mode() == HutScreen.Mode.MAIN && button == 0) {
            for (int which = 1; which <= 2; which++) {
                int[] b = this.bar(which);
                if (b != null && mx >= b[0] - 2 && mx < b[0] + 6 && my >= b[1] && my < b[1] + b[2]) {
                    this.dragging = which;
                    this.dragTo(my);
                    return true;
                }
            }

            if (this.inList(mx, my)) {
                int index = this.listScroll + (int)((my - this.listY()) / this.listRow());
                if (index < this.listSize()) {
                    if (this.tab == TAB_SITES) {
                        if (index != this.site) {
                            this.site = index;
                            this.mScroll = 0;
                            this.confirmCancel = false;
                        }
                    } else {
                        this.building = index;
                    }

                    this.playClick();
                    this.rebuildWidgets();
                    return true;
                }
            }
        }

        return super.mouseClicked(mx, my, button);
    }

    @Override
    public void removed() {
        if (this.tab == TAB_UPGRADE) {
            LAST_BUILDING.put(this.data.getLong("pos"), new int[]{this.building, this.listScroll});
        }

        super.removed();
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (this.dragging != 0) {
            this.dragTo(my);
            return true;
        }

        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        this.dragging = 0;
        return super.mouseReleased(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double dx, double dy) {
        int step = -(int)Math.signum(dy);
        switch (this.mode()) {
            case NO_BUILDER -> {
                int max = Math.max(0, this.residents.size() - this.rVisible());
                if (max > 0) {
                    this.rScroll = Math.max(0, Math.min(max, this.rScroll + step));
                    this.rebuildWidgets();
                    return true;
                }
            }
            case MAIN -> {
                if (this.tab == TAB_SITES && this.inMissing(mx, my) && this.missing().size() > M_VISIBLE) {
                    this.mScroll = Math.max(0, Math.min(this.missing().size() - M_VISIBLE, this.mScroll + step));
                    return true;
                } else if (this.maxListScroll() > 0 && (this.tab == TAB_UPGRADE || mx < this.detailX())) {
                    // na aba Evoluir só há uma lista: a roda vale na janela toda
                    this.listScroll = Math.max(0, Math.min(this.maxListScroll(), this.listScroll + step));
                    return true;
                }
            }
            default -> {
            }
        }

        return super.mouseScrolled(mx, my, dx, dy);
    }

    // Desenho ----------

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        super.render(g, mx, my, pt);
        int cx = this.left() + W / 2;
        switch (this.mode()) {
            case NO_BUILDER -> {
                Skin.centered(g, this.font, Lang.tr("gui.hut.pick_builder"), cx, this.top() + 22, Skin.TITLE);
                Skin.centered(g, this.font, Lang.tr("gui.hut.pick_builder_hint"), cx, this.top() + 33, Skin.MUTED);
                this.renderResidents(g);
            }
            case WAITING_HOUSE -> {
                Skin.centered(g, this.font, Lang.tr("gui.hut.builder", this.data.getString("builderName")), cx, this.top() + 24, Skin.LABEL);
                Skin.wrapped(g, this.font, Lang.tr("gui.hut.needs_house"), this.left() + 12, this.top() + 40, W - 24, Skin.TITLE, true);
            }
            case MAIN -> {
                Component summary = Lang.tr("gui.hut.summary", this.data.getString("builderName"), this.data.getInt("builders"), this.data.getInt("maxBuilders"));
                Skin.centered(g, this.font, this.fit(summary.getString(), W - 16), cx, this.top() + 22, Skin.LABEL);
                if (this.tab == TAB_SITES) {
                    this.renderSites(g, mx, my);
                    this.renderSite(g, mx, my);
                } else {
                    this.renderBuildings(g, mx, my);
                    this.renderBuilding(g, mx, my);
                }
            }
        }
    }

    private void renderResidents(GuiGraphics g) {
        int w = W - 16 - 72;
        for (int i = 0; i < this.rVisible() && this.rScroll + i < this.residents.size(); i++) {
            int index = this.rScroll + i;
            CompoundTag r = this.residents.getCompound(index);
            int y = this.top() + 45 + i * R_ROW;
            Skin.row(g, this.left() + 8, y, w, 20, i % 2 == 1, false);
            Skin.text(g, this.font, this.fit(r.getString("name"), w - 8), this.left() + 12, y + 2, this.data.getInt("mayor") == index ? Skin.GOLD : Skin.TITLE);
            MutableComponent species = Component.translatable("cobblemon.species." + r.getString("species") + ".name");
            Component role = Lang.read(r.getString("role"), this.minecraft.level.registryAccess());
            Component line = r.getString("species").isEmpty() ? role : Component.empty().append(role).append(" · ").append(species);
            Skin.text(g, this.font, this.fit(line.getString(), w - 8), this.left() + 12, y + 11, Skin.MUTED);
        }

        if (this.residents.size() > this.rVisible()) {
            Skin.scrollbar(g, this.left() + 8 + w - 4, this.top() + 45, this.rVisible() * R_ROW - 2, this.rScroll, this.rVisible(), this.residents.size());
        }
    }

    private void renderSites(GuiGraphics g, int mx, int my) {
        int x = this.listX();
        int y0 = this.listY();
        Skin.inset(g, x - 1, y0 - 1, LIST_W + 2, S_VISIBLE * S_ROW + 2);
        if (this.sites.isEmpty()) {
            Skin.wrapped(g, this.font, Lang.tr("gui.hut.no_sites"), x + 6, y0 + 60, LIST_W - 12, Skin.MUTED, true);
            return;
        }

        boolean bar = this.maxListScroll() > 0;
        int w = bar ? LIST_W - 8 : LIST_W;
        for (int i = 0; i < S_VISIBLE && this.listScroll + i < this.sites.size(); i++) {
            int index = this.listScroll + i;
            CompoundTag s = this.sites.getCompound(index);
            int y = y0 + i * S_ROW;
            boolean hover = mx >= x && mx < x + w && my >= y && my < y + S_ROW;
            if (index == this.site) {
                Skin.selected(g, x, y, w, S_ROW);
            } else {
                Skin.row(g, x, y, w, S_ROW, i % 2 == 1, hover);
            }

            int total = Math.max(1, s.getInt("total"));
            int done = Math.min(s.getInt("done"), total);
            int pct = 100 * done / total;
            String p = s.getInt("clear") > 0 ? Lang.tr("gui.hut.clearing_short").getString() : pct + "%";
            Skin.text(g, this.font, this.fit(Names.plan(s.getString("name")).getString(), w - 8 - this.font.width(p) - 4), x + 3, y + 3, Skin.TITLE);
            Skin.text(g, this.font, p, x + w - 3 - this.font.width(p), y + 3, Skin.LABEL);
            Skin.bar(g, x + 3, y + 13, w - 6, 4, s.getInt("clear") > 0 ? 0.0F : (float)done / total, Skin.BAR_PROGRESS);
            ListTag crew = s.getList("crew", 10);
            String names = crew.isEmpty() ? Lang.tr("gui.hut.no_crew").getString() : this.crewNames(crew, true);
            Skin.text(g, this.font, this.fit(names, w - 6), x + 3, y + 20, crew.isEmpty() ? Skin.BAD : Skin.MUTED);
        }

        if (bar) {
            int[] b = this.bar(1);
            Skin.scrollbar(g, b[0], b[1], b[2], this.listScroll, b[3], b[4]);
        }
    }

    private String crewNames(ListTag crew, boolean shortNames) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < crew.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }

            String name = crew.getCompound(i).getString("name");
            sb.append(shortNames ? Names.first(name).getString() : Names.text(name));
        }

        return sb.toString();
    }

    private void renderSite(GuiGraphics g, int mx, int my) {
        int x = this.detailX();
        int w = this.detailW();
        CompoundTag s = this.current();
        if (s == null) {
            Skin.wrapped(g, this.font, Lang.tr(this.data.getBoolean("firstBuilt") ? "gui.hut.idle_hint" : "gui.hut.first_pending"), x + 4, this.top() + 80, w - 8, Skin.MUTED, true);
            return;
        }

        int y = this.top() + 34;
        Skin.text(g, this.font, this.fit(Names.plan(s.getString("name")).getString(), w), x, y, Skin.TITLE);
        Skin.text(g, this.font, Lang.tr("gui.hut.chest_at", BlockPos.of(s.getLong("chest")).toShortString()), x, y + 10, Skin.MUTED);
        int clear = s.getInt("clear");
        int total = Math.max(1, s.getInt("total"));
        int done = Math.min(s.getInt("done"), total);
        Skin.bar(g, x, y + 21, w, 8, clear > 0 ? 0.0F : (float)done / total, Skin.BAR_PROGRESS);
        Component progress = clear > 0 ? Lang.tr("gui.hut.clearing", clear) : Lang.tr("gui.hut.progress", done, s.getInt("total"), 100 * done / total);
        Skin.text(g, this.font, this.fit(progress.getString(), w), x, y + 32, Skin.LABEL);
        ListTag crew = s.getList("crew", 10);
        Component crewLine = crew.isEmpty() ? Lang.tr("gui.hut.no_crew_long") : Lang.tr("gui.hut.crew", this.crewNames(crew, false));
        java.util.List<FormattedCharSequence> lines = this.font.split(crewLine, w);
        for (int i = 0; i < Math.min(2, lines.size()); i++) {
            Skin.text(g, this.font, lines.get(i), x, y + 43 + i * 10, crew.isEmpty() ? Skin.BAD : Skin.LABEL);
        }

        int my0 = this.missingY();
        ListTag missing = this.missing();
        if (s.getBoolean("free")) {
            Skin.text(g, this.font, Lang.tr("gui.hut.free_mode"), x, my0 - 11, Skin.GOOD);
            Skin.wrapped(g, this.font, Lang.tr("gui.hut.free_mode_hint"), x, my0 + 4, w, Skin.MUTED, false);
            return;
        }

        Skin.text(g, this.font, Lang.tr("gui.hut.missing"), x, my0 - 11, Skin.TITLE);
        if (missing.isEmpty()) {
            Skin.wrapped(g, this.font, Lang.tr("gui.hut.all_here"), x, my0 + 4, w, Skin.GOOD, false);
        }

        boolean bar = missing.size() > M_VISIBLE;
        int rw = bar ? w - 8 : w;
        ItemStack hovered = ItemStack.EMPTY;
        for (int i = 0; i < M_VISIBLE && this.mScroll + i < missing.size(); i++) {
            CompoundTag m = missing.getCompound(this.mScroll + i);
            ItemStack stack = new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(m.getString("item"))));
            int ry = my0 + i * M_ROW;
            Skin.row(g, x, ry, rw, M_ROW - 1, i % 2 == 1, false);
            g.renderItem(stack, x + 1, ry - 1);
            String count = "x" + m.getInt("count");
            Skin.text(g, this.font, this.fit(stack.getHoverName().getString(), rw - 26 - this.font.width(count)), x + 19, ry + 4, Skin.TITLE);
            Skin.text(g, this.font, count, x + rw - 3 - this.font.width(count), ry + 4, Skin.BAD);
            if (mx >= x && mx < x + rw && my >= ry && my < ry + M_ROW - 1) {
                hovered = stack;
            }
        }

        if (bar) {
            int[] b = this.bar(2);
            Skin.scrollbar(g, b[0], b[1], b[2], this.mScroll, b[3], b[4]);
        }

        ListTag tools = s.getList("tools", 8);
        if (!tools.isEmpty()) {
            MutableComponent list = Component.empty();
            for (int i = 0; i < tools.size(); i++) {
                if (i > 0) {
                    list.append(", ");
                }

                list.append(Lang.read(tools.getString(i), this.minecraft.level.registryAccess()));
            }

            String text = Lang.tr("gui.hut.missing_tools", list).getString();
            Skin.text(g, this.font, this.fit(text, w), x, my0 + M_VISIBLE * M_ROW + 3, Skin.BAD);
        }

        if (!hovered.isEmpty()) {
            g.renderTooltip(this.font, hovered, mx, my);
        }
    }

    private static ItemStack icon(String key) {
        return new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("civilization", key)));
    }

    private void renderBuildings(GuiGraphics g, int mx, int my) {
        int x = this.listX();
        int y0 = this.listY();
        Skin.inset(g, x - 1, y0 - 1, LIST_W + 2, B_VISIBLE * B_ROW + 2);
        boolean bar = this.maxListScroll() > 0;
        int w = bar ? LIST_W - 8 : LIST_W;
        for (int i = 0; i < B_VISIBLE && this.listScroll + i < this.buildings.size(); i++) {
            int index = this.listScroll + i;
            CompoundTag b = this.buildings.getCompound(index);
            int y = y0 + i * B_ROW;
            boolean hover = mx >= x && mx < x + w && my >= y && my < y + B_ROW;
            if (index == this.building) {
                Skin.selected(g, x, y, w, B_ROW);
            } else {
                Skin.row(g, x, y, w, B_ROW, i % 2 == 1, hover);
            }

            String key = b.getString("key");
            g.renderItem(icon(key), x + 2, y + 2);
            int level = b.getInt("level");
            String lv = level <= 0 ? "-" : Lang.tr("gui.level_short", level).getString();
            Upgrade u = this.upgradeState(b);
            Skin.text(g, this.font, this.fit(Levels.name(key).getString(), w - 26 - this.font.width(lv) - 4), x + 21, y + 6, Skin.TITLE);
            int color = level >= Levels.MAX ? Skin.GOLD : (u == Upgrade.READY ? Skin.GOOD : Skin.LABEL);
            Skin.text(g, this.font, lv, x + w - 3 - this.font.width(lv), y + 6, color);
        }

        if (bar) {
            int[] b = this.bar(1);
            Skin.scrollbar(g, b[0], b[1], b[2], this.listScroll, b[3], b[4]);
            Component range = Lang.tr("gui.list_range", this.listScroll + 1, Math.min(this.buildings.size(), this.listScroll + B_VISIBLE), this.buildings.size());
            Skin.centered(g, this.font, range, x + LIST_W / 2, y0 + B_VISIBLE * B_ROW + 3, Skin.MUTED);
        }
    }

    private void renderBuilding(GuiGraphics g, int mx, int my) {
        CompoundTag b = this.selectedBuilding();
        int x = this.detailX();
        int w = this.detailW();
        if (b == null) {
            Skin.wrapped(g, this.font, Lang.tr("gui.hall.no_buildings"), x + 4, this.top() + 80, w - 8, Skin.MUTED, true);
            return;
        }

        String key = b.getString("key");
        int level = b.getInt("level");
        int y = this.top() + 34;
        Skin.slot(g, x, y);
        g.renderItem(icon(key), x + 1, y + 1);
        Skin.text(g, this.font, this.fit(Levels.name(key).getString(), w - 24), x + 22, y + 1, Skin.TITLE);
        Skin.text(g, this.font, BlockPos.of(b.getLong("pos")).toShortString(), x + 22, y + 10, Skin.MUTED);

        int py = y + 26;
        int plans = b.getInt("plans");
        Skin.text(g, this.font, Lang.tr("gui.hall.levels"), x, py + 2, Skin.TITLE);
        Component tip = null;
        for (int i = 1; i <= Levels.MAX; i++) {
            int px = x + w - Levels.MAX * 18 + (i - 1) * 18 + 2;
            boolean built = i <= level;
            boolean plan = (plans & (1 << i)) != 0;
            int color = built ? 0xFFE0A800 : (plan ? 0xFF4FA34F : 0xFF6B6B6B);
            Skin.sunken(g::fill, px, py, 16, 12, color);
            Skin.centered(g, this.font, String.valueOf(i), px + 8, py + 2, built || plan ? Skin.TITLE : 0xE0E0E0);
            if (mx >= px && mx < px + 16 && my >= py && my < py + 12) {
                tip = built ? Lang.tr("gui.hall.level_built", i) : (plan ? Lang.tr("gui.hall.level_plan", i) : Lang.tr("gui.hall.level_no_plan", i));
            }
        }

        int line = py + 16 + 10 * Skin.wrapped(g, this.font, Lang.tr("gui.hall.levels_legend"), x, py + 16, w, Skin.MUTED, false) + 4;
        java.util.List<FormattedCharSequence> desc = this.font.split(Lang.tr("desc." + key), w);
        for (int i = 0; i < Math.min(3, desc.size()); i++) {
            Skin.text(g, this.font, desc.get(i), x, line, Skin.MUTED);
            line += 10;
        }

        line += 4;
        Upgrade u = this.upgradeState(b);
        int color = u == Upgrade.READY ? Skin.GOOD : (u == Upgrade.MAX ? Skin.GOLD : Skin.BAD);
        Skin.text(g, this.font, Lang.tr("gui.hall.next"), x, line, Skin.TITLE);
        Skin.wrapped(g, this.font, this.upgradeText(b, u), x, line + 11, w, color, false);

        if (tip != null) {
            g.renderTooltip(this.font, tip, mx, my);
        }
    }

    private static enum Mode {
        NO_BUILDER,
        WAITING_HOUSE,
        MAIN;
    }
}
