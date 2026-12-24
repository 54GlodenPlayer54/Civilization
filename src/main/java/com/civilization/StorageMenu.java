package com.civilization;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

final class StorageMenu extends AbstractContainerMenu {
    static final int ROWS = 6;
    static final int SIZE = 54;
    static final int WIDTH = 176;
    static final int HEIGHT = 226;
    static final int STORAGE_Y = 18;
    static final int PLAYER_Y = 144;
    static final int HOTBAR_Y = 202;
    private final Container storage;

    StorageMenu(int n, Inventory inventory, RegistryFriendlyByteBuf buf) {
        this(n, inventory, new SimpleContainer(54));
    }

    StorageMenu(int n, Inventory inventory, Container container) {
        super(Registry.STORAGE_MENU.get(), n);
        this.storage = container;
        container.startOpen(inventory.player);

        for (int i = 0; i < 6; i++) {
            for (int j = 0; j < 9; j++) {
                this.addSlot(new Slot(container, j + i * 9, 8 + j * 18, 18 + i * 18));
            }
        }

        for (int i = 0; i < 3; i++) {
            for (int j = 0; j < 9; j++) {
                this.addSlot(new Slot(inventory, 9 + j + i * 9, 8 + j * 18, 144 + i * 18));
            }
        }

        for (int i = 0; i < 9; i++) {
            this.addSlot(new Slot(inventory, i, 8 + i * 18, 202));
        }
    }

    @Override
    public ItemStack quickMoveStack(Player player, int n) {
        Slot slot = this.slots.get(n);
        if (!slot.hasItem()) {
            return ItemStack.EMPTY;
        } else {
            ItemStack stack = slot.getItem();
            ItemStack held = stack.copy();
            if (n < 54) {
                if (!this.moveItemStackTo(stack, 54, this.slots.size(), true)) {
                    return ItemStack.EMPTY;
                }
            } else if (!this.moveItemStackTo(stack, 0, 54, false)) {
                return ItemStack.EMPTY;
            }

            if (stack.isEmpty()) {
                slot.setByPlayer(ItemStack.EMPTY);
            } else {
                slot.setChanged();
            }

            return held;
        }
    }

    @Override
    public boolean stillValid(Player player) {
        return this.storage.stillValid(player);
    }

    @Override
    public void removed(Player player) {
        super.removed(player);
        this.storage.stopOpen(player);
    }
}
