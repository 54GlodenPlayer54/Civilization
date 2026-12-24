package com.civilization;

import net.neoforged.fml.ModList;

/** Pontos de compatibilidade opcionais. Tudo que é do Cobblemon some quando ele não está carregado. */
final class Compat {
    private Compat() {
    }

    static boolean cobblemon() {
        return ModList.get() != null && ModList.get().isLoaded("cobblemon");
    }

    // espécie do Pokémon do morador, ou vazio sem Cobblemon (mundos antigos guardam a espécie mesmo assim)
    static String species(String species) {
        return cobblemon() && species != null ? species : "";
    }
}
