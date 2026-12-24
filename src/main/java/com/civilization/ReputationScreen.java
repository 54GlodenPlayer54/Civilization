package com.civilization;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;

/** Relações com cada cidade de NPC conhecida: reputação, guerra e paz, acordos, as vizinhas dela e as notícias (ver Relations). */
final class ReputationScreen extends PanelScreen {
    private static final int W = 360;
    private static final int H = 244;
    private static final int ROW = 28;
    private static final int ROWS = 6;
    // cidade escolhida, para a tela reabrir nela depois de um comando
    private static String last = "";
    // aba da direita e modo Notícias, lembrados enquanto o jogo está aberto
    private static int tab;
    private static boolean news;
    private static final int NEWS_ROWS = 7;
    private int newsScroll;
    // acordo que espera a confirmação para ser rompido
    private String breaking = "";
    private final CompoundTag data;
    private final ListTag cities;
    private int selected;
    private int scroll;
    private boolean warArmed;
    private boolean dragging;

    ReputationScreen(CompoundTag data) {
        super(Lang.tr("gui.rep.title"));
        this.data = data;
        this.cities = data.getList("cities", 10);
        for (int i = 0; i < this.cities.size(); i++) {
            if (this.cities.getCompound(i).getString("id").equals(last)) {
                this.selected = i;
            }
        }

        // a lista muda de ordem com a reputação: guarda a cidade aberta para não agir em outra
        last = this.cities.isEmpty() ? "" : this.cities.getCompound(this.selected).getString("id");
        this.scroll = Math.max(0, Math.min(this.selected - ROWS + 1, this.maxScroll()));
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
        return this.top() + 26;
    }

    private int detailX() {
        return this.left() + 162;
    }

    private int maxScroll() {
        return Math.max(0, this.cities.size() - ROWS);
    }

    private CompoundTag city() {
        return this.selected >= 0 && this.selected < this.cities.size() ? this.cities.getCompound(this.selected) : null;
    }

    static int color(String level) {
        return switch (level) {
            case "war", "enemy" -> Skin.BAD;
            case "disliked" -> Skin.GOLD;
            case "liked", "friend" -> Skin.GOOD;
            default -> Skin.MUTED;
        };
    }

    private static final String[] TABS = {"about", "deals", "near"};

    @Override
    protected void init() {
        int fy = this.footY();
        if (this.data.contains("home")) {
            BlockPos pos = BlockPos.of(this.data.getLong("home"));
            this.button(Component.literal("< ").append(Lang.tr("button.rep_hall")), this.left() + 8, fy, 90, 20,
                () -> send("village open " + pos.getX() + " " + pos.getY() + " " + pos.getZ()));
        }

        this.button(Lang.tr("button.close"), this.left() + W - 68, fy, 60, 20, this::onClose);
        this.button(Lang.tr(news ? "button.rel_cities" : "button.rel_news"), this.left() + W - 152, fy, 80, 20, () -> {
            news = !news;
            this.newsScroll = 0;
            this.rebuildWidgets();
        });
        CompoundTag c = this.city();
        if (news || c == null) {
            return;
        }

        for (int i = 0; i < TABS.length; i++) {
            int index = i;
            Button b = this.button(Lang.tr("gui.rel.tab." + TABS[i]), this.detailX() + i * 64, this.listY() - 2, 64, 16, () -> {
                tab = index;
                this.warArmed = false;
                this.rebuildWidgets();
            });
            b.active = tab != i;
        }

        String id = c.getString("id");
        int bx = this.detailX() + 4;
        int by = this.listY() + 154;
        boolean war = c.getBoolean("war");
        boolean member = c.getBoolean("member");
        int emeralds = this.data.getInt("emeralds");
        boolean home = this.data.contains("home");
        if (tab == 0) {
            int cost = c.getInt("cost");
            Button peace = this.primary(cost == 0 ? Lang.tr("button.rep_peace_none") : Lang.tr("button.rep_peace", cost), bx, by, 91, 20,
                () -> send("reputation peace " + id));
            peace.active = cost > 0 && emeralds >= cost;
            peace.setTooltip(Tooltip.create(cost == 0 ? Lang.tr("tooltip.rep_peace_none") : Lang.tr("tooltip.rep_peace", cost, emeralds)));
            Button declare = this.danger(Lang.tr(this.warArmed ? "button.rep_war_confirm" : "button.rep_war"), bx + 93, by, 91, 20, () -> {
                if (this.warArmed) {
                    send("reputation war " + id);
                } else {
                    this.warArmed = true;
                    this.rebuildWidgets();
                }
            });
            declare.active = !war && home && this.data.getBoolean("raiding") && !member;
            declare.setTooltip(Tooltip.create(Lang.tr(war ? "tooltip.rep_war_already" : (home ? "tooltip.rep_war" : "war.need_village"))));
        } else if (tab == 1) {
            int score = c.getInt("score");
            boolean trade = c.getBoolean("trade");
            boolean ally = c.getBoolean("ally");
            Button order = this.primary(Lang.tr("button.rel_order"), bx, by - 22, 91, 20, () -> send("reputation order " + id));
            order.active = !war && !member && !c.getBoolean("orderDone") && c.getBoolean("here") && c.getInt("orderHave") >= c.getInt("orderCount");
            order.setTooltip(Tooltip.create(Lang.tr(c.getBoolean("here") ? "tooltip.rel_order" : "tooltip.rel_order_far")));
            Button gift = this.button(Lang.tr("button.rel_gift", Relations.GIFT), bx + 93, by - 22, 91, 20, () -> send("reputation gift " + id));
            gift.active = !war && !member && !c.getBoolean("gifted") && emeralds >= Relations.GIFT;
            gift.setTooltip(Tooltip.create(Lang.tr(c.getBoolean("gifted") ? "tooltip.rel_gifted" : "tooltip.rel_gift", Relations.GIFT, Relations.GIFT_POINTS, emeralds)));
            this.pact(trade, "trade", id, bx, by, !war && !member && home && (trade || score >= Reputation.LIKED));
            this.pact(ally, "ally", id, bx + 93, by, !war && !member && home && (ally || trade && score >= Reputation.FRIEND && emeralds >= Relations.ALLY_COST));
        } else if (c.getBoolean("nearWar")) {
            Button mediate = this.primary(Lang.tr("button.rel_mediate", Relations.MEDIATE_COST), bx, by, 184, 20, () -> send("reputation mediate " + id));
            mediate.active = !war && !member && emeralds >= Relations.MEDIATE_COST && c.getInt("score") >= Reputation.LIKED;
            mediate.setTooltip(Tooltip.create(Lang.tr("tooltip.rel_mediate", Relations.MEDIATE_COST, Reputation.LIKED, emeralds)));
        }
    }

    // botão de fazer ou romper um acordo (romper pede confirmação)
    private void pact(boolean on, String what, String id, int x, int y, boolean active) {
        boolean armed = on && this.breaking.equals(what);
        Component text = Lang.tr(armed ? "button.rep_war_confirm" : on ? "button.rel_" + what + "_break" : "button.rel_" + what);
        Runnable click = () -> {
            if (on && !armed) {
                this.breaking = what;
                this.rebuildWidgets();
            } else {
                send("reputation " + what + " " + id);
            }
        };
        Button b = on ? this.danger(text, x, y, 91, 20, click) : this.primary(text, x, y, 91, 20, click);
        b.active = active;
        b.setTooltip(Tooltip.create(on ? Lang.tr("tooltip.rel_" + what + "_break") : Lang.tr("tooltip.rel_" + what,
            what.equals("ally") ? Reputation.FRIEND : Reputation.LIKED, Relations.ALLY_COST)));
    }

    private boolean inList(double mx, double my) {
        return !news && mx >= this.left() + 7 && mx < this.left() + 157 && my >= this.listY() && my < this.listY() + ROWS * ROW;
    }

    private boolean onBar(double mx, double my) {
        return !news && this.maxScroll() > 0 && mx >= this.left() + 149 && mx < this.left() + 157 && my >= this.listY() && my < this.listY() + ROWS * ROW;
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (button == 0 && this.onBar(mx, my)) {
            this.dragging = true;
            this.scroll = Skin.scrollAt(my, this.listY(), ROWS * ROW, ROWS, this.cities.size());
            return true;
        }

        if (button == 0 && this.inList(mx, my)) {
            int i = this.scroll + (int)(my - this.listY()) / ROW;
            if (i < this.cities.size()) {
                this.selected = i;
                last = this.cities.getCompound(i).getString("id");
                this.warArmed = false;
                this.breaking = "";
                this.minecraft.getSoundManager().play(
                    net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(net.minecraft.sounds.SoundEvents.UI_BUTTON_CLICK, 1.0F));
                this.rebuildWidgets();
                return true;
            }
        }

        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (this.dragging) {
            this.scroll = Skin.scrollAt(my, this.listY(), ROWS * ROW, ROWS, this.cities.size());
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
        if (news) {
            this.newsScroll = Math.max(0, Math.min(this.newsScroll - (int)Math.signum(dy), this.data.getList("news", 10).size() - NEWS_ROWS));
            return true;
        }

        this.scroll = Math.max(0, Math.min(this.scroll - (int)Math.signum(dy), this.maxScroll()));
        return true;
    }

    @Override
    public void renderBackground(GuiGraphics g, int mx, int my, float pt) {
        super.renderBackground(g, mx, my, pt);
        if (news) {
            Skin.inset(g, this.left() + 6, this.listY() - 1, W - 12, NEWS_ROWS * 26 + 2);
            return;
        }

        Skin.inset(g, this.left() + 6, this.listY() - 1, 152, ROWS * ROW + 2);
        Skin.panel(g, this.detailX(), this.listY() + 14, 192, ROWS * ROW - 5);
    }

    // barra de -100 a 100 com o zero no meio
    private void bar(GuiGraphics g, int x, int y, int w, int score) {
        Skin.bar(g, x, y, w, 7, 0.0F, 0);
        int mid = x + w / 2;
        int len = Math.round((w / 2 - 1) * Math.min(100, Math.abs(score)) / 100.0F);
        int color = score <= Reputation.ENEMY ? Skin.BAR_BAD : (score < 0 ? Skin.BAR_MEDIUM : Skin.BAR_GOOD);
        if (score < 0) {
            g.fill(mid - len, y + 1, mid, y + 6, color);
        } else if (score > 0) {
            g.fill(mid, y + 1, mid + len, y + 6, color);
        }

        g.fill(mid, y, mid + 1, y + 7, 0xFFFFFFFF);
    }

    private static String signed(int score) {
        return (score > 0 ? "+" : "") + score;
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        super.render(g, mx, my, pt);
        if (news) {
            this.news(g);
            return;
        }

        if (this.cities.isEmpty()) {
            Skin.wrapped(g, this.font, Lang.tr("gui.rep.none"), this.left() + 12, this.listY() + 60, 140, Skin.MUTED, true);
            return;
        }

        boolean scrolls = this.maxScroll() > 0;
        int w = scrolls ? 141 : 150;
        for (int k = 0; k < ROWS && this.scroll + k < this.cities.size(); k++) {
            int i = this.scroll + k;
            CompoundTag c = this.cities.getCompound(i);
            int x = this.left() + 7;
            int y = this.listY() + k * ROW;
            if (i == this.selected) {
                Skin.selected(g, x, y, w, ROW);
            } else {
                Skin.row(g, x, y, w, ROW, k % 2 == 1, this.inList(mx, my) && my >= y && my < y + ROW);
            }

            String level = c.getString("level");
            Skin.text(g, this.font, this.fit(c.getString("name"), w - 8), x + 4, y + 3, Skin.TITLE);
            Skin.text(g, this.font, this.fit(Lang.tr("rep.level." + level).getString(), 66), x + 4, y + 16, color(level));
            this.bar(g, x + w - 68, y + 16, 64, c.getInt("score"));
        }

        if (scrolls) {
            Skin.scrollbar(g, this.left() + 151, this.listY(), ROWS * ROW, this.scroll, ROWS, this.cities.size());
        }

        this.details(g, this.city());
    }

    private void details(GuiGraphics g, CompoundTag c) {
        if (c == null) {
            return;
        }

        int x = this.detailX() + 6;
        int y = this.listY() + 19;
        int w = 181;
        switch (tab) {
            case 1 -> this.deals(g, c, x, y, w);
            case 2 -> this.near(g, c, x, y, w);
            default -> this.about(g, c, x, y, w);
        }
    }

    private void about(GuiGraphics g, CompoundTag c, int x, int y, int w) {
        String level = c.getString("level");
        Skin.text(g, this.font, this.fit(c.getString("name"), w), x, y, Skin.TITLE);
        y += 11;
        if (!c.getString("clan").isEmpty()) {
            Skin.text(g, this.font, this.fit(Lang.tr("gui.rep.clan", Names.clan(c.getString("clan")), c.getString("leader")).getString(), w), x, y, Skin.MUTED);
            y += 10;
        }

        int dist = c.getInt("dist");
        String where = "X " + c.getInt("x") + "  Z " + c.getInt("z");
        Skin.text(g, this.font, this.fit(dist < 0 ? where : where + "  (" + Lang.tr("gui.rep.blocks", dist).getString() + ")", w), x, y, Skin.CYAN);
        y += 10;
        Skin.text(g, this.font, this.fit(Lang.tr("gui.rep.people", c.getInt("people"), c.getInt("guards")).getString(), w), x, y, Skin.MUTED);
        y += 14;
        Skin.text(g, this.font, Lang.tr("rep.level." + level), x, y, color(level));
        String score = signed(c.getInt("score"));
        Skin.text(g, this.font, score, x + w - this.font.width(score), y, color(level));
        this.bar(g, x, y + 10, w, c.getInt("score"));
        y += 21;
        y += 10 * Skin.wrapped(g, this.font, Lang.tr(c.getBoolean("member") ? "gui.rep.member" : "rep.about." + level), x, y, w, Skin.LABEL, false) + 3;
        // no máximo duas linhas, a mais importante primeiro
        java.util.List<Component> lines = new java.util.ArrayList<>();
        java.util.List<Integer> colors = new java.util.ArrayList<>();
        if (c.getBoolean("war")) {
            lines.add(Lang.tr("gui.rep.war_ours", c.getInt("ours"), Wars.WIN));
            colors.add(Skin.GOOD);
            lines.add(Lang.tr("gui.rep.war_theirs", c.getInt("theirs"), Wars.LOSSES));
            colors.add(Skin.BAD);
        } else {
            if (c.getBoolean("proof") && c.getInt("cost") > 0) {
                lines.add(Lang.tr("gui.rel.proof"));
                colors.add(Skin.GOOD);
            }

            if (c.getInt("tribute") > 0) {
                lines.add(Lang.tr("gui.rel.tribute", c.getInt("tribute")));
                colors.add(Skin.GOOD);
            }

            if (c.getInt("owed") > 0) {
                lines.add(Lang.tr("gui.rel.owed", c.getInt("owed")));
                colors.add(Skin.GOLD);
            }

            if (c.getInt("stolen") > 0 || c.getInt("kills") > 0) {
                lines.add(Lang.tr("gui.rep.crimes", c.getInt("stolen"), c.getInt("kills")));
                colors.add(Skin.MUTED);
            }
        }

        for (int i = 0; i < Math.min(2, lines.size()); i++) {
            Skin.text(g, this.font, this.fit(lines.get(i).getString(), w), x, y + i * 10, colors.get(i));
        }
    }

    private void deals(GuiGraphics g, CompoundTag c, int x, int y, int w) {
        Skin.text(g, this.font, Lang.tr("gui.rel.order"), x, y, Skin.TITLE);
        if (c.getBoolean("orderDone")) {
            Skin.wrapped(g, this.font, Lang.tr("gui.rel.order_done"), x, y + 12, w, Skin.MUTED, false);
        } else {
            var item = net.minecraft.core.registries.BuiltInRegistries.ITEM.get(net.minecraft.resources.ResourceLocation.parse(c.getString("orderItem")));
            var stack = new net.minecraft.world.item.ItemStack(item);
            int have = c.getInt("orderHave");
            int count = c.getInt("orderCount");
            Skin.slot(g, x, y + 11);
            g.renderItem(stack, x + 1, y + 12);
            Skin.text(g, this.font, this.fit(count + "x " + stack.getHoverName().getString(), w - 24), x + 23, y + 11, Skin.LABEL);
            Skin.text(g, this.font, this.fit(Lang.tr("gui.rel.order_have", Math.min(have, count), count, c.getInt("orderDays")).getString(), w - 24),
                x + 23, y + 21, have >= count ? Skin.GOOD : Skin.MUTED);
            Skin.text(g, this.font, this.fit(Lang.tr("gui.rel.order_pay", c.getInt("orderPay"), c.getInt("orderPoints")).getString(), w), x, y + 33, Skin.GOOD);
        }

        y += 48;
        boolean trade = c.getBoolean("trade");
        Skin.text(g, this.font, Lang.tr(trade ? "gui.rel.trade_on" : "gui.rel.trade_off"), x, y, trade ? Skin.GOOD : Skin.TITLE);
        y += 11 + 10 * Skin.wrapped(g, this.font, trade ? Lang.tr("gui.rel.trade_about_on") : Lang.tr("gui.rel.trade_about", Reputation.LIKED), x, y + 11, w, Skin.MUTED, false);
        boolean ally = c.getBoolean("ally");
        Skin.text(g, this.font, Lang.tr(ally ? "gui.rel.ally_on" : "gui.rel.ally_off"), x, y + 2, ally ? Skin.GOOD : Skin.TITLE);
        Skin.wrapped(g, this.font, ally ? Lang.tr("gui.rel.ally_about_on") : Lang.tr("gui.rel.ally_about", Reputation.FRIEND), x, y + 13, w, Skin.MUTED, false);
    }

    private void near(GuiGraphics g, CompoundTag c, int x, int y, int w) {
        ListTag near = c.getList("near", 10);
        if (near.isEmpty()) {
            Skin.wrapped(g, this.font, Lang.tr("gui.rel.near_none"), x, y + 30, w, Skin.MUTED, true);
            return;
        }

        for (int i = 0; i < Math.min(5, near.size()); i++) {
            CompoundTag n = near.getCompound(i);
            String state = n.getString("state");
            int color = switch (state) {
                case "war" -> Skin.BAD;
                case "ally", "trade" -> Skin.GOOD;
                default -> Skin.MUTED;
            };
            Skin.text(g, this.font, this.fit(n.getString("name"), w - 4), x, y, Skin.TITLE);
            String text = state.equals("war") ? Lang.tr("gui.rel.near_war", n.getInt("ours"), n.getInt("theirs")).getString() : Lang.tr("rel.state." + state).getString();
            Skin.text(g, this.font, this.fit(text, 100), x, y + 11, color);
            this.bar(g, x + w - 76, y + 11, 74, n.getInt("score"));
            y += 25;
        }
    }

    private void news(GuiGraphics g) {
        ListTag list = this.data.getList("news", 10);
        if (list.isEmpty()) {
            Skin.wrapped(g, this.font, Lang.tr("gui.rel.news_none"), this.left() + 60, this.listY() + 70, W - 120, Skin.MUTED, true);
            return;
        }

        for (int k = 0; k < NEWS_ROWS && this.newsScroll + k < list.size(); k++) {
            CompoundTag n = list.getCompound(this.newsScroll + k);
            int y = this.listY() + k * 26;
            Skin.row(g, this.left() + 7, y, W - 14, 26, k % 2 == 1, false);
            int ago = n.getInt("ago");
            Component when = ago == 0 ? Lang.tr("gui.rel.today") : Lang.tr(ago == 1 ? "gui.rel.yesterday" : "gui.rel.days_ago", ago);
            Skin.text(g, this.font, this.fit(when.getString(), 58), this.left() + 12, y + 4, Skin.CYAN);
            var lines = this.font.split(Relations.text(n), W - 96);
            for (int i = 0; i < Math.min(2, lines.size()); i++) {
                Skin.text(g, this.font, lines.get(i), this.left() + 74, y + 4 + i * 10, Skin.LABEL);
            }
        }

        if (list.size() > NEWS_ROWS) {
            Skin.scrollbar(g, this.left() + W - 14, this.listY(), NEWS_ROWS * 26, this.newsScroll, NEWS_ROWS, list.size());
        }
    }
}
