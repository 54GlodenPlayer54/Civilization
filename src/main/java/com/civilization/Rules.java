package com.civilization;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.GameRules;

/**
 * Gamerules do mod (mudam por mundo, com /gamerule):
 * - civilizationCityPvp (falso): com ele ligado (e o pvp do servidor ligado), as cidades ficam abertas para
 *   guerra: quem não tem permissão pode quebrar, colocar, abrir baús, atacar moradores e lutar com jogadores
 *   dentro da cidade. Desligado, só o dono, o clã do dono e os jogadores permitidos mexem na cidade, e não há
 *   PvP dentro das cidades.
 * - civilizationInvasions (verdadeiro): invasões de monstros nas cidades (modo vanilla).
 * - civilizationVillageRaiding (verdadeiro): cidades de NPC podem ser saqueadas e atacadas, com reputação e guerra
 *   (ver Reputation e Wars). Desligado, os baús e os moradores delas voltam a ser protegidos.
 */
final class Rules {
    static final GameRules.Key<GameRules.BooleanValue> CITY_PVP = GameRules.register(
        "civilizationCityPvp", GameRules.Category.PLAYER, GameRules.BooleanValue.create(false)
    );
    static final GameRules.Key<GameRules.BooleanValue> INVASIONS = GameRules.register(
        "civilizationInvasions", GameRules.Category.MOBS, GameRules.BooleanValue.create(true)
    );

    static final GameRules.Key<GameRules.BooleanValue> RAIDING = GameRules.register(
        "civilizationVillageRaiding", GameRules.Category.PLAYER, GameRules.BooleanValue.create(true)
    );

    private Rules() {
    }

    // carrega a classe (registra as gamerules) durante a construção do mod
    static void init() {
    }

    // PvP das cidades: precisa da gamerule e do pvp do servidor (server.properties) ligados
    static boolean cityPvp(MinecraftServer server) {
        return server.isPvpAllowed() && server.getGameRules().getBoolean(CITY_PVP);
    }

    // saquear e atacar cidades de NPC, e os guerreiros delas atacarem as vilas dos jogadores
    static boolean raiding(MinecraftServer server) {
        return server.getGameRules().getBoolean(RAIDING);
    }

    static boolean invasions(MinecraftServer server) {
        return server.getGameRules().getBoolean(INVASIONS);
    }
}
