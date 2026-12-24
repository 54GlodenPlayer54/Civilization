package com.civilization;

import java.util.Locale;
import java.util.Random;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/**
 * Personalidade de cada morador: muda como ele conversa com os outros (e se eles se aproximam ou brigam),
 * como cumprimenta e responde o jogador, o ritmo de trabalho, o lazer e o humor.
 *
 * O psicopata (ver Psycho) não aparece aqui: o jogador só vê a personalidade boa que ele finge ter.
 */
enum Personality {
    SWEET(true, 0.8F, 1.0F, 5),
    CHARMING(true, 0.5F, 1.0F, 0),
    PLAYFUL(true, 0.7F, 1.0F, 0),
    OPTIMIST(true, 0.9F, 1.0F, 10),
    SHY(false, 2.0F, 1.0F, 0),
    GRUMPY(false, 1.6F, 1.0F, -5),
    BRAVE(false, 1.0F, 1.0F, 0),
    LAZY(false, 1.0F, 1.15F, 0),
    DILIGENT(false, 1.3F, 0.88F, 0),
    GOSSIP(false, 0.4F, 1.0F, 0);

    // quem não combina não passa disto só por conviver (e por isso não se casa)
    static final int CLASH_CAP = 45;
    // personalidade boa: é entre elas que um psicopata se esconde
    final boolean nice;
    // multiplica o tempo entre as conversas com outros moradores (menor = conversa mais)
    final float chatGap;
    // multiplica o tempo de trabalho (menor = mais rápido)
    final float work;
    // somado à felicidade
    final int mood;

    Personality(boolean nice, float chatGap, float work, int mood) {
        this.nice = nice;
        this.chatGap = chatGap;
        this.work = work;
        this.mood = mood;
    }

    String key() {
        return "personality." + this.name().toLowerCase(Locale.ROOT);
    }

    MutableComponent title(boolean female) {
        return Lang.tr(this.key() + (female ? ".female" : ".male"));
    }

    MutableComponent description() {
        return Lang.tr(this.key() + ".desc");
    }

    static Personality random(Random random) {
        return values()[random.nextInt(values().length)];
    }

    // lê a personalidade salva; mundos antigos recebem uma sempre igual pro mesmo morador
    static Personality read(String name, UUID id) {
        for (Personality p : values()) {
            if (p.name().equals(name)) {
                return p;
            }
        }

        return values()[Math.floorMod(id.hashCode(), values().length)];
    }

    // filho: puxa a mãe ou o pai na maioria das vezes
    static Personality inherit(Personality mother, Personality father, Random random) {
        int roll = random.nextInt(20);
        return roll < 7 ? mother : (roll < 14 ? father : random(random));
    }

    // dupla que não se entende
    static boolean clash(Personality a, Personality b) {
        return pair(a, b, GRUMPY, GRUMPY) || pair(a, b, GRUMPY, PLAYFUL) || pair(a, b, GRUMPY, GOSSIP) || pair(a, b, LAZY, DILIGENT) || pair(a, b, SHY, GOSSIP);
    }

    private static boolean pair(Personality a, Personality b, Personality x, Personality y) {
        return a == x && b == y || a == y && b == x;
    }

    // quanto uma conversa muda o relacionamento dos dois
    static int chat(Personality a, Personality b) {
        if (clash(a, b)) {
            return -2;
        } else if (a == b && a != SHY) {
            return 3;
        } else {
            return a == CHARMING || b == CHARMING || a == SWEET || b == SWEET ? 2 : 1;
        }
    }

    // com o jogador

    // distância (em blocos) em que cumprimenta um jogador
    double greetRange() {
        return switch (this) {
            case SWEET, CHARMING -> 8.0;
            case SHY, GRUMPY -> 3.0;
            default -> 5.0;
        };
    }

    boolean waves() {
        return this != GRUMPY;
    }

    // o tímido só acena, sem falar nada
    boolean greetsAloud() {
        return this != SHY;
    }

    Component greeting(Component player, Random random) {
        return Lang.tr(this.key() + ".greet." + (1 + random.nextInt(2)), player);
    }

    Component talk(Component player, Random random) {
        return Lang.tr(this.key() + ".talk." + (1 + random.nextInt(3)), player);
    }

    Component hurt(Component player) {
        return Lang.tr(this.key() + ".hurt", player);
    }
}
