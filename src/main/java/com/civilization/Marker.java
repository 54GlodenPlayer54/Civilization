package com.civilization;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.MapColor;

/**
 * Blocos de referência (só do criativo) que se colocam nas plantas pra guiar os moradores.
 * Os três primeiros mantêm os ids antigos dos "preenchimentos", para plantas já salvas continuarem valendo.
 * A Entrada também vale posta no mundo e tem receita (ver Entrances).
 * O Bloco de Nuvem nunca é salvo na planta; os outros viram ar na obra e ficam guardados como zonas.
 */
enum Marker {
    PLANT("plant", "preenchimento_azul", MapColor.COLOR_BLUE),
    PLACE("place", "preenchimento_amarelo", MapColor.COLOR_YELLOW),
    BREAK("break", "preenchimento_vermelho", MapColor.COLOR_RED),
    CLOUD("cloud", "bloco_nuvem", MapColor.SNOW),
    WORK("work", "marcador_trabalho", MapColor.COLOR_LIGHT_GREEN),
    ENTRANCE("entrance", "marcador_entrada", MapColor.QUARTZ),
    STORAGE("storage", "marcador_deposito", MapColor.COLOR_PURPLE),
    ANIMALS("animals", "marcador_animais", MapColor.COLOR_ORANGE),
    WATER("water", "marcador_agua", MapColor.COLOR_CYAN),
    CELL("cell", "marcador_cela", MapColor.COLOR_GRAY);

    final String key;
    final String blockId;
    final MapColor color;

    Marker(String key, String blockId, MapColor color) {
        this.key = key;
        this.blockId = blockId;
        this.color = color;
    }

    Block block() {
        return Registry.MARKERS.get(this).get();
    }

    static Marker of(BlockState state) {
        if (state.getBlock() instanceof MarkerBlock block) {
            return block.marker;
        }
        return null;
    }

    static Marker byKey(String key) {
        for (Marker marker : values()) {
            if (marker.key.equals(key)) {
                return marker;
            }
        }
        return null;
    }
}
