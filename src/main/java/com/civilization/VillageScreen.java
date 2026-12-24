package com.civilization;

import java.util.HashMap;
import java.util.Map;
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
import net.minecraft.world.item.ItemStack;

/**
 * Prefeitura (City Hall). Duas abas:
 * - Moradores: grade com o rosto de cada morador e, ao clicar, os detalhes (papel, emprego, casa, vida,
 *   fome, felicidade, time Cobblemon) e a escolha de profissão (inclui Prefeito e Construtor);
 * - Construções: cada construção da vila com o nível dela e o que falta pra evoluir.
 */
final class VillageScreen extends PanelScreen {
    private static final int COLS = 4;
    private static final int ROWS = 4;
    private static final int CARD_W = 36;
    private static final int CARD_H = 46;
    private static final int B_ROW = 20;
    private static final int B_VISIBLE = 9;
    // último morador escolhido e última aba de cada vila, pra tela reabrir no mesmo lugar
    private static final Map<Long, Integer> LAST = new HashMap<>();
    private static final Map<Long, Integer> LAST_TAB = new HashMap<>();
    private static final Map<Long, Integer> LAST_MEMBER = new HashMap<>();
    private static final int TAB_RESIDENTS = 0;
    private static final int TAB_BUILDINGS = 1;
    private static final int TAB_CLAN = 2;
    private static final int TAB_REQUESTS = 3;
    private static final int P_ROW = 26;
    private static final int C_ROW = 15;
    private static final int C_VISIBLE = 12;

    private final CompoundTag data;
    private final ListTag residents;
    private final ListTag buildings;
    private final Job hiring;
    private final boolean cobblemon;
    private int selected;
    private boolean picking;
    // lista de profissões: primeira linha mostrada e quantas cabem
    private int jobScroll;
    private static final int JOB_ROWS = 5;
    // escolha do prefeito (ícone da coroa): só os rostos e o botão de nomear
    private boolean choosing;
    private Component pendingTip;
    private int scroll;
    private int tab;
    // aba Clã: dados, linhas da lista (membros e permitidos), linha escolhida, rolagem e campo de nome
    private final CompoundTag clan;
    private final java.util.List<CompoundTag> clanRows = new java.util.ArrayList<>();
    private int clanSel = -1;
    private int cScroll;
    private net.minecraft.client.gui.components.EditBox nameField;
    private String nameText = "";
    // aba Clã: mostra as opções (sigla, cor, sair, desfazer) no lugar das permissões
    private static boolean clanOptions;
    // primeiro clique em Desfazer pede confirmação
    private boolean disbandArmed;
    // barra de rolagem sendo arrastada: 0 = nenhuma, 1 = moradores/construções/clã
    private boolean dragging;
    private int building;
    private int bScroll;
    // aba Pedidos: pedidos de construção do prefeito e o escolhido
    private final ListTag proposals;
    private int proposal;

    VillageScreen(CompoundTag data) {
        super(Names.show(data.getString("name")));
        this.data = data;
        this.residents = data.getList("residents", 10);
        this.buildings = data.getList("buildings", 10);
        this.proposals = data.getList("proposals", 10);
        this.hiring = Job.byName(data.getString("hiring"));
        this.cobblemon = data.getBoolean("cobblemon");
        int last = LAST.getOrDefault(data.getLong("pos"), 0);
        this.selected = this.residents.isEmpty() ? -1 : Math.min(last, this.residents.size() - 1);
        this.scroll = this.selected < 0 ? 0 : Math.max(0, Math.min(this.selected / COLS - ROWS + 1, this.maxScroll()));
        this.tab = this.hiring == Job.NONE ? LAST_TAB.getOrDefault(data.getLong("pos"), TAB_RESIDENTS) : TAB_RESIDENTS;
        this.choosing = data.getBoolean("choosing");
        if (this.choosing) {
            this.tab = TAB_RESIDENTS;
        }

        this.clan = data.getCompound("clan");
        ListTag members = this.clan.getList("members", 10);
        for (int i = 0; i < members.size(); i++) {
            CompoundTag m = members.getCompound(i).copy();
            m.putString("kind", "member");
            this.clanRows.add(m);
        }

        ListTag trusted = this.clan.getList("trusted", 10);
        for (int i = 0; i < trusted.size(); i++) {
            CompoundTag m = trusted.getCompound(i).copy();
            m.putString("kind", "trusted");
            this.clanRows.add(m);
        }

        int lastMember = LAST_MEMBER.getOrDefault(data.getLong("pos"), -1);
        this.clanSel = lastMember < this.clanRows.size() ? lastMember : -1;
    }

    @Override
    int panelWidth() {
        return 330;
    }

    @Override
    int panelHeight() {
        return 254;
    }

    private int gridX() {
        return this.left() + 6;
    }

    private int gridY() {
        return this.top() + 34;
    }

    private int detailX() {
        return this.left() + 164;
    }

    private int detailY() {
        return this.top() + 34;
    }

    private int maxScroll() {
        int rows = (this.residents.size() + COLS - 1) / COLS;
        return Math.max(0, rows - ROWS);
    }

    private int maxBScroll() {
        return Math.max(0, this.buildings.size() - B_VISIBLE);
    }

    private CompoundTag resident(int index) {
        return index >= 0 && index < this.residents.size() ? this.residents.getCompound(index) : null;
    }

    private CompoundTag building(int index) {
        return index >= 0 && index < this.buildings.size() ? this.buildings.getCompound(index) : null;
    }

    private String posArgs() {
        BlockPos pos = BlockPos.of(this.data.getLong("pos"));
        return pos.getX() + " " + pos.getY() + " " + pos.getZ() + " ";
    }

    @Override
    protected void init() {
        boolean owner = this.data.getBoolean("owner");
        int bx = this.detailX() + 4;
        int by = this.detailY() + 166;
        if (this.tab == TAB_RESIDENTS) {
            CompoundTag r = this.resident(this.selected);
            if (r != null) {
                int index = r.getInt("index");
                String pos = this.posArgs();
                boolean special = this.isMayor(index) || this.isBuilder(index);
                Job current = Job.byName(r.getString("job"));
                if (this.choosing) {
                    boolean female = r.getBoolean("female");
                    Button choose = this.primary(
                        Lang.tr("button.make_mayor." + (female ? "female" : "male")), bx, by, 152, 20, () -> send("village mayor " + pos + index)
                    );
                    choose.active = owner && !r.contains("age");
                    choose.setTooltip(Tooltip.create(Lang.tr(r.contains("age") ? "gui.hall.mayor_child"
                        : (this.isBuilder(index) ? "gui.hall.mayor_was_builder" : "gui.hall.mayor_hint"))));
                } else if (this.picking) {
                    this.initPicker(r, index, pos, owner, special, current);
                } else if (this.hiring != Job.NONE) {
                    Button work = this.primary(
                        Lang.tr("button.work_here"), bx, by, 152, 20, () -> send("village work " + pos + this.hiring.name() + " hire_hall " + index)
                    );
                    work.active = owner && !special && current != this.hiring;
                } else {
                    Button job = this.button(Lang.tr("button.profession"), bx, by, 74, 20, () -> {
                        this.picking = true;
                        this.rebuildWidgets();
                    });
                    job.active = owner;
                    Button fire = this.danger(Lang.tr("button.fire"), bx + 78, by, 74, 20, () -> send("village work " + pos + "NONE fire_hall " + index));
                    fire.active = owner && (current != Job.NONE || this.isBuilder(index));
                }
            }
        }

        if (this.tab == TAB_BUILDINGS) {
            // evoluir agora é na Cabana do Construtor: aqui só um atalho pra abrir a cabana
            Button hut = this.primary(Lang.tr("button.open_hut"), bx, by, 152, 20, () -> {
                BlockPos hp = BlockPos.of(this.data.getLong("hutPos"));
                send("hut open " + hp.getX() + " " + hp.getY() + " " + hp.getZ());
            });
            hut.active = this.data.getBoolean("hut");
            hut.setTooltip(Tooltip.create(this.data.getBoolean("hut") ? Lang.tr("gui.hall.upgrade_at_hut") : Lang.tr("gui.hall.job_locked", Levels.name(Levels.HUT))));
        }

        if (this.tab == TAB_CLAN) {
            this.initClan();
        }

        if (this.tab == TAB_REQUESTS) {
            CompoundTag p = this.proposalTag(this.proposal);
            if (p != null) {
                String cmd = "village proposal " + this.posArgs() + this.proposal + " ";
                Button show = this.button(Lang.tr("button.proposal_show"), bx, by, 48, 20, () -> send(cmd + "show"));
                show.setTooltip(Tooltip.create(Lang.tr("gui.proposal.show_hint")));
                Button ok = this.primary(Lang.tr("button.proposal_approve"), bx + 50, by, 54, 20, () -> send(cmd + "approve"));
                ok.active = owner;
                ok.setTooltip(Tooltip.create(Lang.tr("gui.proposal.approve_hint")));
                Button no = this.danger(Lang.tr("button.proposal_refuse"), bx + 106, by, 46, 20, () -> send(cmd + "refuse"));
                no.active = owner;
                no.setTooltip(Tooltip.create(Lang.tr("gui.proposal.refuse_hint")));
            }
        }

        int fy = this.footY();
        if (!this.choosing && this.hiring == Job.NONE) {
            // reputação nas cidades de NPC (0.39.0)
            Button rep = this.button(Lang.tr("button.reputation"), this.left() + 6, this.top() + 3, 66, 16, () -> send("reputation open"));
            rep.setTooltip(Tooltip.create(Lang.tr("tooltip.reputation")));
        }

        if (this.choosing) {
            this.button(Lang.tr("button.mayor_later"), this.left() + 8, fy, 130, 20, () -> {
                this.choosing = false;
                this.rebuildWidgets();
            });
        } else if (this.hiring == Job.NONE) {
            if (this.needsMayor()) {
                // o mesmo ícone da coroa, no alto da janela
                Button crown = this.button(Component.empty(), this.left() + this.panelWidth() - 28, this.top() + 3, 22, 22, () -> {
                    this.choosing = true;
                    this.picking = false;
                    this.tab = TAB_RESIDENTS;
                    this.rebuildWidgets();
                });
                crown.setTooltip(Tooltip.create(Lang.tr("gui.mayor_icon.title")));
            }

            String[] keys = {"button.tab_residents", "button.tab_buildings", "button.tab_clan", "button.tab_requests"};
            for (int t = 0; t < 4; t++) {
                int which = t;
                Component label = t == TAB_REQUESTS && !this.proposals.isEmpty()
                    ? Lang.tr("button.tab_requests_n", this.proposals.size()) : Lang.tr(keys[t]);
                Button tb = this.button(label, this.left() + 8 + t * 66, fy, 64, 20, () -> {
                    this.tab = which;
                    this.picking = false;
                    LAST_TAB.put(this.data.getLong("pos"), this.tab);
                    this.rebuildWidgets();
                });
                tb.active = this.tab != t;
            }
        }

        this.button(Lang.tr("button.close"), this.left() + this.panelWidth() - 54, fy, 46, 20, this::onClose);
    }

    private CompoundTag proposalTag(int index) {
        return index >= 0 && index < this.proposals.size() ? this.proposals.getCompound(index) : null;
    }

    private int proposalAt(double mx, double my) {
        if (this.tab != TAB_REQUESTS) {
            return -1;
        }

        int x = (int)Math.floor(mx) - (this.gridX() + 2);
        int y = (int)Math.floor(my) - (this.gridY() + 2);
        if (x >= 0 && y >= 0 && x < 150 && y < 7 * P_ROW) {
            int index = y / P_ROW;
            return index < this.proposals.size() ? index : -1;
        }

        return -1;
    }

    private void renderProposals(GuiGraphics g, int mx, int my) {
        var access = this.minecraft.level.registryAccess();
        if (this.proposals.isEmpty()) {
            int line = this.gridY() + 60;
            Component empty = this.data.getInt("mayor") < 0 ? Lang.tr("gui.proposal.need_mayor") : Lang.tr("gui.proposal.none");
            Skin.wrapped(g, this.font, empty, this.gridX() + 6, line, 142, Skin.MUTED, true);
        }

        int hover = this.proposalAt(mx, my);
        for (int i = 0; i < this.proposals.size() && i < 7; i++) {
            CompoundTag p = this.proposals.getCompound(i);
            int x = this.gridX() + 2;
            int y = this.gridY() + 2 + i * P_ROW;
            if (i == this.proposal) {
                Skin.selected(g, x, y, 150, P_ROW);
            } else {
                Skin.row(g, x, y, 150, P_ROW, i % 2 == 1, i == hover);
            }

            g.renderItem(icon(p.getString("block")), x + 3, y + 5);
            Skin.text(g, this.font, this.fit(Lang.read(p.getString("name"), access).getString(), 124), x + 23, y + 4, Skin.TITLE);
            Skin.text(g, this.font, this.fit(Lang.tr("gui.proposal.by", p.getString("by")).getString(), 124), x + 23, y + 15, Skin.MUTED);
        }

        CompoundTag p = this.proposalTag(this.proposal);
        int x = this.detailX() + 4;
        int y = this.detailY() + 4;
        if (p == null) {
            Skin.wrapped(g, this.font, Lang.tr("gui.proposal.explain"), x, y + 20, 150, Skin.MUTED, false);
            return;
        }

        Skin.slot(g, x, y);
        g.renderItem(icon(p.getString("block")), x + 1, y + 1);
        Skin.text(g, this.font, this.fit(Lang.read(p.getString("name"), access).getString(), 128), x + 24, y + 1, Skin.TITLE);
        Skin.text(g, this.font, this.fit(Lang.tr("gui.proposal.by", p.getString("by")).getString(), 128), x + 24, y + 11, Skin.MUTED);
        int line = y + 26;
        line += 10 * Skin.wrapped(g, this.font, Lang.read(p.getString("reason"), access), x, line, 150, Skin.LABEL, false) + 4;
        BlockPos at = BlockPos.of(p.getLong("pivot"));
        line += 10 * Skin.wrapped(g, this.font, Lang.tr("gui.proposal.where", at.toShortString(), p.getInt("dist")), x, line, 150, Skin.MUTED, false);
        line += 10 * Skin.wrapped(g, this.font, Lang.tr("gui.proposal.size", p.getString("size"), p.getInt("blocks")), x, line, 150, Skin.MUTED, false) + 4;
        Skin.wrapped(g, this.font, Lang.tr("gui.proposal.how"), x, line, 150, Skin.GOOD, false);
    }

    private boolean needsMayor() {
        return this.data.getBoolean("needsMayor") && this.data.getBoolean("owner");
    }

    private boolean isMayor(int index) {
        return this.data.getInt("mayor") == index;
    }

    private boolean isBuilder(int index) {
        for (int b : this.data.getIntArray("builders")) {
            if (b == index) {
                return true;
            }
        }

        return this.data.getInt("builder") == index;
    }

    private boolean buildersFull() {
        return this.data.getIntArray("builders").length >= Math.max(1, this.data.getInt("maxBuilders"));
    }

    /**
     * Lista de profissões: Prefeito e Construtor primeiro, depois os empregos. Um emprego só fica liberado
     * se o local de trabalho dele já existe na vila.
     */
    private void initPicker(CompoundTag r, int index, String pos, boolean owner, boolean special, Job current) {
        int bx = this.detailX() + 4;
        int by = this.detailY() + 48;
        boolean female = r.getBoolean("female");
        Button mayor = this.button(Lang.tr("role.mayor." + (female ? "female" : "male")), bx, by, 74, 18, () -> send("village mayor " + pos + index));
        mayor.active = owner && this.data.getBoolean("firstBuilt") && !this.isMayor(index);
        mayor.setTooltip(Tooltip.create(this.isMayor(index)
            ? Lang.tr("gui.hall.current_job")
            : (this.data.getBoolean("firstBuilt") ? Lang.tr("gui.hall.mayor_hint") : Lang.tr("step.first_build"))));
        Button builder = this.button(
            Lang.tr("role.builder." + (female ? "female" : "male")), bx + 78, by, 74, 18, () -> send("village builder " + pos + index)
        );
        builder.active = owner && this.data.getBoolean("hut") && !this.isBuilder(index) && !this.isMayor(index) && !this.buildersFull();
        builder.setTooltip(Tooltip.create(this.isBuilder(index)
            ? Lang.tr("gui.hall.current_job")
            : (!this.data.getBoolean("hut") ? Lang.tr("gui.hall.job_locked", Levels.name(Levels.HUT))
                : (this.buildersFull() ? Lang.tr("msg.builder_limit", Math.max(1, this.data.getInt("maxBuilders"))) : Lang.tr("gui.hall.builder_hint")))));
        java.util.List<Job> jobs = jobs();
        this.jobScroll = Math.max(0, Math.min(this.jobScroll, jobRows() - JOB_ROWS));
        boolean bar = jobRows() > JOB_ROWS;
        for (int n = this.jobScroll * 2; n < Math.min(jobs.size(), (this.jobScroll + JOB_ROWS) * 2); n++) {
            Job job = jobs.get(n);
            CompoundTag work = this.work(job);
            int x = bx + n % 2 * (bar ? 73 : 78);
            int y = by + 20 + (n / 2 - this.jobScroll) * 19;
            Button b = this.button(job.title(female), x, y, bar ? 71 : 74, 18, () -> send("village work " + pos + job.name() + " hire_hall " + index));
            b.active = owner && !special && work != null && job != current;
            if (job == current) {
                b.setTooltip(Tooltip.create(Lang.tr("gui.hall.current_job")));
            } else if (work == null) {
                b.setTooltip(Tooltip.create(Lang.tr("gui.hall.job_locked", job.place())));
            } else if (special) {
                b.setTooltip(Tooltip.create(Lang.tr("gui.hall.special_no_job")));
            } else {
                b.setTooltip(Tooltip.create(Lang.tr("gui.hall.job_at", job.place(), BlockPos.of(work.getLong("pos")).toShortString())));
            }
        }

        this.button(Lang.tr("button.return"), bx, this.detailY() + 166, 152, 20, () -> {
            this.picking = false;
            this.rebuildWidgets();
        });
    }

    // profissões da lista (praça e parque não têm trabalhador)
    private static java.util.List<Job> jobs() {
        return java.util.Arrays.stream(Job.values()).filter(j -> j.staffed() && j.available()).toList();
    }

    private static int jobRows() {
        return (jobs().size() + 1) / 2;
    }

    private CompoundTag work(Job job) {
        ListTag works = this.data.getList("works", 10);
        for (int i = 0; i < works.size(); i++) {
            if (works.getCompound(i).getString("job").equals(job.name())) {
                return works.getCompound(i);
            }
        }

        return null;
    }

    private Component nextStep() {
        if (this.choosing) {
            return Lang.tr("step.choose_mayor");
        } else if (this.hiring != Job.NONE) {
            return Lang.tr("step.hiring", this.hiring.place());
        } else if (!this.data.getBoolean("firstBuilt")) {
            return Lang.tr("step.first_build");
        } else if (this.data.getInt("mayor") < 0) {
            return Lang.tr("step.mayor");
        } else if (!this.data.getBoolean("hut")) {
            return Lang.tr("step.hut");
        } else if (this.data.getInt("builder") < 0) {
            return Lang.tr("step.builder");
        } else {
            return this.data.getBoolean("hutWaiting") ? Lang.tr("step.hut_house") : Lang.tr(Compat.cobblemon() ? "step.expand_cobblemon" : "step.expand");
        }
    }

    private int cardAt(double mx, double my) {
        if (this.tab != TAB_RESIDENTS) {
            return -1;
        }

        int x = (int)Math.floor(mx) - (this.gridX() + 3);
        int y = (int)Math.floor(my) - (this.gridY() + 3);
        if (x >= 0 && y >= 0 && x < COLS * CARD_W && y < ROWS * CARD_H && x % CARD_W < CARD_W - 2) {
            int index = (this.scroll + y / CARD_H) * COLS + x / CARD_W;
            return index < this.residents.size() ? index : -1;
        } else {
            return -1;
        }
    }

    private int buildingAt(double mx, double my) {
        if (!(this.tab == TAB_BUILDINGS)) {
            return -1;
        }

        int x = (int)Math.floor(mx) - (this.gridX() + 2);
        int y = (int)Math.floor(my) - (this.gridY() + 2);
        int w = this.maxBScroll() > 0 ? 142 : 150;
        if (x >= 0 && y >= 0 && x < w && y < B_VISIBLE * B_ROW) {
            int index = this.bScroll + y / B_ROW;
            return index < this.buildings.size() ? index : -1;
        } else {
            return -1;
        }
    }

    // barra de rolagem da lista da esquerda (x, y, altura, visíveis, total, rolagem atual) ou null se não houver
    private int[] listBar() {
        if (this.tab == TAB_RESIDENTS && this.maxScroll() > 0) {
            return new int[]{this.gridX() + 148, this.gridY() + 2, 186, ROWS, ROWS + this.maxScroll()};
        } else if (this.tab == TAB_BUILDINGS && this.maxBScroll() > 0) {
            return new int[]{this.gridX() + 148, this.gridY() + 2, 186, B_VISIBLE, this.buildings.size()};
        } else if (this.tab == TAB_CLAN && this.maxCScroll() > 0) {
            return new int[]{this.gridX() + 148, this.gridY() + 2, 186, C_VISIBLE, this.clanLines()};
        }

        return null;
    }

    private void dragTo(double my) {
        int[] bar = this.listBar();
        if (bar == null) {
            return;
        }

        int value = Skin.scrollAt(my, bar[1], bar[2], bar[3], bar[4]);
        if (this.tab == TAB_RESIDENTS) {
            this.scroll = value;
        } else if (this.tab == TAB_BUILDINGS) {
            this.bScroll = value;
        } else {
            this.cScroll = value;
        }
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (this.dragging) {
            this.dragTo(my);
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
    public boolean mouseClicked(double mx, double my, int button) {
        int[] bar = this.listBar();
        if (button == 0 && bar != null && mx >= bar[0] - 2 && mx < bar[0] + 6 && my >= bar[1] && my < bar[1] + bar[2]) {
            this.dragging = true;
            this.dragTo(my);
            return true;
        }

        int row = this.clanRowAt(mx, my);
        if (button == 0 && row >= -1 && this.tab == TAB_CLAN && this.clanInList(mx, my)) {
            this.clanSel = row == this.clanSel ? -1 : row;
            LAST_MEMBER.put(this.data.getLong("pos"), this.clanSel);
            this.playClick();
            this.rebuildWidgets();
            return true;
        }

        int prop = this.proposalAt(mx, my);
        if (button == 0 && prop >= 0) {
            if (prop != this.proposal) {
                this.proposal = prop;
                this.playClick();
                this.rebuildWidgets();
            }

            return true;
        }

        int card = this.cardAt(mx, my);
        int b = this.buildingAt(mx, my);
        if (button == 0 && card >= 0) {
            if (card != this.selected) {
                this.selected = card;
                this.picking = false;
                LAST.put(this.data.getLong("pos"), card);
                this.playClick();
                this.rebuildWidgets();
            }

            return true;
        } else if (button == 0 && b >= 0) {
            if (b != this.building) {
                this.building = b;
                this.playClick();
                this.rebuildWidgets();
            }

            return true;
        } else {
            return super.mouseClicked(mx, my, button);
        }
    }

    private void playClick() {
        this.minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double dx, double dy) {
        if (mx < this.detailX()) {
            if (this.tab == TAB_CLAN) {
                this.cScroll = Math.max(0, Math.min(this.cScroll - (int)Math.signum(dy), this.maxCScroll()));
            } else if ((this.tab == TAB_BUILDINGS)) {
                this.bScroll = Math.max(0, Math.min(this.bScroll - (int)Math.signum(dy), this.maxBScroll()));
            } else {
                this.scroll = Math.max(0, Math.min(this.scroll - (int)Math.signum(dy), this.maxScroll()));
            }

            return true;
        } else if (this.picking && this.tab == TAB_RESIDENTS && jobRows() > JOB_ROWS) {
            this.jobScroll = Math.max(0, Math.min(this.jobScroll - (int)Math.signum(dy), jobRows() - JOB_ROWS));
            this.rebuildWidgets();
            return true;
        } else {
            return super.mouseScrolled(mx, my, dx, dy);
        }
    }

    @Override
    public void renderBackground(GuiGraphics g, int mx, int my, float pt) {
        super.renderBackground(g, mx, my, pt);
        Skin.inset(g, this.gridX(), this.gridY(), 154, 190);
        Skin.panel(g, this.detailX(), this.detailY(), 160, 190);
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        super.render(g, mx, my, pt);
        // próximo passo da vila em uma linha; o texto inteiro aparece ao passar o mouse
        Component step = this.nextStep();
        String line = this.fit(step.getString(), this.panelWidth() - 16);
        Skin.centered(g, this.font, line, this.left() + this.panelWidth() / 2, this.top() + 22, Skin.GOOD);
        if (this.choosing) {
            MayorIcon.draw(g, this.left() + 8, this.top() + 1);
        } else if (this.hiring == Job.NONE && this.needsMayor()) {
            MayorIcon.draw(g, this.left() + this.panelWidth() - 25, this.top() + 6);
        }

        boolean stepTip = !line.equals(step.getString()) && my >= this.top() + 20 && my < this.top() + 32 && mx >= this.left() && mx < this.left() + this.panelWidth();
        if (this.tab == TAB_REQUESTS) {
            this.renderProposals(g, mx, my);
        } else if (this.tab == TAB_CLAN) {
            this.renderClan(g, mx, my);
        } else if ((this.tab == TAB_BUILDINGS)) {
            this.renderBuildings(g, mx, my);
            this.pendingTip = null;
            this.renderBuildingDetails(g, mx, my);
            if (this.pendingTip != null) {
                g.renderTooltip(this.font, this.font.split(this.pendingTip, 180), mx, my);
            }
        } else {
            this.renderGrid(g, mx, my);
            this.renderDetails(g, mx, my);
        }

        int hover = this.cardAt(mx, my);
        if (hover >= 0) {
            g.renderTooltip(this.font, Names.show(this.resident(hover).getString("name")), mx, my);
        } else if (stepTip) {
            g.renderTooltip(this.font, this.font.split(step, 220), mx, my);
        }
    }

    // Aba Construções ----------

    private int levelOf(String key) {
        for (int i = 0; i < this.buildings.size(); i++) {
            CompoundTag b = this.buildings.getCompound(i);
            if (b.getString("key").equals(key)) {
                return b.getInt("level");
            }
        }

        return 0;
    }

    private boolean canUpgrade(String key, int target) {
        if (Levels.HALL.equals(key)) {
            return true;
        }

        int hut = this.levelOf(Levels.HUT);
        return target <= this.hallLevel() && (Levels.HUT.equals(key) || hut <= 0 || target <= hut);
    }

    private int hallLevel() {
        return Math.max(1, this.levelOf(Levels.HALL));
    }

    private static ItemStack icon(String key) {
        return new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("civilization", key)));
    }

    private void renderBuildings(GuiGraphics g, int mx, int my) {
        if (this.buildings.isEmpty()) {
            Skin.centered(g, this.font, Lang.tr("gui.hall.no_buildings"), this.gridX() + 77, this.gridY() + 90, Skin.MUTED);
            return;
        }

        boolean bar = this.maxBScroll() > 0;
        int w = bar ? 142 : 150;
        int hover = this.buildingAt(mx, my);
        for (int i = 0; i < B_VISIBLE && this.bScroll + i < this.buildings.size(); i++) {
            int index = this.bScroll + i;
            CompoundTag b = this.building(index);
            int x = this.gridX() + 2;
            int y = this.gridY() + 2 + i * B_ROW;
            if (index == this.building) {
                Skin.selected(g, x, y, w, B_ROW);
            } else {
                Skin.row(g, x, y, w, B_ROW, i % 2 == 1, index == hover);
            }

            String key = b.getString("key");
            g.renderItem(icon(key), x + 2, y + 2);
            int level = b.getInt("level");
            String lv = level <= 0 ? "-" : Lang.tr("gui.level_short", level).getString();
            Skin.text(g, this.font, this.fit(Levels.name(key).getString(), w - 26 - this.font.width(lv) - 4), x + 21, y + 6, Skin.TITLE);
            Skin.text(g, this.font, lv, x + w - 3 - this.font.width(lv), y + 6, level >= Levels.MAX ? Skin.GOLD : Skin.LABEL);
        }

        if (bar) {
            Skin.scrollbar(g, this.gridX() + 148, this.gridY() + 2, 186, this.bScroll, B_VISIBLE, this.buildings.size());
        }
    }

    private void renderBuildingDetails(GuiGraphics g, int mx, int my) {
        CompoundTag b = this.building(this.building);
        int x = this.detailX() + 4;
        int y = this.detailY() + 4;
        if (b == null) {
            Skin.centered(g, this.font, Lang.tr("gui.hall.select_building"), this.detailX() + 80, this.detailY() + 90, Skin.MUTED);
            return;
        }

        String key = b.getString("key");
        int level = b.getInt("level");
        Skin.slot(g, x, y);
        g.renderItem(icon(key), x + 1, y + 1);
        Skin.text(g, this.font, this.fit(Levels.name(key).getString(), 128), x + 24, y + 1, Skin.TITLE);
        Skin.text(g, this.font, BlockPos.of(b.getLong("pos")).toShortString(), x + 24, y + 11, Skin.MUTED);

        // descrição do que a construção faz
        int line = y + 24;
        java.util.List<net.minecraft.util.FormattedCharSequence> desc = this.font.split(Lang.tr("desc." + key), 150);
        for (int i = 0; i < Math.min(4, desc.size()); i++) {
            Skin.text(g, this.font, desc.get(i), x, line, Skin.MUTED);
            line += 10;
        }

        // níveis: dourado = já construído, verde = tem planta pronta, cinza = falta planta
        int py = Math.max(line + 4, y + 58);
        int plans = b.getInt("plans");
        Skin.text(g, this.font, Lang.tr("gui.hall.levels"), x, py + 2, Skin.TITLE);
        Component tip = null;
        for (int i = 1; i <= Levels.MAX; i++) {
            int px = x + 62 + (i - 1) * 18;
            boolean built = i <= level;
            boolean plan = (plans & (1 << i)) != 0;
            int color = built ? 0xFFE0A800 : (plan ? 0xFF4FA34F : 0xFF6B6B6B);
            Skin.sunken(g::fill, px, py, 16, 12, color);
            Skin.centered(g, this.font, String.valueOf(i), px + 8, py + 2, built || plan ? Skin.TITLE : 0xE0E0E0);
            if (mx >= px && mx < px + 16 && my >= py && my < py + 12) {
                tip = built ? Lang.tr("gui.hall.level_built", i)
                    : (plan ? Lang.tr("gui.hall.level_plan", i) : Lang.tr("gui.hall.level_no_plan", i));
            }
        }

        line = py + 15;
        line += 10 * Skin.wrapped(g, this.font, Lang.tr("gui.hall.levels_legend"), x, line, 150, Skin.MUTED, false) + 3;
        for (Component effect : this.effects(key, level, b)) {
            for (var part : this.font.split(effect, 150)) {
                Skin.text(g, this.font, part, x, line, Skin.LABEL);
                line += 10;
            }
        }

        if (tip != null) {
            this.pendingTip = tip;
        }

        line += 4;
        boolean ok = false;
        Component next;
        if (level <= 0) {
            next = Lang.tr("gui.hall.next_build");
        } else if (level >= Levels.MAX) {
            next = Lang.tr("gui.hall.next_max");
        } else {
            int target = level + 1;
            int hall = this.hallLevel();
            int hut = this.levelOf(Levels.HUT);
            if (!Levels.HALL.equals(key) && target > hall) {
                next = Lang.tr("gui.hall.next_need_hall", target);
            } else if (!Levels.HALL.equals(key) && !Levels.HUT.equals(key) && hut > 0 && target > hut) {
                next = Lang.tr("gui.hall.next_need_hut", target);
            } else {
                next = Lang.tr("gui.hall.next_ready", target);
                ok = true;
            }
        }

        for (var part : this.font.split(next, 150)) {
            Skin.text(g, this.font, part, x, line, ok ? Skin.GOOD : (level >= Levels.MAX ? Skin.GOLD : Skin.BAD));
            line += 10;
        }

        if (b.getInt("worker") >= 0 && !Levels.HALL.equals(key)) {
            CompoundTag r = this.resident(b.getInt("worker"));
            if (r != null) {
                ResidentFaces.framed(g, r, x, this.detailY() + 144, 16);
                Skin.text(g, this.font, this.fit(r.getString("name"), 130), x + 22, this.detailY() + 149, Skin.LABEL);
            }
        }
    }

    private java.util.List<Component> effects(String key, int level, CompoundTag b) {
        java.util.List<Component> out = new java.util.ArrayList<>();
        int lv = Math.max(1, level);
        if (Levels.HALL.equals(key)) {
            out.add(Lang.tr("gui.hall.effect_hall", lv));
        } else if (Levels.HUT.equals(key)) {
            out.add(Lang.tr("gui.hall.effect_hut", lv, lv));
        } else if (Levels.HOUSE.equals(key)) {
            out.add(Lang.tr("gui.hall.effect_house", b.getInt("beds")));
        } else if ("warehouse".equals(key)) {
            out.add(Lang.tr("gui.hall.effect_warehouse"));
        } else if (Job.PRACA.blockId.equals(key)) {
            out.add(Lang.tr("gui.hall.effect_plaza", 1 + lv, 10 * lv));
        } else if (Job.PARQUE.blockId.equals(key)) {
            out.add(Lang.tr("gui.hall.effect_park"));
        } else if (Job.MERCADO.blockId.equals(key)) {
            out.add(Lang.tr("gui.hall.effect_market", 2 + lv, 2 * lv));
        } else if (Job.BIBLIOTECA.blockId.equals(key)) {
            out.add(Lang.tr("gui.hall.effect_library", Math.min(20, 10 + 2 * lv)));
        } else if (Job.PORTEIRO.blockId.equals(key)) {
            out.add(Lang.tr("gui.hall.effect_gate", 10 * lv, lv));
        } else {
            out.add(Lang.tr("gui.hall.effect_work", 25 * (lv - 1)));
        }

        return out;
    }

    // Aba Clã ----------

    // linhas da lista do clã: -2 = título Membros, -3 = título Permitidos, -4 = título Convites, >= 0 = linha escolhível
    private java.util.List<Integer> clanLineList() {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        boolean hasClan = this.clan.contains("name");
        if (hasClan) {
            out.add(-2);
        }

        for (int i = 0; i < this.clanRows.size(); i++) {
            if (this.clanRows.get(i).getString("kind").equals("member")) {
                out.add(i);
            }
        }

        if (hasClan && !this.clan.getList("invites", 8).isEmpty()) {
            out.add(-4);
            for (int i = 0; i < this.clan.getList("invites", 8).size(); i++) {
                out.add(-100 - i);
            }
        }

        out.add(-3);
        for (int i = 0; i < this.clanRows.size(); i++) {
            if (this.clanRows.get(i).getString("kind").equals("trusted")) {
                out.add(i);
            }
        }

        return out;
    }

    private int clanLines() {
        return this.clanLineList().size();
    }

    private int maxCScroll() {
        return Math.max(0, this.clanLines() - C_VISIBLE);
    }

    private boolean clanInList(double mx, double my) {
        return mx >= this.gridX() + 2 && mx < this.gridX() + 146 && my >= this.gridY() + 2 && my < this.gridY() + 2 + C_VISIBLE * C_ROW;
    }

    // linha escolhível sob o mouse, -1 se clicou num espaço vazio/título da lista, -9 fora da lista
    private int clanRowAt(double mx, double my) {
        if (this.tab != TAB_CLAN || !this.clanInList(mx, my)) {
            return -9;
        }

        int line = this.cScroll + ((int)Math.floor(my) - this.gridY() - 2) / C_ROW;
        java.util.List<Integer> lines = this.clanLineList();
        return line >= 0 && line < lines.size() && lines.get(line) >= 0 ? lines.get(line) : -1;
    }

    private static void command(String cmd) {
        net.minecraft.client.Minecraft.getInstance().player.connection.sendCommand(cmd);
    }

    // manda um comando e pede a prefeitura de novo, pra tela mostrar o resultado
    private void act(String cmd) {
        command(cmd);
        send("village open " + this.posArgs().strip());
    }

    private String rank(String key) {
        return Lang.tr("clan.rank." + key).getString();
    }

    private void initClan() {
        int x = this.detailX() + 4;
        int y = this.detailY() + 4;
        boolean manage = this.clan.getBoolean("manage");
        boolean hasClan = this.clan.contains("name");
        String viewer = this.clan.getString("viewerRank");
        boolean leader = viewer.equals("leader") || this.clan.getBoolean("owner") && viewer.equals("leader");
        CompoundTag sel = this.clanSel >= 0 && this.clanSel < this.clanRows.size() ? this.clanRows.get(this.clanSel) : null;
        if (sel != null) {
            String name = sel.getString("name");
            if (sel.getString("kind").equals("member")) {
                String r = sel.getString("rank");
                boolean officer = r.equals("officer");
                Button promote = this.button(Lang.tr(officer ? "button.demote" : "button.promote"), x, y + 58, 74, 20,
                    () -> this.act("clan " + (officer ? "demote " : "promote ") + name));
                promote.active = leader && !r.equals("leader");
                promote.setTooltip(Tooltip.create(Lang.tr(officer ? "gui.clan.demote_hint" : "gui.clan.promote_hint")));
                Button kick = this.danger(Lang.tr("button.kick"), x + 78, y + 58, 74, 20, () -> this.act("clan kick " + name));
                kick.active = manage && !r.equals("leader") && !sel.getBoolean("self") && (leader || !officer);
                kick.setTooltip(Tooltip.create(Lang.tr("gui.clan.kick_hint")));
                Button lead = this.button(Lang.tr("button.make_leader"), x, y + 80, 152, 20, () -> this.act("clan leader " + name));
                lead.active = leader && !r.equals("leader") && sel.getBoolean("online");
                lead.setTooltip(Tooltip.create(Lang.tr(sel.getBoolean("online") ? "gui.clan.leader_hint" : "gui.clan.needs_online")));
            } else {
                Button remove = this.danger(Lang.tr("button.untrust"), x, y + 58, 152, 20, () -> this.act("city remove " + name));
                remove.active = manage;
            }

            this.button(Lang.tr("button.see_perms"), x, y + 104, 152, 20, () -> {
                this.clanSel = -1;
                LAST_MEMBER.put(this.data.getLong("pos"), -1);
                this.rebuildWidgets();
            });
        } else if (hasClan && clanOptions && !viewer.isEmpty() && !viewer.equals("none")) {
            // opções do clã: sigla (do campo de baixo), cor, sair e desfazer
            java.util.List<String> colors = java.util.List.of("white", "gray", "dark_gray", "red", "dark_red", "gold", "yellow", "green", "dark_green",
                "aqua", "dark_aqua", "blue", "dark_blue", "light_purple", "dark_purple");
            boolean isLeader = viewer.equals("leader");
            Button tagB = this.primary(Lang.tr("button.clan_tag"), x, y + 40, 152, 18, () -> {
                if (!this.nameText.isBlank()) {
                    this.act("clan tag " + this.nameText.strip());
                    this.nameText = "";
                }
            });
            tagB.active = isLeader;
            tagB.setTooltip(Tooltip.create(Lang.tr(isLeader ? "gui.clan.tag_hint" : "gui.clan.only_leader")));
            String cur = this.clan.getString("color");
            String next = colors.get((Math.max(0, colors.indexOf(cur)) + 1) % colors.size());
            Button colorB = this.button(Lang.tr("button.clan_color", Lang.tr("color." + (cur.isEmpty() ? "aqua" : cur))), x, y + 62, 152, 18,
                () -> this.act("clan color " + next));
            colorB.active = isLeader;
            colorB.setTooltip(Tooltip.create(Lang.tr(isLeader ? "gui.clan.color_hint" : "gui.clan.only_leader")));
            Button leaveB = this.danger(Lang.tr("button.clan_leave"), x, y + 84, 152, 18, () -> {
                clanOptions = false;
                this.act("clan leave");
            });
            leaveB.setTooltip(Tooltip.create(Lang.tr(isLeader ? "gui.clan.leave_leader_hint" : "gui.clan.leave_hint")));
            Button disB = this.danger(Lang.tr(this.disbandArmed ? "button.confirm_disband" : "button.clan_disband"), x, y + 106, 152, 18, () -> {
                if (this.disbandArmed) {
                    this.disbandArmed = false;
                    clanOptions = false;
                    this.act("clan disband");
                } else {
                    this.disbandArmed = true;
                    this.rebuildWidgets();
                }
            });
            disB.active = isLeader;
            disB.setTooltip(Tooltip.create(Lang.tr(isLeader ? "gui.clan.disband_hint" : "gui.clan.only_leader")));
        } else if (hasClan || manage) {
            // permissões por grupo: Construir e Usar
            String[] groups = {"officers", "members", "allowed"};
            int[] perms = this.clan.getIntArray("perms");
            for (int gi = 0; gi < 3; gi++) {
                for (int f = 0; f < 2; f++) {
                    int flag = f == 0 ? 1 : 2;
                    boolean on = gi < perms.length && (perms[gi] & flag) != 0;
                    String group = groups[gi];
                    String what = f == 0 ? "build" : "use";
                    Button t = on
                        ? this.primary(Lang.tr("gui.yes"), x + 72 + f * 42, y + 50 + gi * 22, 38, 18, () -> this.act("city perm " + group + " " + what + " false"))
                        : this.danger(Lang.tr("gui.no"), x + 72 + f * 42, y + 50 + gi * 22, 38, 18, () -> this.act("city perm " + group + " " + what + " true"));
                    t.active = manage && (hasClan || gi == 2);
                    t.setTooltip(Tooltip.create(Lang.tr("gui.clan.perm_" + what + "_hint")));
                }
            }
        }

        // PvP desta cidade: cada clique passa pro próximo modo (o espaço é do convite quando há um)
        boolean invited = !this.clan.getBoolean("viewerHasClan") && !this.clan.getList("myInvites", 8).isEmpty();
        if (sel == null && !invited && !(hasClan && clanOptions && !viewer.isEmpty() && !viewer.equals("none")) && (hasClan || manage)) {
            boolean war = this.clan.getBoolean("pvp");
            int mode = Math.max(0, Math.min(2, this.clan.getInt("pvpMode")));
            Button pvp = this.button(Lang.tr(war ? "gui.clan.pvp_on_short" : "gui.clan.pvp_mode_" + mode), x, y + 113, 152, 15,
                () -> this.act("cidade pvp " + Clans.PVP_MODES.get((mode + 1) % 3)));
            pvp.active = manage && !war;
            pvp.setTooltip(Tooltip.create(Lang.tr(war ? "gui.clan.pvp_on"
                : (!this.clan.getBoolean("serverPvp") ? "city.pvp_server_off" : "gui.clan.pvp_hint_" + mode))));
        }

        // botão de opções do clã (sigla, cor, sair, desfazer) pra quem é do clã
        if (hasClan && sel == null && !viewer.isEmpty() && !viewer.equals("none")) {
            Button opt = this.button(Component.literal(clanOptions ? "<" : "⚙"), x + 138, y + 9, 14, 14, () -> {
                clanOptions = !clanOptions;
                this.disbandArmed = false;
                this.rebuildWidgets();
            });
            opt.setTooltip(Tooltip.create(Lang.tr(clanOptions ? "gui.clan.options_back" : "gui.clan.options_hint")));
        }

        // convite recebido: aceitar (quem ainda não tem clã)
        ListTag myInvites = this.clan.getList("myInvites", 8);
        if (!this.clan.getBoolean("viewerHasClan") && !myInvites.isEmpty() && sel == null) {
            String inviter = myInvites.getString(0);
            Button accept = this.primary(Lang.tr("button.accept_invite", this.fit(inviter, 80)), x, y + 114, 152, 18, () -> this.act("clan entrar " + inviter));
            accept.setTooltip(Tooltip.create(Lang.tr("gui.clan.accept_hint", inviter, myInvites.size())));
        }

        // campo de nome + ações
        this.nameField = this.field(x, this.detailY() + 144, 152, 18, Lang.tr("gui.clan.name_field"));
        this.nameField.setMaxLength(hasClan ? 16 : 24);
        this.nameField.setValue(this.nameText);
        this.nameField.setResponder(v -> this.nameText = v);
        this.nameField.setHint(Lang.tr(hasClan && clanOptions ? "gui.clan.tag_field" : (hasClan ? "gui.clan.player_hint" : "gui.clan.name_hint")).withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
        boolean optsMode = hasClan && clanOptions && sel == null && !viewer.isEmpty() && !viewer.equals("none");
        if (optsMode) {
            // no modo opções o campo serve para a sigla (botão Mudar sigla acima)
        } else if (hasClan) {
            Button invite = this.primary(Lang.tr("button.invite"), x, this.detailY() + 166, 74, 20, () -> {
                if (!this.nameText.isBlank()) {
                    this.act("clan convidar " + this.nameText.strip());
                    this.nameText = "";
                }
            });
            invite.active = manage && this.clan.getString("viewerRank").length() > 0 && !this.clan.getString("viewerRank").equals("none")
                && !this.clan.getString("viewerRank").equals("member");
            invite.setTooltip(Tooltip.create(Lang.tr("gui.clan.invite_hint")));
        } else {
            Button create = this.primary(Lang.tr("button.create_clan"), x, this.detailY() + 166, 74, 20, () -> {
                if (!this.nameText.isBlank()) {
                    this.act("clan criar " + this.nameText.strip());
                    this.nameText = "";
                }
            });
            create.active = this.clan.getBoolean("owner") && !this.clan.getBoolean("viewerHasClan");
            create.setTooltip(Tooltip.create(Lang.tr(this.clan.getBoolean("owner") ? "gui.clan.create_hint" : "gui.clan.only_owner_creates")));
        }

        if (optsMode) {
            return;
        }

        Button trust = this.button(Lang.tr("button.trust"), x + 78, this.detailY() + 166, 74, 20, () -> {
            if (!this.nameText.isBlank()) {
                this.act("cidade permitir " + this.nameText.strip());
                this.nameText = "";
            }
        });
        trust.active = manage;
        trust.setTooltip(Tooltip.create(Lang.tr("gui.clan.trust_hint")));
    }

    private int rankColor(String r) {
        return switch (r) {
            case "leader" -> Skin.GOLD;
            case "officer" -> Skin.CYAN;
            default -> Skin.LABEL;
        };
    }

    private void renderClan(GuiGraphics g, int mx, int my) {
        // lista da esquerda
        java.util.List<Integer> lines = this.clanLineList();
        boolean bar = this.maxCScroll() > 0;
        int w = bar ? 142 : 150;
        int hover = this.clanRowAt(mx, my);
        ListTag invites = this.clan.getList("invites", 8);
        for (int i = 0; i < C_VISIBLE && this.cScroll + i < lines.size(); i++) {
            int v = lines.get(this.cScroll + i);
            int x = this.gridX() + 2;
            int y = this.gridY() + 2 + i * C_ROW;
            if (v == -2) {
                Skin.text(g, this.font, Lang.tr("gui.clan.members", this.clan.getList("members", 10).size()), x + 2, y + 4, Skin.TITLE);
            } else if (v == -3) {
                Skin.text(g, this.font, Lang.tr("gui.clan.trusted", this.clan.getList("trusted", 10).size()), x + 2, y + 4, Skin.TITLE);
            } else if (v == -4) {
                Skin.text(g, this.font, Lang.tr("gui.clan.invites"), x + 2, y + 4, Skin.TITLE);
            } else if (v <= -100) {
                Skin.text(g, this.font, this.fit(invites.getString(-100 - v), w - 12), x + 10, y + 4, Skin.MUTED);
            } else {
                CompoundTag r = this.clanRows.get(v);
                if (v == this.clanSel) {
                    Skin.selected(g, x, y, w, C_ROW - 1);
                } else {
                    Skin.row(g, x, y, w, C_ROW - 1, i % 2 == 1, v == hover);
                }

                g.fill(x + 3, y + 5, x + 7, y + 9, r.getBoolean("online") ? 0xFF3FA83F : 0xFF7A7A7A);
                String label = r.getString("kind").equals("member") ? this.rank(r.getString("rank")) : "";
                Skin.text(g, this.font, this.fit(r.getString("name"), w - 16 - this.font.width(label) - 4), x + 10, y + 3, Skin.TITLE);
                if (!label.isEmpty()) {
                    Skin.text(g, this.font, label, x + w - 3 - this.font.width(label), y + 3, this.rankColor(r.getString("rank")));
                }
            }
        }

        if (lines.size() == 1) {
            Skin.wrapped(g, this.font, Lang.tr("gui.clan.no_trusted"), this.gridX() + 6, this.gridY() + 24, 142, Skin.MUTED, false);
        }

        if (bar) {
            Skin.scrollbar(g, this.gridX() + 148, this.gridY() + 2, 186, this.cScroll, C_VISIBLE, lines.size());
        }

        // painel da direita
        int x = this.detailX() + 4;
        int y = this.detailY() + 4;
        boolean hasClan = this.clan.contains("name");
        if (hasClan) {
            net.minecraft.ChatFormatting color = net.minecraft.ChatFormatting.getByName(this.clan.getString("color"));
            // sigla como um selo escuro (a cor do clã fica legível no fundo cinza) e o nome ao lado
            boolean auto = this.clan.getBoolean("auto");
            String clanName = this.clan.getString("name");
            String clanTag = this.clan.getString("tag");
            Component tag = (auto ? Names.clanTag(clanName, clanTag) : Component.literal(clanTag)).withStyle(color == null ? net.minecraft.ChatFormatting.AQUA : color);
            int tw = this.font.width(tag);
            g.fill(x - 1, y - 2, x + tw + 3, y + 9, 0xFF373737);
            g.drawString(this.font, tag, x + 1, y, 0xFFFFFF, true);
            Skin.text(g, this.font, this.fit(auto ? Names.clan(clanName).getString() : clanName, 148 - tw - 8), x + tw + 7, y, Skin.TITLE);
            String vr = this.clan.getString("viewerRank");
            Skin.text(g, this.font, Lang.tr("gui.clan.your_rank", vr.equals("none") || vr.isEmpty() ? Lang.tr("clan.rank.none") : Lang.tr("clan.rank." + vr)), x, y + 12, Skin.MUTED);
        } else {
            Skin.wrapped(g, this.font, Lang.tr(this.clan.getBoolean("owner") ? "gui.clan.none_owner" : "gui.clan.none"), x, y, 152, Skin.MUTED, false);
        }

        CompoundTag sel = this.clanSel >= 0 && this.clanSel < this.clanRows.size() ? this.clanRows.get(this.clanSel) : null;
        String vrank = this.clan.getString("viewerRank");
        boolean opts = hasClan && clanOptions && sel == null && !vrank.isEmpty() && !vrank.equals("none");
        if (sel != null) {
            Skin.text(g, this.font, this.fit(sel.getString("name"), 150), x, y + 30, Skin.TITLE);
            Component sub = sel.getString("kind").equals("member")
                ? Lang.tr("gui.clan.member_line", this.rank(sel.getString("rank")), Lang.tr(sel.getBoolean("online") ? "gui.clan.online" : "gui.clan.offline"))
                : Lang.tr("gui.clan.trusted_line", Lang.tr(sel.getBoolean("online") ? "gui.clan.online" : "gui.clan.offline"));
            Skin.text(g, this.font, sub, x, y + 41, Skin.MUTED);
        } else if (opts) {
            Skin.text(g, this.font, Lang.tr("gui.clan.options_title"), x, y + 28, Skin.TITLE);
        } else if (hasClan || this.clan.getBoolean("manage")) {
            Skin.text(g, this.font, Lang.tr("gui.clan.perms_title"), x, y + 28, Skin.TITLE);
            Skin.centered(g, this.font, Lang.tr("gui.clan.col_build"), x + 91, y + 40, Skin.LABEL);
            Skin.centered(g, this.font, Lang.tr("gui.clan.col_use"), x + 133, y + 40, Skin.LABEL);
            String[] groups = {"gui.clan.group_officers", "gui.clan.group_members", "gui.clan.group_trusted"};
            for (int gi = 0; gi < 3; gi++) {
                Skin.text(g, this.font, this.fit(Lang.tr(groups[gi]).getString(), 68), x, y + 55 + gi * 22, hasClan || gi == 2 ? Skin.LABEL : Skin.DISABLED_TEXT);
            }
        }

        Skin.text(g, this.font, Lang.tr(opts ? "gui.clan.field_label_tag" : (hasClan ? "gui.clan.field_label_player" : "gui.clan.field_label")), x, this.detailY() + 134, Skin.LABEL);
    }

    // Aba Moradores ----------

    private void renderGrid(GuiGraphics g, int mx, int my) {
        if (this.residents.isEmpty()) {
            Skin.centered(g, this.font, Lang.tr("gui.hall.empty"), this.gridX() + 77, this.gridY() + 90, Skin.MUTED);
            return;
        }

        int hover = this.cardAt(mx, my);
        for (int slot = 0; slot < COLS * ROWS; slot++) {
            int index = this.scroll * COLS + slot;
            CompoundTag r = this.resident(index);
            if (r == null) {
                break;
            }

            int cx = this.gridX() + 3 + slot % COLS * CARD_W;
            int cy = this.gridY() + 3 + slot / COLS * CARD_H;
            if (index == this.selected) {
                Skin.selected(g, cx, cy, CARD_W - 2, CARD_H - 1);
            } else if (index == hover) {
                Skin.row(g, cx, cy, CARD_W - 2, CARD_H - 1, false, true);
            }

            ResidentFaces.framed(g, r, cx + 4, cy + 5, 24);
            int badge = ResidentFaces.badge(this.data, r);
            if (badge != 0) {
                g.fill(cx + 26, cy + 2, cx + 32, cy + 8, 0xFF000000);
                g.fill(cx + 27, cy + 3, cx + 31, cy + 7, badge);
            }

            if (!r.getBoolean("home")) {
                g.fill(cx + 2, cy + 2, cx + 8, cy + 8, 0xFF000000);
                g.fill(cx + 3, cy + 3, cx + 7, cy + 7, 0xFFD04040);
            }

            if (r.contains("need")) {
                // o que o morador mais precisa agora (a lista inteira fica na aba Requisições dele)
                int edge = r.getBoolean("needUrgent") ? RequestIconsHud.RED : RequestIconsHud.GOLD;
                g.fill(cx + 20, cy + 21, cx + 32, cy + 33, edge);
                g.fill(cx + 21, cy + 22, cx + 31, cy + 32, 0xFFF4F4F4);
                g.pose().pushPose();
                g.pose().translate(cx + 21, cy + 22, 0);
                g.pose().scale(0.625F, 0.625F, 1.0F);
                g.renderItem(new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(r.getString("need")))), 0, 0);
                g.pose().popPose();
            }

            String first = r.contains("first") ? r.getString("first") : r.getString("name");
            Skin.centered(g, this.font, this.fit(Names.first(first).getString(), CARD_W - 2), cx + (CARD_W - 2) / 2, cy + 34, index == this.selected ? Skin.TITLE : Skin.LABEL);
        }

        if (this.maxScroll() > 0) {
            Skin.scrollbar(g, this.gridX() + 148, this.gridY() + 2, 186, this.scroll, ROWS, ROWS + this.maxScroll());
        }
    }

    private void renderDetails(GuiGraphics g, int mx, int my) {
        int x = this.detailX() + 4;
        int y = this.detailY() + 4;
        CompoundTag r = this.resident(this.selected);
        if (r == null) {
            Skin.centered(g, this.font, Lang.tr("gui.hall.select"), this.detailX() + 80, this.detailY() + 90, Skin.MUTED);
            return;
        }

        var access = this.minecraft.level.registryAccess();
        ResidentFaces.framed(g, r, x, y, 32);
        Skin.text(g, this.font, this.fit(r.getString("name"), 116), x + 38, y + 2, Skin.TITLE);
        Component role = Component.empty().append(Lang.read(r.getString("role"), access)).append(" · ").append(Lang.read(r.getString("personality"), access));
        Skin.text(g, this.font, this.fit(role.getString(), 116), x + 38, y + 13, ResidentFaces.roleColor(this.data, r));
        MutableComponent home = r.getBoolean("home")
            ? Lang.tr("gui.hall.home", BlockPos.of(r.getLong("homePos")).toShortString())
            : Lang.tr("gui.hall.home_none");
        Skin.text(g, this.font, this.fit(home.getString(), 116), x + 38, y + 24, r.getBoolean("home") ? Skin.MUTED : Skin.BAD);
        if (this.picking) {
            Skin.text(g, this.font, Lang.tr("gui.hall.pick_job"), x, y + 36, Skin.LABEL);
            if (jobRows() > JOB_ROWS) {
                Skin.scrollbar(g, this.detailX() + 152, this.detailY() + 68, JOB_ROWS * 19 - 1, this.jobScroll, JOB_ROWS, jobRows());
            }

            return;
        }

        Job current = Job.byName(r.getString("job"));
        CompoundTag work = current == Job.NONE ? null : this.work(current);
        int line = y + 37;
        if (r.contains("age")) {
            // criança: idade e os pais no lugar do emprego
            Skin.text(g, this.font, this.fit(Lang.read(r.getString("age"), access).getString(), 150), x, line, Skin.GOLD);
            String parents = r.getString("mother") + (r.contains("mother") && r.contains("father") ? " & " : "") + r.getString("father");
            if (!parents.isBlank()) {
                Skin.text(g, this.font, this.fit(Lang.tr("gui.hall.parents", parents).getString(), 150), x, line + 9, Skin.MUTED);
            }
        } else if (current == Job.NONE) {
            Skin.text(g, this.font, Lang.tr("gui.hall.unemployed"), x, line, Skin.MUTED);
        } else {
            Skin.text(
                g,
                this.font,
                this.fit(Lang.tr(r.getBoolean("female") ? "gui.hall.employed.female" : "gui.hall.employed.male", current.place()).getString(), 150),
                x,
                line,
                Skin.GOOD
            );
            if (work != null) {
                Skin.text(g, this.font, BlockPos.of(work.getLong("pos")).toShortString(), x + 8, line + 9, Skin.MUTED);
            }
        }

        line += 18;
        if (r.contains("partner")) {
            Skin.text(g, this.font, this.fit(Lang.tr("gui.hall.partner", r.getString("partner")).getString(), 150), x, line, Skin.LABEL);
        }

        int bars = y + 66;
        int maxHealth = Math.max(1, r.getInt("maxHealth"));
        if (r.contains("health")) {
            this.bar(g, x, bars, (float)r.getInt("health") / maxHealth, Skin.BAR_HEALTH, Lang.tr("gui.health", r.getInt("health"), r.getInt("maxHealth")));
        } else {
            this.bar(g, x, bars, 0.0F, Skin.BAR_HEALTH, Lang.tr("gui.hall.away"));
        }

        int hunger = r.getInt("hunger");
        this.bar(g, x, bars + 12, hunger / 20.0F, hunger > 6 ? Skin.BAR_FOOD : Skin.BAR_BAD, Lang.tr("gui.hunger", hunger));
        int happy = r.getInt("happiness");
        this.bar(
            g, x, bars + 24, happy / 100.0F, happy >= 70 ? Skin.BAR_GOOD : (happy >= 40 ? Skin.BAR_MEDIUM : Skin.BAR_BAD), Lang.tr("gui.happiness", happy)
        );
        if (this.cobblemon) {
            this.renderTeam(g, x, bars + 40, r.getList("team", 10), mx, my);
        }
    }

    private void bar(GuiGraphics g, int x, int y, float value, int color, Component label) {
        Skin.bar(g, x, y, 152, 11, value, color);
        g.drawString(this.font, label, x + (152 - this.font.width(label)) / 2, y + 2, 0xFFFFFF, true);
    }

    private void renderTeam(GuiGraphics g, int x, int y, ListTag team, int mx, int my) {
        Skin.text(g, this.font, Lang.tr("gui.hall.team"), x, y, Skin.LABEL);
        if (team.isEmpty()) {
            Skin.text(g, this.font, Lang.tr("gui.hall.team_empty"), x + 60, y, Skin.MUTED);
            return;
        }

        ItemStack ball = ResidentFaces.pokeBall();
        int shown = Math.min(team.size(), 6);
        for (int i = 0; i < shown; i++) {
            CompoundTag p = team.getCompound(i);
            int sx = x + i * 26;
            int sy = y + 10;
            Skin.slot(g, sx, sy);
            g.renderItem(ball, sx + 1, sy + 1);
            int max = Math.max(1, p.getInt("maxHp"));
            if (p.getInt("maxHp") > 0) {
                g.fill(sx + 1, sy + 19, sx + 17, sy + 21, 0xFF2B2B2B);
                g.fill(sx + 1, sy + 19, sx + 1 + 16 * Math.min(p.getInt("hp"), max) / max, sy + 21, p.getInt("hp") * 2 >= max ? Skin.BAR_GOOD : Skin.BAR_BAD);
            }

            if (mx >= sx && mx < sx + 18 && my >= sy && my < sy + 18) {
                java.util.List<Component> lines = new java.util.ArrayList<>();
                lines.add(Component.translatable("cobblemon.species." + p.getString("species") + ".name"));
                lines.add(Lang.tr("gui.hall.level", p.getInt("level")));
                if (p.getInt("maxHp") > 0) {
                    lines.add(Lang.tr("gui.pokemon_health", p.getInt("hp"), p.getInt("maxHp")));
                }

                lines.add(Lang.tr("gui.bond", p.getInt("bond") * 100 / 255));
                g.renderComponentTooltip(this.font, lines, mx, my);
            }
        }

        if (shown == 1) {
            CompoundTag p = team.getCompound(0);
            Component name = Component.translatable("cobblemon.species." + p.getString("species") + ".name");
            Skin.text(g, this.font, this.fit(name.getString(), 128), x + 24, y + 11, Skin.TITLE);
            Skin.text(g, this.font, Lang.tr("gui.hall.level", p.getInt("level")), x + 24, y + 21, Skin.MUTED);
        }
    }
}
