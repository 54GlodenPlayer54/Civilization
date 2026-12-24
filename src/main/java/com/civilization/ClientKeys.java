package com.civilization;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.InputConstants.Type;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent.Post;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.common.NeoForge;

final class ClientKeys {
    private static final String CATEGORY = "key.categories.civilization";

    // escolher o prefeito, enquanto o ícone da coroa está na tela (MayorIcon)
    static final KeyMapping CHOOSE_MAYOR = new KeyMapping("key.civilization.choose_mayor", KeyConflictContext.IN_GAME, Type.KEYSYM, 74, CATEGORY);

    // ícones de pedidos: todos, só os urgentes ou nenhum (RequestIconsHud)
    static final KeyMapping TOGGLE_ICONS = new KeyMapping("key.civilization.toggle_icons", KeyConflictContext.IN_GAME, Type.KEYSYM, 75, CATEGORY);

    static void init(IEventBus iEventBus) {
        iEventBus.addListener(RegisterKeyMappingsEvent.class, event -> {
            for (ClientKeys.Move move : ClientKeys.Move.values()) {
                event.register(move.key);
            }

            event.register(CHOOSE_MAYOR);
            event.register(TOGGLE_ICONS);
        });
        NeoForge.EVENT_BUS.addListener(Post.class, event -> {
            while (CHOOSE_MAYOR.consumeClick()) {
                MayorIcon.choose();
            }

            while (TOGGLE_ICONS.consumeClick()) {
                RequestIconsHud.toggle();
            }

            for (ClientKeys.Move move : ClientKeys.Move.values()) {
                while (move.key.consumeClick()) {
                    if (ClientPreview.active() && Minecraft.getInstance().player != null) {
                        move.run();
                    }
                }
            }
        });
    }

    static boolean press(int n, int count) {
        for (ClientKeys.Move move : ClientKeys.Move.values()) {
            if (move.key.getKey().equals(InputConstants.getKey(n, count))) {
                move.run();
                return true;
            }
        }

        return false;
    }

    private static enum Move {
        FORWARD("forward", 265),
        BACK("back", 264),
        LEFT("left", 263),
        RIGHT("right", 262),
        UP("up", 266),
        DOWN("down", 267),
        ROTATE("rotate", 268);

        final KeyMapping key;
        final String way;

        private Move(String way, int n) {
            this.way = way;
            this.key = new KeyMapping("key.civilization." + way, KeyConflictContext.IN_GAME, Type.KEYSYM, n, "key.categories.civilization");
        }

        void run() {
            if (this == ROTATE) {
                PanelScreen.send("build rotate");
            } else {
                PanelScreen.send("build move " + this.way + (Screen.hasShiftDown() ? " 5" : ""));
            }
        }
    }
}
