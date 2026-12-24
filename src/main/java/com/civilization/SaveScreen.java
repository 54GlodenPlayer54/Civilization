package com.civilization;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;

final class SaveScreen extends PanelScreen {
    private final List<String> projects = new ArrayList<>();
    private String project;
    private String name;
    private EditBox projectBox;
    private int browsing = -1;
    private Category category;
    private Button categoryButton;
    private Button levelButton;
    private int level;

    SaveScreen(CompoundTag tag) {
        super(Lang.tr("gui.save_plan"));
        ListTag list = tag.getList("projects", 8);

        for (int i = 0; i < list.size(); i++) {
            this.projects.add(list.getString(i));
        }

        // o projeto aparece no idioma do jogo e é salvo com o nome guardado
        this.project = Names.project(tag.getString("project")).getString();
        this.name = tag.getString("name");
        Category byKey = Category.byKey(tag.getString("category"));
        this.category = byKey == null ? Category.OTHER : byKey;
        this.level = Levels.parse(this.name);
    }

    @Override
    int panelWidth() {
        return 220;
    }

    @Override
    int panelHeight() {
        return 166;
    }

    @Override
    protected void init() {
        int n = this.left() + 8;
        this.projectBox = this.field(n + 18, this.top() + 32, 168, 18, Lang.tr("gui.project"));
        this.projectBox.setMaxLength(40);
        this.projectBox.setValue(this.project);
        this.projectBox.setResponder(project -> this.project = project);
        this.button("<", n, this.top() + 33, 16, 16, () -> this.browse(-1)).active = !this.projects.isEmpty();
        this.button(">", n + 188, this.top() + 33, 16, 16, () -> this.browse(1)).active = !this.projects.isEmpty();
        EditBox field = this.field(n, this.top() + 70, 204, 18, Lang.tr("gui.building"));
        field.setMaxLength(40);
        field.setValue(this.name);
        field.setResponder(name -> this.name = name);
        this.setInitialFocus(field);
        this.levelButton = this.button(this.levelLabel(), n + 148, this.top() + 94, 56, 18, () -> {
            this.level = this.level % Levels.MAX + 1;
            this.levelButton.setMessage(this.levelLabel());
        });
        this.levelButton.setTooltip(net.minecraft.client.gui.components.Tooltip.create(Lang.tr("gui.level_hint")));
        this.categoryButton = this.button(this.categoryLabel(), n, this.top() + 94, 144, 18, () -> {
            this.category = Category.values()[(this.category.ordinal() + 1) % Category.values().length];
            this.categoryButton.setMessage(this.categoryLabel());
        });
        this.primary(Lang.tr("button.save"), n, this.footY(), 112, 20, this::save);
        this.button(Lang.tr("button.cancel"), n + 116, this.footY(), 88, 20, this::onClose);
    }

    private Component levelLabel() {
        return Lang.tr("gui.level_short", this.level);
    }

    private Component categoryLabel() {
        return Lang.tr("gui.category", this.category.label());
    }

    private void browse(int n) {
        this.browsing = this.browsing < 0 ? Math.max(0, this.projects.indexOf(this.original())) : this.browsing;
        this.browsing = Math.floorMod(this.browsing + n, this.projects.size());
        this.projectBox.setValue(Names.project(this.projects.get(this.browsing)).getString());
    }

    private String original() {
        for (String p : this.projects) {
            if (Names.project(p).getString().equalsIgnoreCase(this.project.strip())) {
                return p;
            }
        }

        return this.project;
    }

    private void save() {
        if (!this.project.isBlank() && !this.name.isBlank()) {
            this.onClose();
            send("plan save " + quote(this.original()) + " " + quote(this.name) + " " + this.category.key() + " " + this.level);
        }
    }

    @Override
    public boolean keyPressed(int n, int count, int index) {
        if (n != 257 && n != 335) {
            return super.keyPressed(n, count, index);
        } else {
            this.save();
            return true;
        }
    }

    @Override
    public void render(GuiGraphics graphics, int n, int count, float amount) {
        super.render(graphics, n, count, amount);
        Skin.text(graphics, this.font, Lang.tr("gui.project_hint"), this.left() + 8, this.top() + 21, 14737632);
        Skin.text(graphics, this.font, Lang.tr("gui.building_name"), this.left() + 8, this.top() + 59, 14737632);
    }
}
