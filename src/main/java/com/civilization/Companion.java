package com.civilization;

import java.util.List;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Mob;
import net.neoforged.fml.ModList;

/**
 * O companheiro de cada morador. O núcleo do mod só conversa com esta interface; nenhuma classe do
 * núcleo importa nada do Cobblemon.
 *
 * Sem o Cobblemon, vale {@link #NONE} (ninguém tem companheiro). Com o Cobblemon instalado, a
 * implementação é {@code CobblemonCompanion}, carregada por nome para que as classes do Cobblemon
 * nunca sejam tocadas quando ele não está presente.
 */
interface Companion {
    Companion NONE = new Companion() {
    };

    // true quando há companheiros (Cobblemon instalado)
    default boolean present() {
        return false;
    }

    // escolhe a espécie do companheiro de um morador novo ("" = nenhum)
    default String pickSpecies(Random random, List<String> taken) {
        return "";
    }

    /** Cria o companheiro do morador no mundo, perto de {@code at}. */
    default void spawn(ServerLevel level, VillageData.Village village, int index, BlockPos at) {
    }

    // copia vida, nível e vínculo do companheiro pros campos do morador
    default void refresh(ServerLevel level, VillageData.Resident resident) {
    }

    // cuidado de cada segundo: treino, descanso, cura e evolução
    default void care(
        MinecraftServer server,
        VillageData data,
        VillageData.Village village,
        ServerLevel level,
        ServerPlayer owner,
        int index,
        VillageData.Resident resident,
        Mob body,
        BlockPos healer
    ) {
    }

    // O curandeiro cura um companheiro ferido. Devolve true se curou alguém
    default boolean healOne(ServerLevel level, VillageData.Village village) {
        return false;
    }

    /**
     * Ajuda do Pokémon no trabalho do morador, de forma "orgânica": cada elemento ajuda numa área (fogo acende a
     * fornalha do ferreiro, planta faz a plantação crescer, água molha a terra...). Chamado a cada segundo.
     */
    default void assist(ServerLevel level, VillageData.Village village, VillageData.Resident resident, Mob body, BlockPos work) {
    }

    // O Centro Pokémon cura o time dos jogadores que estão perto dele. Devolve true se curou alguém
    default boolean healPlayers(ServerLevel level, BlockPos center) {
        return false;
    }

    // o companheiro ajuda mais rápido na obra (tipos lutador, terra, pedra e aço)
    default boolean fastHelper(Mob helper) {
        return false;
    }

    /**
     * Status do companheiro como o Cobblemon mostra: nível, natureza, habilidade, tipos e, para
     * PS, Ataque, Defesa, Ataque Esp., Defesa Esp. e Velocidade, o valor atual, o IV e o EV.
     * null quando não há companheiro.
     */
    default net.minecraft.nbt.CompoundTag details(ServerLevel level, VillageData.Resident resident) {
        return null;
    }

    // a cada segundo por vila: soltar e guardar o time, procurar Pokémon selvagens, marcar batalhas e brincadeiras
    default void second(MinecraftServer server, VillageData data, VillageData.Village village, ServerLevel level) {
    }

    // todo tick: brincadeiras, capturas e batalhas dos moradores com os Pokémon deles
    default void tick(MinecraftServer server) {
    }

    /** Comando de operador: faz já, com um dos moradores de {@code near}, soltar, guardar, capturar, batalhar, carinho... */
    default boolean order(ServerLevel level, VillageData.Village village, List<Integer> near, String action) {
        return false;
    }

    // O jogador clicou num Pokémon ou morador numa batalha: abre a batalha pra assistir (null = a mais perto). true = era isso mesmo
    default boolean watch(ServerPlayer player, net.minecraft.world.entity.Entity target) {
        return false;
    }

    // false = este Pokémon sobrou de uma batalha que já acabou e não pode voltar ao mundo
    default boolean allowed(net.minecraft.world.entity.Entity entity) {
        return true;
    }

    // o parceiro principal está na Poké Ball: desmaiou e descansa, ou luta agora
    default boolean resting(VillageData.Resident resident) {
        return false;
    }

    static Companion get() {
        return Holder.INSTANCE;
    }

    final class Holder {
        static final Companion INSTANCE = load();

        private Holder() {
        }

        private static Companion load() {
            if (!ModList.get().isLoaded("cobblemon")) {
                Civilization.LOG.info("Civilization: Cobblemon not installed, residents have no companions");
                return NONE;
            } else {
                try {
                    return (Companion)Class.forName("com.civilization.CobblemonCompanion").getDeclaredConstructor().newInstance();
                } catch (ReflectiveOperationException | LinkageError e) {
                    Civilization.LOG.error("Civilization: could not load the Cobblemon compatibility", e);
                    return NONE;
                }
            }
        }
    }
}
