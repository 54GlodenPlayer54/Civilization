package com.civilization;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

/**
 * Abas "Atributos" e "Relações" do menu do morador. A aba "Geral" é o próprio menu (inventário),
 * que o servidor reabre. Todas as abas mostram o rosto do morador; a de relações mostra o rosto de
 * cada morador da vila com a barra de relacionamento.
 */
final class ResidentInfoScreen extends PanelScreen {
    private static final String[] TABS = {"general", "attributes", "relations", "requests"};
    private static final String[] STAT_KEYS = {"hp", "attack", "defence", "special_attack", "special_defence", "speed"};
    private static final int ROW = 22;
    private static final int VISIBLE = 5;
    private final CompoundTag data;
    private final List<CompoundTag> relations = new ArrayList<>();
    private int scroll;

    ResidentInfoScreen(CompoundTag data) {
        super(Names.show(data.getString("name")));
        this.data = data;
        ListTag list = data.getList("relations", 10);
        for (int i = 0; i < list.size(); i++) {
            this.relations.add(list.getCompound(i));
        }

        this.relations.sort(Comparator.comparingInt((CompoundTag t) -> -t.getInt("value")));
    }

    private String tab() {
        return this.data.getString("tab");
    }

    private boolean pokemon() {
        return this.data.contains("pokemon");
    }

    @Override
    int panelWidth() {
        return 300;
    }

    @Override
    int panelHeight() {
        return 236;
    }

    private String base() {
        BlockPos pos = BlockPos.of(this.data.getLong("village"));
        return "village resident " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + " " + this.data.getInt("index") + " ";
    }

    @Override
    protected void init() {
        int x = this.left() + 8;
        for (String t : TABS) {
            Button b = this.button(Lang.tr("tab." + t), x, this.top() + 22, 68, 16, () -> send(this.base() + t));
            b.active = !t.equals(this.tab());
            x += 71;
        }

        this.button(Lang.tr("button.close"), this.left() + this.panelWidth() - 68, this.footY(), 60, 20, this::onClose);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double dx, double dy) {
        if (this.tab().equals("relations")) {
            this.scroll = Math.max(0, Math.min(this.relations.size() - VISIBLE, this.scroll - (int)Math.signum(dy)));
            return true;
        }

        return super.mouseScrolled(mx, my, dx, dy);
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        super.render(g, mx, my, pt);
        int x = this.left() + 8;
        int y = this.top() + 44;
        // cabeçalho com o rosto do morador
        ResidentFaces.framed(g, this.data, x, y, 24);
        Skin.text(g, this.font, this.fit(this.data.getString("name"), 240), x + 32, y + 3, Skin.TITLE);
        Component role = Lang.read(this.data.getString("role"), this.minecraft.level.registryAccess());
        Skin.text(g, this.font, this.fit(role.getString(), 240), x + 32, y + 14, Skin.MUTED);
        if (mx >= x && mx < x + 32 + this.font.width(role) && my >= y && my < y + 24) {
            // passa o mouse no nome: o que a personalidade muda
            Component hint = Lang.read(this.data.getString("personalityHint"), this.minecraft.level.registryAccess());
            this.setTooltipForNextRenderPass(this.font.split(hint, 200));
        }

        if (this.tab().equals("requests")) {
            this.renderRequests(g, mx, my, x, y + 34);
        } else if (this.tab().equals("relations")) {
            this.renderRelations(g, mx, my, x, y + 34);
        } else {
            this.renderAttributes(g, mx, my, x, y + 34);
        }
    }

    // aba Requisições: o que o morador precisa para trabalhar (vermelho) e o que ele gostaria (dourado)
    private void renderRequests(GuiGraphics g, int mx, int my, int x, int y) {
        ListTag list = this.data.getList("requests", 10);
        int width = this.panelWidth() - 16;
        Skin.text(g, this.font, Lang.tr("gui.requests.title"), x, y, Skin.TITLE);
        if (list.isEmpty()) {
            Skin.wrapped(g, this.font, Lang.tr("gui.requests.none"), x, y + 40, width, Skin.GOOD, true);
            return;
        }

        int rows = Math.min(list.size(), 5);
        Component tip = null;
        for (int i = 0; i < rows; i++) {
            CompoundTag r = list.getCompound(i);
            int ry = y + 12 + i * 23;
            Skin.row(g, x, ry, width, 22, i % 2 == 1, false);
            g.renderItem(new ItemStack(net.minecraft.core.registries.BuiltInRegistries.ITEM.get(net.minecraft.resources.ResourceLocation.parse(r.getString("item")))), x + 2, ry + 3);
            Component text = Lang.read(r.getString("text"), this.minecraft.level.registryAccess());
            boolean urgent = r.getBoolean("urgent");
            // até duas linhas por pedido; o resto aparece na dica ao passar o mouse
            java.util.List<net.minecraft.util.FormattedCharSequence> lines = this.font.split(text, width - 26);
            int color = 0xFF000000 | (urgent ? Skin.BAD : Skin.GOLD);
            if (lines.size() == 1) {
                g.drawString(this.font, lines.get(0), x + 22, ry + 7, color, false);
            } else {
                g.drawString(this.font, lines.get(0), x + 22, ry + 2, color, false);
                String second = lines.size() > 2
                    ? this.fit(text.getString().substring(Math.min(text.getString().length(), this.firstLength(text, width - 26))).trim() , width - 26)
                    : null;
                if (second != null) {
                    Skin.text(g, this.font, second, x + 22, ry + 12, color);
                    if (mx >= x && mx < x + width && my >= ry && my < ry + 22) {
                        tip = text;
                    }
                } else {
                    g.drawString(this.font, lines.get(1), x + 22, ry + 12, color, false);
                }
            }
        }

        Skin.wrapped(g, this.font, Lang.tr("gui.requests.hint"), x, y + 14 + rows * 23, width, Skin.MUTED, false);
        if (tip != null) {
            g.renderTooltip(this.font, this.font.split(tip, 220), mx, my);
        }
    }

    @Override
    public void removed() {
        super.removed();
        // avisa o servidor que a conversa acabou: o morador volta ao trabalho
        // (só se a tela não foi trocada por outra aba do mesmo morador)
        net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
        String base = this.base();
        mc.tell(() -> {
            if (mc.player != null && !(mc.screen instanceof ResidentInfoScreen) && !(mc.screen instanceof ResidentScreen)) {
                send(base + "close");
            }
        });
    }

    // quantos caracteres do texto cabem na primeira linha quebrada
    private int firstLength(Component text, int width) {
        return this.font.getSplitter().splitLines(text.getString(), width, net.minecraft.network.chat.Style.EMPTY).get(0).getString().length();
    }

    // efeito de um atributo no morador, com as mesmas contas do Stats (servidor)
    static Component attrEffect(int i, int value) {
        int d = value - 10;
        return switch (i) {
            case Stats.STRENGTH -> Lang.tr("attr.effect.strength", signed(2 * d), String.format(java.util.Locale.ROOT, "%.2f", Math.max(0.5, 1.0 + 0.15 * d)), signed(4 * d));
            case Stats.DEFENSE -> Lang.tr("attr.effect.defense", 20 + d, signed(-2 * d));
            case Stats.INTELLIGENCE -> Lang.tr("attr.effect.intelligence", signed(2 * d));
            case Stats.AGILITY -> Lang.tr("attr.effect.agility", signed(2 * d), signed(Math.round(2.5F * d)));
            case Stats.VISION -> Lang.tr("attr.effect.vision", String.format(java.util.Locale.ROOT, "%.1f", 16.0 * (1.0 + 0.03 * d)));
            case Stats.WILLPOWER -> Lang.tr("attr.effect.willpower", signed(3 * d));
            default -> Lang.tr("attr.effect.charisma");
        };
    }

    private static String signed(int pct) {
        return (pct > 0 ? "+" : "") + pct + "%";
    }

    private void renderAttributes(GuiGraphics g, int mx, int my, int x, int y) {
        int[] attrs = this.data.getIntArray("attrs");
        int width = this.pokemon() ? 132 : this.panelWidth() - 16;
        Skin.text(g, this.font, Lang.tr("gui.attributes"), x, y, Skin.TITLE);
        int hover = -1;
        int labelW = 0;
        for (int i = 0; i < Social.ATTRS.length; i++) {
            labelW = Math.max(labelW, this.font.width(Social.attrName(i)) + 6);
        }

        labelW = Math.min(labelW, width / 2);
        for (int i = 0; i < attrs.length && i < Social.ATTRS.length; i++) {
            int ry = y + 13 + i * 15;
            Skin.text(g, this.font, this.fit(Social.attrName(i).getString(), labelW - 4), x, ry + 1, Skin.LABEL);
            int bx = x + labelW;
            int bw = width - labelW - 22;
            Skin.bar(g, bx, ry, bw, 9, attrs[i] / (float)Social.MAX_ATTR, attrs[i] >= 14 ? Skin.BAR_GOOD : (attrs[i] >= 8 ? Skin.BAR_MEDIUM : Skin.BAR_BAD));
            Skin.text(g, this.font, String.valueOf(attrs[i]), bx + bw + 4, ry + 1, Skin.TITLE);
            if (mx >= x && mx < x + width && my >= ry - 2 && my < ry + 13) {
                hover = i;
            }
        }

        if (this.pokemon()) {
            this.renderPokemon(g, x + 142, y);
        }

        if (this.data.contains("combat")) {
            // guarda: resumo do combate, já com os atributos, a arma e o nível do Quartel
            CompoundTag c = this.data.getCompound("combat");
            java.util.Locale l = java.util.Locale.ROOT;
            Component combat = Lang.tr("gui.guard_combat", String.format(l, "%.1f", c.getFloat("damage")), String.format(l, "%.0f", c.getFloat("health")),
                String.format(l, "%.2f", c.getFloat("every")), String.format(l, "%.0f", c.getFloat("sight")), c.getInt("taken") + "%");
            Skin.wrapped(g, this.font, combat, x, y + 13 + Social.ATTRS.length * 15 + 2, width - 66, Skin.GOOD, false);
        } else {
            Skin.wrapped(g, this.font, Lang.tr("gui.attr_hint"), x, y + 13 + Social.ATTRS.length * 15 + 2, width, Skin.MUTED, false);
        }
        if (hover >= 0) {
            java.util.List<net.minecraft.util.FormattedCharSequence> tip = new java.util.ArrayList<>();
            tip.add(Social.attrName(hover).copy().append(": " + attrs[hover]).getVisualOrderText());
            tip.addAll(this.font.split(attrEffect(hover, attrs[hover]), 180));
            g.renderTooltip(this.font, tip, mx, my);
        }

    }

    // status do Pokémon como no Cobblemon: valor atual, IV e EV de cada status
    private void renderPokemon(GuiGraphics g, int x, int y) {
        CompoundTag p = this.data.getCompound("pokemon");
        Component species = Component.translatable("cobblemon.species." + p.getString("species") + ".name");
        Skin.text(g, this.font, this.fit(Lang.tr("gui.pokemon", species, p.getInt("level")).getString(), 142), x, y, Skin.TITLE);
        Skin.text(g, this.font, this.fit(Lang.tr("gui.info.nature", Component.translatable(p.getString("nature"))).getString(), 142), x, y + 11, Skin.LABEL);
        Skin.text(g, this.font, this.fit(Lang.tr("gui.info.ability", Component.translatable(p.getString("ability"))).getString(), 142), x, y + 21, Skin.LABEL);
        ListTag types = p.getList("types", 8);
        List<String> names = new ArrayList<>();
        for (int i = 0; i < types.size(); i++) {
            names.add(Component.translatable("cobblemon.type." + types.getString(i)).getString());
        }

        Skin.text(g, this.font, this.fit(Lang.tr("gui.info.types", String.join(" / ", names)).getString(), 142), x, y + 31, Skin.LABEL);
        int ty = y + 46;
        Skin.text(g, this.font, Lang.tr("gui.info.stat"), x, ty, Skin.MUTED);
        Skin.text(g, this.font, Lang.tr("gui.info.value"), x + 74, ty, Skin.MUTED);
        Skin.text(g, this.font, "IV", x + 104, ty, Skin.MUTED);
        Skin.text(g, this.font, "EV", x + 124, ty, Skin.MUTED);
        int[] stats = p.getIntArray("stats");
        int[] ivs = p.getIntArray("ivs");
        int[] evs = p.getIntArray("evs");
        for (int i = 0; i < STAT_KEYS.length && i < stats.length; i++) {
            int ry = ty + 12 + i * 12;
            if (i % 2 == 0) {
                g.fill(x - 2, ry - 2, x + 146, ry + 10, 0x18000000);
            }

            Skin.text(g, this.font, Lang.tr("stat." + STAT_KEYS[i]), x, ry, Skin.LABEL);
            String value = i == 0 ? p.getInt("hp") + "/" + stats[i] : String.valueOf(stats[i]);
            Skin.text(g, this.font, value, x + 74, ry, Skin.TITLE);
            Skin.text(g, this.font, String.valueOf(ivs.length > i ? ivs[i] : 0), x + 104, ry, ivs.length > i && ivs[i] >= 25 ? Skin.GOOD : Skin.LABEL);
            Skin.text(g, this.font, String.valueOf(evs.length > i ? evs[i] : 0), x + 124, ry, Skin.LABEL);
        }
    }

    private void renderRelations(GuiGraphics g, int mx, int my, int x, int y) {
        if (this.relations.isEmpty()) {
            Skin.text(g, this.font, Lang.tr("gui.info.alone"), x, y + 4, Skin.MUTED);
            return;
        }

        int width = this.panelWidth() - 16;
        boolean bar = this.relations.size() > VISIBLE;
        int rowW = bar ? width - 8 : width;
        Skin.text(g, this.font, Lang.tr("gui.info.marry_hint", this.data.getInt("marry")), x, y - 1, Skin.MUTED);
        int top = y + 11;
        Component tip = null;
        for (int i = 0; i < VISIBLE && this.scroll + i < this.relations.size(); i++) {
            CompoundTag r = this.relations.get(this.scroll + i);
            int ry = top + i * ROW;
            Skin.row(g, x, ry, rowW, ROW - 2, i % 2 == 1, false);
            ResidentFaces.framed(g, r, x + 2, ry + 1, 16);
            Skin.text(g, this.font, this.fit(r.getString("name"), 110), x + 22, ry + 2, Skin.TITLE);
            Component label = Lang.tr(r.getString("label"));
            Skin.text(g, this.font, this.fit(label.getString(), 110), x + 22, ry + 11, this.color(r));
            int value = r.getInt("value");
            int bx = x + 138;
            int bw = rowW - 138 - 30;
            Skin.bar(g, bx, ry + 5, bw, 9, value / 100.0F, this.barColor(r));
            Skin.text(g, this.font, value + "", bx + bw + 4, ry + 6, Skin.TITLE);
            if (mx >= x && mx < x + rowW && my >= ry && my < ry + ROW - 2) {
                tip = Lang.read(r.getString("role"), this.minecraft.level.registryAccess());
            }
        }

        if (bar) {
            Skin.scrollbar(g, x + width - 6, top, VISIBLE * ROW - 2, this.scroll, VISIBLE, this.relations.size());
        }

        if (tip != null) {
            g.renderTooltip(this.font, tip, mx, my);
        }
    }

    private int color(CompoundTag r) {
        String label = r.getString("label");
        if (label.equals("relation.spouse") || label.equals("relation.love") || label.equals("relation.affair")) {
            return 0xB0306A;
        } else {
            return label.equals("relation.sibling") ? Skin.GOLD : Skin.LABEL;
        }
    }

    private int barColor(CompoundTag r) {
        int v = r.getInt("value");
        if (this.color(r) == 0xB0306A) {
            return 0xFFE0508A;
        } else {
            return v >= 40 ? Skin.BAR_GOOD : Skin.BAR_MEDIUM;
        }
    }
}
