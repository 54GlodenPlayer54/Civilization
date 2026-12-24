package com.civilization;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.ToIntFunction;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Oficina do Artesão: transforma os blocos básicos do armazém (pedregulho, troncos, areia...) nos blocos que faltam
 * nas obras (pedra polida, tijolos, escadas, lajes, tábuas, vidro...), usando as receitas de verdade do jogo:
 * cortador de pedras, bancada e fornalha (esta gasta combustível do armazém).
 */
final class Workshop {
    enum Kind {
        CUT, CRAFT, SMELT
    }

    // uma receita: o que sai e o que entra (cada entrada é um Ingredient com quantidade)
    record Route(Kind kind, Item out, int outCount, List<Need> needs) {
    }

    record Need(Ingredient ingredient, int count) {
    }

    // como fazer 1 unidade: a receita escolhida e quanto de cada bloco básico vai no total
    record Plan(Route route, Map<Item, Double> basics, int steps) {
    }

    private static final int MAX_DEPTH = 3;
    private static final int SMELT_TICKS = 200;
    private static RecipeManager cachedFor;
    private static final Map<Item, List<Route>> ROUTES = new HashMap<>();
    private static final Map<Item, Plan> PLANS = new HashMap<>();
    private static final Set<Item> NO_PLAN = new HashSet<>();
    // combustível que sobrou na fornalha de cada artesão (em ticks; não salvo)
    private static final Map<UUID, Integer> FUEL = new HashMap<>();
    // última estação usada por cada artesão (não salvo), pra ele andar até ela
    private static final Map<UUID, Kind> LAST = new HashMap<>();

    private Workshop() {
    }

    // blocos que vêm direto da natureza ou dos outros trabalhadores: o jogador entrega estes
    static boolean basic(Item item) {
        ItemStack s = new ItemStack(item);
        return s.is(ItemTags.LOGS) || s.is(ItemTags.SAND) || s.is(ItemTags.WOOL) || s.is(ItemTags.SAPLINGS) || s.is(ItemTags.LEAVES)
            || item == Items.COBBLESTONE || item == Items.COBBLED_DEEPSLATE || item == Items.BLACKSTONE || item == Items.NETHERRACK
            || item == Items.END_STONE || item == Items.GRAVEL || item == Items.CLAY_BALL || item == Items.CLAY || item == Items.DIRT
            || item == Items.ANDESITE || item == Items.DIORITE || item == Items.GRANITE || item == Items.TUFF || item == Items.CALCITE
            || item == Items.DEEPSLATE || item == Items.BASALT || item == Items.MUD || item == Items.SNOWBALL || item == Items.ICE
            || item == Items.IRON_INGOT || item == Items.GOLD_INGOT || item == Items.COPPER_INGOT || item == Items.RAW_IRON
            || item == Items.RAW_GOLD || item == Items.RAW_COPPER || item == Items.COAL || item == Items.CHARCOAL || item == Items.QUARTZ
            || item == Items.AMETHYST_SHARD || item == Items.FLINT || item == Items.STRING || item == Items.LEATHER || item == Items.WHEAT
            || item == Items.SUGAR_CANE || item == Items.BAMBOO || item == Items.GLOWSTONE_DUST || item == Items.REDSTONE
            || item == Items.LAPIS_LAZULI || item == Items.PRISMARINE_SHARD || item == Items.MOSS_BLOCK || item == Items.VINE
            || item == Items.KELP || item == Items.SLIME_BALL || item == Items.HONEYCOMB || item == Items.FEATHER || item == Items.BONE_MEAL
            || item == Items.EMERALD || item == Items.DIAMOND || item == Items.OBSIDIAN || item == Items.MAGMA_CREAM || item == Items.STICK;
    }

    private static void index(ServerLevel level) {
        RecipeManager rm = level.getRecipeManager();
        if (rm == cachedFor) {
            return;
        }

        cachedFor = rm;
        ROUTES.clear();
        PLANS.clear();
        NO_PLAN.clear();
        add(level, rm.getAllRecipesFor(RecipeType.STONECUTTING), Kind.CUT);
        add(level, rm.getAllRecipesFor(RecipeType.CRAFTING), Kind.CRAFT);
        add(level, rm.getAllRecipesFor(RecipeType.SMELTING), Kind.SMELT);
    }

    private static <T extends Recipe<?>> void add(ServerLevel level, List<RecipeHolder<T>> recipes, Kind kind) {
        for (RecipeHolder<T> holder : recipes) {
            Recipe<?> r = holder.value();
            ItemStack out;
            try {
                out = r.getResultItem(level.registryAccess());
            } catch (RuntimeException e) {
                continue;
            }

            if (out.isEmpty() || r.isSpecial()) {
                continue;
            }

            Map<Ingredient, Integer> grouped = new LinkedHashMap<>();
            boolean bad = false;
            for (Ingredient ing : r.getIngredients()) {
                if (ing.isEmpty()) {
                    continue;
                }

                ItemStack[] items = ing.getItems();
                if (items.length == 0 || ing.test(out)) {
                    bad = true;
                    break;
                }

                for (ItemStack it : items) {
                    if (it.hasCraftingRemainingItem()) {
                        bad = true;
                        break;
                    }
                }

                Ingredient same = null;
                for (Ingredient g : grouped.keySet()) {
                    if (sameIngredient(g, ing)) {
                        same = g;
                        break;
                    }
                }

                grouped.merge(same != null ? same : ing, 1, Integer::sum);
            }

            if (bad || grouped.isEmpty() || grouped.size() > 3) {
                continue;
            }

            List<Need> needs = new ArrayList<>();
            grouped.forEach((ing, n) -> needs.add(new Need(ing, n)));
            ROUTES.computeIfAbsent(out.getItem(), k -> new ArrayList<>()).add(new Route(kind, out.getItem(), out.getCount(), needs));
        }
    }

    private static boolean sameIngredient(Ingredient a, Ingredient b) {
        ItemStack[] x = a.getItems();
        ItemStack[] y = b.getItems();
        if (x.length != y.length) {
            return false;
        }

        for (int i = 0; i < x.length; i++) {
            if (x[i].getItem() != y[i].getItem()) {
                return false;
            }
        }

        return true;
    }

    // melhor jeito de fazer o item a partir de blocos básicos (null = a Oficina não faz)
    static Plan plan(ServerLevel level, Item target) {
        index(level);
        if (PLANS.containsKey(target)) {
            return PLANS.get(target);
        }

        if (NO_PLAN.contains(target) || basic(target)) {
            return null;
        }

        Plan p = best(target, 0, new HashSet<>());
        if (p == null) {
            NO_PLAN.add(target);
        } else {
            PLANS.put(target, p);
        }

        return p;
    }

    private static Plan best(Item target, int depth, Set<Item> path) {
        List<Route> routes = ROUTES.get(target);
        if (routes == null || depth >= MAX_DEPTH || !path.add(target)) {
            return null;
        }

        Plan best = null;
        double bestCost = Double.MAX_VALUE;
        for (Route r : routes) {
            Map<Item, Double> basics = new LinkedHashMap<>();
            int steps = 1;
            boolean ok = true;
            for (Need n : r.needs()) {
                Leaf leaf = cheapest(n.ingredient(), depth, path);
                if (leaf == null) {
                    ok = false;
                    break;
                }

                steps += leaf.steps;
                double per = (double)n.count() / r.outCount();
                leaf.basics.forEach((item, amount) -> basics.merge(item, amount * per, Double::sum));
            }

            if (!ok) {
                continue;
            }

            double cost = basics.values().stream().mapToDouble(Double::doubleValue).sum() + steps * 0.01 + (r.kind() == Kind.CUT ? 0 : 0.001);
            if (cost < bestCost) {
                bestCost = cost;
                best = new Plan(r, basics, steps);
            }
        }

        path.remove(target);
        return best;
    }

    private record Leaf(Map<Item, Double> basics, int steps) {
    }

    private static Leaf cheapest(Ingredient ing, int depth, Set<Item> path) {
        Leaf best = null;
        double cost = Double.MAX_VALUE;
        for (ItemStack s : ing.getItems()) {
            Item item = s.getItem();
            if (basic(item)) {
                return new Leaf(Map.of(item, 1.0), 0);
            }

            Plan sub = best(item, depth + 1, path);
            if (sub != null) {
                double c = sub.basics().values().stream().mapToDouble(Double::doubleValue).sum();
                if (c < cost) {
                    cost = c;
                    best = new Leaf(sub.basics(), sub.steps());
                }
            }
        }

        return best;
    }

    // blocos básicos pra fazer `amount` unidades (arredondado pra cima)
    static Map<Item, Integer> basicsFor(ServerLevel level, Item target, int amount) {
        Plan p = plan(level, target);
        Map<Item, Integer> out = new LinkedHashMap<>();
        if (p != null) {
            p.basics().forEach((item, per) -> out.put(item, (int)Math.ceil(per * amount - 1.0E-6)));
        }

        return out;
    }

    static CompoundTag stackTag(Item item, int count) {
        CompoundTag t = new CompoundTag();
        t.putString("item", BuiltInRegistries.ITEM.getKey(item).toString());
        t.putInt("count", count);
        return t;
    }

    static ListTag basicsTag(Map<Item, Integer> basics) {
        ListTag list = new ListTag();
        basics.forEach((item, n) -> list.add(stackTag(item, n)));
        return list;
    }

    // trabalho do artesão

    /**
     * Um ciclo de trabalho: escolhe o item que mais falta nas obras e que dá pra fazer com o que tem no armazém
     * (sem gastar o que as próprias obras ainda precisam) e faz uma leva. Devolve true se fabricou algo.
     */
    static boolean work(ServerLevel level, VillageData.Village village, VillageData.Resident res, List<Container> warehouse,
                        Map<Item, Integer> demand, Map<Item, Integer> needed, Runnable noFuel) {
        if (demand == null || demand.isEmpty() || warehouse.isEmpty()) {
            return false;
        }

        index(level);
        ToIntFunction<Item> spare = item -> Storage.count(warehouse, Storage.plain(item)) - needed.getOrDefault(item, 0);
        List<Map.Entry<Item, Integer>> wanted = new ArrayList<>(demand.entrySet());
        wanted.sort((a, b) -> b.getValue() - a.getValue());
        boolean fuelShort = false;
        for (Map.Entry<Item, Integer> e : wanted) {
            if (plan(level, e.getKey()) == null) {
                continue;
            }

            Result r = attempt(level, res, warehouse, spare, e.getKey(), e.getValue(), 0, new HashSet<>());
            if (r == Result.MADE) {
                return true;
            }

            fuelShort |= r == Result.NO_FUEL;
        }

        if (fuelShort) {
            noFuel.run();
        }

        return false;
    }

    private enum Result {
        MADE, NO_FUEL, CANT
    }

    private static Result attempt(ServerLevel level, VillageData.Resident res, List<Container> warehouse, ToIntFunction<Item> spare,
                                  Item target, int want, int depth, Set<Item> path) {
        if (depth >= MAX_DEPTH || !path.add(target)) {
            return Result.CANT;
        }

        List<Route> routes = new ArrayList<>(ROUTES.getOrDefault(target, List.of()));
        Plan best = PLANS.get(target);
        if (best != null) {
            routes.remove(best.route());
            routes.add(0, best.route());
        }

        Result worst = Result.CANT;
        for (Route r : routes) {
            int batch = switch (r.kind()) {
                case CUT -> 8;
                case SMELT -> 8;
                case CRAFT -> 2 * r.outCount();
            };
            int crafts = Math.max(1, (int)Math.ceil((double)Math.min(want, batch) / r.outCount()));
            // quantas levas dá pra fazer com o que sobra no armazém
            int possible = crafts;
            Need missing = null;
            for (Need n : r.needs()) {
                int have = 0;
                for (ItemStack s : n.ingredient().getItems()) {
                    have += Math.max(0, spare.applyAsInt(s.getItem()));
                }

                int can = have / n.count();
                if (can < possible) {
                    possible = can;
                }

                if (can == 0 && missing == null) {
                    missing = n;
                }
            }

            if (possible > 0) {
                if (r.kind() == Kind.SMELT && !fuel(res, warehouse, spare, possible * r.outCount())) {
                    worst = Result.NO_FUEL;
                    continue;
                }

                for (Need n : r.needs()) {
                    take(warehouse, spare, n.ingredient(), n.count() * possible);
                }

                ItemStack made = new ItemStack(r.out(), r.outCount() * possible);
                Storage.insert(warehouse, made);
                if (!made.isEmpty()) {
                    Storage.insert(res.items, made);
                }

                LAST.put(res.id, r.kind());
                return Result.MADE;
            }

            // falta uma entrada: tenta fazer ela antes (ex.: pedra lisa antes dos tijolos de pedra)
            if (missing != null) {
                for (ItemStack s : missing.ingredient().getItems()) {
                    if (basic(s.getItem())) {
                        continue;
                    }

                    Result sub = attempt(level, res, warehouse, spare, s.getItem(), missing.count() * crafts, depth + 1, path);
                    if (sub == Result.MADE) {
                        return sub;
                    }

                    if (sub == Result.NO_FUEL) {
                        worst = sub;
                    }
                }
            }
        }

        path.remove(target);
        return worst;
    }

    private static void take(List<Container> warehouse, ToIntFunction<Item> spare, Ingredient ing, int amount) {
        for (ItemStack s : ing.getItems()) {
            if (amount <= 0) {
                return;
            }

            int can = Math.min(amount, Math.max(0, spare.applyAsInt(s.getItem())));
            if (can > 0) {
                amount -= Storage.remove(warehouse, Storage.plain(s.getItem()), can);
            }
        }
    }

    // calor que ainda resta do último combustível do morador (em ticks de fornalha)
    static int fuelLeft(VillageData.Resident res) {
        return FUEL.getOrDefault(res.id, 0);
    }

    static void fuelSet(VillageData.Resident res, int ticks) {
        FUEL.put(res.id, ticks);
    }

    // garante combustível para `items` fundições, gastando carvão (ou madeira que sobra) do armazém
    static boolean fuel(VillageData.Resident res, List<Container> warehouse, ToIntFunction<Item> spare, int items) {
        int need = items * SMELT_TICKS;
        int have = FUEL.getOrDefault(res.id, 0);
        Item[] order = {Items.COAL, Items.CHARCOAL, Items.COAL_BLOCK, Items.BLAZE_ROD, Items.DRIED_KELP_BLOCK};
        while (have < need) {
            Item pick = null;
            for (Item f : order) {
                if (spare.applyAsInt(f) > 0) {
                    pick = f;
                    break;
                }
            }

            if (pick == null) {
                for (Container c : warehouse) {
                    for (int i = 0; i < c.getContainerSize() && pick == null; i++) {
                        ItemStack s = c.getItem(i);
                        if (!s.isEmpty() && (s.is(ItemTags.LOGS_THAT_BURN) || s.is(ItemTags.PLANKS) || s.is(Items.STICK))
                            && spare.applyAsInt(s.getItem()) > 0) {
                            pick = s.getItem();
                        }
                    }
                }
            }

            if (pick == null) {
                return false;
            }

            int burn = new ItemStack(pick).getBurnTime(RecipeType.SMELTING);
            if (burn <= 0 || Storage.remove(warehouse, Storage.plain(pick), 1) <= 0) {
                return false;
            }

            have += burn;
        }

        FUEL.put(res.id, have - need);
        return true;
    }

    // estação e efeitos

    // cortador de pedras, bancada ou fornalha perto do bloco da Oficina, conforme a última leva
    static BlockPos station(ServerLevel level, BlockPos work, VillageData.Resident res) {
        Kind kind = LAST.getOrDefault(res.id, Kind.CUT);
        BlockPos cut = null;
        BlockPos craft = null;
        BlockPos smelt = null;
        for (BlockPos p : BlockPos.betweenClosed(work.offset(-7, -2, -7), work.offset(7, 3, 7))) {
            BlockState s = level.getBlockState(p);
            if (cut == null && s.is(Blocks.STONECUTTER)) {
                cut = p.immutable();
            } else if (craft == null && s.is(Blocks.CRAFTING_TABLE)) {
                craft = p.immutable();
            } else if (smelt == null && s.getBlock() instanceof AbstractFurnaceBlock) {
                smelt = p.immutable();
            }
        }

        BlockPos want = switch (kind) {
            case CUT -> cut;
            case CRAFT -> craft;
            case SMELT -> smelt;
        };
        return want != null ? want : (cut != null ? cut : (craft != null ? craft : smelt));
    }

    static void effect(ServerLevel level, BlockPos at) {
        BlockState s = level.getBlockState(at);
        double x = at.getX() + 0.5, y = at.getY() + 1.0, z = at.getZ() + 0.5;
        if (s.getBlock() instanceof AbstractFurnaceBlock) {
            if (s.hasProperty(AbstractFurnaceBlock.LIT) && !s.getValue(AbstractFurnaceBlock.LIT)) {
                level.setBlock(at, s.setValue(AbstractFurnaceBlock.LIT, true), 3);
            }

            level.playSound(null, at, SoundEvents.FURNACE_FIRE_CRACKLE, SoundSource.BLOCKS, 1.0F, 1.0F);
            level.sendParticles(ParticleTypes.FLAME, x, y - 0.3, z, 6, 0.25, 0.2, 0.25, 0.01);
        } else if (s.is(Blocks.STONECUTTER)) {
            level.playSound(null, at, SoundEvents.UI_STONECUTTER_TAKE_RESULT, SoundSource.BLOCKS, 0.8F, 1.0F);
            level.sendParticles(ParticleTypes.CRIT, x, y, z, 8, 0.2, 0.1, 0.2, 0.1);
        } else {
            level.playSound(null, at, SoundEvents.WOOD_HIT, SoundSource.BLOCKS, 0.8F, 1.0F);
            level.sendParticles(ParticleTypes.HAPPY_VILLAGER, x, y, z, 5, 0.3, 0.2, 0.3, 0.0);
        }
    }

    // some as levas antigas de quem saiu da vila
    static void forget(UUID id) {
        FUEL.remove(id);
        LAST.remove(id);
    }

    static boolean has(MinecraftServer server, VillageData.Village village) {
        return village.works.containsKey(Job.ARTESAO) && !VillageManager.waiting(server, village, Registry.WORK_BLOCKS.get(Job.ARTESAO).get());
    }
}
