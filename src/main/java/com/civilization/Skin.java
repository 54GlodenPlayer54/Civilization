package com.civilization;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;

/**
 * Visual do Civilization no estilo das telas do Minecraft vanilla: janela cinza clara com borda
 * em relevo (como o inventário), slots afundados, botões e campos de texto com os sprites do jogo,
 * texto escuro sem sombra.
 */
final class Skin {
    // Cores da janela vanilla (inventário, baú, fornalha...)
    static final int OUTLINE = 0xFF000000;
    static final int BODY = 0xFFC6C6C6;
    static final int LIGHT = 0xFFFFFFFF;
    static final int SHADE = 0xFF555555;
    static final int SLOT_BODY = 0xFF8B8B8B;
    static final int SLOT_SHADE = 0xFF373737;

    // Linhas de lista
    static final int ROW = 0xFFBDBDBD;
    static final int ROW_ALT = 0xFFB4B4B4;
    static final int ROW_HOVER = 0xFFD8D8D8;
    static final int ROW_SELECTED = 0xFFE8E8E8;

    // Texto sobre o fundo claro (sem sombra), como os rótulos das telas vanilla
    static final int LABEL = 0x404040;
    static final int TITLE = 0x303030;
    static final int MUTED = 0x5A5A5A;
    static final int GOOD = 0x1F6E1F;
    static final int BAD = 0xA52626;
    static final int GOLD = 0x8A5A00;
    static final int CYAN = 0x1C5F80;
    static final int DISABLED_TEXT = 0x8B8B8B;

    // Cores antigas (tema escuro) que ainda chegam das telas; convertidas por ink()
    private static final int OLD_WHITE = 0xFFFFFF;
    private static final int OLD_SUB = 0xE0E0E0;
    private static final int OLD_MUTED = 0xC4C4C4;
    private static final int OLD_GOOD = 0x9CF09C;
    private static final int OLD_BAD = 0xFFA0A0;
    private static final int OLD_GOLD = 0xFFE080;
    private static final int OLD_CYAN = 0x8CE4FF;
    private static final int OLD_DISABLED = 0x9A9A9A;

    // Barras
    static final int BAR_HEALTH = 0xFFD03F40;
    static final int BAR_FOOD = 0xFFC89A40;
    static final int BAR_GOOD = 0xFF3FA83F;
    static final int BAR_MEDIUM = 0xFFC8A030;
    static final int BAR_BAD = 0xFFD05048;
    static final int BAR_PROGRESS = 0xFF3F8CD8;
    static final int BAR_POKEMON = 0xFF4A8FD8;
    static final int BAR_BOND = 0xFFD86C9C;

    private Skin() {
    }

    // Texto ----------

    // converte as cores claras usadas no tema antigo para tons escuros legíveis no fundo cinza
    static int ink(int color) {
        switch (color & 0xFFFFFF) {
            case OLD_WHITE:
                return TITLE;
            case OLD_SUB:
                return LABEL;
            case OLD_MUTED:
                return MUTED;
            case OLD_GOOD:
                return GOOD;
            case OLD_BAD:
                return BAD;
            case OLD_GOLD:
                return GOLD;
            case OLD_CYAN:
                return CYAN;
            case OLD_DISABLED:
                return DISABLED_TEXT;
            default:
                return color & 0xFFFFFF;
        }
    }

    // Limites da janela aberta: textos que passam da borda quebram em linhas em vez de sair da tela.
    private static int areaLeft = Integer.MIN_VALUE / 2;
    private static int areaRight = Integer.MAX_VALUE / 2;

    static void area(int left, int right) {
        areaLeft = left;
        areaRight = right;
    }

    // Desenha quebrando linha na largura dada. Devolve quantas linhas usou
    static int wrapped(GuiGraphics g, Font font, Component text, int x, int y, int width, int color, boolean center) {
        var lines = font.split(text, Math.max(20, width));
        for (int i = 0; i < lines.size(); i++) {
            var line = lines.get(i);
            int lx = center ? x + (width - font.width(line)) / 2 : x;
            g.drawString(font, line, lx, y + i * 10, ink(color), false);
        }

        return lines.size();
    }

    static void text(GuiGraphics g, Font font, Component text, int x, int y, int color) {
        int room = areaRight - 6 - x;
        if (room > 20 && font.width(text) > room) {
            wrapped(g, font, text, x, y, room, color, false);
        } else {
            g.drawString(font, text, x, y, ink(color), false);
        }
    }

    static void text(GuiGraphics g, Font font, String text, int x, int y, int color) {
        g.drawString(font, text, x, y, ink(color), false);
    }

    static void text(GuiGraphics g, Font font, FormattedCharSequence text, int x, int y, int color) {
        g.drawString(font, text, x, y, ink(color), false);
    }

    static void centered(GuiGraphics g, Font font, Component text, int x, int y, int color) {
        int half = Math.min(x - areaLeft, areaRight - x) - 6;
        if (half > 10 && font.width(text) > half * 2) {
            wrapped(g, font, text, x - half, y, half * 2, color, true);
        } else {
            g.drawString(font, text, x - font.width(text) / 2, y, ink(color), false);
        }
    }

    static void centered(GuiGraphics g, Font font, String text, int x, int y, int color) {
        g.drawString(font, text, x - font.width(text) / 2, y, ink(color), false);
    }

    // Formas básicas ----------

    static void cut(Skin.Canvas c, int x, int y, int w, int h, int r, int color) {
        if (w > 0 && h > 0) {
            r = Math.max(0, Math.min(r, Math.min(w, h) / 2));
            c.fill(x, y + r, x + w, y + h - r, color);

            for (int i = 0; i < r; i++) {
                int d = r - i;
                c.fill(x + d, y + i, x + w - d, y + i + 1, color);
                c.fill(x + d, y + h - 1 - i, x + w - d, y + h - i, color);
            }
        }
    }

    static void box(Skin.Canvas c, int x, int y, int w, int h, int r, int edge, int body) {
        cut(c, x, y, w, h, r, edge);
        cut(c, x + 1, y + 1, w - 2, h - 2, Math.max(0, r - 1), body);
    }

    // relevo pra dentro: sombra em cima/esquerda, luz embaixo/direita (como um slot)
    static void sunken(Skin.Canvas c, int x, int y, int w, int h, int body) {
        c.fill(x, y, x + w - 1, y + 1, SLOT_SHADE);
        c.fill(x, y + 1, x + 1, y + h - 1, SLOT_SHADE);
        c.fill(x + 1, y + h - 1, x + w, y + h, LIGHT);
        c.fill(x + w - 1, y + 1, x + w, y + h - 1, LIGHT);
        c.fill(x + w - 1, y, x + w, y + 1, SLOT_BODY);
        c.fill(x, y + h - 1, x + 1, y + h, SLOT_BODY);
        c.fill(x + 1, y + 1, x + w - 1, y + h - 1, body);
    }

    // relevo pra fora: luz em cima/esquerda, sombra embaixo/direita
    static void raised(Skin.Canvas c, int x, int y, int w, int h, int body) {
        c.fill(x, y, x + w - 1, y + 1, LIGHT);
        c.fill(x, y + 1, x + 1, y + h - 1, LIGHT);
        c.fill(x + 1, y + h - 1, x + w, y + h, SHADE);
        c.fill(x + w - 1, y + 1, x + w, y + h - 1, SHADE);
        c.fill(x + 1, y + 1, x + w - 1, y + h - 1, body);
    }

    // Peças da interface ----------

    // janela vanilla: contorno preto arredondado, 2 px de luz, 2 px de sombra e corpo cinza
    static void window(Skin.Canvas c, int x, int y, int w, int h) {
        cut(c, x, y, w, h, 2, OUTLINE);
        cut(c, x + 1, y + 1, w - 2, h - 2, 1, LIGHT);
        cut(c, x + 3, y + 3, w - 4, h - 4, 1, SHADE);
        c.fill(x + 3, y + 3, x + w - 3, y + h - 3, BODY);
        // cantos de transição (sobe-direita e baixo-esquerda) como no inventário
        c.fill(x + w - 3, y + 2, x + w - 2, y + 3, BODY);
        c.fill(x + 2, y + h - 3, x + 3, y + h - 2, BODY);
    }

    // separa áreas dentro da janela com um sulco discreto
    static void panel(Skin.Canvas c, int x, int y, int w, int h) {
        c.fill(x, y, x + w - 1, y + 1, SHADE);
        c.fill(x, y + 1, x + 1, y + h - 1, SHADE);
        c.fill(x + 1, y + 1, x + w - 1, y + 2, LIGHT);
        c.fill(x + 1, y + 2, x + 2, y + h - 1, LIGHT);
        c.fill(x + 1, y + h - 2, x + w - 1, y + h - 1, SHADE);
        c.fill(x + w - 2, y + 1, x + w - 1, y + h - 1, SHADE);
        c.fill(x, y + h - 1, x + w, y + h, LIGHT);
        c.fill(x + w - 1, y, x + w, y + h, LIGHT);
    }

    // área afundada para listas
    static void inset(Skin.Canvas c, int x, int y, int w, int h) {
        sunken(c, x, y, w, h, ROW);
    }

    static void row(Skin.Canvas c, int x, int y, int w, int h, boolean alt, boolean hover) {
        c.fill(x, y, x + w, y + h, hover ? ROW_HOVER : (alt ? ROW_ALT : ROW));
    }

    // linha selecionada de uma lista: fundo claro com contorno escuro
    static void selected(Skin.Canvas c, int x, int y, int w, int h) {
        c.fill(x, y, x + w, y + h, ROW_SELECTED);
        outline(c, x, y, w, h, SHADE);
    }

    // slot vanilla de 18x18 (o item vai em x+1, y+1)
    static void slot(Skin.Canvas c, int x, int y) {
        sunken(c, x, y, 18, 18, SLOT_BODY);
    }

    static void outline(Skin.Canvas c, int x, int y, int w, int h, int color) {
        c.fill(x, y, x + w, y + 1, color);
        c.fill(x, y + h - 1, x + w, y + h, color);
        c.fill(x, y + 1, x + 1, y + h - 1, color);
        c.fill(x + w - 1, y + 1, x + w, y + h - 1, color);
    }

    // barra de progresso: trilho escuro afundado com preenchimento colorido
    static void bar(Skin.Canvas c, int x, int y, int w, int h, float value, int color) {
        sunken(c, x, y, w, h, 0xFF2B2B2B);
        int inner = w - 2;
        int filled = Math.round(inner * Math.max(0.0F, Math.min(1.0F, value)));
        if (filled > 0) {
            c.fill(x + 1, y + 1, x + 1 + filled, y + h - 1, color);
            c.fill(x + 1, y + 1, x + 1 + filled, y + 2, lighter(color));
            c.fill(x + 1, y + h - 2, x + 1 + filled, y + h - 1, darker(color));
        }
    }

    static int lighter(int color) {
        int r = Math.min(255, (color >> 16 & 0xFF) + 40);
        int g = Math.min(255, (color >> 8 & 0xFF) + 40);
        int b = Math.min(255, (color & 0xFF) + 40);
        return 0xFF000000 | r << 16 | g << 8 | b;
    }

    static int darker(int color) {
        int r = Math.max(0, (color >> 16 & 0xFF) - 40);
        int g = Math.max(0, (color >> 8 & 0xFF) - 40);
        int b = Math.max(0, (color & 0xFF) - 40);
        return 0xFF000000 | r << 16 | g << 8 | b;
    }

    // Versões para GuiGraphics ----------

    static void window(GuiGraphics g, int x, int y, int w, int h) {
        window(g::fill, x, y, w, h);
    }

    static void panel(GuiGraphics g, int x, int y, int w, int h) {
        panel(g::fill, x, y, w, h);
    }

    static void inset(GuiGraphics g, int x, int y, int w, int h) {
        inset(g::fill, x, y, w, h);
    }

    static void row(GuiGraphics g, int x, int y, int w, int h, boolean alt, boolean hover) {
        row(g::fill, x, y, w, h, alt, hover);
    }

    static void selected(GuiGraphics g, int x, int y, int w, int h) {
        selected(g::fill, x, y, w, h);
    }

    static void slot(GuiGraphics g, int x, int y) {
        slot(g::fill, x, y);
    }

    static void outline(GuiGraphics g, int x, int y, int w, int h, int color) {
        outline(g::fill, x, y, w, h, color);
    }

    static void bar(GuiGraphics g, int x, int y, int w, int h, float value, int color) {
        bar(g::fill, x, y, w, h, value, color);
    }

    static void raised(GuiGraphics g, int x, int y, int w, int h) {
        raised(g::fill, x, y, w, h, BODY);
    }

    /**
     * Barra de rolagem (6 px de largura). x é a borda esquerda da faixa
     * de 4 px que as telas reservavam; a barra ocupa de x-1 até x+5.
     */
    // rolagem pro mouse em my ao arrastar a barra (mesma conta do desenho de scrollbar)
    static int scrollAt(double my, int y, int h, int visible, int total) {
        int max = Math.max(0, total - visible);
        if (max == 0) {
            return 0;
        }

        int thumb = Math.max(8, h * visible / total);
        double t = (my - y - thumb / 2.0) / Math.max(1, h - thumb);
        return Math.max(0, Math.min(max, (int)Math.round(t * max)));
    }

    static void scrollbar(GuiGraphics g, int x, int y, int h, int scroll, int visible, int total) {
        // trilho cinza e puxador em relevo: com o fundo preto do jogo, o trilho parecia ser o puxador
        int left = x - 1;
        sunken(g::fill, left, y, 6, h, SLOT_BODY);
        if (total > visible) {
            int thumb = Math.max(8, h * visible / total);
            int top = y + (h - thumb) * scroll / Math.max(1, total - visible);
            g.fill(left, top, left + 6, top + thumb, OUTLINE);
            raised(g::fill, left + 1, top + 1, 4, thumb - 2, 0xFFE8E8E8);
        }
    }

    interface Canvas {
        void fill(int x1, int y1, int x2, int y2, int color);
    }

    // tipo de botão: o sprite vanilla com um leve tom de cor
    static enum Kind {
        NORMAL(1.0F, 1.0F, 1.0F),
        PRIMARY(0.72F, 1.0F, 0.72F),
        DANGER(1.0F, 0.66F, 0.66F);

        final float red;
        final float green;
        final float blue;

        private Kind(float red, float green, float blue) {
            this.red = red;
            this.green = green;
            this.blue = blue;
        }
    }
}
