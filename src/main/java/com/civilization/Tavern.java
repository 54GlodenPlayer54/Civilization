package com.civilization;

import java.util.List;
import java.util.Map;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Taverna: o taverneiro cozinha a comida crua do armazém (gasta combustível) e assa pão com o trigo que sobra.
 * Nada é criado do nada: o que entra na panela sai do armazém.
 */
final class Tavern {
    private static final int BATCH = 4;
    // trigo que fica guardado pros animais e as obras
    private static final int WHEAT_KEPT = 16;
    private static final Map<Item, Item> COOKED = Map.of(
        Items.BEEF, Items.COOKED_BEEF, Items.PORKCHOP, Items.COOKED_PORKCHOP, Items.MUTTON, Items.COOKED_MUTTON,
        Items.CHICKEN, Items.COOKED_CHICKEN, Items.RABBIT, Items.COOKED_RABBIT, Items.COD, Items.COOKED_COD,
        Items.SALMON, Items.COOKED_SALMON
    );

    private Tavern() {
    }

    static boolean cook(ServerLevel level, VillageData.Village village, VillageData.Resident cook, List<Container> store) {
        if (store.isEmpty()) {
            return false;
        }

        Map<Item, Integer> needs = ConstructionManager.INSTANCE.needs(level.getServer(), village);
        java.util.function.ToIntFunction<Item> spare = i -> Storage.count(store, Storage.plain(i)) - needs.getOrDefault(i, 0);
        for (Map.Entry<Item, Item> e : COOKED.entrySet()) {
            if (cook(cook, store, spare, e.getKey(), e.getValue(), 0)) {
                return true;
            }
        }

        // batata vira batata assada, mas sobra semente para o fazendeiro
        if (cook(cook, store, spare, Items.POTATO, Items.BAKED_POTATO, 16)) {
            return true;
        }

        if (spare.applyAsInt(Items.WHEAT) >= WHEAT_KEPT + 3 && Storage.count(store, Storage.plain(Items.BREAD)) < 64) {
            Storage.remove(store, Storage.plain(Items.WHEAT), 3);
            put(cook, store, new ItemStack(Items.BREAD));
            return true;
        }

        return false;
    }

    private static boolean cook(VillageData.Resident cook, List<Container> store, java.util.function.ToIntFunction<Item> spare, Item raw, Item done, int kept) {
        int n = Math.min(BATCH, spare.applyAsInt(raw) - kept);
        if (n <= 0 || !Workshop.fuel(cook, store, spare, n)) {
            return false;
        }

        n = Storage.remove(store, Storage.plain(raw), n);
        put(cook, store, new ItemStack(done, n));
        return n > 0;
    }

    private static void put(VillageData.Resident cook, List<Container> store, ItemStack stack) {
        Storage.insert(store, stack);
        if (!stack.isEmpty()) {
            Storage.insert(cook.items, stack);
        }
    }
}
