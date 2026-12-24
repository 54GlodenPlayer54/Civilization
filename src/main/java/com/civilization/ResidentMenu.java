package com.civilization;

import com.mojang.datafixers.util.Pair;
import java.util.function.Predicate;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

final class ResidentMenu extends AbstractContainerMenu {
    static final int STATS = 9;
    static final int GRID_X = 120;
    static final int MAIN_Y = 30;
    static final int HOTBAR_Y = 88;
    static final int PLAYER_Y = 119;
    static final int PLAYER_HOTBAR_Y = 177;
    static final int ARMOR_Y = 168;
    private static final int OWN = 41;
    final CompoundTag info;
    final Container items;
    private final ContainerData stats;
    private final Predicate<Player> valid;
    private final boolean editable;

    ResidentMenu(int n, Inventory inventory, RegistryFriendlyByteBuf buf) {
        this(n, inventory, new SimpleContainer(41), new SimpleContainerData(9), buf.readNbt(), player -> true);
    }

    ResidentMenu(int n, Inventory inventory, Container container, ContainerData containerData, CompoundTag tag, Predicate<Player> predicate) {
        super(Registry.RESIDENT_MENU.get(), n);
        this.info = tag;
        this.items = container;
        this.stats = containerData;
        this.valid = predicate;
        this.editable = tag.getBoolean("owner");

        for (int i = 0; i < 9; i++) {
            this.addSlot(new ResidentMenu.ResidentSlot(container, i, 120 + i * 18, 88));
        }

        for (int i = 9; i < 36; i++) {
            int count = i - 9;
            this.addSlot(new ResidentMenu.ResidentSlot(container, i, 120 + count % 9 * 18, 30 + count / 9 * 18));
        }

        Player player = inventory.player;
        this.addSlot(this.armor(container, 36, 62, EquipmentSlot.FEET, InventoryMenu.EMPTY_ARMOR_SLOT_BOOTS, player));
        this.addSlot(this.armor(container, 37, 44, EquipmentSlot.LEGS, InventoryMenu.EMPTY_ARMOR_SLOT_LEGGINGS, player));
        this.addSlot(this.armor(container, 38, 26, EquipmentSlot.CHEST, InventoryMenu.EMPTY_ARMOR_SLOT_CHESTPLATE, player));
        this.addSlot(this.armor(container, 39, 8, EquipmentSlot.HEAD, InventoryMenu.EMPTY_ARMOR_SLOT_HELMET, player));
        this.addSlot(new ResidentMenu.ResidentSlot(container, 40, 86, 168) {
            @Override
            public Pair<ResourceLocation, ResourceLocation> getNoItemIcon() {
                return Pair.of(InventoryMenu.BLOCK_ATLAS, InventoryMenu.EMPTY_ARMOR_SLOT_SHIELD);
            }
        });

        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 9; j++) {
                this.addSlot(new Slot(inventory, 9 + i * 9 + j, 120 + j * 18, 119 + i * 18));
            }
        }

        for (int i = 0; i < 9; i++) {
            this.addSlot(new Slot(inventory, i, 120 + i * 18, 177));
        }

        this.addDataSlots(containerData);
    }

    private Slot armor(Container container, int n, int count, final EquipmentSlot equipmentSlot, final ResourceLocation id, final Player player) {
        return new ResidentMenu.ResidentSlot(container, n, count, 168) {
            @Override
            public boolean mayPlace(ItemStack stack) {
                return ResidentMenu.this.editable && player.getEquipmentSlotForItem(stack) == equipmentSlot;
            }

            @Override
            public int getMaxStackSize() {
                return 1;
            }

            @Override
            public Pair<ResourceLocation, ResourceLocation> getNoItemIcon() {
                return Pair.of(InventoryMenu.BLOCK_ATLAS, id);
            }
        };
    }

    int hunger() {
        return this.stats.get(0);
    }

    int happiness() {
        return this.stats.get(1);
    }

    int health() {
        return this.stats.get(2);
    }

    int maxHealth() {
        return this.stats.get(3);
    }

    int held() {
        return this.stats.get(4);
    }

    int pokemonHealth() {
        return this.stats.get(5);
    }

    int pokemonMaxHealth() {
        return this.stats.get(6);
    }

    int bond() {
        return this.stats.get(7);
    }

    int pokemonLevel() {
        return this.stats.get(8);
    }

    @Override
    public ItemStack quickMoveStack(Player player, int n) {
        Slot slot = this.slots.get(n);
        if (this.editable && slot.hasItem()) {
            ItemStack stack = slot.getItem();
            ItemStack held = stack.copy();
            if (n < 41) {
                if (!this.moveItemStackTo(stack, 41, this.slots.size(), true)) {
                    return ItemStack.EMPTY;
                }
            } else {
                boolean ok = false;

                for (int i = 36; i <= 39 && !ok; i++) {
                    Slot otherSlot = this.slots.get(i);
                    if (!otherSlot.hasItem() && otherSlot.mayPlace(stack)) {
                        ok = this.moveItemStackTo(stack, i, i + 1, false);
                    }
                }

                if (!ok && ToolKind.isTool(stack)) {
                    ok = this.moveItemStackTo(stack, 0, 9, false);
                }

                if (!ok && !this.moveItemStackTo(stack, 0, 36, false)) {
                    return ItemStack.EMPTY;
                }
            }

            if (stack.isEmpty()) {
                slot.setByPlayer(ItemStack.EMPTY);
            } else {
                slot.setChanged();
            }

            return held;
        } else {
            return ItemStack.EMPTY;
        }
    }

    @Override
    public boolean stillValid(Player player) {
        return this.valid.test(player);
    }

    private class ResidentSlot extends Slot {
        ResidentSlot(Container container, int n, int count, int index) {
            super(container, n, count, index);
        }

        @Override
        public boolean mayPlace(ItemStack stack) {
            return ResidentMenu.this.editable;
        }

        @Override
        public boolean mayPickup(Player player) {
            return ResidentMenu.this.editable;
        }
    }
}
