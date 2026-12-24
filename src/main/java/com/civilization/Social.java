package com.civilization;

import java.util.Random;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

/**
 * Atributos dos moradores e o relacionamento de cada morador com cada outro da vila.
 *
 * Atributos vão de 1 a 20 (3d6, como num RPG de mesa). O relacionamento vai de 0 a 100, é simétrico
 * e sobe quando os dois passam tempo perto um do outro ou moram juntos. Casamento só acontece entre
 * dois moradores solteiros com relacionamento de {@link #MARRY} ou mais que estejam apaixonados (ver Romance).
 */
final class Social {
    static final String[] ATTRS = {"strength", "defense", "intelligence", "charisma", "agility", "vision", "willpower"};
    static final int CHARISMA = 3;
    static final int MAX_ATTR = 20;
    static final int MARRY = 80;
    static final int START = 20;
    static final int SIBLING = 70;
    static final int SPOUSE = 85;

    private Social() {
    }

    static int[] roll(Random random) {
        int[] out = new int[ATTRS.length];
        for (int i = 0; i < out.length; i++) {
            out[i] = 3 + random.nextInt(6) + random.nextInt(6) + random.nextInt(6);
        }

        return out;
    }

    static int bond(VillageData.Village village, int a, int b) {
        VillageData.Resident ra = village.residents.get(a);
        VillageData.Resident rb = village.residents.get(b);
        Integer v = ra.bonds.get(rb.id);
        return v != null ? v : floor(ra, rb, a, b);
    }

    private static int floor(VillageData.Resident ra, VillageData.Resident rb, int a, int b) {
        if (ra.partner == b || rb.partner == a) {
            return SPOUSE;
        } else {
            return ra.sibling == b || rb.sibling == a ? SIBLING : START;
        }
    }

    static void set(VillageData.Village village, int a, int b, int value) {
        int v = Math.max(0, Math.min(100, value));
        village.residents.get(a).bonds.put(village.residents.get(b).id, v);
        village.residents.get(b).bonds.put(village.residents.get(a).id, v);
    }

    // nome do nível de relacionamento (chave de tradução)
    static String label(VillageData.Village village, int a, int b, int value) {
        VillageData.Resident ra = village.residents.get(a);
        if (ra.partner == b) {
            return "relation.spouse";
        } else if (ra.sibling == b) {
            return "relation.sibling";
        } else if (Romance.affair(ra, village.residents.get(b))) {
            return "relation.affair";
        } else if (Romance.love(village, a, b)) {
            return "relation.love";
        } else if (value >= MARRY) {
            return "relation.best";
        } else if (value >= 60) {
            return "relation.close";
        } else if (value >= 40) {
            return "relation.friend";
        } else {
            return value >= 20 ? "relation.acquaintance" : "relation.stranger";
        }
    }

    // a cada 30 segundos: quem está perto ou mora junto se aproxima; quem nunca se vê esfria devagar
    static void tick(MinecraftServer server, VillageData data, VillageData.Village village, ServerLevel level) {
        int n = village.residents.size();
        if (n < 2) {
            return;
        }

        Entity[] bodies = new Entity[n];
        for (int i = 0; i < n; i++) {
            bodies[i] = VillageManager.entity(level, village.residents.get(i).entityId);
        }

        Random random = new Random(level.getGameTime());
        boolean changed = false;
        for (int a = 0; a < n; a++) {
            for (int b = a + 1; b < n; b++) {
                VillageData.Resident ra = village.residents.get(a);
                VillageData.Resident rb = village.residents.get(b);
                int before = bond(village, a, b);
                int gain = 0;
                if (bodies[a] != null && bodies[b] != null && bodies[a].distanceToSqr(bodies[b]) <= 64.0) {
                    gain++;
                }

                if (ra.home != null && ra.home.equals(rb.home)) {
                    gain++;
                }

                if (gain > 0 && ra.attrs[CHARISMA] + rb.attrs[CHARISMA] >= 26) {
                    gain++;
                }

                if (gain > 0) {
                    if (ra.personality == Personality.CHARMING || rb.personality == Personality.CHARMING) {
                        gain++;
                    }

                    if (reserved(ra) || reserved(rb)) {
                        gain = random.nextInt(2);
                    }

                    if (Personality.clash(ra.personality, rb.personality) && before >= Personality.CLASH_CAP) {
                        gain = 0;
                    }
                }

                int after = before + gain;
                if (gain == 0 && before > floor(ra, rb, a, b) && random.nextInt(20) == 0) {
                    after--;
                }

                if (after != before || !ra.bonds.containsKey(rb.id)) {
                    set(village, a, b, after);
                    changed = true;
                }
            }
        }

        changed |= marry(server, village, random);
        if (changed) {
            data.setDirty();
        }
    }

    // tímidos e rabugentos demoram o dobro para se aproximar de alguém
    private static boolean reserved(VillageData.Resident r) {
        return r.personality == Personality.SHY || r.personality == Personality.GRUMPY;
    }

    // Quem era próximo do morto (família ou amizade de 60 ou mais) fica de luto por dois dias. Chamar antes de tirá-lo da vila
    static void mourn(VillageData.Village village, int dead, long now) {
        VillageData.Resident gone = village.residents.get(dead);
        for (int i = 0; i < village.residents.size(); i++) {
            VillageData.Resident r = village.residents.get(i);
            if (i != dead && !gone.exposed && (bond(village, i, dead) >= 60 || r.partner == dead || r.sibling == dead || Family.related(r, gone))) {
                r.mournUntil = now + 48000L;
            }
        }
    }

    // dois solteiros apaixonados namoram por um tempo (em média um dia de jogo) e se casam
    private static boolean marry(MinecraftServer server, VillageData.Village village, Random random) {
        for (int a = 0; a < village.residents.size(); a++) {
            int b = Romance.sweetheart(village, a);
            if (b > a && random.nextInt(40) == 0) {
                VillageData.Resident ra = village.residents.get(a);
                VillageData.Resident rb = village.residents.get(b);
                ra.partner = b;
                rb.partner = a;
                VillageManager.tellAll(server, village, Lang.tr("msg.married", ra.fullName(), rb.fullName(), village.name), ChatFormatting.LIGHT_PURPLE);
                return true;
            }
        }

        return false;
    }

    static Component attrName(int i) {
        return Lang.tr("attr." + ATTRS[i]);
    }

    static UUID newId() {
        return UUID.randomUUID();
    }
}
