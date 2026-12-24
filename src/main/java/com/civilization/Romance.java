package com.civilization;

import com.mojang.brigadier.context.CommandContext;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.InteractionHand;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Romance (0.41.0). Amizade alta não basta: só algumas duplas têm química, e cada solteiro gosta de uma pessoa por vez.
 * Os outros viram melhores amigos.
 *
 * Casado não se apaixona por mais ninguém, a não ser numa traição, que é rara: no máximo uma por vila de cada vez. Os
 * dois se encontram escondidos de dia e às vezes o cônjuge desconfia e vai atrás; se o marido ou a esposa vê (ou um fofoqueiro vê e conta), reage do jeito da
 * personalidade: se separa, parte para a briga ou perdoa. Se ninguém descobre, o caso acaba sozinho em alguns dias.
 */
final class Romance {
    static final Romance INSTANCE = new Romance();
    private static final long DAY = 24000L;
    // descanso da vila entre o fim de uma traição e a próxima
    private static final long REST = 5L * DAY;
    // até que distância o cônjuge ou um fofoqueiro percebe o encontro, se estiver vendo os dois
    private static final double SEES = 18.0;
    private static final long DATE_TICKS = 240L;
    private static final long BRAWL_TICKS = 240L;

    enum Reaction { SEPARATE, FIGHT, FORGIVE }

    // o que a vila guarda: dia do último sorteio e até quando não surge outra traição
    static final class State {
        long day = -1L;
        long restUntil;

        CompoundTag save() {
            CompoundTag tag = new CompoundTag();
            tag.putLong("day", this.day);
            tag.putLong("rest", this.restUntil);
            return tag;
        }

        void load(CompoundTag tag) {
            this.day = tag.contains("day") ? tag.getLong("day") : -1L;
            this.restUntil = tag.getLong("rest");
        }
    }

    // encontro escondido (não salvo): quem trai, com quem, onde e desde quando estão juntos
    private static final class Date {
        UUID cheater;
        UUID lover;
        BlockPos spot;
        long giveUp;
        long together;
        // desta vez o cônjuge desconfiou e foi atrás
        boolean followed;
    }

    // briga depois do flagrante (não salvo)
    private static final class Brawl {
        UUID victim;
        UUID cheater;
        UUID lover;
        long until;
        int blows;
        boolean started;
    }

    private final Map<UUID, Date> dates = new HashMap<>();
    private final Map<UUID, Brawl> brawls = new HashMap<>();

    private Romance() {
    }

    // quem gosta de quem

    private static int mix(UUID id, int salt) {
        long h = (id.getMostSignificantBits() ^ id.getLeastSignificantBits()) + salt * 0x9E3779B97F4A7C15L;
        h = (h ^ h >>> 30) * 0xBF58476D1CE4E5B9L;
        h = (h ^ h >>> 27) * 0x94D049BB133111EBL;
        return (int)((h ^ h >>> 31) & 0x7FFFFFFFL);
    }

    // Química: é sempre a mesma para a mesma dupla. Um em cada cinco moradores não quer saber de namoro
    static boolean spark(VillageData.Resident a, VillageData.Resident b) {
        if (mix(a.id, 1) % 5 == 0 || mix(b.id, 1) % 5 == 0) {
            return false;
        }

        UUID pair = new UUID(a.id.getMostSignificantBits() ^ b.id.getMostSignificantBits(), a.id.getLeastSignificantBits() ^ b.id.getLeastSignificantBits());
        return mix(pair, 2) % 100 < Config.ROMANCE_CHANCE.get();
    }

    // podem se gostar: adultos, sem parentesco, e não são ex um do outro
    private static boolean eligible(VillageData.Village village, int a, int b) {
        VillageData.Resident ra = village.residents.get(a);
        VillageData.Resident rb = village.residents.get(b);
        return a != b && !ra.child() && !rb.child() && ra.sibling != b && rb.sibling != a && !Family.related(ra, rb)
            && !rb.id.equals(ra.ex) && !ra.id.equals(rb.ex);
    }

    // o solteiro de quem este solteiro mais gosta; -1 = ninguém
    private static int crush(VillageData.Village village, int a) {
        VillageData.Resident ra = village.residents.get(a);
        if (ra.partner >= 0 || ra.child()) {
            return -1;
        }

        int best = -1;
        int bestValue = Social.MARRY - 1;
        for (int b = 0; b < village.residents.size(); b++) {
            VillageData.Resident rb = village.residents.get(b);
            if (rb.partner < 0 && eligible(village, a, b) && spark(ra, rb)) {
                int v = Social.bond(village, a, b);
                if (v > bestValue) {
                    best = b;
                    bestValue = v;
                }
            }
        }

        return best;
    }

    // apaixonados: dois solteiros que são os preferidos um do outro
    static boolean love(VillageData.Village village, int a, int b) {
        return crush(village, a) == b && crush(village, b) == a;
    }

    // o par deste solteiro, ou -1
    static int sweetheart(VillageData.Village village, int a) {
        int b = crush(village, a);
        return b >= 0 && crush(village, b) == a ? b : -1;
    }

    // os dois têm um caso escondido
    static boolean affair(VillageData.Resident a, VillageData.Resident b) {
        return b.id.equals(a.lover) && a.id.equals(b.lover);
    }

    // num encontro ou numa briga: não trabalha, não passeia e não conversa com os outros
    static boolean busy(VillageData.Resident res) {
        return Life.now() < res.romanceUntil;
    }

    // tick

    @SubscribeEvent
    public void onTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (server.getTickCount() % 20 != 13) {
            return;
        }

        VillageData data = VillageData.get(server);
        for (VillageData.Village village : data.villages) {
            ServerLevel level = server.getLevel(village.dimension);
            if (level != null && level.isPositionEntityTicking(village.center)) {
                Civilization.guard("romance", () -> this.village(server, data, village, level));
            }
        }
    }

    private void village(MinecraftServer server, VillageData data, VillageData.Village village, ServerLevel level) {
        long now = level.getGameTime();
        if (server.getTickCount() / 20 % 30 == 0) {
            homes(server, data, village);
        }

        Brawl brawl = this.brawls.get(village.id);
        if (brawl != null) {
            this.brawl(server, data, village, level, brawl, now);
            return;
        }

        int cheater = cheater(data, village);
        if (cheater < 0) {
            this.dates.remove(village.id);
            this.roll(data, village, now, new Random(level.getRandom().nextLong()));
            return;
        }

        village.romance.restUntil = now + REST;
        VillageData.Resident res = village.residents.get(cheater);
        int lover = index(village, res.lover);
        if (now >= res.affairUntil) {
            this.dates.remove(village.id);
            this.over(server, data, village, cheater, lover, new Random(level.getRandom().nextLong()));
            return;
        }

        this.date(server, data, village, level, cheater, lover, now);
    }

    private static int index(VillageData.Village village, UUID id) {
        if (id != null) {
            for (int i = 0; i < village.residents.size(); i++) {
                if (id.equals(village.residents.get(i).id)) {
                    return i;
                }
            }
        }

        return -1;
    }

    // quem está traindo na vila agora (o casado do caso); limpa casos que perderam alguém (morte, viuvez)
    private static int cheater(VillageData data, VillageData.Village village) {
        int found = -1;
        for (int i = 0; i < village.residents.size(); i++) {
            VillageData.Resident r = village.residents.get(i);
            if (r.lover == null) {
                continue;
            }

            int other = index(village, r.lover);
            VillageData.Resident o = other < 0 ? null : village.residents.get(other);
            if (o == null || !r.id.equals(o.lover) || r.partner < 0 && o.partner < 0) {
                r.lover = null;
                if (o != null) {
                    o.lover = null;
                }

                data.setDirty();
            } else if (found < 0 && r.partner >= 0) {
                found = i;
            }
        }

        return found;
    }

    // começo e fim do caso

    // uma vez por dia de jogo: chance pequena de um casado se envolver com alguém
    private void roll(VillageData data, VillageData.Village village, long now, Random random) {
        long day = now / DAY;
        if (village.romance.day == day) {
            return;
        }

        village.romance.day = day;
        data.setDirty();
        if (!Config.AFFAIRS.get() || now < village.romance.restUntil) {
            return;
        }

        for (int i = 0; i < village.residents.size(); i++) {
            if (random.nextDouble() * 100.0 < Config.AFFAIR_CHANCE.get() * temptation(village, i)) {
                int other = temptress(village, i, 60, true);
                if (other >= 0) {
                    start(data, village, i, other, now, random);
                    return;
                }
            }
        }
    }

    // multiplica a chance de trair: personalidade, força de vontade e como vai o casamento
    private static double temptation(VillageData.Village village, int i) {
        VillageData.Resident r = village.residents.get(i);
        if (r.partner < 0 || r.partner >= village.residents.size() || r.child() || r.psycho || Prison.jailed(village, i)) {
            return 0.0;
        }

        double p = switch (r.personality) {
            case CHARMING -> 2.0;
            case PLAYFUL, GOSSIP -> 1.4;
            case SWEET, DILIGENT, SHY -> 0.5;
            default -> 1.0;
        };
        p *= Math.max(0.3, 1.0 + (10 - Stats.get(r, Stats.WILLPOWER)) * 0.08);
        return Social.bond(village, i, r.partner) < 70 ? p * 1.5 : p;
    }

    private static int temptress(VillageData.Village village, int i, int least, boolean chemistry) {
        VillageData.Resident r = village.residents.get(i);
        int best = -1;
        int bestValue = least - 1;
        for (int j = 0; j < village.residents.size(); j++) {
            VillageData.Resident o = village.residents.get(j);
            if (j == r.partner || !eligible(village, i, j) || o.psycho || Prison.jailed(village, j) || chemistry && !spark(r, o)) {
                continue;
            }

            int v = Social.bond(village, i, j);
            if (v > bestValue) {
                best = j;
                bestValue = v;
            }
        }

        return best;
    }

    private static void start(VillageData data, VillageData.Village village, int a, int b, long now, Random random) {
        VillageData.Resident ra = village.residents.get(a);
        VillageData.Resident rb = village.residents.get(b);
        ra.lover = rb.id;
        rb.lover = ra.id;
        ra.affairUntil = now + 3L * DAY + random.nextInt((int)(3L * DAY));
        rb.affairUntil = ra.affairUntil;
        Social.set(village, a, b, Math.max(Social.MARRY, Social.bond(village, a, b)));
        data.setDirty();
    }

    // ninguém descobriu: quase sempre acaba em segredo; às vezes ele larga o casamento para ficar com o outro
    private void over(MinecraftServer server, VillageData data, VillageData.Village village, int cheater, int lover, Random random) {
        VillageData.Resident res = village.residents.get(cheater);
        VillageData.Resident other = village.residents.get(lover);
        end(res, other);
        if (other.partner < 0 && random.nextInt(4) == 0) {
            VillageData.Resident left = village.residents.get(res.partner);
            VillageManager.tellAll(server, village, Lang.tr("msg.affair_left", res.fullName(), left.fullName(), other.fullName()), ChatFormatting.LIGHT_PURPLE);
            separate(village, res.partner, cheater);
        } else {
            Social.set(village, cheater, lover, 50);
        }

        data.setDirty();
    }

    private static void end(VillageData.Resident a, VillageData.Resident b) {
        a.lover = null;
        b.lover = null;
        a.romanceUntil = 0L;
        b.romanceUntil = 0L;
    }

    // encontros

    private static ResidentEntity body(ServerLevel level, VillageData.Resident res) {
        return VillageManager.entity(level, res.entityId) instanceof ResidentEntity b && b.isAlive() ? b : null;
    }

    private static boolean calm(MinecraftServer server, VillageData.Village village, int i) {
        VillageData.Resident r = village.residents.get(i);
        return !r.scared && !r.wounded && r.hunger > 2 && !Life.talking(r) && r.guardTarget == null && r.escortOf == null && !Psycho.busy(r)
            && !Prison.jailed(village, i) && !Invasions.INSTANCE.active(village) && !ConstructionManager.INSTANCE.busy(server, village, i);
    }

    private void date(MinecraftServer server, VillageData data, VillageData.Village village, ServerLevel level, int a, int b, long now) {
        VillageData.Resident ra = village.residents.get(a);
        VillageData.Resident rb = village.residents.get(b);
        ResidentEntity ba = body(level, ra);
        ResidentEntity bb = body(level, rb);
        Date date = this.dates.get(village.id);
        long time = level.getDayTime() % DAY;
        boolean can = ba != null && bb != null && time >= 1000L && time < 12000L && calm(server, village, a) && calm(server, village, b);
        if (date == null) {
            if (can && now >= ra.dateNext && !Sleep.asleep(ba) && !Sleep.asleep(bb)) {
                Random random = new Random(level.getRandom().nextLong());
                BlockPos spot = hideout(level, village, a, random);
                if (spot == null) {
                    ra.dateNext = now + 1200L;
                    return;
                }

                date = new Date();
                date.cheater = ra.id;
                date.lover = rb.id;
                date.spot = spot;
                date.followed = random.nextInt(5) == 0;
                date.giveUp = now + (date.followed ? 3000L : 1800L);
                this.dates.put(village.id, date);
            }

            return;
        }

        boolean finished = date.together > 0L && now >= date.together + (date.followed ? DATE_TICKS * 5L : DATE_TICKS);
        if (!can || finished || now >= date.giveUp || !ra.id.equals(date.cheater) || !rb.id.equals(date.lover)) {
            this.dates.remove(village.id);
            ra.romanceUntil = 0L;
            rb.romanceUntil = 0L;
            // um ou dois encontros por dia
            ra.dateNext = now + (finished ? 4000L + level.getRandom().nextInt(6000) : 1200L);
            return;
        }

        ra.romanceUntil = now + 40L;
        rb.romanceUntil = now + 40L;
        if (ba.distanceToSqr(bb) > 9.0) {
            for (ResidentEntity who : new ResidentEntity[]{ba, bb}) {
                if (!who.blockPosition().closerThan(date.spot, 2.0)) {
                    Walking.go(who, date.spot, null);
                }
            }

            return;
        }

        if (date.together == 0L) {
            date.together = now;
        }

        chat(ra, b, now);
        chat(rb, a, now);
        level.sendParticles(ParticleTypes.HEART, (ba.getX() + bb.getX()) / 2, ba.getEyeY() + 0.5, (ba.getZ() + bb.getZ()) / 2, 1, 0.3, 0.1, 0.3, 0.0);
        if (date.followed && ra.partner >= 0 && calm(server, village, ra.partner)) {
            VillageData.Resident spouse = village.residents.get(ra.partner);
            ResidentEntity bs = body(level, spouse);
            if (bs != null && !Sleep.asleep(bs)) {
                spouse.romanceUntil = now + 40L;
                Walking.go(bs, date.spot, null);
            }
        }

        int witness = this.witness(level, village, a, b, ba, bb);
        if (witness >= 0) {
            this.caught(server, data, village, level, a, b, witness, now, null);
        }
    }

    private static void chat(VillageData.Resident res, int with, long now) {
        res.chatWith = with;
        res.chatUntil = now + 30L;
        res.quarrel = false;
    }

    // lugar do encontro: dos sorteados, o mais longe de quem não pode ver (nem sempre dá certo)
    private static BlockPos hideout(ServerLevel level, VillageData.Village village, int cheater, Random random) {
        ResidentEntity spouse = body(level, village.residents.get(village.residents.get(cheater).partner));
        BlockPos best = null;
        double bestDist = -1.0;
        for (int i = 0; i < 2; i++) {
            BlockPos p = Spots.find(level, village, village.center, 6, 24, random, true);
            double d = p == null ? -1.0 : (spouse == null ? 0.0 : p.distSqr(spouse.blockPosition()));
            if (d > bestDist) {
                best = p;
                bestDist = d;
            }
        }

        return best;
    }

    // Quem viu os dois juntos: um dos traídos ou, metade das vezes, um fofoqueiro. -1 = ninguém
    private int witness(ServerLevel level, VillageData.Village village, int a, int b, ResidentEntity ba, ResidentEntity bb) {
        for (int who : new int[]{village.residents.get(a).partner, village.residents.get(b).partner}) {
            if (who >= 0 && sees(level, village, who, ba, bb)) {
                return who;
            }
        }

        for (int i = 0; i < village.residents.size(); i++) {
            if (i != a && i != b && village.residents.get(i).personality == Personality.GOSSIP && !village.residents.get(i).child()
                && sees(level, village, i, ba, bb) && level.getRandom().nextInt(12) == 0) {
                return i;
            }
        }

        return -1;
    }

    private static boolean sees(ServerLevel level, VillageData.Village village, int i, ResidentEntity ba, ResidentEntity bb) {
        ResidentEntity eyes = body(level, village.residents.get(i));
        return eyes != null && !Sleep.asleep(eyes) && !Prison.jailed(village, i) && eyes.distanceToSqr(ba) < SEES * SEES
            && eyes.hasLineOfSight(ba) && eyes.hasLineOfSight(bb);
    }

    // flagrante

    // Chances (em %) de se separar, brigar e perdoar. Quem já perdoou uma vez dificilmente perdoa outra
    static int[] odds(Personality p, int strays) {
        int[] o = switch (p) {
            case SWEET, OPTIMIST -> new int[]{25, 10, 65};
            case LAZY -> new int[]{20, 15, 65};
            case SHY -> new int[]{55, 0, 45};
            case CHARMING -> new int[]{50, 20, 30};
            case PLAYFUL -> new int[]{40, 25, 35};
            case DILIGENT -> new int[]{65, 20, 15};
            case GOSSIP -> new int[]{60, 30, 10};
            case BRAVE -> new int[]{40, 50, 10};
            case GRUMPY -> new int[]{45, 50, 5};
        };
        if (strays > 0) {
            int less = o[2] * 3 / 4;
            o[2] -= less;
            o[0] += less;
        }

        return o;
    }

    private static Reaction react(VillageData.Resident victim, int strays, Random random) {
        int[] o = odds(victim.personality, strays);
        int roll = random.nextInt(o[0] + o[1] + o[2]);
        return roll < o[0] ? Reaction.SEPARATE : (roll < o[0] + o[1] ? Reaction.FIGHT : Reaction.FORGIVE);
    }

    private void caught(MinecraftServer server, VillageData data, VillageData.Village village, ServerLevel level, int a, int b, int witness, long now, Reaction forced) {
        this.dates.remove(village.id);
        // quem viu foi o cônjuge do outro: ele é o traído principal
        if (witness == village.residents.get(b).partner && witness >= 0) {
            int t = a;
            a = b;
            b = t;
        }

        VillageData.Resident cheater = village.residents.get(a);
        VillageData.Resident lover = village.residents.get(b);
        int v = cheater.partner;
        VillageData.Resident victim = village.residents.get(v);
        Random random = new Random(level.getRandom().nextLong());
        Reaction reaction = forced != null ? forced : react(victim, cheater.strays, random);
        end(cheater, lover);
        cheater.chatWith = -1;
        lover.chatWith = -1;
        cheater.strays++;
        village.romance.restUntil = now + REST;
        if (witness == v) {
            VillageManager.tellAll(server, village, Lang.tr("msg.affair_caught", victim.fullName(), cheater.fullName(), lover.fullName()), ChatFormatting.RED);
        } else {
            VillageManager.tellAll(server, village,
                Lang.tr("msg.affair_told", village.residents.get(witness).fullName(), victim.fullName(), cheater.fullName(), lover.fullName()), ChatFormatting.RED);
        }

        Social.set(village, a, b, 40);
        Social.set(village, v, b, 10);
        ResidentEntity vb = body(level, victim);
        ResidentEntity lb = body(level, lover);
        if (vb != null) {
            level.sendParticles(ParticleTypes.ANGRY_VILLAGER, vb.getX(), vb.getEyeY() + 0.6, vb.getZ(), 5, 0.3, 0.2, 0.3, 0.0);
        }

        // o amante também era casado: o cônjuge dele fica sabendo (sem briga, uma basta)
        int second = lover.partner;
        if (second >= 0) {
            lover.strays++;
            Social.set(village, second, a, 10);
            Reaction r = react(village.residents.get(second), lover.strays - 1, random);
            this.settle(server, village, second, b, r == Reaction.FORGIVE, now);
        }

        if (reaction == Reaction.FIGHT && vb != null && lb != null && !victim.wounded && !lover.wounded && !Sleep.asleep(lb)) {
            Brawl brawl = new Brawl();
            brawl.victim = victim.id;
            brawl.cheater = cheater.id;
            brawl.lover = lover.id;
            brawl.until = now + BRAWL_TICKS;
            this.brawls.put(village.id, brawl);
            VillageManager.tellAll(server, village, Lang.tr("msg.affair_fight", victim.fullName(), lover.fullName()), ChatFormatting.GOLD);
        } else {
            this.settle(server, village, v, a, reaction == Reaction.FORGIVE, now);
        }

        data.setDirty();
    }

    // o traído decide: perdoa (com o casamento abalado) ou se separa
    private void settle(MinecraftServer server, VillageData.Village village, int victim, int cheater, boolean forgive, long now) {
        VillageData.Resident rv = village.residents.get(victim);
        VillageData.Resident rc = village.residents.get(cheater);
        rv.heartUntil = now + (forgive ? DAY : 2L * DAY);
        if (forgive) {
            Social.set(village, victim, cheater, 55);
            VillageManager.tellAll(server, village, Lang.tr("msg.affair_forgiven", rv.fullName(), rc.fullName()), ChatFormatting.LIGHT_PURPLE);
        } else {
            VillageManager.tellAll(server, village, Lang.tr("msg.separated", rv.fullName(), rc.fullName()), ChatFormatting.GOLD);
            separate(village, victim, cheater);
        }
    }

    private static void separate(VillageData.Village village, int a, int b) {
        VillageData.Resident ra = village.residents.get(a);
        VillageData.Resident rb = village.residents.get(b);
        ra.partner = -1;
        rb.partner = -1;
        ra.ex = rb.id;
        rb.ex = ra.id;
        ra.strays = 0;
        rb.strays = 0;
        ra.heartUntil = Math.max(ra.heartUntil, Life.now() + 2L * DAY);
        Social.set(village, a, b, 15);
        moveOut(village, b);
    }

    // Briga: o traído vai até o amante e os dois trocam empurrões. Ninguém morre disso (para com 60% da vida)
    private void brawl(MinecraftServer server, VillageData data, VillageData.Village village, ServerLevel level, Brawl brawl, long now) {
        int v = index(village, brawl.victim);
        int c = index(village, brawl.cheater);
        int l = index(village, brawl.lover);
        ResidentEntity vb = v < 0 ? null : body(level, village.residents.get(v));
        ResidentEntity lb = l < 0 ? null : body(level, village.residents.get(l));
        boolean go = vb != null && lb != null && now < brawl.until && brawl.blows < 8 && calm(server, village, v) && calm(server, village, l);
        if (!go) {
            this.brawls.remove(village.id);
            for (int i : new int[]{v, l}) {
                if (i >= 0) {
                    village.residents.get(i).romanceUntil = 0L;
                }
            }

            // de cabeça fria: metade das vezes o casamento acaba
            if (v >= 0 && c >= 0 && village.residents.get(v).partner == c) {
                this.settle(server, village, v, c, level.getRandom().nextBoolean(), now);
            }

            data.setDirty();
            return;
        }

        village.residents.get(v).romanceUntil = now + 40L;
        village.residents.get(l).romanceUntil = now + 40L;
        if (vb.distanceToSqr(lb) > 6.25) {
            Walking.go(vb, lb.blockPosition(), null);
            if (!brawl.started) {
                Walking.stop(lb);
            }

            return;
        }

        brawl.started = true;
        Walking.stop(vb);
        Walking.stop(lb);
        vb.getLookControl().setLookAt(lb, 60.0F, 60.0F);
        lb.getLookControl().setLookAt(vb, 60.0F, 60.0F);
        boolean turn = brawl.blows++ % 2 == 0;
        ResidentEntity from = turn ? vb : lb;
        ResidentEntity to = turn ? lb : vb;
        from.swing(InteractionHand.MAIN_HAND);
        if (to.getHealth() - 1.0F > to.getMaxHealth() * 0.6F) {
            to.hurt(level.damageSources().generic(), 1.0F);
        }

        to.knockback(0.25, from.getX() - to.getX(), from.getZ() - to.getZ());
        to.playSound(SoundEvents.PLAYER_ATTACK_WEAK, 0.7F, 1.0F);
        level.sendParticles(ParticleTypes.ANGRY_VILLAGER, from.getX(), from.getEyeY() + 0.6, from.getZ(), 2, 0.2, 0.1, 0.2, 0.0);
    }

    // casas

    private static boolean room(VillageData.Village village, VillageData.House house) {
        return house.built && Family.living(village, house.pos) < house.beds;
    }

    private static boolean exLives(VillageData.Village village, VillageData.Resident res, BlockPos house) {
        int ex = index(village, res.ex);
        return ex >= 0 && house.equals(village.residents.get(ex).home);
    }

    // sai da casa do ex se houver vaga em outra; sem vaga, os dois continuam dividindo a casa até ter
    private static boolean moveOut(VillageData.Village village, int i) {
        VillageData.Resident res = village.residents.get(i);
        if (res.home == null || !exLives(village, res, res.home)) {
            return false;
        }

        for (VillageData.House house : village.houses) {
            if (!house.pos.equals(res.home) && room(village, house)) {
                res.home = house.pos;
                return true;
            }
        }

        return false;
    }

    // a cada 30 s: ex-casais deixam de dividir a casa e casais que moram separados se juntam, se houver cama
    private static void homes(MinecraftServer server, VillageData data, VillageData.Village village) {
        boolean changed = false;
        for (int i = 0; i < village.residents.size(); i++) {
            VillageData.Resident res = village.residents.get(i);
            changed |= moveOut(village, i);
            if (res.partner >= 0 && res.partner < village.residents.size()) {
                BlockPos other = village.residents.get(res.partner).home;
                VillageData.House house = other == null || other.equals(res.home) ? null : village.house(other);
                if (house != null && room(village, house) && !exLives(village, res, other)) {
                    res.home = other;
                    changed = true;
                }
            }
        }

        if (changed) {
            data.setDirty();
        }
    }

    // falas

    // o fofoqueiro às vezes entrega um caso que ainda é segredo; null = não sabe de nada
    static Component gossip(VillageData.Village village, VillageData.Resident teller, Random random) {
        for (VillageData.Resident r : village.residents) {
            int other = index(village, r.lover);
            if (other >= 0 && r != teller && !r.lover.equals(teller.id) && random.nextInt(3) == 0) {
                return Lang.tr("say.affair_rumor", r.fullName(), village.residents.get(other).fullName());
            }
        }

        return null;
    }

    // comandos de admin

    @SubscribeEvent
    public void onCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("civilization").then(Commands.literal("romance").requires(s -> s.hasPermission(2))
            .then(Commands.literal("info").executes(c -> this.command(c, "info")))
            .then(Commands.literal("affair").executes(c -> this.command(c, "trair")))
            .then(Commands.literal("expose").executes(c -> this.command(c, "flagrar"))
                .then(Commands.literal("separate").executes(c -> this.command(c, "separate")))
                .then(Commands.literal("fight").executes(c -> this.command(c, "fight")))
                .then(Commands.literal("forgive").executes(c -> this.command(c, "forgive"))))));
    }

    private int command(CommandContext<CommandSourceStack> c, String action) {
        CommandSourceStack source = c.getSource();
        ServerLevel level = source.getLevel();
        VillageData data = VillageData.get(source.getServer());
        VillageData.Village village = data.near(level, BlockPos.containing(source.getPosition()), Config.CITY_RADIUS.get());
        if (village == null) {
            source.sendFailure(Lang.tr("msg.psycho_no_village"));
            return 0;
        }

        long now = level.getGameTime();
        int cheater = cheater(data, village);
        if (action.equals("info")) {
            List<String> married = new ArrayList<>();
            List<String> loving = new ArrayList<>();
            for (int i = 0; i < village.residents.size(); i++) {
                VillageData.Resident r = village.residents.get(i);
                if (r.partner > i && r.partner < village.residents.size()) {
                    married.add(r.fullName() + " + " + village.residents.get(r.partner).fullName());
                }

                int s = sweetheart(village, i);
                if (s > i) {
                    loving.add(r.fullName() + " + " + village.residents.get(s).fullName());
                }
            }

            String secret = cheater < 0 ? "-" : village.residents.get(cheater).fullName() + " + "
                + village.residents.get(index(village, village.residents.get(cheater).lover)).fullName();
            source.sendSuccess(() -> Lang.tr("msg.romance_info", Names.join(married), Names.join(loving), secret), false);
            return 1 + married.size();
        }

        if (action.equals("trair")) {
            for (int i = 0; cheater < 0 && i < village.residents.size(); i++) {
                int other = temptation(village, i) > 0.0 ? temptress(village, i, 0, false) : -1;
                if (other >= 0) {
                    start(data, village, i, other, now, new Random(level.getRandom().nextLong()));
                    cheater = i;
                }
            }

            if (cheater < 0) {
                source.sendFailure(Lang.tr("msg.romance_nobody"));
                return 0;
            }

            VillageData.Resident r = village.residents.get(cheater);
            r.dateNext = now;
            source.sendSuccess(() -> Lang.tr("msg.romance_started", r.fullName(), village.residents.get(index(village, r.lover)).fullName()), false);
            return 1;
        }

        if (cheater < 0) {
            source.sendFailure(Lang.tr("msg.romance_none"));
            return 0;
        }

        VillageData.Resident r = village.residents.get(cheater);
        Reaction forced = switch (action) {
            case "separate" -> Reaction.SEPARATE;
            case "fight" -> Reaction.FIGHT;
            case "forgive" -> Reaction.FORGIVE;
            default -> null;
        };
        this.caught(source.getServer(), data, village, level, cheater, index(village, r.lover), r.partner, now, forced);
        return 1;
    }
}
