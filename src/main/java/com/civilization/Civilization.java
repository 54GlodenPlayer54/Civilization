package com.civilization;

import com.mojang.logging.LogUtils;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig.Type;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import org.slf4j.Logger;

@Mod("civilization")
public final class Civilization {
    public static final String ID = "civilization";
    public static final Logger LOG = LogUtils.getLogger();
    private static long lastReport = -1000000L;

    static void guard(String text, Runnable runnable) {
        try {
            runnable.run();
        } catch (RuntimeException exception) {
            long currentTimeMillis = System.currentTimeMillis();
            if (currentTimeMillis - lastReport > 60000L) {
                lastReport = currentTimeMillis;
                LOG.error("Civilization: error while running {} (the game keeps going)", text, exception);
            }
        }
    }

    public Civilization(IEventBus iEventBus, ModContainer modContainer) {
        modContainer.registerConfig(Type.COMMON, Config.SPEC);
        Registry.register(iEventBus);
        CityStructure.register(iEventBus);
        iEventBus.addListener(
            RegisterPayloadHandlersEvent.class,
            event -> event.registrar("1")
                .playToClient(PreviewPayload.TYPE, PreviewPayload.CODEC, (previewPayload, iPayloadContext) -> iPayloadContext.enqueueWork(() -> ClientPreview.set(previewPayload)))
                .playToClient(ScreenPayload.TYPE, ScreenPayload.CODEC, (screenPayload, iPayloadContext) -> iPayloadContext.enqueueWork(() -> Screens.open(screenPayload)))
        );
        if (FMLEnvironment.dist == Dist.CLIENT) {
            ClientPreview.init();
            ClientSetup.init(iEventBus);
            ClientKeys.init(iEventBus);
            MayorIcon.init(iEventBus);
            RequestIconsHud.init(iEventBus);
            SpeechBubbles.init();
            modContainer.registerConfig(Type.CLIENT, RequestIconsHud.SPEC);
        }

        NeoForge.EVENT_BUS.register(Planner.INSTANCE);
        NeoForge.EVENT_BUS.register(VillageManager.INSTANCE);
        NeoForge.EVENT_BUS.register(ConstructionManager.INSTANCE);
        NeoForge.EVENT_BUS.register(Walking.INSTANCE);
        // Clãs, proteção das cidades (gamerule civilizationCityPvp), guardas e invasões de monstros.
        Rules.init();
        NeoForge.EVENT_BUS.register(Clans.INSTANCE);
        NeoForge.EVENT_BUS.register(CityProtection.INSTANCE);
        NeoForge.EVENT_BUS.register(GuardWork.INSTANCE);
        NeoForge.EVENT_BUS.register(Invasions.INSTANCE);
        // Vida social dos moradores: conversar, comer, cumprimentar e esperar o jogador.
        NeoForge.EVENT_BUS.register(Life.INSTANCE);
        NeoForge.EVENT_BUS.register(Psycho.INSTANCE);
        NeoForge.EVENT_BUS.register(Romance.INSTANCE);
        NeoForge.EVENT_BUS.register(PetCommands.INSTANCE);
        NeoForge.EVENT_BUS.register(Proposals.INSTANCE);
        NeoForge.EVENT_BUS.register(MayorCall.INSTANCE);
        NeoForge.EVENT_BUS.register(OldFacing.INSTANCE);
        NeoForge.EVENT_BUS.register(RequestIcons.INSTANCE);
        NeoForge.EVENT_BUS.register(Family.INSTANCE);
        NeoForge.EVENT_BUS.register(Dangers.INSTANCE);
        NeoForge.EVENT_BUS.register(Roads.INSTANCE);
        NeoForge.EVENT_BUS.register(Merchants.INSTANCE);
        // Viajantes e mendigos que chegam pedindo comida, com o ícone deles na tela.
        NeoForge.EVENT_BUS.register(Travelers.INSTANCE);
        NeoForge.EVENT_BUS.register(Thieves.INSTANCE);
        NeoForge.EVENT_BUS.register(Prison.INSTANCE);
        RequestIcons.source(Travelers::icons);
        NeoForge.EVENT_BUS.register(Cities.INSTANCE);
        NeoForge.EVENT_BUS.register(CityAutonomy.INSTANCE);
        // Baús com loot, reputação com as cidades de NPC e guerra entre elas e as vilas dos jogadores.
        NeoForge.EVENT_BUS.register(Loot.INSTANCE);
        NeoForge.EVENT_BUS.register(Reputation.INSTANCE);
        NeoForge.EVENT_BUS.register(Wars.INSTANCE);
        // Relações entre as vilas: diplomacia, caravanas de comércio e reforços das aliadas.
        NeoForge.EVENT_BUS.register(Relations.INSTANCE);
        NeoForge.EVENT_BUS.register(Caravans.INSTANCE);
        NeoForge.EVENT_BUS.register(Allies.INSTANCE);
        NeoForge.EVENT_BUS.register(CommandWords.INSTANCE);
        if (ModList.get().isLoaded("cobblemon")) {
            // Compatibilidade com o Cobblemon: invasores Pokémon e o bloqueio de mobs vanilla.
            // Carregados por nome para que nada do Cobblemon seja tocado quando ele não está instalado.
            for (String text : new String[]{"com.civilization.SpawnBlocker", "com.civilization.RaidManager"}) {
                try {
                    NeoForge.EVENT_BUS.register(Class.forName(text).getDeclaredConstructor().newInstance());
                } catch (ReflectiveOperationException | LinkageError throwable) {
                    LOG.error("Civilization: could not start {}", text, throwable);
                }
            }

            LOG.info("Civilization: Cobblemon compatibility enabled");
        }
        LOG.info("Civilization loaded");
    }
}
