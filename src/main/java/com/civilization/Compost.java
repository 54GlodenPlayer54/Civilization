package com.civilization;

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BonemealableBlock;
import net.minecraft.world.level.block.ComposterBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.StemBlock;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Adubo (0.42.0): quando não há mais nada pra plantar nem colher, o fazendeiro põe farinha de osso nas plantações e o
 * lenhador nas mudas. O fazendeiro faz mais farinha de osso na composteira da fazenda com o que sobra: sementes, mudas,
 * folhas que o lenhador corta com a tesoura e outras plantas que ninguém come.
 */
final class Compost {
    // sementes e mudas que ficam guardadas no armazém antes de irem pra composteira
    private static final int KEPT = 64;

    private Compost() {
    }

    static void tasks(ServerLevel level, VillageData.Village village, VillageData.Resident res, Zones zones, Errands.Store store, List<ZoneWork.Task> out) {
        if (res.job != Job.FAZENDEIRO && res.job != Job.LENHADOR) {
            return;
        }

        boolean young = zones.get(Marker.PLANT).stream().anyMatch(p -> level.isLoaded(p) && grows(level, res.job, p));
        if (young) {
            if (res.has(Compost::meal)) {
                for (BlockPos p : zones.get(Marker.PLANT)) {
                    if (level.isLoaded(p) && grows(level, res.job, p)) {
                        out.add(new ZoneWork.Task(p, ZoneWork.Kind.MEAL));
                    }
                }

                return;
            }

            if (Errands.fetch(level, res, store, Compost::meal, res.job == Job.FAZENDEIRO ? 32 : 16)) {
                return;
            }
        }

        if (res.job != Job.FAZENDEIRO) {
            return;
        }

        BlockPos bin = composter(level, village, zones);
        if (bin == null) {
            return;
        }

        if (level.getBlockState(bin).getValue(ComposterBlock.LEVEL) >= ComposterBlock.MAX_LEVEL || !pick(village, res).isEmpty()) {
            out.add(new ZoneWork.Task(bin, ZoneWork.Kind.COMPOST));
            return;
        }

        // nada na mochila: folhas e outras sobras do armazém, sem mexer no que as obras precisam
        if (store == null || Storage.count(res.items, Compost::meal) >= 64) {
            return;
        }

        Map<Item, Integer> needs = ConstructionManager.INSTANCE.needs(level.getServer(), village);
        Predicate<ItemStack> spare = s -> scrap(s)
            && Storage.count(store.containers(), x -> x.is(s.getItem())) > needs.getOrDefault(s.getItem(), 0) + (saved(s) ? KEPT : 0);
        Errands.fetch(level, res, store, spare, 64);
    }

    private static boolean meal(ItemStack s) {
        return s.is(Items.BONE_MEAL);
    }

    // plantação ou muda que ainda aceita adubo
    private static boolean grows(ServerLevel level, Job job, BlockPos p) {
        BlockState s = level.getBlockState(p);
        boolean kind = job == Job.FAZENDEIRO ? s.getBlock() instanceof CropBlock || s.getBlock() instanceof StemBlock : s.is(BlockTags.SAPLINGS);
        return kind && s.getBlock() instanceof BonemealableBlock b && b.isValidBonemealTarget(level, p, s);
    }

    // sementes e mudas: servem pra plantar, então uma reserva fica
    private static boolean saved(ItemStack s) {
        return Reference.seed(s) || Reference.sapling(s);
    }

    // coisas que só servem pra composteira: nada que os moradores comam
    private static boolean scrap(ItemStack s) {
        return !s.isEmpty() && s.getComponentsPatch().isEmpty() && VillageLife.nutrition(s) == 0 && ComposterBlock.getValue(s) > 0.0F
            && (saved(s) || s.is(ItemTags.LEAVES) || s.is(Items.SHORT_GRASS) || s.is(Items.TALL_GRASS) || s.is(Items.FERN) || s.is(Items.LARGE_FERN)
                || s.is(Items.VINE) || s.is(Items.DEAD_BUSH) || s.is(Items.POISONOUS_POTATO) || s.is(Items.HANGING_ROOTS) || s.is(Items.MOSS_CARPET));
    }

    // o fazendeiro guarda na mochila o que vai pra composteira (sementes: só as que não são as que ele planta)
    static boolean carries(VillageData.Village village, VillageData.Resident res, ItemStack s) {
        return village.zones.containsKey(res.job.blockId) && scrap(s) && !Reference.seed(s);
    }

    // Próxima sobra da mochila. Da semente que ele planta, só o que passa de uma pilha
    private static ItemStack pick(VillageData.Village village, VillageData.Resident res) {
        Item ref = Reference.of(village, res.job);
        for (int i = 0; i < 36; i++) {
            ItemStack s = res.items.getItem(i);
            if (scrap(s) && (!Reference.seed(s) || ref != null && !s.is(ref) || Storage.count(res.items, x -> x.is(s.getItem())) > KEPT)) {
                return s;
            }
        }

        return ItemStack.EMPTY;
    }

    // a composteira da fazenda: a mais perto do bloco de trabalho
    private static BlockPos composter(ServerLevel level, VillageData.Village village, Zones zones) {
        BlockPos work = village.works.get(Job.FAZENDEIRO);
        if (work == null) {
            return null;
        }

        if (zones.composter != null && level.isLoaded(zones.composter) && level.getBlockState(zones.composter).is(Blocks.COMPOSTER)) {
            return zones.composter;
        }

        if (level.getGameTime() < zones.composterAt) {
            return null;
        }

        zones.composter = null;
        zones.composterAt = level.getGameTime() + 600L;
        for (BlockPos p : BlockPos.withinManhattan(work, 20, 4, 20)) {
            if (level.isLoaded(p) && level.getBlockState(p).is(Blocks.COMPOSTER)) {
                zones.composter = p.immutable();
                return zones.composter;
            }
        }

        return null;
    }

    static boolean fertilize(ServerLevel level, VillageData.Resident res, BlockPos pos) {
        if (!grows(level, res.job, pos)) {
            return false;
        }

        ItemStack used = Storage.takeOne(List.of(res.items), Compost::meal);
        if (used.isEmpty()) {
            return false;
        }

        BlockState s = level.getBlockState(pos);
        BonemealableBlock b = (BonemealableBlock)s.getBlock();
        if (b.isBonemealSuccess(level, level.getRandom(), pos, s)) {
            b.performBonemeal(level, level.getRandom(), pos, s);
        }

        level.levelEvent(1505, pos, 15);
        return true;
    }

    // põe até 4 sobras por segundo na composteira; cheia, tira a farinha de osso
    static boolean fill(ServerLevel level, VillageData.Village village, VillageData.Resident res, BlockPos pos) {
        BlockState s = level.getBlockState(pos);
        if (!s.is(Blocks.COMPOSTER)) {
            return false;
        }

        if (s.getValue(ComposterBlock.LEVEL) == ComposterBlock.READY) {
            ItemStack made = new ItemStack(Items.BONE_MEAL);
            Storage.insert(res.items, made);
            if (!made.isEmpty()) {
                return false;
            }

            level.setBlock(pos, s.setValue(ComposterBlock.LEVEL, 0), 3);
            level.playSound(null, pos, SoundEvents.COMPOSTER_EMPTY, SoundSource.BLOCKS, 1.0F, 1.0F);
            return true;
        }

        boolean any = false;
        for (int i = 0; i < 4 && s.getValue(ComposterBlock.LEVEL) < ComposterBlock.MAX_LEVEL; i++) {
            ItemStack scrap = pick(village, res);
            if (scrap.isEmpty()) {
                break;
            }

            BlockState after = ComposterBlock.insertItem(null, s, level, scrap, pos);
            level.levelEvent(1500, pos, after != s ? 1 : 0);
            s = after;
            any = true;
        }

        if (any) {
            res.items.setChanged();
        }

        return any;
    }
}
