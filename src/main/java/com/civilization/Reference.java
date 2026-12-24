package com.civilization;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.SaplingBlock;
import net.minecraft.world.level.block.StemBlock;

/**
 * Item de referência dos locais de trabalho que plantam: o jogador clica no bloco de trabalho com uma semente
 * ou muda (de qualquer mod) e o trabalhador passa a plantar e colher só aquele tipo.
 */
final class Reference {
    private Reference() {
    }

    // semente de plantação: qualquer item que planta um bloco de plantação (CropBlock/caule), de qualquer mod
    static boolean seed(ItemStack stack) {
        if (stack.getItem() instanceof BlockItem bi) {
            Block block = bi.getBlock();
            return block instanceof CropBlock || block instanceof StemBlock;
        }
        return false;
    }

    // muda de árvore de qualquer mod (tag minecraft:saplings ou bloco de muda), menos as de Apricorn
    static boolean sapling(ItemStack stack) {
        if (stack.getItem() instanceof BlockItem bi) {
            Block block = bi.getBlock();
            return !ZoneWork.isApricornSapling(block) && (stack.is(ItemTags.SAPLINGS) || block instanceof SaplingBlock);
        }
        return false;
    }

    static boolean apricornSapling(ItemStack stack) {
        return stack.getItem() instanceof BlockItem bi && ZoneWork.isApricornSapling(bi.getBlock());
    }

    // empregos que têm slot de referência na tela do local de trabalho
    static boolean uses(Job job) {
        return job == Job.FAZENDEIRO || job == Job.LENHADOR || job == Job.APRICORN;
    }

    static boolean accepts(Job job, ItemStack stack) {
        return switch (job) {
            case FAZENDEIRO -> seed(stack);
            case LENHADOR -> sapling(stack);
            case APRICORN -> apricornSapling(stack);
            default -> false;
        };
    }

    // o item de referência do emprego nessa vila, ou null se não houver (aí vale qualquer um do tipo certo)
    static Item of(VillageData.Village village, Job job) {
        String id = village.references.get(job.blockId);
        if (id == null || id.isEmpty()) {
            return null;
        }
        ResourceLocation key = ResourceLocation.tryParse(id);
        Item item = key == null ? Items.AIR : BuiltInRegistries.ITEM.get(key);
        return item == Items.AIR ? null : item;
    }

    // o bloco que a referência planta (pra colher só a plantação daquele tipo)
    static Block block(VillageData.Village village, Job job) {
        Item item = of(village, job);
        return item instanceof BlockItem bi ? bi.getBlock() : null;
    }
}
