package com.civilization;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.Block;

/**
 * Níveis das construções (1 a 5).
 *
 * Uma planta tem nível pelo campo "nivel" salvo nela (tela Salvar Planta) ou, nas plantas antigas, por um
 * final no nome como "Fazenda Nível 2", "Fazenda Nv 2" ou "Farm Lv 2". Sem isso, é nível 1.
 *
 * Regras pra evoluir:
 * - pra construir o nível N, a construção precisa estar no nível N-1 (a planta é construída por cima dela);
 * - nenhuma construção passa do nível da Prefeitura (City Hall);
 * - o construtor só constrói até o nível da Builder's Hut (a própria Hut pode ir até o nível da Prefeitura).
 *
 * Efeito atual: locais de trabalho trabalham 25% mais rápido por nível acima do 1.
 */
final class Levels {
    static final int MAX = 5;
    static final String HALL = "marco_da_vila";
    static final String HUT = "casa_do_construtor";
    static final String HOUSE = "house";
    private static final Pattern SUFFIX = Pattern.compile("(?:n[ií]vel|nivel|nv\\.?|lv\\.?|lvl\\.?|level)\\s*(\\d+)\\s*$", Pattern.CASE_INSENSITIVE);

    private Levels() {
    }

    // nome sem o sufixo de nível ("Prefeitura Nv 2" -> "Prefeitura")
    static String base(String name) {
        return SUFFIX.matcher(name.strip()).replaceFirst("").replaceAll("[\\s\\-_(]+$", "").strip();
    }

    /**
     * Nome do arquivo de uma planta: o nível 1 fica com o nome-base e os outros ganham " Nv N",
     * assim cada nível da mesma construção é um arquivo próprio, lado a lado no mesmo projeto.
     */
    static String fileName(String name, int level) {
        String base = base(name);
        if (base.isEmpty()) {
            base = name.strip();
            if (parse(base) == level || SUFFIX.matcher(base).find()) {
                return "Nv " + level;
            }
        }

        return level > 1 ? base + " Nv " + level : base;
    }

    static int parse(String name) {
        if (name == null) {
            return 1;
        }

        Matcher m = SUFFIX.matcher(name.strip());
        if (m.find()) {
            try {
                return Math.max(1, Math.min(MAX, Integer.parseInt(m.group(1))));
            } catch (NumberFormatException e) {
                return 1;
            }
        } else {
            return 1;
        }
    }

    static String key(Block block) {
        return BuiltInRegistries.BLOCK.getKey(block).getPath();
    }

    static boolean levelled(Block block) {
        return block == Registry.TOWN_HALL.get()
            || block == Registry.BUILDER_HUT.get()
            || block == Registry.WAREHOUSE.get()
            || block == Registry.HOUSE.get()
            || block instanceof WorkBlock;
    }

    // a construção que a planta representa: a casa, o primeiro bloco especial que não seja a Prefeitura, ou a Prefeitura
    static String target(Blueprint plan) {
        String hall = null;
        for (Blueprint.Piece piece : plan.pieces()) {
            Block block = piece.state().getBlock();
            if (block == Registry.HOUSE.get()) {
                return HOUSE;
            }

            if (levelled(block)) {
                if (block == Registry.TOWN_HALL.get()) {
                    hall = HALL;
                } else {
                    return key(block);
                }
            }
        }

        return hall;
    }

    // nível atual de uma construção única (0 = não construída)
    static int of(VillageData.Village village, String key) {
        Integer stored = village.levels.get(key);
        if (stored != null) {
            return stored;
        } else if (HALL.equals(key)) {
            return 1;
        } else {
            return village.built.contains(key) ? 1 : 0;
        }
    }

    static int of(VillageData.Village village, Job job) {
        return job == Job.NONE ? 0 : of(village, job.blockId);
    }

    // multiplicador do tempo de trabalho: nível 1 = 1.0, nível 2 = 0.8, nível 3 ≈ 0.67..
    static float workTime(VillageData.Village village, Job job) {
        int level = Math.max(1, of(village, job));
        return 1.0F / (1.0F + 0.25F * (level - 1));
    }

    // casa que vai receber uma planta de casa de nível > 1: a escolhida, se servir, ou a mais perto da obra no nível anterior
    static VillageData.House houseToUpgrade(VillageData.Village village, Blueprint plan, BlockPos chosen, BlockPos origin) {
        int need = plan.level() - 1;
        VillageData.House pick = chosen == null ? null : village.house(chosen);
        if (pick != null && pick.built && pick.level == need) {
            return pick;
        } else {
            VillageData.House best = null;
            double dist = Double.MAX_VALUE;
            for (VillageData.House house : village.houses) {
                if (house.built && house.level == need) {
                    double d = house.pos.distSqr(origin);
                    if (d < dist) {
                        dist = d;
                        best = house;
                    }
                }
            }

            return best;
        }
    }

    static Component name(String key) {
        return Component.translatable("block.civilization." + key);
    }

    // null se pode construir; senão, a mensagem do motivo
    static Component check(VillageData.Village village, Blueprint plan, VillageData.House house) {
        String key = target(plan);
        int level = plan.level();
        if (key == null || level <= 1 && !HALL.equals(key)) {
            return capCheck(village, key, level);
        } else if (level > MAX) {
            return Lang.tr("msg.level_max", MAX);
        } else {
            int current = HOUSE.equals(key) ? (house != null && house.built ? house.level : 0) : of(village, key);
            if (level > 1 && current != level - 1) {
                return current >= level
                    ? Lang.tr("msg.level_already", name(key), current)
                    : Lang.tr("msg.level_order", name(key), level - 1, level);
            } else {
                return capCheck(village, key, level);
            }
        }
    }

    private static Component capCheck(VillageData.Village village, String key, int level) {
        if (key == null || !village.firstBuilt || HALL.equals(key)) {
            return null;
        }

        int hall = of(village, HALL);
        if (level > hall) {
            return Lang.tr("msg.level_hall", name(key), level, hall);
        }

        if (!HUT.equals(key)) {
            int hut = of(village, HUT);
            if (hut > 0 && level > hut) {
                return Lang.tr("msg.level_hut", name(key), level, hut);
            }
        }

        return null;
    }

    // Chamado quando a obra termina. Devolve true se alguma construção subiu de nível
    static boolean apply(VillageData.Village village, Blueprint plan, VillageData.House house) {
        String key = target(plan);
        int level = Math.max(1, plan.level());
        if (key == null) {
            return false;
        } else if (HOUSE.equals(key)) {
            if (house == null) {
                return false;
            }

            boolean up = level > house.level;
            house.level = Math.max(house.level, level);
            return up && level > 1;
        } else {
            int current = of(village, key);
            village.levels.put(key, Math.max(current, level));
            return level > current && level > 1;
        }
    }

    static String lower(String s) {
        return s.toLowerCase(Locale.ROOT);
    }
}
