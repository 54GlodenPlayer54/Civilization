package com.civilization;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Trabalho de verdade nas zonas das construções:
 * azul = plantio (fazendeiro planta e colhe, lenhador planta mudas e corta as árvores),
 * vermelho = quebra constante (o minerador também desce o poço por baixo dele),
 * amarelo = colocação (o minerador põe escadas e calço atrás delas).
 */
final class ZoneWork {
    private static final int SKIP_TICKS = 1200;
    // espera menor quando só falta a semente, a muda ou o pedregulho
    private static final int MATERIAL_TICKS = 200;
    private static final int GIVE_UP = 12;
    private static final int WALK_LIMIT = 90;

    enum Kind { BREAK, HARVEST, STAIR, SUPPORT, TILL, CROP, SAPLING, MEAL, COMPOST }

    record Task(BlockPos pos, Kind kind, Direction facing) {
        Task(BlockPos pos, Kind kind) {
            this(pos, kind, null);
        }
    }

    private static final Item[] SEEDS = {Items.WHEAT_SEEDS, Items.CARROT, Items.POTATO, Items.BEETROOT_SEEDS};
    private static final Set<Item> SUPPORT = Set.of(
        Items.COBBLESTONE, Items.COBBLED_DEEPSLATE, Items.STONE, Items.DEEPSLATE, Items.ANDESITE, Items.DIORITE, Items.GRANITE,
        Items.TUFF, Items.DIRT, Items.NETHERRACK
    );

    // as zonas que esse emprego usa, ou null se a construção não tem nenhuma (aí vale o trabalho antigo)
    static Zones zonesFor(VillageData.Village village, Job job) {
        Zones zones = village.zones.get(job.blockId);
        if (zones == null || !village.works.containsKey(job)) {
            return null;
        }
        boolean any = switch (job) {
            case MINERADOR -> !zones.get(Marker.BREAK).isEmpty() || !zones.get(Marker.PLACE).isEmpty();
            case FAZENDEIRO, LENHADOR, APRICORN -> !zones.get(Marker.PLANT).isEmpty() || !zones.get(Marker.BREAK).isEmpty();
            default -> !zones.get(Marker.BREAK).isEmpty();
        };
        return any ? zones : null;
    }

    // Um segundo de trabalho. Devolve true se mudou alguma coisa que precise ser salva
    static boolean work(
        ServerLevel level, VillageData.Village village, VillageData.Resident res, Mob mob, Zones zones, Errands.Store store, float slow,
        Consumer<Component> complain
    ) {
        long now = level.getGameTime();
        res.zoneSkip.values().removeIf(until -> until < now);
        List<Container> stock = new ArrayList<>();
        stock.add(res.items);

        List<Task> tasks = tasks(level, village, res, zones, now);
        tasks.removeIf(t -> res.zoneSkip.containsKey(t.pos()));
        if (tasks.isEmpty()) {
            // tudo plantado e colhido: aduba o que está crescendo e faz mais adubo na composteira
            Compost.tasks(level, village, res, zones, store, tasks);
            tasks.removeIf(t -> res.zoneSkip.containsKey(t.pos()));
            if (res.errand != null) {
                reset(level, res, mob);
                res.zoneSpot = null;
                return false;
            }
        }
        if (res.job == Job.MINERADOR) {
            // minério que a picareta atual não consegue tirar (ex.: ferro com picareta de madeira) fica para depois
            ItemStack pick = res.hand();
            boolean[] weak = {false};
            tasks.removeIf(t -> {
                BlockState st = level.getBlockState(t.pos());
                if (t.kind() == Kind.BREAK && isOre(st) && st.requiresCorrectToolForDrops() && !pick.isCorrectToolForDrops(st)) {
                    weak[0] = true;
                    return true;
                }
                return false;
            });
            if (weak[0]) {
                complain.accept(Lang.tr("say.need_better_pick"));
            }
        }
        if (tasks.isEmpty()) {
            int waited = res.zoneTarget == null ? res.zoneWait : 0;
            reset(level, res, mob);
            res.zoneWait = waited;
            res.zoneSpot = null;
            return collect(level, zones, res, mob, true);
        }

        Task task = null;
        for (Task t : tasks) {
            if (t.pos().equals(res.zoneTarget)) {
                task = t;
                break;
            }
        }
        if (task == null) {
            // plantar vem primeiro (arar e pôr a semente ou a muda); depois colher e quebrar. Entre iguais, o mais perto
            Vec3 at = mob.position();
            task = tasks.stream().min(java.util.Comparator.<Task>comparingInt(t -> plants(t.kind()) ? 0 : 1)
                .thenComparingDouble(t -> at.distanceToSqr(Vec3.atCenterOf(t.pos())))).get();
            reset(level, res, mob);
            res.zoneTarget = task.pos();
            res.zoneSpot = null;
        }

        Predicate<ItemStack> need = material(level, task, res.job, Reference.of(village, res.job));
        if (need != null && Storage.count(stock, need) == 0) {
            if (Errands.fetch(level, res, store, need, 64)) {
                // tem no armazém: vai lá buscar a pé
                res.zoneSpot = null;
                return false;
            }

            complain.accept(Lang.tr(missing(task.kind())));
            skip(res, task.pos(), now);
            // só falta o item: tenta de novo logo, para buscar assim que ele chegar no armazém
            res.zoneSkip.put(task.pos(), now + MATERIAL_TICKS);
            if (task.kind() == Kind.SAPLING) {
                // sem muda para nenhuma cova: não perde um segundo em cada uma, segue com as árvores
                for (Task t : tasks) {
                    if (t.kind() == Kind.SAPLING && Storage.count(stock, material(level, t, res.job, Reference.of(village, res.job))) == 0) {
                        res.zoneSkip.put(t.pos(), now + MATERIAL_TICKS);
                    }
                }
                return work(level, village, res, mob, zones, store, slow, complain);
            }
            return false;
        } else if (need != null) {
            res.notes.remove("civilization." + missing(task.kind()));
        }

        double reach = res.job == Job.LENHADOR || res.job == Job.APRICORN ? 72.0 : 30.0;
        // o lenhador corta de pé no chão, por mais alta que a árvore seja
        boolean felling = res.job == Job.LENHADOR && task.kind() == Kind.BREAK;
        if (mob.position().distanceToSqr(Vec3.atCenterOf(task.pos())) > reach && !(felling && Felling.reaches(mob, task.pos()))) {
            if (res.zoneSpot == null || mob.blockPosition().equals(res.zoneSpot)) {
                res.zoneSpot = felling && !zones.get(Marker.PLANT).isEmpty() ? Felling.stand(level, task.pos(), mob, zones.get(Marker.PLANT).get(0).getY())
                    : stand(level, task.pos(), mob, reach, res.job == Job.APRICORN || res.job == Job.LENHADOR ? -8 : -2);
                if (res.zoneSpot == null) {
                    skip(res, task.pos(), now);
                    return false;
                }
            }
            if (late(res, mob)) {
                // não consegue chegar: deixa esta para depois e vai fazer outra
                Walking.stop(mob);
                skip(res, task.pos(), now);
            }
            return false;
        }

        res.zoneSpot = mob.blockPosition();
        res.zoneWait = 0;
        Walking.stop(mob);
        BlockPos pos = task.pos();
        mob.getLookControl().setLookAt(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
        boolean done = switch (task.kind()) {
            case BREAK, HARVEST -> dig(level, village, res, mob, task, stock, slow);
            case STAIR -> {
                ItemStack item = Storage.takeOne(stock, need);
                level.setBlock(pos, Blocks.COBBLESTONE_STAIRS.defaultBlockState().setValue(StairBlock.FACING, task.facing()), 3);
                level.playSound(null, pos, SoundEvents.STONE_PLACE, SoundSource.BLOCKS, 1.0F, 1.0F);
                yield !item.isEmpty();
            }
            case SUPPORT -> {
                ItemStack item = Storage.takeOne(stock, need);
                Block block = item.getItem() instanceof BlockItem bi ? bi.getBlock() : Blocks.COBBLESTONE;
                level.setBlock(pos, block.defaultBlockState(), 3);
                level.playSound(null, pos, SoundEvents.STONE_PLACE, SoundSource.BLOCKS, 1.0F, 1.0F);
                yield true;
            }
            case TILL -> {
                level.setBlock(pos, Blocks.FARMLAND.defaultBlockState(), 3);
                level.playSound(null, pos, SoundEvents.HOE_TILL, SoundSource.BLOCKS, 1.0F, 1.0F);
                yield true;
            }
            case CROP, SAPLING -> plant(level, pos, stock, need);
            case MEAL -> Compost.fertilize(level, res, pos);
            case COMPOST -> Compost.fill(level, village, res, pos);
        };
        if (!done && (task.kind() == Kind.MEAL || task.kind() == Kind.COMPOST)) {
            res.zoneTarget = null;
        }
        if (done) {
            mob.swing(InteractionHand.MAIN_HAND);
            if (task.kind() != Kind.BREAK && task.kind() != Kind.HARVEST || res.zoneProgress == 0) {
                res.zoneTarget = null;
            }
            collect(level, zones, res, mob, false);
        }
        return done;
    }

    private static void reset(ServerLevel level, VillageData.Resident res, Mob mob) {
        if (res.zoneTarget != null && res.zoneProgress > 0) {
            level.destroyBlockProgress(mob.getId(), res.zoneTarget, -1);
        }
        res.zoneTarget = null;
        res.zoneProgress = 0;
        res.zoneWait = 0;
    }

    private static String missing(Kind kind) {
        return switch (kind) {
            case CROP -> "say.need_seeds";
            case SAPLING -> "say.need_saplings";
            default -> "say.need_cobble";
        };
    }

    // demorou demais para chegar (quem ainda está andando tem mais tempo)
    private static boolean late(VillageData.Resident res, Mob mob) {
        return ++res.zoneWait > (Walking.walking(mob) ? WALK_LIMIT : GIVE_UP);
    }

    private static void skip(VillageData.Resident res, BlockPos pos, long now) {
        res.zoneSkip.put(pos, now + SKIP_TICKS);
        res.zoneTarget = null;
        res.zoneSpot = null;
        res.zoneProgress = 0;
        res.zoneWait = 0;
    }

    private static Predicate<ItemStack> material(ServerLevel level, Task task, Job job, Item ref) {
        if (task.kind() == Kind.CROP) {
            // semente de qualquer mod; com referência na mesa de trabalho, só ela
            return s -> (ref != null ? s.is(ref) : Reference.seed(s)) && s.getComponentsPatch().isEmpty();
        }
        if (task.kind() == Kind.SAPLING) {
            Predicate<ItemStack> kind = ref != null ? s -> s.is(ref) : job == Job.APRICORN ? Reference::apricornSapling : Reference::sapling;
            return s -> kind.test(s) && s.getItem() instanceof BlockItem bi && bi.getBlock().defaultBlockState().canSurvive(level, task.pos());
        }
        return switch (task.kind()) {
            case STAIR -> s -> s.is(Items.COBBLESTONE_STAIRS) || s.is(Items.COBBLESTONE);
            case SUPPORT -> s -> SUPPORT.contains(s.getItem()) && s.getComponentsPatch().isEmpty();
            case CROP -> s -> {
                for (Item seed : SEEDS) {
                    if (s.is(seed)) {
                        return true;
                    }
                }
                return false;
            };
            case SAPLING -> s -> s.is(ItemTags.SAPLINGS)
                && s.getItem() instanceof BlockItem bi && !isApricornSapling(bi.getBlock())
                && bi.getBlock().defaultBlockState().canSurvive(level, task.pos());
            default -> null;
        };
    }

    private static boolean plant(ServerLevel level, BlockPos pos, List<Container> stock, Predicate<ItemStack> need) {
        ItemStack item = Storage.takeOne(stock, need);
        if (!(item.getItem() instanceof BlockItem bi)) {
            return false;
        }
        BlockState state = bi.getBlock().defaultBlockState();
        if (!state.canSurvive(level, pos)) {
            Storage.insert(stock, item);
            return false;
        }
        level.setBlock(pos, state, 3);
        level.playSound(null, pos, SoundEvents.CROP_PLANTED, SoundSource.BLOCKS, 1.0F, 1.0F);
        return true;
    }

    private static boolean dig(
        ServerLevel level, VillageData.Village village, VillageData.Resident res, Mob mob, Task task, List<Container> stock, float slow
    ) {
        BlockPos pos = task.pos();
        BlockState state = level.getBlockState(pos);
        float hardness = Math.max(0.0F, state.getDestroySpeed(level, pos));
        // folha com tesoura (se já tem mudas de sobra): sai inteira, para o fazendeiro fazer adubo
        boolean shear = shears(res) && leaf(state) && res.hold(s -> ToolKind.SHEARS.matches(s));
        if (!shear && res.job.tool != null) {
            res.hold(s -> s.is(res.job.tool));
        }
        ItemStack tool = res.hand();
        int ticks = ConstructionManager.breakTicks(level, state, hardness, tool);
        res.zoneProgress += Math.max(2, Math.round(20.0F / Math.max(0.25F, slow)));
        if (res.zoneProgress < ticks) {
            level.destroyBlockProgress(mob.getId(), pos, res.zoneProgress * 10 / ticks);
            mob.swing(InteractionHand.MAIN_HAND);
            return false;
        }

        res.zoneProgress = 0;
        level.destroyBlockProgress(mob.getId(), pos, -1);
        Item replant = state.getBlock() instanceof CropBlock ? state.getBlock().asItem() : null;
        for (ItemStack drop : Block.getDrops(state, level, pos, null, mob, tool)) {
            keep(level, res, pos, drop);
        }
        level.levelEvent(2001, pos, Block.getId(state));
        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
        if (!tool.isEmpty() && hardness > 0.0F) {
            tool.hurtAndBreak(1, level, mob, item -> {});
            res.items.setChanged();
        }
        boolean sweep = res.job == Job.LENHADOR && Felling.looseLeaf(state);
        if (shear || sweep) {
            // a tesoura é rápida: corta junto até 3 folhas encostadas; copa sem tronco se desmancha até 8 de cada vez
            int more = sweep ? 8 : 3;
            for (BlockPos q : BlockPos.betweenClosed(pos.offset(-1, -1, -1), pos.offset(1, 1, 1))) {
                BlockPos p = q.immutable();
                BlockState near = level.getBlockState(p);
                if (more > 0 && (sweep ? Felling.looseLeaf(near) : leaf(near) && !tool.isEmpty())) {
                    more--;
                    for (ItemStack drop : Block.getDrops(near, level, p, null, mob, tool)) {
                        keep(level, res, pos, drop);
                    }
                    level.levelEvent(2001, p, Block.getId(near));
                    level.setBlock(p, Blocks.AIR.defaultBlockState(), 3);
                    if (shear && !tool.isEmpty()) {
                        tool.hurtAndBreak(1, level, mob, item -> {});
                    }
                }
            }
        }
        if (task.kind() == Kind.HARVEST && replant != null) {
            Item seed = replant;
            plant(level, pos, stock, s -> s.is(seed));
        }
        return true;
    }

    // guarda na mochila; o que não cabe cai no chão ali mesmo
    private static void keep(ServerLevel level, VillageData.Resident res, BlockPos pos, ItemStack stack) {
        Storage.insert(res.items, stack);
        if (!stack.isEmpty()) {
            Block.popResource(level, pos, stack);
        }
    }

    // trabalho de plantar: vem antes de colher, quebrar e entregar
    private static boolean plants(Kind kind) {
        return kind == Kind.TILL || kind == Kind.CROP || kind == Kind.SAPLING;
    }

    // nada para fazer agora: tudo plantado, colhido e adubado com o que ele tem na mochila
    static boolean idle(ServerLevel level, VillageData.Village village, VillageData.Resident res, Zones zones) {
        List<Task> tasks = tasks(level, village, res, zones, level.getGameTime());
        if (tasks.isEmpty()) {
            Compost.tasks(level, village, res, zones, null, tasks);
        }
        return tasks.stream().allMatch(t -> res.zoneSkip.containsKey(t.pos()));
    }

    // o fazendeiro ainda tem terra para arar ou semear e semente para isso (na mochila ou no armazém)?
    static boolean planting(ServerLevel level, VillageData.Village village, VillageData.Resident res, Zones zones, Errands.Store store) {
        long now = level.getGameTime();
        Item ref = Reference.of(village, res.job);
        for (Task t : tasks(level, village, res, zones, now)) {
            if (!plants(t.kind()) || res.zoneSkip.getOrDefault(t.pos(), 0L) >= now) {
                continue;
            }

            if (t.kind() == Kind.TILL) {
                return true;
            }

            Predicate<ItemStack> need = material(level, t, res.job, ref);
            return res.has(need) || store != null && Storage.count(store.containers(), need) > 0;
        }

        return false;
    }

    /**
     * Recolhe itens caídos perto do morador (mudas e maçãs das folhas, colheita que caiu...).
     * walk = sem mais nada para fazer, anda até o item caído mais perto dentro da área.
     */
    private static boolean collect(ServerLevel level, Zones zones, VillageData.Resident res, Mob mob, boolean walk) {
        if (res.job != Job.LENHADOR && res.job != Job.FAZENDEIRO && res.job != Job.APRICORN) {
            return false;
        }
        List<BlockPos> plant = zones.get(Marker.PLANT);
        if (plant.isEmpty()) {
            return false;
        }
        AABB box = new AABB(plant.get(0));
        for (BlockPos p : plant) {
            box = box.minmax(new AABB(p));
        }
        boolean any = false;
        ItemEntity far = null;
        for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, box.inflate(4.0, 3.0, 4.0), e -> e.isAlive() && !e.hasPickUpDelay())) {
            double dx = item.getX() - mob.getX(), dz = item.getZ() - mob.getZ();
            if (dx * dx + dz * dz > 12.0 || Math.abs(item.getY() - mob.getY()) > 4.0) {
                if (!res.zoneSkip.containsKey(item.blockPosition()) && (far == null || item.distanceToSqr(mob) < far.distanceToSqr(mob))) {
                    far = item;
                }
                continue;
            }
            ItemStack stack = item.getItem().copy();
            int before = stack.getCount();
            Storage.insert(res.items, stack);
            if (stack.getCount() != before) {
                any = true;
                if (stack.isEmpty()) {
                    item.discard();
                } else {
                    item.setItem(stack);
                }
            }
        }
        if (walk && !any && far != null && Storage.space(res.items)) {
            BlockPos at = far.blockPosition();
            if (late(res, mob)) {
                res.zoneSkip.put(at, level.getGameTime() + SKIP_TICKS);
                res.zoneWait = 0;
            } else {
                res.zoneSpot = stand(level, at, mob, 11.0, -4);
                if (res.zoneSpot == null) {
                    res.zoneSkip.put(at, level.getGameTime() + SKIP_TICKS);
                }
            }
        }
        return any;
    }

    private static BlockPos stand(ServerLevel level, BlockPos target, Mob mob, double reach, int down) {
        Pathfinder.Terrain terrain = Walking.terrain(level, null);
        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;
        for (int dy = down; dy <= 3; dy++) {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    int x = target.getX() + dx;
                    int y = target.getY() + dy;
                    int z = target.getZ() + dz;
                    if (dx == 0 && dz == 0 && (dy == 0 || dy == -1)) {
                        continue;
                    }
                    if (!Pathfinder.standable(terrain, x, y, z)) {
                        continue;
                    }
                    BlockPos p = new BlockPos(x, y, z);
                    double d = Vec3.atBottomCenterOf(p).distanceToSqr(Vec3.atCenterOf(target));
                    if (d > reach) {
                        continue;
                    }
                    double score = d + (y < target.getY() ? 4.0 : 0.0) + (dx == 0 && dz == 0 ? 3.0 : 0.0) + mob.blockPosition().distSqr(p) * 0.01;
                    if (score < bestScore) {
                        bestScore = score;
                        best = p;
                    }
                }
            }
        }
        return best;
    }

    // o que fazer ----------------

    // folha de árvore de verdade (não a que alguém colocou de enfeite)
    private static boolean leaf(BlockState state) {
        return state.getBlock() instanceof net.minecraft.world.level.block.LeavesBlock && !state.getValue(net.minecraft.world.level.block.LeavesBlock.PERSISTENT);
    }

    // Lenhador com tesoura e mudas de sobra: corta as folhas inteiras. Sem mudas, quebra as folhas para conseguir mudas
    static boolean shears(VillageData.Resident res) {
        return res.job == Job.LENHADOR && res.has(s -> ToolKind.SHEARS.matches(s)) && Storage.count(res.items, Reference::sapling) >= 3;
    }

    static List<Task> tasks(ServerLevel level, VillageData.Village village, VillageData.Resident res, Zones zones, long now) {
        Job job = res.job;
        Block ref = village == null ? null : Reference.block(village, job);
        List<Task> out = new ArrayList<>();
        switch (job) {
            case MINERADOR -> mine(level, zones, now, out);
            case FAZENDEIRO -> {
                farm(level, zones, out, ref);
                breakRed(level, zones, out);
            }
            case LENHADOR -> {
                forest(level, village, zones, out, shears(res));
                breakRed(level, zones, out);
            }
            case APRICORN -> {
                orchard(level, zones, out, ref);
                breakRed(level, zones, out);
            }
            default -> breakRed(level, zones, out);
        }
        return out;
    }

    private static void breakRed(ServerLevel level, Zones zones, List<Task> out) {
        for (BlockPos p : zones.get(Marker.BREAK)) {
            if (breakable(level, p)) {
                out.add(new Task(p, Kind.BREAK));
            }
        }
    }

    private static void farm(ServerLevel level, Zones zones, List<Task> out, Block ref) {
        for (BlockPos p : zones.get(Marker.PLANT)) {
            if (!level.isLoaded(p)) {
                continue;
            }
            BlockState state = level.getBlockState(p);
            BlockState soil = level.getBlockState(p.below());
            if (state.getBlock() instanceof CropBlock crop) {
                if (crop.isMaxAge(state) && (ref == null || state.is(ref))) {
                    out.add(new Task(p, Kind.HARVEST));
                }
            } else if (state.isAir()) {
                if (soil.is(Blocks.FARMLAND)) {
                    out.add(new Task(p, Kind.CROP));
                } else if (soil.is(Blocks.DIRT) || soil.is(Blocks.GRASS_BLOCK) || soil.is(Blocks.DIRT_PATH) || soil.is(Blocks.COARSE_DIRT)) {
                    out.add(new Task(p.below(), Kind.TILL));
                }
            } else if (state.canBeReplaced() && state.getFluidState().isEmpty()) {
                out.add(new Task(p, Kind.BREAK));
            }
        }
    }

    private static void forest(ServerLevel level, VillageData.Village village, Zones zones, List<Task> out, boolean shears) {
        Set<BlockPos> cut = new java.util.LinkedHashSet<>();
        for (BlockPos p : zones.get(Marker.PLANT)) {
            if (!level.isLoaded(p)) {
                continue;
            }
            if (Felling.foot(level, p) != null) {
                if (shears) {
                    // tosa a copa junto com os galhos
                    for (BlockPos q : BlockPos.betweenClosed(p.offset(-3, 1, -3), p.offset(3, 7, 3))) {
                        if (leaf(level.getBlockState(q))) {
                            cut.add(q.immutable());
                        }
                    }
                }
                continue;
            }
            BlockState state = level.getBlockState(p);
            if (state.isAir()) {
                if (level.getBlockState(p.below()).is(BlockTags.DIRT)) {
                    out.add(new Task(p, Kind.SAPLING));
                }
            } else if ((state.canBeReplaced() || state.is(BlockTags.LEAVES)) && state.getFluidState().isEmpty()) {
                cut.add(p);
            }
        }
        cut.addAll(Felling.next(level, village, zones));
        for (BlockPos p : cut) {
            out.add(new Task(p, Kind.BREAK));
        }
    }

    // muda de Apricorn do Cobblemon (cobblemon:*_apricorn_sapling)
    static boolean isApricornSapling(Block block) {
        var key = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block);
        return key.getNamespace().equals("cobblemon") && key.getPath().endsWith("_apricorn_sapling");
    }

    // fruto de Apricorn do Cobblemon (cobblemon:*_apricorn) já maduro (idade máxima)
    static boolean ripeApricorn(BlockState state) {
        var key = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (!key.getNamespace().equals("cobblemon") || !key.getPath().endsWith("_apricorn")) {
            return false;
        }
        for (var prop : state.getProperties()) {
            if (prop.getName().equals("age") && prop instanceof net.minecraft.world.level.block.state.properties.IntegerProperty age) {
                return state.getValue(age) >= age.getPossibleValues().stream().mapToInt(Integer::intValue).max().orElse(0);
            }
        }
        return false;
    }

    /**
     * Pomar de Apricorn: cada Zona de Plantio é o lugar de uma árvore. Sem nada lá, planta uma muda de Apricorn;
     * com a árvore crescida, colhe os frutos maduros que nascem nas folhas em volta (lugares aleatórios).
     */
    private static void orchard(ServerLevel level, Zones zones, List<Task> out, Block ref) {
        // com uma muda de referência (ex.: red_apricorn_sapling), só colhe o fruto da mesma cor (red_apricorn)
        String fruit = ref == null ? null : net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(ref).getPath().replace("_sapling", "");
        for (BlockPos p : zones.get(Marker.PLANT)) {
            if (!level.isLoaded(p)) {
                continue;
            }
            BlockState state = level.getBlockState(p);
            if (state.isAir()) {
                if (level.getBlockState(p.below()).is(BlockTags.DIRT)) {
                    out.add(new Task(p, Kind.SAPLING));
                }
                continue;
            }
            if (!state.is(BlockTags.LOGS)) {
                continue;
            }
            for (BlockPos q : BlockPos.betweenClosed(p.offset(-3, 0, -3), p.offset(3, 9, 3))) {
                BlockState fruitState = level.getBlockState(q);
                if (ripeApricorn(fruitState)
                    && (fruit == null || net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(fruitState.getBlock()).getPath().equals(fruit))) {
                    out.add(new Task(q.immutable(), Kind.HARVEST));
                }
            }
        }
    }

    private static void mine(ServerLevel level, Zones zones, long now, List<Task> out) {
        Zones.Mine m = zones.mine();
        if (m.shaft.isEmpty()) {
            return;
        }
        // Dentro da planta: vermelho sempre limpo, amarelo com escada.
        for (BlockPos p : m.red) {
            if (m.stairAt(p.getX(), p.getY(), p.getZ()) == null && m.stairAt(p.getX(), p.getY() + 1, p.getZ()) == null && breakable(level, p)) {
                out.add(new Task(p, Kind.BREAK));
            }
        }
        for (BlockPos p : m.yellow) {
            Zones.Step s = m.stairAt(p.getX(), p.getY(), p.getZ());
            if (s != null) {
                stair(level, m, p, s, out);
            } else if (breakable(level, p)) {
                out.add(new Task(p, Kind.BREAK));
            }
        }
        if (!out.isEmpty()) {
            return;
        }

        // Minérios achados nas paredes do poço: tira todos antes de descer mais.
        zones.ores.removeIf(p -> !level.isLoaded(p) || !isOre(level.getBlockState(p)));
        for (BlockPos p : zones.ores) {
            if (!nearLiquid(level, p)) {
                out.add(new Task(p, Kind.BREAK));
            }
        }
        if (!out.isEmpty()) {
            return;
        }

        // Abaixo da planta: desce uma camada por vez.
        int floor = level.getMinBuildHeight() + 6;
        if (now - zones.checkedAt > 1200L || zones.checkedLayer >= m.bottomY) {
            zones.checkedAt = now;
            zones.checkedLayer = m.bottomY - 1;
        }
        for (int y = zones.checkedLayer; y >= floor; y--) {
            boolean diggable = layer(level, m, y, out);
            if (!out.isEmpty()) {
                zones.checkedLayer = y;
                return;
            }
            // camada pronta: procura minérios nas paredes em volta dela
            if (scanOres(level, m, zones, y)) {
                zones.checkedLayer = y;
                return;
            }
            if (!diggable) {
                break;
            }
        }
        zones.checkedLayer = floor;
    }

    // até onde (em blocos, para fora do poço) o minerador procura minério
    private static final int ORE_RANGE = 3;

    static boolean isOre(BlockState state) {
        return state.is(net.neoforged.neoforge.common.Tags.Blocks.ORES);
    }

    // minério do lado de água ou lava fica para depois: abrir o buraco inundaria o poço
    private static boolean nearLiquid(ServerLevel level, BlockPos p) {
        for (Direction d : Direction.values()) {
            if (!level.getFluidState(p.relative(d)).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static int distanceToShaft(Zones.Mine m, int x, int z) {
        int best = Integer.MAX_VALUE;
        for (long key : m.shaft) {
            int sx = (int)(key >> 32);
            int sz = (int)key;
            best = Math.min(best, Math.max(Math.abs(sx - x), Math.abs(sz - z)));
        }
        return best;
    }

    /**
     * Procura minério nas paredes de uma camada já cavada (até ORE_RANGE blocos para fora do poço) e segue o veio
     * (blocos de minério encostados), sem sair desse limite. Devolve true se achou algum novo.
     */
    private static boolean scanOres(ServerLevel level, Zones.Mine m, Zones zones, int y) {
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        for (long key : m.shaft) {
            int x = (int)(key >> 32);
            int z = (int)key;
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x);
            minZ = Math.min(minZ, z);
            maxZ = Math.max(maxZ, z);
        }
        boolean found = false;
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        for (int x = minX - ORE_RANGE; x <= maxX + ORE_RANGE; x++) {
            for (int z = minZ - ORE_RANGE; z <= maxZ + ORE_RANGE; z++) {
                if (m.inShaft(x, z)) {
                    continue;
                }
                BlockPos p = new BlockPos(x, y, z);
                if (level.isLoaded(p) && isOre(level.getBlockState(p)) && distanceToShaft(m, x, z) <= ORE_RANGE && zones.ores.add(p)) {
                    queue.add(p);
                    found = true;
                }
            }
        }
        // segue o veio para cima e para baixo também
        int guard = 0;
        while (!queue.isEmpty() && guard++ < 256) {
            BlockPos p = queue.poll();
            for (Direction d : Direction.values()) {
                BlockPos n = p.relative(d);
                if (Math.abs(n.getY() - y) <= ORE_RANGE && !m.inShaft(n.getX(), n.getZ()) && distanceToShaft(m, n.getX(), n.getZ()) <= ORE_RANGE
                    && level.isLoaded(n) && isOre(level.getBlockState(n)) && zones.ores.add(n)) {
                    queue.add(n);
                    found = true;
                }
            }
        }
        return found;
    }

    // Junta as tarefas de uma camada do poço. Devolve false se a camada só tem blocos inquebráveis (rocha-mãe)
    private static boolean layer(ServerLevel level, Zones.Mine m, int y, List<Task> out) {
        boolean diggable = false;
        for (long key : m.shaft) {
            int x = (int)(key >> 32);
            int z = (int)key;
            BlockPos p = new BlockPos(x, y, z);
            if (!level.isLoaded(p)) {
                return false;
            }
            BlockState state = level.getBlockState(p);
            if (state.getDestroySpeed(level, p) >= 0.0F || state.isAir()) {
                diggable = true;
            }
            Zones.Step s = m.stairAt(x, y, z);
            if (s != null) {
                stair(level, m, p, s, out);
            } else if (m.stairAt(x, y + 1, z) != null) {
                if (soft(level, p)) {
                    out.add(new Task(p, Kind.SUPPORT));
                }
            } else if (state.getBlock() instanceof LiquidBlock) {
                out.add(new Task(p, Kind.SUPPORT));
            } else if (breakable(level, p)) {
                out.add(new Task(p, Kind.BREAK));
            }
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos n = p.relative(d);
                if (!m.inShaft(n.getX(), n.getZ()) && level.getBlockState(n).getBlock() instanceof LiquidBlock) {
                    out.add(new Task(n, Kind.SUPPORT));
                }
            }
        }
        return diggable;
    }

    private static void stair(ServerLevel level, Zones.Mine m, BlockPos p, Zones.Step s, List<Task> out) {
        BlockState state = level.getBlockState(p);
        if (!(state.getBlock() instanceof StairBlock)) {
            if (breakable(level, p)) {
                out.add(new Task(p, Kind.BREAK));
            } else {
                out.add(new Task(p, Kind.STAIR, s.facing()));
            }
        }
        BlockPos behind = p.relative(s.facing());
        if (!m.inShaft(behind.getX(), behind.getZ()) && soft(level, behind)) {
            out.add(new Task(behind, Kind.SUPPORT));
        }
    }

    private static boolean soft(ServerLevel level, BlockPos p) {
        BlockState state = level.getBlockState(p);
        return state.isAir() || state.getBlock() instanceof LiquidBlock || state.canBeReplaced() && Marker.of(state) == null;
    }

    private static boolean breakable(ServerLevel level, BlockPos p) {
        if (!level.isLoaded(p)) {
            return false;
        }
        BlockState state = level.getBlockState(p);
        return !state.isAir()
            && !(state.getBlock() instanceof LiquidBlock)
            && Marker.of(state) == null
            && state.getDestroySpeed(level, p) >= 0.0F
            && state.getLightEmission(level, p) == 0
            && level.getBlockEntity(p) == null
            && !(state.getBlock() instanceof WorkBlock)
            && !(state.getBlock() instanceof VillageBlock);
    }
}
