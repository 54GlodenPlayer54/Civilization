package com.civilization;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map.Entry;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ArmorItem.Type;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;

final class Storage {
    static final int HOTBAR = 9;
    static final int MAIN = 36;
    static final int FEET = 36;
    static final int LEGS = 37;
    static final int CHEST = 38;
    static final int HEAD = 39;
    static final int OFFHAND = 40;
    static final int SIZE = 41;

    private static int usable(Container container) {
        return container.getContainerSize() == 41 ? 36 : container.getContainerSize();
    }

    static void insert(Container container, ItemStack stack) {
        int n = usable(container);
        boolean ok = false;

        for (int i = 0; i < 2 && !stack.isEmpty(); i++) {
            for (int j = 0; j < n && !stack.isEmpty(); j++) {
                ItemStack held = container.getItem(j);
                if (i == 0 && !held.isEmpty() && ItemStack.isSameItemSameComponents(held, stack)) {
                    int count = Math.min(stack.getCount(), Math.min(container.getMaxStackSize(), held.getMaxStackSize()) - held.getCount());
                    if (count > 0) {
                        held.grow(count);
                        stack.shrink(count);
                        ok = true;
                    }
                } else if (i == 1 && held.isEmpty() && container.canPlaceItem(j, stack)) {
                    container.setItem(j, stack.split(stack.getMaxStackSize()));
                    ok = true;
                }
            }
        }

        if (ok) {
            container.setChanged();
        }
    }

    static void insert(List<Container> containers, ItemStack stack) {
        for (Container container : containers) {
            if (stack.isEmpty()) {
                return;
            }

            insert(container, stack);
        }
    }

    static int count(Container container, Predicate<ItemStack> predicate) {
        int n = 0;

        for (int i = 0; i < usable(container); i++) {
            ItemStack stack = container.getItem(i);
            if (!stack.isEmpty() && predicate.test(stack)) {
                n += stack.getCount();
            }
        }

        return n;
    }

    static int count(List<Container> containers, Predicate<ItemStack> predicate) {
        int n = 0;

        for (Container container : containers) {
            n += count(container, predicate);
        }

        return n;
    }

    static Predicate<ItemStack> plain(Item item) {
        return stack -> stack.is(item) && stack.getComponentsPatch().isEmpty();
    }

    static int remove(List<Container> containers, Predicate<ItemStack> predicate, int n) {
        int count = 0;

        for (Container container : containers) {
            boolean ok = false;

            for (int i = 0; i < usable(container) && count < n; i++) {
                ItemStack stack = container.getItem(i);
                if (!stack.isEmpty() && predicate.test(stack)) {
                    count += container.removeItem(i, n - count).getCount();
                    ok = true;
                }
            }

            if (ok) {
                container.setChanged();
            }

            if (count >= n) {
                break;
            }
        }

        return count;
    }

    static ItemStack takeOne(List<Container> containers, Predicate<ItemStack> predicate) {
        for (Container container : containers) {
            for (int i = 0; i < usable(container); i++) {
                ItemStack stack = container.getItem(i);
                if (!stack.isEmpty() && predicate.test(stack)) {
                    ItemStack held = container.removeItem(i, 1);
                    container.setChanged();
                    return held;
                }
            }
        }

        return ItemStack.EMPTY;
    }

    static int freeSlots(Container container) {
        int n = 0;

        for (int i = 0; i < usable(container); i++) {
            if (container.getItem(i).isEmpty()) {
                n++;
            }
        }

        return n;
    }

    static List<Container> warehouse(ServerLevel level, VillageData.Village village) {
        ArrayList arrayList = new ArrayList();
        if (village.warehouse == null) {
            return arrayList;
        } else {
            arrayList.add(village.storage);
            BoxArea warehouseBox = village.warehouseBox;
            if (warehouseBox == null) {
                return arrayList;
            } else {
                BlockPos pos = warehouseBox.min();
                BlockPos spot = warehouseBox.max();

                for (int i = pos.getX() >> 4; i <= spot.getX() >> 4; i++) {
                    for (int j = pos.getZ() >> 4; j <= spot.getZ() >> 4; j++) {
                        if (level.hasChunk(i, j)) {
                            LevelChunk chunk = level.getChunk(i, j);

                            for (Entry entry : chunk.getBlockEntities().entrySet()) {
                                BlockPos at = (BlockPos)entry.getKey();
                                BlockEntity blockEntity = (BlockEntity)entry.getValue();
                                if (blockEntity instanceof Container container
                                    && at.getX() >= pos.getX()
                                    && at.getX() <= spot.getX()
                                    && at.getY() >= pos.getY()
                                    && at.getY() <= spot.getY()
                                    && at.getZ() >= pos.getZ()
                                    && at.getZ() <= spot.getZ()) {
                                    arrayList.add(container);
                                }
                            }
                        }
                    }
                }

                return arrayList;
            }
        }
    }

    static int food(ItemStack stack) {
        FoodProperties foodProperties = stack.get(DataComponents.FOOD);
        return foodProperties == null ? 0 : foodProperties.nutrition();
    }

    // cabe pelo menos mais uma pilha?
    static boolean space(Container bag) {
        return freeSlots(bag) > 0;
    }

    /**
     * Quanto de cada espaço da mochila sobra para o armazém. Fica com uma ferramenta e uma armadura de cada tipo,
     * (se `gear`), `food` comidas e, de cada item, o que `keep` mandar (sementes do fazendeiro, materiais da obra...).
     */
    static int[] surplus(VillageData.Resident res, java.util.function.ToIntFunction<ItemStack> keep, int food, boolean gear) {
        int[] out = new int[MAIN];
        EnumSet<ToolKind> kinds = EnumSet.noneOf(ToolKind.class);
        EnumSet<Type> armor = EnumSet.noneOf(Type.class);
        java.util.Map<Item, Integer> kept = new java.util.HashMap<>();
        boolean hoe = false;
        int meals = 0;
        List<Integer> order = new ArrayList<>();
        order.add(res.held);
        for (int i = 0; i < MAIN; i++) {
            if (i != res.held) {
                order.add(i);
            }
        }

        for (int slot : order) {
            ItemStack s = res.items.getItem(slot);
            if (s.isEmpty() || slot >= MAIN) {
                continue;
            }

            int limit = keep.applyAsInt(s);
            if (limit == Integer.MAX_VALUE) {
                continue;
            }

            if (!gear) {
                // ferreiro: o que ele faz é para os outros
            } else if (ToolKind.isTool(s)) {
                boolean only = false;
                for (ToolKind k : ToolKind.values()) {
                    if (k.matches(s)) {
                        only |= kinds.add(k);
                    }
                }

                if (!hoe && Job.FAZENDEIRO.tool != null && s.is(Job.FAZENDEIRO.tool)) {
                    hoe = true;
                    only = true;
                }

                if (only) {
                    continue;
                }
            } else if (s.getItem() instanceof ArmorItem a && armor.add(a.getType())) {
                continue;
            }

            int have = kept.getOrDefault(s.getItem(), 0);
            int stay = Math.min(s.getCount(), Math.max(0, limit - have));
            kept.put(s.getItem(), have + stay);
            if (food(s) > 0) {
                int more = Math.min(s.getCount() - stay, Math.max(0, food - meals));
                stay += more;
                meals += more;
            }

            out[slot] = s.getCount() - stay;
        }

        return out;
    }
}
