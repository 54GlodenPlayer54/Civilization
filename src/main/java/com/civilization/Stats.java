package com.civilization;

/**
 * Efeito dos atributos dos moradores (1 a 20, média 10) nas atividades. Cada ponto acima ou abaixo
 * de 10 muda um pouco o valor, para que diferenças sejam sentidas sem quebrar o jogo.
 */
final class Stats {
    static final int STRENGTH = 0;
    static final int DEFENSE = 1;
    static final int INTELLIGENCE = 2;
    static final int AGILITY = 4;
    static final int VISION = 5;
    static final int WILLPOWER = 6;

    private Stats() {
    }

    static int get(VillageData.Resident res, int attr) {
        return res.attrs != null && attr < res.attrs.length ? Math.max(1, Math.min(Social.MAX_ATTR, res.attrs[attr])) : 10;
    }

    private static int delta(VillageData.Resident res, int attr) {
        return get(res, attr) - 10;
    }

    // agilidade: velocidade de andar, 2% por ponto (de -18% a +20%)
    static double speed(VillageData.Resident res) {
        return Walking.PERSON_SPEED * (1.0 + 0.02 * delta(res, AGILITY));
    }

    // defesa: vida máxima, 1 coração a cada 2 pontos (de 11 a 30 de vida)
    static double health(VillageData.Resident res) {
        return 20.0 + delta(res, DEFENSE);
    }

    // força: dano do golpe sem arma, 0,15 por ponto (de 0,5 a 2,5)
    static double attack(VillageData.Resident res) {
        return Math.max(0.5, 1.0 + 0.15 * delta(res, STRENGTH));
    }

    // atributo que pesa no trabalho: força nos braçais, inteligência nos de ofício
    static int workAttr(Job job) {
        return switch (job) {
            case FERREIRO, NURSE, APRICORN, ARTESAO, CURANDEIRO, BIBLIOTECA -> INTELLIGENCE;
            case ESTALAJADEIRO, PORTEIRO, MERCADO, TAVERNA -> Social.CHARISMA;
            default -> STRENGTH;
        };
    }

    // multiplicador do tempo de trabalho (menor é mais rápido): 2% por ponto, de 0,80 a 1,18
    static float work(VillageData.Resident res, Job job) {
        return (float)(1.0 - 0.02 * delta(res, workAttr(job))) * res.personality.work;
    }

    // força de vontade: tempo até a fome baixar, 3% por ponto
    static int hungerEvery(VillageData.Resident res, int base) {
        return (int)Math.round(base * (1.0 + 0.03 * delta(res, WILLPOWER)));
    }

    // visão: alcance em que o guarda percebe monstros e inimigos, 3% por ponto
    static double sight(VillageData.Resident res, double base) {
        return base * (1.0 + 0.03 * delta(res, VISION));
    }

    // combate (guardas)

    // força: dano dos golpes do guarda (com ou sem arma), 4% por ponto (de -36% a +40%)
    static float guardDamage(VillageData.Resident res) {
        return (float)(1.0 + 0.04 * delta(res, STRENGTH)) * (res.personality == Personality.BRAVE ? 1.1F : 1.0F);
    }

    // agilidade: tempo entre golpes do guarda, 2,5% por ponto (mais ágil = golpes mais rápidos)
    static int guardCooldown(VillageData.Resident res, int base) {
        return Math.max(6, (int)Math.round(base * (1.0 - 0.025 * delta(res, AGILITY))));
    }

    // agilidade: velocidade de corrida do guarda em combate e na escolta
    static double guardRun(VillageData.Resident res) {
        return 1.35 * (1.0 + 0.02 * delta(res, AGILITY));
    }

    // defesa: o guarda recebe 2% menos dano por ponto acima de 10 (e mais abaixo de 10)
    static float guardTaken(VillageData.Resident res) {
        return (float)Math.max(0.5, 1.0 - 0.02 * delta(res, DEFENSE));
    }
}
