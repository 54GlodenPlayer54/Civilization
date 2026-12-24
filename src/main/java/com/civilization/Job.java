package com.civilization;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;

enum Job {
    NONE("resident", "", null, ""),
    FERREIRO("blacksmith", "ferraria", null, ""),
    FAZENDEIRO("farmer", "fazenda", ItemTags.HOES, "hoe"),
    LENHADOR("lumberjack", "madeireira", ItemTags.AXES, "axe"),
    MINERADOR("miner", "pedreira", ItemTags.PICKAXES, "pickaxe"),
    APRICORN("apricorn_collector", "apricorn_collector", null, ""),
    NURSE("nurse", "pokemon_center", null, ""),
    // guarda: patrulha a cidade e luta contra monstros, invasores e inimigos (ver GuardWork)
    GUARDA("guard", "quartel", ItemTags.SWORDS, "sword"),
    // artesão: na Oficina, transforma os blocos básicos do armazém nos blocos que faltam nas obras (ver Workshop)
    ARTESAO("craftsman", "oficina", null, ""),
    // estalajadeiro: cuida da Estalagem, onde o jogador contrata moradores novos (ver Inn)
    ESTALAJADEIRO("innkeeper", "estalagem", null, ""),
    // curandeiro: na Enfermaria, cura os moradores feridos (e jogadores perto); existe com ou sem Cobblemon
    CURANDEIRO("healer", "enfermaria", null, ""),
    // porteiro: recebe no Portão da Cidade os comerciantes das outras cidades (ver Merchants); com ele as visitas são mais frequentes
    PORTEIRO("gatekeeper", "portao", null, ""),
    // praça (sem trabalhador): onde os moradores se sentam pra conversar e os viajantes esperam comida (ver Places e Travelers)
    PRACA("plaza", "praca", null, ""),
    // feirante: atende na barraca do Mercado; vende o que sobra no armazém e mercadorias de fora (ver Market)
    MERCADO("marketer", "mercado", null, ""),
    // taverneiro: cozinha a comida crua do armazém e recebe os moradores no fim do dia (ver Tavern)
    TAVERNA("tavernkeeper", "taverna", null, ""),
    // bibliotecário: ensina quem visita a Biblioteca (ver Places.teach)
    BIBLIOTECA("librarian", "biblioteca", null, ""),
    // parque (sem trabalhador): lugar de passeio, o preferido das crianças
    PARQUE("park", "parque", null, "");

    private final String key;
    final String blockId;
    final TagKey<Item> tool;
    private final String toolKey;

    private Job(String key, String blockId, TagKey<Item> tagKey, String toolKey) {
        this.key = key;
        this.blockId = blockId;
        this.tool = tagKey;
        this.toolKey = toolKey;
    }

    // Tem trabalhador. Praça e Parque são só lugares: ninguém é contratado pra eles
    boolean staffed() {
        return this != NONE && this != PRACA && this != PARQUE;
    }

    MutableComponent title(boolean ok) {
        return Lang.tr("job." + this.key + (ok ? ".female" : ".male"));
    }

    MutableComponent place() {
        return Component.translatable("block.civilization." + this.blockId);
    }

    MutableComponent toolName() {
        return Lang.tr("tool." + this.toolKey);
    }

    static Job byName(String text) {
        for (Job job : values()) {
            if (job.name().equals(text)) {
                return job;
            }
        }

        return NONE;
    }

    // coletor de Apricorns e Pokémon Center só existem com o Cobblemon instalado
    boolean available() {
        return (this != APRICORN && this != NURSE) || Compat.cobblemon();
    }
}
