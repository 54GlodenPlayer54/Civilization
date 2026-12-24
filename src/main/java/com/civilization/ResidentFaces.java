package com.civilization;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Rostos dos moradores nas telas: a chave "skin" dos dados é a mesma textura do corpo (ver Looks); sem ela vale a do nome.
 */
final class ResidentFaces {
    private ResidentFaces() {
    }

    static ResourceLocation skin(CompoundTag resident) {
        ResourceLocation own = resident.getString("skin").isEmpty() ? null : ResourceLocation.tryParse(resident.getString("skin"));
        return own != null ? own : ResourceLocation.parse(Looks.byName(resident.getString("name"), resident.getBoolean("female"), 0));
    }

    // desenha o rosto (com a camada do chapéu) de size x size pixels
    static void draw(GuiGraphics g, CompoundTag resident, int x, int y, int size) {
        PlayerFaceRenderer.draw(g, skin(resident), x, y, size);
    }

    // rosto dentro de uma moldura afundada; a moldura tem size + 2 pixels
    static void framed(GuiGraphics g, CompoundTag resident, int x, int y, int size) {
        Skin.sunken(g::fill, x, y, size + 2, size + 2, Skin.SLOT_BODY);
        draw(g, resident, x + 1, y + 1, size);
    }

    // cor do selo do papel do morador (prefeito, construtor, trabalhador) ou 0 se não tiver
    static int badge(CompoundTag village, CompoundTag resident) {
        int index = resident.getInt("index");
        if (village != null && village.getInt("mayor") == index) {
            return 0xFFE0A800;
        } else if (village != null && village.getInt("builder") == index) {
            return 0xFF2F9FD0;
        } else {
            return Job.byName(resident.getString("job")) != Job.NONE ? 0xFF3FA83F : 0;
        }
    }

    static int roleColor(CompoundTag village, CompoundTag resident) {
        int index = resident.getInt("index");
        if (village != null && village.getInt("mayor") == index) {
            return Skin.GOLD;
        } else if (village != null && village.getInt("builder") == index) {
            return Skin.CYAN;
        } else {
            return Job.byName(resident.getString("job")) != Job.NONE ? Skin.GOOD : Skin.MUTED;
        }
    }

    static ItemStack pokeBall() {
        Item ball = BuiltInRegistries.ITEM.get(ResourceLocation.fromNamespaceAndPath("cobblemon", "poke_ball"));
        return new ItemStack(ball == Items.AIR ? Items.ENDER_PEARL : ball);
    }
}
