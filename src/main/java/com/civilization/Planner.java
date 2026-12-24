package com.civilization;

import net.neoforged.neoforge.items.ItemHandlerHelper;

import net.minecraft.world.item.ItemStack;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Rotation;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerChangedDimensionEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedOutEvent;
import net.neoforged.neoforge.network.PacketDistributor;

public final class Planner {
    static final Planner INSTANCE = new Planner();
    private final Map<UUID, Planner.Selection> selections = new HashMap<>();
    private final Map<UUID, Planner.Preview> previews = new HashMap<>();
    private final Map<UUID, String> lastProject = new HashMap<>();

    void mark(ServerPlayer player, BlockPos pos) {
        Planner.Selection selection = this.selections.get(player.getUUID());
        ResourceKey dimension = player.serverLevel().dimension();
        if (selection != null && selection.second() == null && selection.dimension() == dimension) {
            Planner.Selection otherSelection = new Planner.Selection(dimension, selection.first(), pos.immutable());
            BlockPos spot = BlockPos.min(otherSelection.first(), otherSelection.second());
            BlockPos at = BlockPos.max(otherSelection.first(), otherSelection.second());
            int sizeX = at.getX() - spot.getX() + 1;
            int sizeY = at.getY() - spot.getY() + 1;
            int sizeZ = at.getZ() - spot.getZ() + 1;
            if (sizeX <= 48 && sizeY <= 48 && sizeZ <= 48 && (long)sizeX * sizeY * sizeZ <= 40000L) {
                this.selections.put(player.getUUID(), otherSelection);
                send(player, new PreviewPayload(spot, sizeX, sizeY, sizeZ, new int[0], new int[0]));
                player.sendSystemMessage(
                    Lang.tr("msg.area_marked", sizeX + "x" + sizeY + "x" + sizeZ)
                        .append(" ")
                        .append(button(Lang.tr("button.save"), ClickEvent.Action.RUN_COMMAND, "/civilization plan window"))
                );
                if (sizeY == 1) {
                    tell(player, Lang.tr("msg.one_high"), ChatFormatting.GRAY);
                }
            } else {
                this.selections.remove(player.getUUID());
                tell(player, Lang.tr("msg.area_too_big", sizeX + "x" + sizeY + "x" + sizeZ, 48, 40000), ChatFormatting.RED);
            }
        } else {
            this.selections.put(player.getUUID(), new Planner.Selection(dimension, pos.immutable(), null));
            send(player, PreviewPayload.empty());
            tell(player, Lang.tr("msg.corner_one"), ChatFormatting.AQUA);
        }
    }

    private Planner.Selection finished(ServerPlayer player) {
        Planner.Selection selection = this.selections.get(player.getUUID());
        if (selection != null && selection.second() != null && selection.dimension() == player.serverLevel().dimension()) {
            return selection;
        } else {
            tell(player, Lang.tr("msg.need_two_corners"), ChatFormatting.RED);
            return null;
        }
    }

    void openSave(ServerPlayer player) {
        Planner.Selection finished = this.finished(player);
        if (finished != null) {
            var refs = Library.all(player.server);
            var projects = Library.projects(refs);
            projects.remove("My Projects");
            String text = this.lastProject.getOrDefault(player.getUUID(), projects.isEmpty() ? (Names.portuguese(player) ? "Vila da Floresta" : "Forest Village") : (String)projects.get(0));
            var blocks = BlockPos.betweenClosedStream(finished.first(), finished.second())
                .map(pos -> player.serverLevel().getBlockState(pos).getBlock())
                .distinct()
                .toList();
            Category guess = Category.guess(blocks);
            boolean pt = Names.portuguese(player);
            String line;
            if (blocks.contains(Registry.TOWN_HALL.get())) {
                line = pt ? "Prefeitura" : "City Hall";
            } else if (blocks.contains(Registry.BUILDER_HUT.get())) {
                line = pt ? "Cabana do Construtor" : "Builder's Hut";
            } else if (blocks.contains(Registry.WAREHOUSE.get())) {
                line = pt ? "Armazém" : "Warehouse";
            } else if (blocks.contains(Registry.HOUSE.get())) {
                line = pt ? "Casa" : "House";
            } else if (guess == Category.PRODUCTION) {
                line = pt ? "Oficina" : "Workshop";
            } else {
                line = pt ? "Construção" : "Building";
            }

            String label = line;

            for (int i = 2; exists(refs, text, label); i++) {
                label = line + " " + i;
            }

            CompoundTag tag = new CompoundTag();
            ListTag list = new ListTag();

            for (String name : projects) {
                list.add(StringTag.valueOf(name));
            }

            tag.put("projects", list);
            tag.putString("project", text);
            tag.putString("name", label);
            tag.putString("category", guess.key());
            ScreenPayload.send(player, "save", tag);
        }
    }

    // "Vila Clássica: Casa, Fazenda, ..." no idioma de quem lê
    private static MutableComponent listed(String project, List<Library.Ref> plans) {
        MutableComponent out = Names.project(project).append(": ");
        boolean first = true;
        for (Library.Ref ref : plans) {
            if (ref.project().equalsIgnoreCase(project)) {
                out.append(first ? "" : ", ").append(Names.plan(ref.name()));
                first = false;
            }
        }

        return out;
    }

    private static boolean exists(List<Library.Ref> refs, String text, String line) {
        return refs.stream().anyMatch(ref -> ref.project().equalsIgnoreCase(text) && ref.name().equalsIgnoreCase(line));
    }

    private int save(ServerPlayer player, String text, String line, String label) {
        return this.save(player, text, line, label, 0);
    }

    private int save(ServerPlayer player, String text, String line, String label, int level) {
        Planner.Selection finished = this.finished(player);
        if (finished == null) {
            return 0;
        } else {
            String project = Library.clean(text);
            String name = Library.clean(line);
            if (!project.isEmpty() && !name.isEmpty()) {
                var refs = Library.all(player.server);
                project = Library.projects(refs).stream().filter(project::equalsIgnoreCase).findFirst().orElse(project);
                BlockPos pos = BlockPos.min(finished.first(), finished.second());
                BlockPos spot = BlockPos.max(finished.first(), finished.second());
                Blueprint capture = Blueprint.capture(
                    player.serverLevel(), pos, spot.getX() - pos.getX() + 1, spot.getY() - pos.getY() + 1, spot.getZ() - pos.getZ() + 1, name
                );
                if (level <= 0) {
                    level = Levels.parse(name);
                }

                capture = capture.withLevel(level);
                // cada nível vira um arquivo próprio no mesmo projeto (antes o nível 2 sobrescrevia o 1)
                name = Levels.fileName(name, level);

                if (capture.pieces().stream().allMatch(piece -> piece.state().isAir())) {
                    tell(player, Lang.tr("msg.area_empty"), ChatFormatting.RED);
                    return 0;
                } else {
                    Category byKey = Category.byKey(label);
                    if (byKey == null) {
                        byKey = Category.guess(capture.pieces().stream().map(piece -> piece.state().getBlock()).distinct().toList());
                    }

                    try {
                        Library.save(new Library.Ref(project, name), capture, byKey);
                    } catch (InvalidPathException | IOException exception) {
                        Civilization.LOG.error("Could not save plan {}/{}", project, name, exception);
                        tell(player, Lang.tr("msg.save_failed"), ChatFormatting.RED);
                        return 0;
                    }

                    this.lastProject.put(player.getUUID(), project);
                    this.selections.remove(player.getUUID());
                    send(player, PreviewPayload.empty());
                    tell(player, Lang.tr("msg.saved_level", name, project, byKey.label(), level), ChatFormatting.GREEN);
                    if (capture.pieces().stream().noneMatch(p -> Marker.of(p.state()) == Marker.ENTRANCE)) {
                        tell(player, Lang.tr("msg.no_entrance"), ChatFormatting.GRAY);
                    }

                    return 1;
                }
            } else {
                tell(player, Lang.tr("msg.name_both"), ChatFormatting.RED);
                return 0;
            }
        }
    }

    private Planner.Preview preview(ServerPlayer player) {
        Planner.Preview preview = this.previews.computeIfAbsent(player.getUUID(), id -> new Planner.Preview());
        if (Library.all(player.server).isEmpty()) {
            tell(player, Lang.tr("msg.no_plans"), ChatFormatting.RED);
            return null;
        } else {
            var refs = candidates(player, preview);
            if (refs.isEmpty()) {
                preview.category = null;
                refs = candidates(player, preview);
            }

            if (preview.ref == null || !refs.contains(preview.ref)) {
                preview.ref = (Library.Ref)refs.get(0);
            }

            return preview;
        }
    }

    private static List<Library.Ref> candidates(ServerPlayer player, Planner.Preview preview) {
        if (preview.pivot != null) {
            var withBlock = Library.withBlock(player.server, preview.pivot);
            if (preview.level > 0) {
                List<Library.Ref> refs = ofLevel(player, withBlock, preview.level);
                if (!refs.isEmpty()) {
                    return refs;
                }
            }

            if (!withBlock.isEmpty()) {
                return withBlock;
            }
        }

        var all = Library.all(player.server);
        return preview.category == null ? all : all.stream().filter(ref -> Library.category(player.server, ref) == preview.category).toList();
    }

    private int cycleCategory(ServerPlayer player) {
        Planner.Preview preview = this.preview(player);
        if (preview == null) {
            return 0;
        } else {
            var refs = Library.all(player.server);
            ArrayList arrayList = new ArrayList();
            arrayList.add(null);

            for (Category category : Category.values()) {
                if (refs.stream().anyMatch(ref -> Library.category(player.server, ref) == category)) {
                    arrayList.add(category);
                }
            }

            preview.pivot = null;
            preview.category = (Category)arrayList.get((arrayList.indexOf(preview.category) + 1) % arrayList.size());
            var otherRefs = candidates(player, preview);
            if (!otherRefs.contains(preview.ref)) {
                preview.ref = (Library.Ref)otherRefs.get(0);
            }

            if (preview.anchor != null && preview.dimension == player.serverLevel().dimension()) {
                this.show(player, preview);
            }

            this.openMenu(player);
            return 1;
        }
    }

    boolean planning(ServerPlayer player) {
        return this.previews.containsKey(player.getUUID()) || this.selections.containsKey(player.getUUID());
    }

    private static List<Library.Ref> ofLevel(ServerPlayer player, List<Library.Ref> refs, int n) {
        return refs.stream().filter(ref -> {
            Blueprint load = Library.load(player.server, ref);
            return load != null && load.level() == n;
        }).toList();
    }

    /**
     * Ao evoluir, gira a planta do jeito que a construção atual foi feita: compara a planta do nível anterior
     * (mesmo projeto e mesma construção) com os blocos do mundo em cada um dos 4 giros e fica com o que mais bate.
     */
    private static Rotation matchRotation(ServerPlayer player, Library.Ref ref, Block pivot, BlockPos anchor, int level) {
        String base = group(ref);
        Blueprint previous = null;
        for (Library.Ref other : Library.all(player.server)) {
            if (other.project().equalsIgnoreCase(ref.project()) && group(other).equalsIgnoreCase(base)) {
                Blueprint plan = Library.load(player.server, other);
                if (plan != null && plan.level() == level - 1) {
                    previous = plan;
                    break;
                }
            }
        }

        if (previous == null) {
            previous = Library.load(player.server, ref);
        }

        if (previous == null) {
            return Rotation.NONE;
        }

        // a construção de pé veio de outra planta: compara com a planta dela, não com a do novo projeto
        Footprints.Match standing = Footprints.standingAt(player.serverLevel(), anchor);
        if (standing != null && !(standing.entry().ref().project().equalsIgnoreCase(ref.project()) && group(standing.entry().ref()).equalsIgnoreCase(base))) {
            return standing.rotation();
        }

        Rotation best = Rotation.NONE;
        int bestScore = -1;
        for (Rotation rotation : Rotation.values()) {
            Blueprint plan = previous.rotated(rotation);
            BlockPos origin = null;
            for (Blueprint.Piece piece : plan.pieces()) {
                if (piece.state().is(pivot)) {
                    origin = anchor.subtract(piece.pos());
                    break;
                }
            }

            if (origin == null) {
                continue;
            }

            int score = 0;
            for (Blueprint.Piece piece : plan.pieces()) {
                if (!piece.state().isAir() && Marker.of(piece.state()) == null
                    && player.serverLevel().getBlockState(origin.offset(piece.pos())).is(piece.state().getBlock())) {
                    score++;
                }
            }

            if (score > bestScore) {
                bestScore = score;
                best = rotation;
            }
        }

        return best;
    }

    // menor nível entre as plantas que têm o bloco (pra uma construção nova começar sempre do começo)
    private static int lowestLevel(ServerPlayer player, List<Library.Ref> refs) {
        int n = Integer.MAX_VALUE;
        for (Library.Ref ref : refs) {
            Blueprint load = Library.load(player.server, ref);
            if (load != null) {
                n = Math.min(n, load.level());
            }
        }

        return n == Integer.MAX_VALUE ? 1 : n;
    }

    void startHouse(ServerPlayer player, BlockPos pos, Block block) {
        this.startHouse(player, pos, block, 0);
    }

    /**
     * Mostra a planta da construção no lugar do bloco pro jogador posicionar e confirmar.
     * level 0 = construção nova (começa no menor nível, normalmente o 1); level N = evolução pro nível N.
     */
    void startHouse(ServerPlayer player, BlockPos pos, Block block, int level) {
        var withBlock = Library.withBlock(player.server, block);
        int n = level > 0 ? level : lowestLevel(player, withBlock);
        var refs = ofLevel(player, withBlock, n);
        if (level > 0 && refs.isEmpty()) {
            tell(player, Lang.tr("msg.level_no_plan", block.getName(), level), ChatFormatting.RED);
            return;
        }

        if (refs.isEmpty()) {
            refs = withBlock;
        }

        if (!player.getInventory().contains(new ItemStack(Registry.PROJECT.get()))) {
            ItemHandlerHelper.giveItemToPlayer(player, new ItemStack(Registry.PROJECT.get()));
        }

        if (refs.isEmpty()) {
            this.openMenu(player);
        } else {
            Planner.Preview preview = this.previews.computeIfAbsent(player.getUUID(), id -> new Planner.Preview());
            String text = preview.ref != null ? preview.ref.project() : this.lastProject.getOrDefault(player.getUUID(), "");
            // evolução: de preferência no mesmo projeto da construção que já está de pé (é o espaço que ficou guardado)
            Footprints.Match match = level > 1 ? Footprints.standingAt(player.serverLevel(), pos) : null;
            String line = match != null && refs.stream().anyMatch(ref -> ref.project().equalsIgnoreCase(match.entry().ref().project()))
                ? match.entry().ref().project()
                : text;
            List<Library.Ref> plans = refs;
            // e a mesma construção: a Casa da Torre continua sendo a Casa da Torre
            preview.ref = plans.stream().filter(r -> match != null && r.project().equalsIgnoreCase(line) && group(r).equalsIgnoreCase(group(match.entry().ref())))
                .findFirst()
                .or(() -> plans.stream().filter(ref -> ref.project().equalsIgnoreCase(line)).findFirst()).orElse(plans.get(0));
            preview.rotation = Rotation.NONE;
            preview.anchor = pos.immutable();
            preview.dimension = player.serverLevel().dimension();
            preview.pivot = block;
            preview.level = n;
            preview.category = null;
            if (level > 1) {
                preview.rotation = matchRotation(player, preview.ref, block, pos, level);
            }
            this.show(player, preview);
            this.openMenu(player);
            tell(player, Lang.tr("msg.house_shown"), ChatFormatting.AQUA);
        }
    }

    // nome que aparece na lista: os níveis da mesma construção ("Prefeitura", "Prefeitura Nv 2"...) viram uma entrada só
    static String group(Library.Ref ref) {
        String base = Levels.base(ref.name());
        return base.isEmpty() ? ref.project() : base;
    }

    private static int levelOf(ServerPlayer player, Library.Ref ref) {
        Blueprint load = Library.load(player.server, ref);
        return load == null ? Levels.parse(ref.name()) : load.level();
    }

    // Escolhe outro nível da construção selecionada (botões Nv. da tela de construir)
    private int chooseLevel(ServerPlayer player, int n) {
        Planner.Preview preview = this.preview(player);
        if (preview == null || preview.ref == null) {
            return 0;
        }

        String text = group(preview.ref);
        for (Library.Ref ref : candidates(player, preview)) {
            if (ref.project().equalsIgnoreCase(preview.ref.project()) && group(ref).equalsIgnoreCase(text) && levelOf(player, ref) == n) {
                preview.ref = ref;
                if (preview.anchor != null && preview.dimension == player.serverLevel().dimension()) {
                    this.show(player, preview);
                }

                this.openMenu(player);
                return 1;
            }
        }

        tell(player, Lang.tr("msg.not_found"), ChatFormatting.RED);
        return 0;
    }

    private int choose(ServerPlayer player, String text, String line) {
        Planner.Preview preview = this.preview(player);
        if (preview == null) {
            return 0;
        } else {
            Library.Ref ref = null;
            int n = Integer.MAX_VALUE;
            for (Library.Ref otherRef : candidates(player, preview)) {
                if (otherRef.project().equalsIgnoreCase(text) && group(otherRef).equalsIgnoreCase(line)) {
                    int count = levelOf(player, otherRef);
                    if (count < n) {
                        n = count;
                        ref = otherRef;
                    }
                }
            }

            for (Library.Ref otherRef : ref == null ? candidates(player, preview) : List.of(ref)) {
                if (otherRef.project().equalsIgnoreCase(text) && (otherRef == ref || otherRef.name().equalsIgnoreCase(line))) {
                    preview.ref = otherRef;
                    if (preview.anchor != null && preview.dimension == player.serverLevel().dimension()) {
                        this.show(player, preview);
                    }

                    this.openMenu(player);
                    return 1;
                }
            }

            tell(player, Lang.tr("msg.not_found"), ChatFormatting.RED);
            return 0;
        }
    }

    // Botão Excluir da tela de construir: apaga a planta que está selecionada. Só operador ou dono do mundo
    private int deletePlan(ServerPlayer player) {
        Planner.Preview preview = this.preview(player);
        if (preview == null || preview.ref == null) {
            return 0;
        } else if (!ConstructionManager.admin(player)) {
            tell(player, Lang.tr("msg.delete_no_permission"), ChatFormatting.RED);
            return 0;
        }

        Library.Ref ref = preview.ref;
        int n;
        try {
            n = Library.delete(player.server, ref);
        } catch (IOException exception) {
            Civilization.LOG.error("Could not delete plan {}", ref, exception);
            tell(player, Lang.tr("msg.delete_failed"), ChatFormatting.RED);
            return 0;
        }

        if (n == 2) {
            tell(player, Lang.tr("msg.delete_bundled", Names.plan(ref.name())), ChatFormatting.RED);
            return 0;
        } else if (n == 1) {
            tell(player, Lang.tr("msg.not_found"), ChatFormatting.RED);
            return 0;
        }

        tell(player, Lang.tr("msg.deleted", Names.plan(ref.name()), Names.project(ref.project())), ChatFormatting.YELLOW);
        var refs = candidates(player, preview);
        if (refs.isEmpty()) {
            this.cancel(player);
            ScreenPayload.send(player, "close", new CompoundTag());
            return 1;
        }

        preview.ref = refs.stream().filter(r -> r.project().equalsIgnoreCase(ref.project())).findFirst().orElse((Library.Ref)refs.get(0));
        if (preview.anchor != null && preview.dimension == player.serverLevel().dimension()) {
            this.show(player, preview);
        }

        this.openMenu(player);
        return 1;
    }

    private int move(ServerPlayer player, String text, int n) {
        Direction side = player.getDirection();

        Direction otherSide = switch (text) {
            case "forward" -> side;
            case "back" -> side.getOpposite();
            case "left" -> side.getCounterClockWise();
            case "right" -> side.getClockWise();
            case "up" -> Direction.UP;
            default -> Direction.DOWN;
        };
        return this.adjust(player, preview -> preview.anchor = preview.anchor.relative(otherSide, n));
    }

    private int browse(ServerPlayer player, boolean ok, int n) {
        Planner.Preview preview = this.preview(player);
        if (preview == null) {
            return 0;
        } else {
            var refs = candidates(player, preview);
            if (ok) {
                var projects = Library.projects(refs);
                int count = 0;

                for (int i = 0; i < projects.size(); i++) {
                    if (((String)projects.get(i)).equalsIgnoreCase(preview.ref.project())) {
                        count = i;
                    }
                }

                String text = (String)projects.get(Math.floorMod(count + n, projects.size()));
                preview.ref = refs.stream().filter(ref -> ref.project().equalsIgnoreCase(text)).findFirst().orElse((Library.Ref)refs.get(0));
            } else {
                var otherRefs = refs.stream().filter(ref -> ref.project().equalsIgnoreCase(preview.ref.project())).toList();
                preview.ref = (Library.Ref)otherRefs.get(Math.floorMod(otherRefs.indexOf(preview.ref) + n, otherRefs.size()));
            }

            if (preview.anchor != null && preview.dimension == player.serverLevel().dimension()) {
                this.show(player, preview);
            }

            this.openMenu(player);
            return 1;
        }
    }

    void place(ServerPlayer player, BlockPos pos) {
        boolean ok = !this.previews.containsKey(player.getUUID()) || this.previews.get(player.getUUID()).anchor == null;
        Planner.Preview preview = this.preview(player);
        if (preview != null) {
            preview.anchor = pos.immutable();
            preview.dimension = player.serverLevel().dimension();
            preview.pivot = null;
            this.show(player, preview);
            MutableComponent literal = Component.literal("");

            for (MutableComponent text : new MutableComponent[]{
                run("rotate", "rotate"), run("up", "up"), run("down", "down"), run("build", "confirm"), run("cancel", "cancel"), run("menu", "menu")
            }) {
                literal.append(text).append(" ");
            }

            player.sendSystemMessage(literal);
            if (ok) {
                tell(player, Lang.tr("msg.move_hint"), ChatFormatting.GRAY);
            }

            Blueprint load = Library.load(player.server, preview.ref);
            if (load != null && (ok || missingFill(load, preview))) {
                this.openMenu(player);
            }
        }
    }

    private static boolean missingFill(Blueprint blueprint, Planner.Preview preview) {
        int[] fillCounts = blueprint.fillCounts();
        // Os antigos preenchimentos agora são zonas de trabalho (ver Marker): não pedem mais um bloco.
        return false;
    }

    void openMenu(ServerPlayer player) {
        Planner.Preview preview = this.preview(player);
        if (preview != null) {
            Blueprint load = Library.load(player.server, preview.ref);
            if (load == null) {
                tell(player, Lang.tr("msg.plan_unreadable", Names.plan(preview.ref.name())), ChatFormatting.RED);
            } else {
                if (preview.anchor == null || preview.dimension != player.serverLevel().dimension()) {
                    int n = Math.max(load.sizeX(), load.sizeZ()) / 2 + 3;
                    preview.anchor = player.blockPosition().relative(player.getDirection(), n);
                    preview.dimension = player.serverLevel().dimension();
                    preview.pivot = null;
                    this.show(player, preview);
                }

                MinecraftServer server = player.server;
                CompoundTag tag = new CompoundTag();
                ListTag list = new ListTag();

                java.util.LinkedHashSet<String> texts = new java.util.LinkedHashSet<>();
                java.util.TreeSet<Integer> numbers = new java.util.TreeSet<>();
                String text = group(preview.ref);
                for (Library.Ref ref : candidates(player, preview)) {
                    if (ref.project().equalsIgnoreCase(preview.ref.project())) {
                        if (texts.stream().noneMatch(group(ref)::equalsIgnoreCase)) {
                            texts.add(group(ref));
                        }

                        if (group(ref).equalsIgnoreCase(text)) {
                            numbers.add(levelOf(player, ref));
                        }
                    }
                }

                texts.forEach(line -> list.add(StringTag.valueOf(line)));
                tag.put("list", list);
                tag.putString("project", preview.ref.project());
                tag.putString("name", text);
                tag.putString("plan", preview.ref.name());
                tag.putIntArray("levels", numbers.stream().mapToInt(Integer::intValue).toArray());
                tag.putInt("level", load.level());
                tag.putString("category", preview.category == null ? "" : preview.category.key());
                tag.putString("planCategory", Library.category(server, preview.ref).key());
                tag.putBoolean("locked", preview.pivot != null);
                tag.putString("size", load.sizeX() + "x" + load.sizeY() + "x" + load.sizeZ());
                tag.putIntArray("counts", new int[Fill.values().length]);

                for (Fill fill : Fill.values()) {
                    Block block = preview.fills.get(fill);
                    tag.putString(fill.key, block == null ? "" : BuiltInRegistries.BLOCK.getKey(block).toString());
                }

                ScreenPayload.send(player, "build", tag);
            }
        }
    }

    private int fill(ServerPlayer player, String text, Block block) {
        Planner.Preview preview = this.preview(player);
        Fill byKey = Fill.byKey(text);
        if (preview == null) {
            return 0;
        } else if (byKey == null) {
            tell(player, Lang.tr("msg.fill_colors"), ChatFormatting.RED);
            return 0;
        } else if (block != null && Fill.allowed(block)) {
            preview.fills.put(byKey, block);
            if (preview.anchor != null && preview.dimension == player.serverLevel().dimension()) {
                this.show(player, preview);
            }

            tell(player, Lang.tr("msg.fill_set", byKey.label(), block.getName()), ChatFormatting.AQUA);
            return 1;
        } else {
            tell(player, Lang.tr("msg.fill_bad_block"), ChatFormatting.RED);
            return 0;
        }
    }

    private Planner.Placed resolve(ServerPlayer player, Planner.Preview preview) {
        Blueprint load = Library.load(player.server, preview.ref);
        if (load == null) {
            tell(player, Lang.tr("msg.plan_unreadable_big", Names.plan(preview.ref.name())), ChatFormatting.RED);
            return null;
        } else {
            Blueprint rotated = load.rotated(preview.rotation);
            if (preview.pivot != null) {
                for (Blueprint.Piece piece : rotated.pieces()) {
                    if (piece.state().is(preview.pivot)) {
                        return new Planner.Placed(rotated, preview.anchor.subtract(piece.pos()));
                    }
                }
            }

            return new Planner.Placed(rotated, preview.anchor.offset(-rotated.sizeX() / 2, -(rotated.ground() + 1), -rotated.sizeZ() / 2));
        }
    }

    // mostra a planta fantasma num lugar fixo (pedidos do prefeito: "Ver local")
    static void previewAt(ServerPlayer player, Blueprint plan, BlockPos origin) {
        INSTANCE.showPlaced(player, new Planner.Placed(plan, origin));
    }

    static void clearPreview(ServerPlayer player) {
        if (!INSTANCE.previews.containsKey(player.getUUID())) {
            send(player, PreviewPayload.empty());
        }
    }

    private void show(ServerPlayer player, Planner.Preview preview) {
        Planner.Placed resolve = this.resolve(player, preview);
        this.showPlaced(player, resolve);
        if (resolve != null) {
            warnOverlap(player, resolve, preview.pivot != null ? preview.anchor : null);
        }
    }

    // avisa já na prévia, em cima da barra de itens, se a planta bateria em outra construção
    private static void warnOverlap(ServerPlayer player, Planner.Placed placed, BlockPos chosen) {
        Blueprint plan = placed.plan();
        BlockPos middle = placed.origin().offset(plan.sizeX() / 2, 0, plan.sizeZ() / 2);
        VillageData.Village village = VillageData.get(player.server).near(player.serverLevel(), middle, 96);
        if (village == null || !CityProtection.runs(player, village)) {
            return;
        }

        VillageData.House house = plan.level() > 1 && Levels.HOUSE.equals(Levels.target(plan))
            ? Levels.houseToUpgrade(village, plan, chosen, placed.origin())
            : null;
        MutableComponent overlap = Footprints.check(player.serverLevel(), village, plan, placed.origin(), house);
        if (overlap != null) {
            player.displayClientMessage(overlap.withStyle(ChatFormatting.RED), true);
        }
    }

    private void showPlaced(ServerPlayer player, Planner.Placed placed) {
        if (placed != null) {
            Blueprint plan = placed.plan();
            ArrayList<Blueprint.Piece> pieces = new ArrayList<>(plan.pieces());
            pieces.removeIf(piece -> piece.state().isAir());
            var poses = pieces.stream().filter(piece -> piece.state().canOcclude()).map(Blueprint.Piece::pos).collect(Collectors.toSet());
            // o que fica escondido (cercado por blocos sólidos, ou por baixo da planta) não vai pra prévia
            pieces.removeIf(piece -> Arrays.stream(Direction.values()).allMatch(side -> {
                BlockPos pos = piece.pos().relative(side);
                return pos.getY() < 0 || poses.contains(pos);
            }));
            int[] numbers = new int[pieces.size()];
            int[] otherNumbers = new int[pieces.size()];

            for (int i = 0; i < numbers.length; i++) {
                BlockPos pos = ((Blueprint.Piece)pieces.get(i)).pos();
                numbers[i] = pos.getX() + plan.sizeX() * (pos.getZ() + plan.sizeZ() * pos.getY());
                otherNumbers[i] = Block.getId(((Blueprint.Piece)pieces.get(i)).state());
            }

            send(player, new PreviewPayload(placed.origin(), plan.sizeX(), plan.sizeY(), plan.sizeZ(), numbers, otherNumbers));
        }
    }

    private int adjust(ServerPlayer player, Consumer<Planner.Preview> consumer) {
        Planner.Preview preview = this.previews.get(player.getUUID());
        if (preview != null && preview.anchor != null && preview.dimension == player.serverLevel().dimension()) {
            consumer.accept(preview);
            this.show(player, preview);
            return 1;
        } else {
            tell(player, Lang.tr("msg.place_first"), ChatFormatting.RED);
            return 0;
        }
    }

    private int confirm(ServerPlayer player) {
        Planner.Preview preview = this.previews.get(player.getUUID());
        if (preview != null && preview.anchor != null && preview.dimension == player.serverLevel().dimension()) {
            Planner.Placed resolve = this.resolve(player, preview);
            if (resolve == null) {
                return 0;
            } else if (missingFill(resolve.plan(), preview)) {
                tell(player, Lang.tr("msg.pick_fills"), ChatFormatting.RED);
                this.openMenu(player);
                return 0;
            } else {
                BlockPos pos = preview.pivot != null ? preview.anchor : null;
                if (!ConstructionManager.INSTANCE.start(player, resolve.plan(), resolve.origin(), pos)) {
                    return 0;
                } else {
                    this.lastProject.put(player.getUUID(), preview.ref.project());
                    this.previews.remove(player.getUUID());
                    send(player, PreviewPayload.empty());
                    ConstructionManager.INSTANCE.showGhost(player);
                    return 1;
                }
            }
        } else {
            tell(player, Lang.tr("msg.place_first"), ChatFormatting.RED);
            return 0;
        }
    }

    private int cancel(ServerPlayer player) {
        if (this.previews.remove(player.getUUID()) == null && this.selections.remove(player.getUUID()) == null) {
            return ConstructionManager.INSTANCE.cancel(player);
        } else {
            send(player, PreviewPayload.empty());
            ConstructionManager.INSTANCE.showGhost(player);
            tell(player, Lang.tr("msg.marking_cancelled"), ChatFormatting.GRAY);
            return 1;
        }
    }

    private static Command<CommandSourceStack> player(Planner.Action action) {
        return context -> action.run(context.getSource().getPlayerOrException(), context);
    }

    @SubscribeEvent
    public void onCommands(RegisterCommandsEvent event) {
        LiteralArgumentBuilder<CommandSourceStack> then = Commands.literal("plan")
            .then(Commands.literal("window").executes(player((player, context) -> {
                this.openSave(player);
                return 1;
            })))
            .then(
                Commands.literal("save")
                    .then(
                        Commands.argument("project", StringArgumentType.string())
                            .then(
                                Commands.argument("name", StringArgumentType.string())
                                    .executes(
                                        player(
                                            (player, context) -> this.save(
                                                player, StringArgumentType.getString(context, "project"), StringArgumentType.getString(context, "name"), ""
                                            )
                                        )
                                    )
                                    .then(
                                        Commands.argument("category", StringArgumentType.word())
                                            .suggests(
                                                (context, suggestionsBuilder) -> SharedSuggestionProvider.suggest(Arrays.stream(Category.values()).map(Category::key), suggestionsBuilder)
                                            )
                                            .executes(
                                                player(
                                                    (player, context) -> this.save(
                                                        player,
                                                        StringArgumentType.getString(context, "project"),
                                                        StringArgumentType.getString(context, "name"),
                                                        StringArgumentType.getString(context, "category")
                                                    )
                                                )
                                            )
                                            .then(
                                                Commands.argument("level", IntegerArgumentType.integer(1, Levels.MAX))
                                                    .executes(
                                                        player(
                                                            (player, context) -> this.save(
                                                                player,
                                                                StringArgumentType.getString(context, "project"),
                                                                StringArgumentType.getString(context, "name"),
                                                                StringArgumentType.getString(context, "category"),
                                                                IntegerArgumentType.getInteger(context, "level")
                                                            )
                                                        )
                                                    )
                                            )
                                    )
                            )
                    )
            )
            .then(
                Commands.literal("list")
                    .executes(
                        player(
                            (player, context) -> {
                                List<Library.Ref> refs = Library.all(player.server);

                                for (String project : Library.projects(refs)) {
                                    tell(
                                        player,
                                        listed(project, refs),
                                        ChatFormatting.AQUA
                                    );
                                }

                                if (refs.isEmpty()) {
                                    tell(player, Lang.tr("msg.no_plans_saved"), ChatFormatting.AQUA);
                                }

                                return refs.size();
                            }
                        )
                    )
            );
        LiteralArgumentBuilder<CommandSourceStack> literalArgumentBuilder = Commands.literal("build")
            .then(
                Commands.literal("rotate")
                    .executes(player((player, context) -> this.adjust(player, preview -> preview.rotation = preview.rotation.getRotated(Rotation.CLOCKWISE_90))))
            )
            .then(Commands.literal("delete").executes(player((player, context) -> this.deletePlan(player))))
            .then(
                Commands.literal("level")
                    .then(
                        Commands.argument("level", IntegerArgumentType.integer(1, Levels.MAX))
                            .executes(player((player, context) -> this.chooseLevel(player, IntegerArgumentType.getInteger(context, "level"))))
                    )
            )
            .then(Commands.literal("up").executes(player((player, context) -> this.adjust(player, preview -> preview.anchor = preview.anchor.above()))))
            .then(Commands.literal("down").executes(player((player, context) -> this.adjust(player, preview -> preview.anchor = preview.anchor.below()))))
            .then(
                Commands.literal("project")
                    .then(Commands.literal("prev").executes(player((player, context) -> this.browse(player, true, -1))))
                    .then(Commands.literal("next").executes(player((player, context) -> this.browse(player, true, 1))))
            )
            .then(
                Commands.literal("plan")
                    .then(Commands.literal("prev").executes(player((player, context) -> this.browse(player, false, -1))))
                    .then(Commands.literal("next").executes(player((player, context) -> this.browse(player, false, 1))))
            )
            .then(Commands.literal("category").executes(player((player, context) -> this.cycleCategory(player))))
            .then(this.mover())
            .then(
                Commands.literal("choose")
                    .then(
                        Commands.argument("project", StringArgumentType.string())
                            .then(
                                Commands.argument("name", StringArgumentType.string())
                                    .executes(
                                        player(
                                            (player, context) -> this.choose(
                                                player, StringArgumentType.getString(context, "project"), StringArgumentType.getString(context, "name")
                                            )
                                        )
                                    )
                            )
                    )
            )
            .then(Commands.literal("menu").executes(player((player, context) -> {
                this.openMenu(player);
                return 1;
            })))
            .then(
                Commands.literal("fill")
                    .then(
                        Commands.argument("color", StringArgumentType.word())
                            .suggests((context, suggestionsBuilder) -> CommandWords.suggest(context.getSource(), suggestionsBuilder, Arrays.stream(Fill.values()).map(fill -> fill.key).toList()))
                            .executes(
                                player(
                                    (player, context) -> this.fill(
                                        player,
                                        StringArgumentType.getString(context, "color"),
                                        player.getMainHandItem().getItem() instanceof BlockItem blockItem ? blockItem.getBlock() : null
                                    )
                                )
                            )
                            .then(
                                Commands.argument("block", ResourceLocationArgument.id())
                                    .executes(
                                        player(
                                            (player, context) -> this.fill(
                                                player,
                                                StringArgumentType.getString(context, "color"),
                                                BuiltInRegistries.BLOCK.getOptional(ResourceLocationArgument.getId(context, "block")).orElse(null)
                                            )
                                        )
                                    )
                            )
                    )
            )
            .then(Commands.literal("confirm").executes(player((player, context) -> this.confirm(player))))
            .then(Commands.literal("cancel").executes(player((player, context) -> this.cancel(player))))
            .then(Commands.literal("materials").executes(player((player, context) -> {
                ConstructionManager.INSTANCE.materials(player);
                return 1;
            })).then(Commands.argument("site", com.mojang.brigadier.arguments.IntegerArgumentType.integer(0)).executes(c -> {
                ConstructionManager.INSTANCE.materials(c.getSource().getPlayerOrException(), com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "site"));
                return 1;
            })))
            .then(Commands.literal("status").executes(player((player, context) -> ConstructionManager.INSTANCE.status(player))))
            .then(Commands.literal("finish").executes(player((player, context) -> ConstructionManager.INSTANCE.finishNow(player, null)))
                .then(Commands.argument("chest", BlockPosArgument.blockPos()).executes(c ->
                    ConstructionManager.INSTANCE.finishNow(c.getSource().getPlayerOrException(), BlockPosArgument.getBlockPos(c, "chest")))))
            .then(Commands.literal("free").executes(player((player, context) -> ConstructionManager.INSTANCE.free(player)))
                .then(Commands.argument("site", com.mojang.brigadier.arguments.IntegerArgumentType.integer(0)).executes(c ->
                    ConstructionManager.INSTANCE.free(c.getSource().getPlayerOrException(), com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(c, "site")))));
        event.getDispatcher().register(Commands.literal("civilization").then(then).then(literalArgumentBuilder));
    }

    private LiteralArgumentBuilder<CommandSourceStack> mover() {
        LiteralArgumentBuilder<CommandSourceStack> literal = Commands.literal("move");

        for (String text : new String[]{"forward", "back", "left", "right", "up", "down"}) {
            literal.then(
                Commands.literal(text)
                    .executes(player((player, context) -> this.move(player, text, 1)))
                    .then(
                        Commands.argument("steps", IntegerArgumentType.integer(1, 32))
                            .executes(player((player, context) -> this.move(player, text, IntegerArgumentType.getInteger(context, "steps"))))
                    )
            );
        }

        return literal;
    }

    @SubscribeEvent
    public void onLogout(PlayerLoggedOutEvent event) {
        this.selections.remove(event.getEntity().getUUID());
        this.previews.remove(event.getEntity().getUUID());
        this.lastProject.remove(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public void onDimension(PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            send(player, PreviewPayload.empty());
        }
    }

    private static void send(ServerPlayer player, PreviewPayload previewPayload) {
        PacketDistributor.sendToPlayer(player, previewPayload);
    }

    private static MutableComponent run(String text, String line) {
        return button(Lang.tr("button." + text), ClickEvent.Action.RUN_COMMAND, "/civilization build " + line);
    }

    static MutableComponent button(Component text, ClickEvent.Action action, String line) {
        return Component.literal("[")
            .append(text)
            .append("]")
            .withStyle(style -> style.withColor(ChatFormatting.YELLOW).withClickEvent(new ClickEvent(action, line)));
    }

    private static void tell(ServerPlayer player, MutableComponent text, ChatFormatting chatFormatting) {
        player.sendSystemMessage(text.withStyle(chatFormatting));
    }

    private interface Action {
        int run(ServerPlayer player, CommandContext<CommandSourceStack> context) throws CommandSyntaxException;
    }

    private record Placed(Blueprint plan, BlockPos origin) {
    }

    private static final class Preview {
        Library.Ref ref;
        Rotation rotation = Rotation.NONE;
        BlockPos anchor;
        ResourceKey<Level> dimension;
        Block pivot;
        // nível da planta a mostrar pra construção (0 = qualquer)
        int level;
        Category category;
        final Map<Fill, Block> fills = new EnumMap<>(Fill.class);
    }

    private record Selection(ResourceKey<Level> dimension, BlockPos first, BlockPos second) {
    }
}
