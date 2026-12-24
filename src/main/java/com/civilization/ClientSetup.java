package com.civilization;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;

final class ClientSetup {
    static void init(IEventBus iEventBus) {
        iEventBus.addListener(RegisterMenuScreensEvent.class, event -> {
            event.register(Registry.RESIDENT_MENU.get(), ResidentScreen::new);
            event.register(Registry.STORAGE_MENU.get(), StorageScreen::new);
        });
        iEventBus.addListener(EntityRenderersEvent.RegisterRenderers.class, e -> {
            e.registerEntityRenderer(Registry.RESIDENT.get(), ResidentRenderer::new);
            // mascates e vendedores ambulantes têm aparência humana, não de villager
            e.registerEntityRenderer(net.minecraft.world.entity.EntityType.WANDERING_TRADER, HumanTraderRenderer::new);
            e.registerEntityRenderer(Registry.CART.get(), CartRenderer::new);
            e.registerEntityRenderer(Registry.SEAT.get(), net.minecraft.client.renderer.entity.NoopRenderer::new);
        });
        iEventBus.addListener(EntityRenderersEvent.RegisterLayerDefinitions.class, e -> {
            for (int i = 1; i <= CartModel.LEVELS; i++) {
                int level = i;
                e.registerLayerDefinition(CartModel.layer(level), () -> CartShapes.level(level));
            }
        });
    }
}
