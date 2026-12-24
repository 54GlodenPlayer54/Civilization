package com.civilization;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

/**
 * Skins dos NPCs. Cada nome de VillageManager.MALE / FEMALE tem a skin dele, sempre do
 * sexo do nome, e mais duas versões (outra pessoa com o mesmo nome) para quando a skin já está em uso.
 *
 * O morador guarda a skin escolhida em Resident.look; enquanto houver skin livre ninguém da vila repete, e de preferência
 * ninguém do mundo. Ladrões, salteadores, guerreiros e os bandidos de cada RaidType têm grupos próprios.
 */
final class Looks {
    static final String THIEF = "ladrao";
    static final String BANDIT = "salteador";
    static final String WARRIOR = "guerreiro";
    private static final String BASE = Civilization.ID + ":textures/entity/npc/";
    private static final String PEOPLE = "morador";
    private static final int VERSIONS = 3;

    private Looks() {
    }

    private static String path(String group, boolean female, String name) {
        return BASE + group + (female ? "/f/" : "/m/") + name + ".png";
    }

    static String slug(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("[^A-Za-z0-9]", "").toLowerCase(Locale.ROOT);
    }

    private static List<String> names(boolean female) {
        return female ? VillageManager.FEMALE : VillageManager.MALE;
    }

    // as versões da skin de um nome, a principal primeiro; vazio se o nome não for um dos nomes do mod
    private static List<String> versions(String first, boolean female) {
        List<String> out = new ArrayList<>();
        if (names(female).contains(first)) {
            for (int n = 1; n <= VERSIONS; n++) {
                out.add(path(PEOPLE, female, slug(first) + (n == 1 ? "" : "_" + n)));
            }
        }

        return out;
    }

    // mulheres usam o modelo de braço fino
    static boolean slim(String skin) {
        return skin.contains("/f/");
    }

    // skin de quem não tem uma escolhida: a do nome ou, com nome desconhecido, sempre a mesma pro mesmo nome
    static String byName(String fullName, boolean female, int version) {
        int space = fullName.indexOf(' ');
        List<String> own = versions(space < 0 ? fullName : fullName.substring(0, space), female);
        if (own.isEmpty()) {
            own = versions(names(female).get(Math.floorMod(fullName.hashCode(), names(female).size())), female);
        }

        return own.get(Math.floorMod(version, own.size()));
    }

    // o mesmo a partir da chave de ResidentEntity.skinKey
    static String byKey(String key) {
        String name = key.startsWith(Civilization.ID + ":") ? key.substring(Civilization.ID.length() + 1) : key;
        boolean female = name.endsWith(":f");
        return byName(name.endsWith(":f") || name.endsWith(":m") ? name.substring(0, name.length() - 2) : name, female, 0);
    }

    // Skin do morador, escolhida na primeira vez (também pros moradores dos mundos antigos). Criança usa a versão sem barba
    static String of(VillageData.Village village, VillageData.Resident r) {
        if (r.look.isEmpty() || slim(r.look) != r.female) {
            r.look = "";
            r.look = choose(village, r.first, r.female, List.of());
            MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
            if (server != null) {
                VillageData.get(server).setDirty();
            }
        }

        return r.child() ? r.look.replace(".png", "_c.png") : r.look;
    }

    // a skin mostrada na Estalagem continua com quem foi contratado, a não ser que alguém da vila já esteja com ela
    static void keep(VillageData.Village village, VillageData.Resident r, String skin) {
        if (!skin.isEmpty() && inVillage(village).getOrDefault(skin, 0) == 0) {
            r.look = skin;
        }
    }

    // Uma skin livre para este nome, sem guardar. taken = outras já prometidas (candidatos da Estalagem)
    static String choose(VillageData.Village village, String first, boolean female, Collection<String> taken) {
        Map<String, Integer> here = inVillage(village);
        taken.forEach(s -> here.merge(s, 1, Integer::sum));
        Map<String, Integer> world = inWorld();
        String best = least(versions(first, female), here, world);
        if (best == null || here.getOrDefault(best, 0) > 0) {
            // as versões do nome acabaram: qualquer uma livre do mesmo sexo
            List<String> all = new ArrayList<>();
            for (int n = 0; n < VERSIONS; n++) {
                for (String name : names(female)) {
                    all.add(versions(name, female).get(n));
                }
            }

            best = least(all, here, world);
        }

        return best;
    }

    // skin de um grupo de fora da lei: a menos usada entre os corpos carregados
    static String foe(ServerLevel level, String group, boolean female) {
        int count = count(group, female);
        RandomSource random = level.getRandom();
        Map<String, Integer> used = new HashMap<>();
        bodies(level, used);
        List<String> all = new ArrayList<>();
        int start = random.nextInt(count);
        for (int i = 0; i < count; i++) {
            all.add(path(group, female, String.valueOf(1 + (start + i) % count)));
        }

        return least(all, used, Map.of());
    }

    // aspecto da skin sorteada pra um bandido do Cobblemon (assets/civilization/bedrock/npcs/variations/invasores.json)
    static String raiderAspect(RandomSource random, RaidType type) {
        int n = random.nextInt(count(type.id, false) + count(type.id, true));
        int men = count(type.id, false);
        return Civilization.ID + "-" + type.id + (n < men ? "-m-" + (n + 1) : "-f-" + (n - men + 1));
    }

    // quantas skins o grupo tem de cada sexo
    static int count(String group, boolean female) {
        return group.equals(THIEF) ? (female ? 9 : 11) : 5;
    }

    private static String least(List<String> options, Map<String, Integer> first, Map<String, Integer> second) {
        String best = null;
        long low = Long.MAX_VALUE;
        for (String s : options) {
            long n = first.getOrDefault(s, 0) * 100000L + second.getOrDefault(s, 0);
            if (n < low) {
                low = n;
                best = s;
            }
        }

        return best;
    }

    private static Map<String, Integer> inVillage(VillageData.Village village) {
        Map<String, Integer> used = new HashMap<>();
        add(village, used);
        return used;
    }

    private static void add(VillageData.Village village, Map<String, Integer> used) {
        for (VillageData.Resident r : village.residents) {
            used.merge(r.look, 1, Integer::sum);
        }

        for (Travelers.Guest g : village.guests) {
            used.merge(g.who.look, 1, Integer::sum);
        }
    }

    private static Map<String, Integer> inWorld() {
        Map<String, Integer> used = new HashMap<>();
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server != null) {
            VillageData.get(server).villages.forEach(v -> add(v, used));
            server.getAllLevels().forEach(level -> bodies(level, used));
        }

        return used;
    }

    private static void bodies(ServerLevel level, Map<String, Integer> used) {
        for (Entity e : level.getAllEntities()) {
            if (e instanceof ResidentEntity body) {
                used.merge(body.skin(), 1, Integer::sum);
            }
        }
    }
}
