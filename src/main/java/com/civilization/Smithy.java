package com.civilization;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.Container;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ArmorMaterials;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.TieredItem;
import net.minecraft.world.item.Tiers;

/**
 * Trabalho do Ferreiro (0.25.0). Por ordem:
 * 1) quem está sem ferramenta ganha uma (de ferro se houver lingotes, senão de pedra);
 * 2) guardas ganham armadura (ferro; couro se não houver ferro) e trocam couro por ferro;
 * 3) ferramentas fracas (madeira, pedra, ouro) viram de ferro;
 * 4) o lenhador ganha uma tesoura;
 * 5) funde minério bruto (ferro, cobre, ouro) na fornalha, gastando combustível do armazém.
 * Só usa o que sobra das obras, e nada é criado do nada. Desde a 0.42.0 as peças prontas vão pro armazém e quem
 * precisa busca lá a pé (ver Errands); `warehouse` aqui é a cópia em que o Errands planeja as levas.
 */
final class Smithy {
    private static final int SMELT_BATCH = 4;

    private Smithy() {
    }

    private record Pool(List<Container> all, List<Container> warehouse, Map<Item, Integer> needs) {
        int spare(Item item) {
            return Storage.count(this.all, Storage.plain(item)) - this.needs.getOrDefault(item, 0);
        }

        int spareTag(TagKey<Item> tag) {
            Map<Item, Integer> per = new java.util.HashMap<>();
            for (Container c : this.all) {
                for (int i = 0; i < c.getContainerSize(); i++) {
                    ItemStack s = c.getItem(i);
                    if (!s.isEmpty() && s.is(tag) && s.getComponentsPatch().isEmpty()) {
                        per.merge(s.getItem(), s.getCount(), Integer::sum);
                    }
                }
            }

            int total = 0;
            for (var e : per.entrySet()) {
                total += Math.max(0, e.getValue() - this.needs.getOrDefault(e.getKey(), 0));
            }

            return total;
        }

        boolean take(Item item, int n) {
            if (this.spare(item) < n) {
                return false;
            }

            return Storage.remove(this.all, Storage.plain(item), n) >= n;
        }

        // tira `n` itens de uma tag, só dos tipos que sobram
        boolean takeTag(TagKey<Item> tag, int n) {
            int left = n;
            for (Container c : this.all) {
                for (int i = 0; i < c.getContainerSize() && left > 0; i++) {
                    ItemStack s = c.getItem(i);
                    if (!s.isEmpty() && s.is(tag) && s.getComponentsPatch().isEmpty()) {
                        int can = Math.min(left, Math.min(s.getCount(), this.spare(s.getItem())));
                        if (can > 0) {
                            s.shrink(can);
                            c.setChanged();
                            left -= can;
                        }
                    }
                }
            }

            return left == 0;
        }

        // garante `n` gravetos (fazendo de tábuas ou troncos que sobram) e gasta
        boolean sticks(int n) {
            int have = Math.max(0, this.spare(Items.STICK));
            if (have < n) {
                int planksNeeded = (n - have + 3) / 4 * 2;
                if (this.spareTag(ItemTags.PLANKS) < planksNeeded) {
                    int logs = (planksNeeded - this.spareTag(ItemTags.PLANKS) + 3) / 4;
                    if (this.spareTag(ItemTags.LOGS) < logs || !this.takeTag(ItemTags.LOGS, logs)) {
                        return false;
                    }

                    Storage.insert(this.warehouse, new ItemStack(Items.OAK_PLANKS, logs * 4));
                }

                if (!this.takeTag(ItemTags.PLANKS, planksNeeded)) {
                    return false;
                }

                ItemStack made = new ItemStack(Items.STICK, planksNeeded * 2);
                Storage.insert(this.warehouse, made);
                if (!made.isEmpty()) {
                    return false;
                }
            }

            return Storage.remove(this.all, Storage.plain(Items.STICK), n) >= n;
        }
    }

    static boolean work(MinecraftServer server, VillageData.Village village, VillageData.Resident smith, List<Container> warehouse,
        Map<Item, Integer> needs, Runnable noFuel) {
        List<Container> all = new ArrayList<>(warehouse);
        Pool pool = new Pool(all, warehouse, needs);

        // 1) ferramenta pra quem não tem
        Map<TagKey<Item>, Integer> lacking = new java.util.HashMap<>();
        for (int i = 0; i < village.residents.size(); i++) {
            VillageData.Resident r = village.residents.get(i);
            if (r == smith || r.child()) {
                continue;
            }

            Item stone = missingTool(server, village, i);
            // quem espera uma ferramenta que já está no armazém não precisa de outra
            if (stone != null) {
                TagKey<Item> tag = tagOf(stone);
                if (lacking.merge(tag, 1, Integer::sum) > Storage.count(all, s -> s.is(tag)) && make(pool, stone, true)) {
                    return true;
                }
            }
        }

        // 2) armadura dos guardas
        for (EquipmentSlot slot : PIECES) {
            int waiting = 0;
            for (VillageData.Resident r : village.residents) {
                if (r.job == Job.GUARDA && wantsArmor(r, slot)) {
                    waiting++;
                    boolean bare = r.items.getItem(VillageManager.equipmentSlot(slot)).isEmpty();
                    int ready = Storage.count(all, s -> s.is(ironPiece(slot)) || bare && s.is(leatherPiece(slot)));
                    if (waiting > ready && armor(pool, slot, bare)) {
                        return true;
                    }
                }
            }
        }

        // 3) trocar ferramenta fraca por uma de ferro
        for (int i = 0; i < village.residents.size(); i++) {
            VillageData.Resident r = village.residents.get(i);
            if (r != smith && !r.child() && upgrade(village, pool, i, lacking)) {
                return true;
            }
        }

        // 4) tesoura pro lenhador (as folhas viram adubo na fazenda)
        long cutters = village.residents.stream().filter(r -> r.job == Job.LENHADOR && !r.has(ToolKind.SHEARS::matches)).count();
        if (cutters > Storage.count(all, ToolKind.SHEARS::matches) && pool.take(Items.IRON_INGOT, 2)) {
            Storage.insert(warehouse, new ItemStack(Items.SHEARS));
            return true;
        }

        // 5) fundir minério
        Item[][] ores = {{Items.RAW_IRON, Items.IRON_INGOT}, {Items.RAW_COPPER, Items.COPPER_INGOT}, {Items.RAW_GOLD, Items.GOLD_INGOT}};
        for (Item[] o : ores) {
            int n = Math.min(SMELT_BATCH, pool.spare(o[0]));
            if (n > 0 && Storage.count(all, Storage.plain(o[1])) < 64) {
                if (!Workshop.fuel(smith, warehouse, pool::spare, n)) {
                    noFuel.run();
                    return false;
                }

                Storage.remove(all, Storage.plain(o[0]), n);
                ItemStack out = new ItemStack(o[1], n);
                Storage.insert(warehouse, out);
                return true;
            }
        }

        return false;
    }

    // Ferramenta de pedra que falta pro trabalho do morador (null = não falta nada). Igual ao que o jogo sempre pediu
    static Item missingTool(MinecraftServer server, VillageData.Village village, int index) {
        VillageData.Resident r = village.residents.get(index);
        if (r.job.tool != null) {
            if (r.has(s -> s.is(r.job.tool))) {
                return null;
            }

            return stoneFor(r.job.tool);
        }

        for (ToolKind k : village.isBuilder(index) ? EnumSet.of(ToolKind.PICKAXE, ToolKind.AXE, ToolKind.SHOVEL)
            : ConstructionManager.INSTANCE.toolsFor(server, village, index)) {
            if (k.stone != null && !r.has(k::matches)) {
                return k.stone;
            }
        }

        return null;
    }

    private static Item stoneFor(TagKey<Item> tag) {
        if (tag == ItemTags.AXES) {
            return Items.STONE_AXE;
        } else if (tag == ItemTags.PICKAXES) {
            return Items.STONE_PICKAXE;
        } else if (tag == ItemTags.SWORDS) {
            return Items.STONE_SWORD;
        } else if (tag == ItemTags.SHOVELS) {
            return Items.STONE_SHOVEL;
        }

        return Items.STONE_HOE;
    }

    private static TagKey<Item> tagOf(Item stone) {
        if (stone == Items.STONE_AXE) {
            return ItemTags.AXES;
        } else if (stone == Items.STONE_PICKAXE) {
            return ItemTags.PICKAXES;
        } else if (stone == Items.STONE_SWORD) {
            return ItemTags.SWORDS;
        } else if (stone == Items.STONE_SHOVEL) {
            return ItemTags.SHOVELS;
        }

        return ItemTags.HOES;
    }

    private static Item ironOf(Item stone) {
        if (stone == Items.STONE_AXE) {
            return Items.IRON_AXE;
        } else if (stone == Items.STONE_PICKAXE) {
            return Items.IRON_PICKAXE;
        } else if (stone == Items.STONE_SWORD) {
            return Items.IRON_SWORD;
        } else if (stone == Items.STONE_SHOVEL) {
            return Items.IRON_SHOVEL;
        }

        return Items.IRON_HOE;
    }

    // material da cabeça e gravetos de cada ferramenta (receitas do jogo)
    private static int[] cost(Item stone) {
        if (stone == Items.STONE_AXE || stone == Items.STONE_PICKAXE) {
            return new int[]{3, 2};
        } else if (stone == Items.STONE_SWORD) {
            return new int[]{2, 1};
        } else if (stone == Items.STONE_SHOVEL) {
            return new int[]{1, 2};
        }

        return new int[]{2, 2};
    }

    // faz a ferramenta (ferro se der, senão pedra quando `allowStone`) e deixa no armazém pro morador buscar
    private static boolean make(Pool pool, Item stone, boolean allowStone) {
        int[] c = cost(stone);
        Item made = null;
        if (pool.spare(Items.IRON_INGOT) >= c[0] && pool.sticks(c[1])) {
            pool.take(Items.IRON_INGOT, c[0]);
            made = ironOf(stone);
        } else if (allowStone && pool.spare(Items.COBBLESTONE) >= c[0] && pool.sticks(c[1])) {
            pool.take(Items.COBBLESTONE, c[0]);
            made = stone;
        } else if (allowStone && pool.spare(Items.COBBLED_DEEPSLATE) >= c[0] && pool.sticks(c[1])) {
            pool.take(Items.COBBLED_DEEPSLATE, c[0]);
            made = stone;
        }

        if (made == null) {
            return false;
        }

        Storage.insert(pool.warehouse(), new ItemStack(made));
        return true;
    }

    private static boolean weak(ItemStack tool) {
        return tool.getItem() instanceof TieredItem t && (t.getTier() == Tiers.WOOD || t.getTier() == Tiers.STONE || t.getTier() == Tiers.GOLD);
    }

    // faz uma ferramenta de ferro pra quem só tem uma fraca; ele troca no armazém e deixa a velha lá (Errands.gear)
    private static boolean upgrade(VillageData.Village village, Pool pool, int index, Map<TagKey<Item>, Integer> waiting) {
        VillageData.Resident r = village.residents.get(index);
        List<TagKey<Item>> tags = new ArrayList<>();
        if (r.job.tool != null) {
            tags.add(r.job.tool);
        } else if (village.isBuilder(index)) {
            tags.add(ItemTags.PICKAXES);
            tags.add(ItemTags.AXES);
            tags.add(ItemTags.SHOVELS);
        }

        for (TagKey<Item> tag : tags) {
            if (!r.has(s -> s.is(tag)) || r.has(s -> s.is(tag) && !weak(s))) {
                continue;
            }

            Item stone = stoneFor(tag);
            if (waiting.merge(tag, 1, Integer::sum) <= Storage.count(pool.all(), Storage.plain(ironOf(stone)))) {
                continue;
            }

            if (pool.spare(Items.IRON_INGOT) >= cost(stone)[0] && make(pool, stone, false)) {
                return true;
            }
        }

        return false;
    }

    static final EquipmentSlot[] PIECES = {EquipmentSlot.CHEST, EquipmentSlot.HEAD, EquipmentSlot.LEGS, EquipmentSlot.FEET};

    // o guarda ainda quer esta peça: está sem ela (ou com uma de couro) e não tem outra na mochila
    static boolean wantsArmor(VillageData.Resident guard, EquipmentSlot slot) {
        for (int i = 0; i < 36; i++) {
            if (guard.items.getItem(i).getItem() instanceof ArmorItem a && a.getEquipmentSlot() == slot) {
                return false;
            }
        }

        ItemStack worn = guard.items.getItem(VillageManager.equipmentSlot(slot));
        return worn.isEmpty() || worn.getItem() instanceof ArmorItem a && a.getMaterial().is(ArmorMaterials.LEATHER);
    }

    // uma peça de armadura: ferro ou, pra quem não tem nenhuma, couro
    private static boolean armor(Pool pool, EquipmentSlot slot, boolean leather) {
        int n = switch (slot) {
            case HEAD -> 5;
            case CHEST -> 8;
            case LEGS -> 7;
            default -> 4;
        };
        if (pool.take(Items.IRON_INGOT, n)) {
            Storage.insert(pool.warehouse(), new ItemStack(ironPiece(slot)));
            return true;
        } else if (leather && pool.take(Items.LEATHER, n)) {
            Storage.insert(pool.warehouse(), new ItemStack(leatherPiece(slot)));
            return true;
        }

        return false;
    }

    private static Item ironPiece(EquipmentSlot slot) {
        return switch (slot) {
            case HEAD -> Items.IRON_HELMET;
            case CHEST -> Items.IRON_CHESTPLATE;
            case LEGS -> Items.IRON_LEGGINGS;
            default -> Items.IRON_BOOTS;
        };
    }

    private static Item leatherPiece(EquipmentSlot slot) {
        return switch (slot) {
            case HEAD -> Items.LEATHER_HELMET;
            case CHEST -> Items.LEATHER_CHESTPLATE;
            case LEGS -> Items.LEATHER_LEGGINGS;
            default -> Items.LEATHER_BOOTS;
        };
    }
}
