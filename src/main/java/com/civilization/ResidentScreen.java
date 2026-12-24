package com.civilization;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ArmorItem;

final class ResidentScreen extends AbstractContainerScreen<ResidentMenu> {
    private static final int BAR_X = 8;
    private static final int BAR_W = 104;
    private static final int HEALTH_Y = 40;
    private static final int HUNGER_Y = 52;
    private static final int HAPPY_Y = 64;
    private static final int POKEMON_Y = 76;
    private static final int BOND_Y = 88;

    ResidentScreen(ResidentMenu residentMenu, Inventory inventory, Component text) {
        super(residentMenu, inventory, text);
        this.imageWidth = 290;
        this.imageHeight = 200;
    }

    @Override
    protected void init() {
        super.init();
        // abas do menu do morador: Geral (esta tela), Atributos e Relações
        CompoundTag info = this.menu.info;
        net.minecraft.core.BlockPos pos = net.minecraft.core.BlockPos.of(info.getLong("village"));
        String base = "village resident " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + " " + info.getInt("index") + " ";
        String[] tabs = {"general", "attributes", "relations", "requests"};
        // abas alinhadas à direita, cada uma do tamanho do próprio nome
        int x = this.leftPos + this.imageWidth - 5;
        for (int i = tabs.length - 1; i >= 0; i--) {
            String t = tabs[i];
            int w = this.font.width(Lang.tr("tab." + t)) + 10;
            x -= w;
            CobbleButton b = new CobbleButton(x, this.topPos - 14, w, 13, Lang.tr("tab." + t), Skin.Kind.NORMAL, () -> PanelScreen.send(base + t));
            b.active = !t.equals("general") && info.contains("village");
            this.addRenderableWidget(b);
            x -= 2;
        }
    }

    private Component read(String text) {
        RegistryAccess registryAccess = this.minecraft.level.registryAccess();
        return Lang.read(text, registryAccess);
    }

    @Override
    public void render(GuiGraphics graphics, int n, int count, float amount) {
        super.render(graphics, n, count, amount);
        this.renderTooltip(graphics, n, count);
        if (this.isHovering(8, this.natureY(), 104, 9, n, count)) {
            graphics.renderTooltip(this.font, this.font.split(this.read(this.menu.info.getString("personalityHint")), 200), n, count);
        }

        if (this.isHovering(8, 64, 104, 10, n, count)) {
            ArrayList arrayList = new ArrayList();

            for (Tag tag : this.menu.info.getList("reasons", 8)) {
                arrayList.add(this.read(tag.getAsString()));
            }

            graphics.renderComponentTooltip(this.font, arrayList, n, count);
        }
    }

    @Override
    protected void renderBg(GuiGraphics graphics, float amount, int n, int count) {
        Skin.window(graphics, this.leftPos, this.topPos, this.imageWidth, this.imageHeight);
        graphics.fill(this.leftPos + 115, this.topPos + 6, this.leftPos + 116, this.topPos + this.imageHeight - 6, Skin.SHADE);
        graphics.fill(this.leftPos + 116, this.topPos + 6, this.leftPos + 117, this.topPos + this.imageHeight - 6, Skin.LIGHT);
        Skin.inset(graphics, this.leftPos + 6, this.topPos + 168 - 3, 104, 24);

        for (Slot slot : this.menu.slots) {
            Skin.slot(graphics, this.leftPos + slot.x - 1, this.topPos + slot.y - 1);
        }

        Slot otherSlot = this.menu.slots.get(Math.floorMod(this.menu.held(), 9));
        Skin.outline(graphics, this.leftPos + otherSlot.x - 2, this.topPos + otherSlot.y - 2, 20, 20, 0xFFFFFFFF);
        Skin.outline(graphics, this.leftPos + otherSlot.x - 3, this.topPos + otherSlot.y - 3, 22, 22, 0xFF000000);
        int index = Math.max(1, this.menu.maxHealth());
        this.bar(graphics, 40, (float)this.menu.health() / index, Skin.BAR_HEALTH);
        int hunger = this.menu.hunger();
        int happiness = this.menu.happiness();
        this.bar(graphics, 52, hunger / 20.0F, hunger > 6 ? Skin.BAR_FOOD : Skin.BAR_BAD);
        this.bar(graphics, 64, happiness / 100.0F, happiness >= 70 ? Skin.BAR_GOOD : (happiness >= 40 ? Skin.BAR_MEDIUM : Skin.BAR_BAD));
        if (!this.hasCompanion()) {
            return;
        }

        int total = Math.max(1, this.menu.pokemonMaxHealth());
        this.bar(graphics, 76, (float)this.menu.pokemonHealth() / total, this.menu.pokemonHealth() * 2 >= total ? Skin.BAR_POKEMON : Skin.BAR_BAD);
        this.bar(graphics, 88, this.menu.bond() / 255.0F, Skin.BAR_BOND);
    }

    private void bar(GuiGraphics graphics, int n, float amount, int color) {
        Skin.bar(graphics, this.leftPos + 8, this.topPos + n, 104, 10, amount, color);
    }

    @Override
    protected void renderLabels(GuiGraphics graphics, int n, int count) {
        Skin.area(0, this.imageWidth);
        CompoundTag info = this.menu.info;
        Skin.text(graphics, this.font, this.fit(info.getString("name"), 104), 8, 7, 16769152);
        Skin.text(graphics, this.font, this.fit(this.read(info.getString("job")).getString(), 104), 8, 18, 16777215);
        if (this.hasCompanion()) Skin.text(
            graphics,
            this.font,
            this.fit(
                Lang.tr("gui.pokemon", Component.translatable("cobblemon.species." + info.getString("species") + ".name"), this.menu.pokemonLevel())
                    .getString(),
                104
            ),
            8,
            28,
            12895428
        );
        this.centred(graphics, Lang.tr("gui.health", this.menu.health(), this.menu.maxHealth()), 41);
        this.centred(graphics, Lang.tr("gui.hunger", this.menu.hunger()), 53);
        this.centred(graphics, Lang.tr("gui.happiness", this.menu.happiness()), 65);
        if (this.hasCompanion()) {
            this.centred(graphics, Lang.tr("gui.pokemon_health", this.menu.pokemonHealth(), this.menu.pokemonMaxHealth()), 77);
            this.centred(graphics, Lang.tr("gui.bond", this.menu.bond() * 100 / 255), 89);
        }
        ListTag list = info.getList("family", 8);

        // sem Pokémon, família e dica de ferramentas sobem pro espaço livre
        Skin.text(graphics, this.font, this.fit(Lang.tr("gui.personality", this.read(info.getString("personality"))).getString(), 106), 8, this.natureY(), 14737632);
        int famY = this.hasCompanion() ? 111 : 80;
        int fams = Math.min(list.size(), 2);
        for (int i = 0; i < fams; i++) {
            Skin.text(graphics, this.font, this.fit(this.read(list.getString(i)).getString(), 106), 8, famY + i * 10, 14737632);
        }

        var formattedCharSequences = this.font.split(this.read(info.getString("toolHint")), 106);
        int hintY = Math.max(famY + fams * 10 + 2, this.hasCompanion() ? 130 : 0);
        int hintLines = Math.max(2, (150 - hintY) / 10);

        for (int i = 0; i < formattedCharSequences.size() && i < hintLines; i++) {
            Skin.text(graphics, this.font, (FormattedCharSequence)formattedCharSequences.get(i), 8, hintY + i * 10, 10285212);
        }

        int index = 0;

        for (int i = 36; i <= 39; i++) {
            if (this.menu.items.getItem(i).getItem() instanceof ArmorItem armorItem) {
                index += armorItem.getDefense();
            }
        }

        Skin.text(graphics, this.font, Lang.tr("gui.armor", index), 8, 156, 14737632);
        Skin.text(graphics, this.font, Lang.tr("gui.resident_inventory"), 120, 18, 14737632);
        Skin.text(graphics, this.font, Lang.tr("gui.your_inventory"), 120, 108, 14737632);
    }

    private void centred(GuiGraphics graphics, Component text, int n) {
        graphics.drawString(this.font, text, 8 + (104 - this.font.width(text)) / 2, n, 16777215);
    }

    // linha da personalidade: embaixo das barras com Pokémon; sem ele, no lugar do nome do Pokémon
    private int natureY() {
        return this.hasCompanion() ? 101 : 28;
    }

    private boolean hasCompanion() {
        return !this.menu.info.getString("species").isEmpty();
    }

    private String fit(String text, int n) {
        String line = Names.text(text);
        return this.font.width(line) <= n ? line : this.font.plainSubstrByWidth(line, n - this.font.width("...")) + "...";
    }
}
