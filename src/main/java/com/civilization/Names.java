package com.civilization;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.level.ServerPlayer;

/**
 * Nomes próprios que o mod inventa (moradores, cidades de NPC e clãs delas) e nomes das plantas que vêm no mod.
 *
 * O mundo guarda sempre o nome em português, que também escolhe a skin; o que muda é só o que aparece: cada jogador lê
 * no idioma do jogo dele, pelas chaves civilization.name.* dos arquivos de idioma ("João Silva" ou "John Wood").
 * Nome escrito por um jogador nunca muda.
 *
 * Lang.tr já troca sozinho os nomes completos de pessoas e cidades. Nome de uma palavra só (primeiro nome, clã, planta)
 * pode ser igual ao de um jogador, então quem mostra precisa chamar first, clan ou plan.
 */
final class Names {
    private static final Pattern NUMBERED = Pattern.compile("^(.*) (\\d+)$");
    private static final Pattern LEVELLED = Pattern.compile("^(.*) Nv (\\d+)$");
    private static final Set<String> FIRST = new HashSet<>();
    private static final Map<String, String> BY_SLUG = new HashMap<>();
    private static final Set<String> LAST = Set.copyOf(VillageManager.SURNAMES);
    // plantas e projetos que vêm no mod; as chaves são civilization.name.plan.* e civilization.name.project.*
    private static final Set<String> PLANS = Set.of("armazem", "biblioteca", "cabanadoconstrutor", "casa", "casadatorre", "casaalta", "casachale",
        "casadojardim", "centropokemon", "coletordeapricorn", "enfermaria", "estalagem", "fazenda", "ferraria", "madeireira", "mercado", "oficina",
        "parque", "pedreira", "portaodacidade", "praca", "prefeitura", "quartel", "taverna", "builderhouse", "cityhall");
    private static final Set<String> PROJECTS = Set.of("vilaclassica", "viladafloresta", "myprojects");

    static {
        FIRST.addAll(VillageManager.FEMALE);
        FIRST.addAll(VillageManager.MALE);
        FIRST.forEach(n -> BY_SLUG.put(Looks.slug(n), n));
    }

    private Names() {
    }

    private static MutableComponent key(String kind, String name) {
        return Component.translatable("civilization.name." + kind + "." + Looks.slug(name));
    }

    // nome completo de pessoa ou de cidade criado pelo mod (ou dois deles, "A & B"); null se não for
    static MutableComponent known(String name) {
        int space = name.indexOf(' ');
        if (space <= 0) {
            return null;
        }

        for (String and : new String[]{" & ", " + "}) {
            int at = name.indexOf(and);
            if (at > 0) {
                MutableComponent a = one(name.substring(0, at));
                MutableComponent b = one(name.substring(at + and.length()));
                return a == null || b == null ? null : a.append(and).append(b);
            }
        }

        String start = name.substring(0, space);
        String rest = name.substring(space + 1);
        if (FIRST.contains(start)) {
            return LAST.contains(rest) ? Component.translatable("civilization.name.full", key("first", start), key("last", rest)) : null;
        }

        if (!Cities.PLACES.contains(start)) {
            return null;
        }

        Matcher number = NUMBERED.matcher(rest);
        boolean numbered = number.matches();
        String of = numbered ? number.group(1) : rest;
        if (!Cities.OF.contains(of)) {
            return null;
        }

        MutableComponent city = Component.translatable("civilization.name.city", key("place", start), key("of", of));
        return numbered ? city.append(" " + number.group(2)) : city;
    }

    private static MutableComponent one(String name) {
        return FIRST.contains(name) ? first(name) : known(name);
    }

    // pessoa ou cidade: traduzida se o nome for do mod, como está se não for
    static MutableComponent show(String name) {
        MutableComponent known = known(name);
        return known != null ? known : Component.literal(name);
    }

    // o mesmo pras telas (só no cliente: no servidor o texto sairia no idioma do servidor)
    static String text(String name) {
        MutableComponent known = known(name);
        return known != null ? known.getString() : name;
    }

    // Só o primeiro nome. Aceita também o nome completo
    static MutableComponent first(String name) {
        int space = name.indexOf(' ');
        String start = space < 0 ? name : name.substring(0, space);
        return FIRST.contains(start) ? key("first", start) : Component.literal(start);
    }

    // o primeiro nome guardado, a partir do que foi mostrado com first (ou do texto puro dos mundos antigos)
    static String original(Object shown) {
        if (shown instanceof Component c) {
            if (c.getContents() instanceof TranslatableContents t && t.getKey().startsWith("civilization.name.first.")) {
                String slug = t.getKey().substring("civilization.name.first.".length());
                return BY_SLUG.getOrDefault(slug, slug);
            }

            return c.getString();
        }

        return String.valueOf(shown);
    }

    private static String clanBase(String name) {
        Matcher number = NUMBERED.matcher(name);
        String base = number.matches() ? number.group(1) : name;
        return Cities.CLANS.contains(base) ? base : null;
    }

    // Nome do clã de uma cidade de NPC. Clã de jogador nao passa por aqui (ver ClanData.Clan.label)
    static MutableComponent clan(String name) {
        String base = clanBase(name);
        return base == null ? Component.literal(name) : key("clan", base).append(name.substring(base.length()));
    }

    // sigla de um clã de cidade de NPC, tirada do nome no idioma de quem lê
    static MutableComponent clanTag(String name, String tag) {
        String base = clanBase(name);
        return base == null || !tag.equals(Clans.autoTag(name)) ? Component.literal(tag) : key("clan_tag", base);
    }

    // nome de uma planta; o " Nv 3" do fim (ver Levels.fileName) também é traduzido
    static MutableComponent plan(String name) {
        Matcher level = LEVELLED.matcher(name);
        if (level.matches()) {
            return Component.translatable("civilization.name.plan_level", plan(level.group(1)), level.group(2));
        }

        return PLANS.contains(Looks.slug(name)) ? key("plan", name) : Component.literal(name);
    }

    static MutableComponent project(String name) {
        return PROJECTS.contains(Looks.slug(name)) ? key("project", name) : Component.literal(name);
    }

    // lista separada por vírgulas de pessoas ou cidades
    static MutableComponent join(List<String> names) {
        MutableComponent out = Component.empty();
        for (int i = 0; i < names.size(); i++) {
            out.append(i == 0 ? "" : ", ").append(show(names.get(i)));
        }

        return out;
    }

    // o jogo deste jogador está em português: pros poucos textos que viram nome salvo no mundo, como o da vila
    static boolean portuguese(ServerPlayer player) {
        return player.clientInformation().language().startsWith("pt");
    }
}
