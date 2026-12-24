package com.civilization;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.nbt.CompoundTag;

final class Screens {
    static void open(ScreenPayload screenPayload) {
        CompoundTag data = screenPayload.data();
        Minecraft minecraft = Minecraft.getInstance();
        if (screenPayload.kind().equals("hut") && data.getBoolean("refresh")) {
            if (minecraft.screen instanceof HutScreen hutScreen) {
                hutScreen.update(data);
            }
        } else if (screenPayload.kind().equals("mayor_icon")) {
            MayorIcon.set(data);
        } else if (screenPayload.kind().equals("balao")) {
            SpeechBubbles.add(data);
        } else if (screenPayload.kind().equals("request_icons")) {
            RequestIconsHud.set(data);
        } else if (screenPayload.kind().equals("close")) {
            if (minecraft.screen instanceof PanelScreen) {
                minecraft.setScreen(null);
            }
        } else {
            String kind = screenPayload.kind();

            Object value = switch (kind) {
                case "build" -> new BuildScreen(data);
                case "found" -> new FoundScreen(data);
                case "save" -> new SaveScreen(data);
                case "village" -> new VillageScreen(data);
                case "materials" -> new MaterialsScreen(data);
                case "hut" -> new HutScreen(data);
                case "work" -> new WorkScreen(data);
                case "prison" -> new PrisonScreen(data);
                case "reputation" -> new ReputationScreen(data);
                case "inn" -> new InnScreen(data);
                case "resident_info" -> new ResidentInfoScreen(data);
                default -> null;
            };
            if (value != null) {
                minecraft.setScreen((Screen)value);
            }
        }
    }
}
