package com.civilization;

import java.util.List;
import net.minecraft.network.chat.MutableComponent;

public enum RaidType {
    INCENDIARIOS(
        "incendiarios",
        List.of(
            line("torchic", 0, "combusken", 16, "blaziken", 36),
            line("litwick", 0, "lampent", 41, "chandelure", 52),
            line("slugma", 0, "magcargo", 38),
            line("magby", 0, "magmar", 30, "magmortar", 45)
        )
    ),
    ARQUEIROS("arqueiros", List.of(line("rowlet", 0, "dartrix", 17, "decidueye", 34), line("spinarak", 0, "ariados", 22))),
    CATADORES("catadores", List.of(line("trubbish", 0, "garbodor", 36), line("koffing", 0, "weezing", 35), line("goomy", 0, "sliggoo", 40, "goodra", 50))),
    ASSALTANTES("assaltantes", List.of(line("meowth", 0, "persian", 28), line("geodude", 0, "graveler", 25, "golem", 40), line("magnemite", 0, "magneton", 30))),
    CACADORES(
        "cacadores",
        List.of(
            line("miltank", 0),
            line("tauros", 0),
            line("lechonk", 0, "oinkologne", 18),
            line("mareep", 0, "flaaffy", 15, "ampharos", 30),
            line("starly", 0, "staravia", 14, "staraptor", 34),
            line("bunnelby", 0, "diggersby", 20)
        )
    ),
    PIRATAS("piratas", List.of(line("horsea", 0, "seadra", 32, "kingdra", 48), line("shellder", 0, "cloyster", 30), line("tentacool", 0, "tentacruel", 30))),
    COVEIROS(
        "coveiros",
        List.of(
            line("duskull", 0, "dusclops", 37, "dusknoir", 48),
            line("cubone", 0, "marowak", 28),
            line("drifloon", 0, "drifblim", 28),
            line("yamask", 0, "cofagrigus", 34)
        )
    ),
    MENTALISTAS(
        "mentalistas",
        List.of(
            line("abra", 0, "kadabra", 16, "alakazam", 40),
            line("ralts", 0, "kirlia", 20, "gardevoir", 30),
            line("gothita", 0, "gothorita", 32, "gothitelle", 41),
            line("elgyem", 0, "beheeyem", 42),
            line("spoink", 0, "grumpig", 32),
            line("beldum", 0, "metang", 20, "metagross", 45)
        )
    );

    public final String id;
    public final List<List<RaidType.Stage>> lines;

    private RaidType(String id, List<List<RaidType.Stage>> stageses) {
        this.id = id;
        this.lines = stageses;
    }

    MutableComponent title() {
        return Lang.tr("raid.type." + this.id);
    }

    static RaidType byId(String word) {
        for (RaidType raidType : values()) {
            if (CommandWords.en(raidType.id).equals(CommandWords.en(word))) {
                return raidType;
            }
        }

        return null;
    }

    private static List<RaidType.Stage> line(Object... values) {
        RaidType.Stage[] stages = new RaidType.Stage[values.length / 2];

        for (int i = 0; i < stages.length; i++) {
            stages[i] = new RaidType.Stage((String)values[i * 2], (Integer)values[i * 2 + 1]);
        }

        return List.of(stages);
    }

    public record Stage(String species, int fromLevel) {
    }
}
