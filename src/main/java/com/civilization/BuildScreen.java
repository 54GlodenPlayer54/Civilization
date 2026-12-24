package com.civilization;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;

final class BuildScreen extends PanelScreen {
    private static final int CARD = 52;
    private static final int COLUMNS = 9;
    private static final int ROWS = 4;
    private static final int CELL = 18;
    private static final int GRID_Y = 78;
    private static final int LIST_Y = 54;
    private static final int LIST_ROWS = 6;
    private static final int LIST_ROW = 12;
    private final CompoundTag data;
    private final int[] counts;
    private final String[] chosen = new String[Fill.values().length];
    private final List<Fill> used = new ArrayList<>();
    private final List<ItemStack> options = new ArrayList<>();
    private final List<String> names = new ArrayList<>();
    private Fill selected;
    private boolean blocks;
    private int scroll;

    BuildScreen(CompoundTag tag) {
        super(Lang.tr("gui.build_menu"));
        this.data = tag;
        this.counts = tag.getIntArray("counts");

        for (Fill fill : Fill.values()) {
            this.chosen[fill.ordinal()] = tag.getString(fill.key);
            if (this.counts.length > fill.ordinal() && this.counts[fill.ordinal()] > 0) {
                this.used.add(fill);
            }
        }

        if (!this.used.isEmpty()) {
            this.selected = this.used.get(0);
        }

        this.blocks = this.selectMissing();
        ListTag list = tag.getList("list", 8);

        for (int i = 0; i < list.size(); i++) {
            this.names.add(list.getString(i));
        }

        this.scroll = Math.max(0, Math.min(this.names.indexOf(tag.getString("name")) - 2, this.names.size() - LIST_ROWS));
    }

    private boolean selectMissing() {
        for (Fill fill : this.used) {
            if (this.chosen[fill.ordinal()].isEmpty()) {
                this.selected = fill;
                return true;
            }
        }

        return false;
    }

    private boolean confirmDelete;

    @Override
    int panelWidth() {
        return 176;
    }

    @Override
    int panelHeight() {
        return this.blocks ? 184 : 248;
    }

    @Override
    int left() {
        return this.width - this.panelWidth() - 8;
    }

    private int cardX(int n) {
        return this.left() + (this.panelWidth() - this.used.size() * 52 - (this.used.size() - 1) * 4) / 2 + n * 56;
    }

    private int gridLeft() {
        return this.left() + (this.panelWidth() - 162) / 2;
    }

    @Override
    protected void init() {
        int n = this.left() + 6;
        if (!this.blocks) {
            this.button("<", n, this.top() + 21, 14, 14, () -> send("build project prev"));
            this.button(">", n + 150, this.top() + 21, 14, 14, () -> send("build project next"));
            String category = this.data.getString("category");
            MutableComponent text = category.isEmpty()
                ? Lang.tr("category.all")
                : (Category.byKey(category) == null ? Component.literal(category) : Category.byKey(category).label());
            Button button = this.button(Lang.tr("gui.category", text), n, this.top() + 37, 146, 14, () -> send("build category"));
            Button danger = this.danger(Component.literal(this.confirmDelete ? "!" : "X"), n + 150, this.top() + 37, 14, 14, () -> {
                if (!this.confirmDelete) {
                    this.confirmDelete = true;
                    this.rebuildWidgets();
                } else {
                    this.confirmDelete = false;
                    send("build delete");
                }
            });
            danger.setTooltip(net.minecraft.client.gui.components.Tooltip.create(
                this.confirmDelete ? Lang.tr("gui.delete_confirm", Names.plan(this.data.getString("name"))) : Lang.tr("gui.delete_plan", Names.plan(this.data.getString("name")))
            ));
            button.active = !this.data.getBoolean("locked");
            // níveis da construção escolhida: aparece um botão por nível que tem planta
            int[] intArray = this.data.getIntArray("levels");
            int level = this.data.getInt("level");
            for (int i = 0; i < intArray.length; i++) {
                int count = intArray[i];
                Button otherButton = this.button(Lang.tr("gui.level_short", count), n + i * 33, this.top() + 130, 31, 14, () -> send("build level " + count));
                otherButton.active = count != level;
            }

            int index = this.top() + 158;
            this.button(Lang.tr("button.up"), n, index, 52, 18, () -> this.move("up"));
            this.button(Lang.tr("button.forward"), n + 56, index, 52, 18, () -> this.move("forward"));
            this.button(Lang.tr("button.down"), n + 112, index, 52, 18, () -> this.move("down"));
            this.button(Lang.tr("button.left"), n, index + 20, 52, 18, () -> this.move("left"));
            this.button(Lang.tr("button.back"), n + 56, index + 20, 52, 18, () -> this.move("back"));
            this.button(Lang.tr("button.right"), n + 112, index + 20, 52, 18, () -> this.move("right"));
            this.button(Lang.tr("button.rotate"), n, index + 40, this.used.isEmpty() ? 164 : 80, 18, () -> send("build rotate"));
            if (!this.used.isEmpty()) {
                this.button(Lang.tr("button.blocks"), n + 84, index + 40, 80, 18, () -> {
                    this.blocks = true;
                    this.rebuildWidgets();
                });
            }

            this.primary(Lang.tr("button.build"), n, index + 64, 108, 20, () -> {
                this.onClose();
                send("build confirm");
            });
            this.danger(Lang.tr("button.cancel"), n + 112, index + 64, 52, 20, () -> {
                this.onClose();
                send("build cancel");
            });
        } else {
            this.options.clear();
            HashSet hashSet = new HashSet();
            Inventory inventory = this.minecraft.player.getInventory();

            for (int i = 0; i < inventory.getContainerSize() && this.options.size() < 36; i++) {
                if (inventory.getItem(i).getItem() instanceof BlockItem blockItem && Fill.allowed(blockItem.getBlock()) && hashSet.add(blockItem)) {
                    this.options.add(new ItemStack(blockItem));
                }
            }

            this.button(Lang.tr("button.return"), n, this.footY(), 164, 20, () -> {
                this.blocks = false;
                this.rebuildWidgets();
            });
        }
    }

    private void move(String text) {
        send("build move " + text + (hasShiftDown() ? " 5" : ""));
    }

    @Override
    public boolean keyPressed(int n, int count, int index) {
        return ClientKeys.press(n, count) || super.keyPressed(n, count, index);
    }

    private int rowAt(double amount, double d) {
        if (!this.blocks && !(amount < this.left() + 6) && !(amount >= this.left() + 170)) {
            double f = d - (this.top() + 54);
            if (!(f < 0.0) && !(f >= LIST_ROWS * LIST_ROW)) {
                int n = this.scroll + (int)(f / 12.0);
                return n < this.names.size() ? n : -1;
            } else {
                return -1;
            }
        } else {
            return -1;
        }
    }

    @Override
    public boolean mouseScrolled(double amount, double d, double f, double g) {
        if (!this.blocks && this.names.size() > LIST_ROWS) {
            this.scroll = Math.max(0, Math.min(this.names.size() - LIST_ROWS, this.scroll - (int)Math.signum(g)));
            return true;
        } else {
            return super.mouseScrolled(amount, d, f, g);
        }
    }

    // a barra de rolagem está sendo arrastada
    private boolean dragging;

    private boolean onBar(double x, double y) {
        return !this.blocks && this.names.size() > LIST_ROWS && x >= this.left() + 164 && x < this.left() + 173
            && y >= this.top() + LIST_Y && y < this.top() + LIST_Y + LIST_ROWS * LIST_ROW;
    }

    private void dragTo(double y) {
        this.scroll = Skin.scrollAt(y, this.top() + LIST_Y, LIST_ROWS * LIST_ROW, LIST_ROWS, this.names.size());
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (this.dragging) {
            this.dragTo(y);
            return true;
        }

        return super.mouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        this.dragging = false;
        return super.mouseReleased(x, y, button);
    }

    private int optionAt(double amount, double d) {
        if (!this.blocks) {
            return -1;
        } else {
            double f = amount - this.gridLeft();
            double g = d - (this.top() + 78);
            if (!(f < 0.0) && !(g < 0.0) && !(f >= 162.0)) {
                int n = (int)(g / 18.0) * 9 + (int)(f / 18.0);
                return n < this.options.size() ? n : -1;
            } else {
                return -1;
            }
        }
    }

    private Fill cardAt(double amount, double d) {
        if (!this.blocks) {
            return null;
        } else {
            for (int i = 0; i < this.used.size(); i++) {
                if (amount >= this.cardX(i) && amount < this.cardX(i) + 52 && d >= this.top() + 22 && d < this.top() + 60) {
                    return this.used.get(i);
                }
            }

            return null;
        }
    }

    @Override
    public boolean mouseClicked(double amount, double d, int n) {
        if (n == 0) {
            if (this.onBar(amount, d)) {
                this.dragging = true;
                this.dragTo(d);
                return true;
            }

            int rowAt = this.rowAt(amount, d);
            if (rowAt >= 0) {
                send("build choose " + quote(this.data.getString("project")) + " " + quote(this.names.get(rowAt)));
                return true;
            }

            Fill cardAt = this.cardAt(amount, d);
            if (cardAt != null) {
                this.selected = cardAt;
                return true;
            }

            int optionAt = this.optionAt(amount, d);
            if (optionAt >= 0 && this.selected != null && this.options.get(optionAt).getItem() instanceof BlockItem blockItem) {
                String toString = BuiltInRegistries.BLOCK.getKey(blockItem.getBlock()).toString();
                this.chosen[this.selected.ordinal()] = toString;
                send("build fill " + this.selected.key + " " + toString);
                this.selectMissing();
                return true;
            }
        }

        return super.mouseClicked(amount, d, n);
    }

    private ItemStack chosenStack(Fill fill) {
        ResourceLocation tryParse = ResourceLocation.tryParse(this.chosen[fill.ordinal()]);
        return tryParse != null && !tryParse.getPath().isEmpty() ? new ItemStack(BuiltInRegistries.BLOCK.get(tryParse)) : ItemStack.EMPTY;
    }

    @Override
    public void render(GuiGraphics graphics, int n, int count, float amount) {
        super.render(graphics, n, count, amount);
        int index = this.left() + this.panelWidth() / 2;
        if (this.blocks) {
            this.renderBlocks(graphics, index, n, count);
        } else {
            Skin.centered(graphics, this.font, this.fit(Names.project(this.data.getString("project")).getString(), 128), index, this.top() + 24, 16769152);
            boolean ok = this.names.size() > LIST_ROWS;
            Skin.inset(graphics, this.left() + 5, this.top() + 54 - 2, 167, LIST_ROWS * LIST_ROW + 4);
            int rowAt = this.rowAt(n, count);

            for (int i = this.scroll; i < Math.min(this.names.size(), this.scroll + LIST_ROWS); i++) {
                int total = this.top() + 54 + (i - this.scroll) * 12;
                boolean equalsIgnoreCase = this.names.get(i).equalsIgnoreCase(this.data.getString("name"));
                if (equalsIgnoreCase) {
                    Skin.selected(graphics, this.left() + 6, total, (ok ? 164 : 170) - 6, 12);
                } else if (i == rowAt) {
                    Skin.row(graphics, this.left() + 6, total, (ok ? 164 : 170) - 6, 12, false, true);
                }

                Skin.text(graphics, this.font, this.fit(Names.plan(this.names.get(i)).getString(), 150), this.left() + 10, total + 2, equalsIgnoreCase ? 16777215 : 14737632);
            }

            if (ok) {
                Skin.scrollbar(graphics, this.left() + 166, this.top() + 54, LIST_ROWS * LIST_ROW, this.scroll, LIST_ROWS, this.names.size());
            }

            Category byKey = Category.byKey(this.data.getString("planCategory"));
            // tamanho · categoria; a dica das setas só entra se couber na janela
            String info = this.data.getString("size") + (byKey == null ? "" : " · " + byKey.label().getString());
            String full = info + " · " + Lang.tr("gui.arrows_move").getString();
            Skin.centered(graphics,
                this.font,
                this.font.width(full) <= this.panelWidth() - 12 ? full : this.fit(info, this.panelWidth() - 12),
                index,
                this.top() + 146,
                12895428
            );
        }
    }

    private void renderBlocks(GuiGraphics graphics, int n, int count, int index) {
        for (int i = 0; i < this.used.size(); i++) {
            Fill fill = this.used.get(i);
            int cardX = this.cardX(i);
            int total = this.top() + 22;
            if (fill == this.selected) {
                Skin.selected(graphics, cardX, total, 52, 38);
                Skin.outline(graphics, cardX + 1, total + 1, 50, 36, fill.color);
            } else {
                Skin.inset(graphics, cardX, total, 52, 38);
            }
            graphics.renderItem(new ItemStack(fill.filler()), cardX + 5, total + 4);
            Skin.text(graphics, this.font, ">", cardX + 23, total + 8, 12895428);
            ItemStack stack = this.chosenStack(fill);
            if (stack.isEmpty()) {
                Skin.text(graphics, this.font, "?", cardX + 36, total + 8, 16752800);
            } else {
                graphics.renderItem(stack, cardX + 31, total + 4);
            }

            Skin.centered(graphics, this.font, this.counts[fill.ordinal()] + "x", cardX + 26, total + 26, 14737632);
        }

        Skin.centered(graphics, this.font, Lang.tr("gui.pick_from_inventory"), n, this.top() + 66, 14737632);
        int optionAt = this.optionAt(count, index);

        for (int i = 0; i < this.options.size(); i++) {
            int total = this.gridLeft() + i % 9 * 18;
            int size = this.top() + 78 + i / 9 * 18;
            Skin.slot(graphics, total, size);
            graphics.renderItem(this.options.get(i), total + 1, size + 1);
            if (i == optionAt) {
                graphics.fill(total + 1, size + 1, total + 17, size + 17, -2130706433);
            }
        }

        if (this.options.isEmpty()) {
            Skin.centered(graphics, this.font, Lang.tr("gui.no_full_blocks"), n, this.top() + 104, 16752800);
        }

        Fill cardAt = this.cardAt(count, index);
        if (optionAt >= 0) {
            graphics.renderTooltip(this.font, this.options.get(optionAt), count, index);
        } else if (cardAt != null && !this.chosenStack(cardAt).isEmpty()) {
            graphics.renderTooltip(this.font, this.chosenStack(cardAt), count, index);
        }
    }
}
