package com.civilization;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.phys.Vec3;

/**
 * Conversas entre dois moradores: cada um fala na sua vez, num balão com texto ou só com desenhos, e no fim eles se
 * abraçam, apertam as mãos, batem as mãos ou dão risada, conforme a amizade. O assunto combina com o momento: tempo,
 * fome, luto, casal, crianças, Pokémon, a última batalha...
 */
final class Talk {
    // duração de cada fala (um pouco mais que um balão curto)
    private static final int STEP = 62;
    private static final int CLOSING = 56;
    // conversas mostradas só com desenhos, em %
    private static final int DRAWN = 35;

    /** {@code turns}: quem fala cada linha (a ou b). {@code icons}: o desenho de cada linha. */
    private record Dialog(String id, String turns, String[] icons) {
    }

    private static Dialog d(String id, String turns, String icons) {
        return new Dialog(id, turns, icons.split("\\|"));
    }

    private static final Map<String, Dialog> DIALOGS = Stream.of(
        d("sun1", "aba", "sun|smile|item:minecraft:poppy"),
        d("sun2", "abab", "sun|sweat|item:minecraft:water_bucket|laugh"),
        d("rain1", "aba", "rain|sad|home"),
        d("rain2", "ab", "rain|note"),
        d("night1", "aba", "moon|zzz|star"),
        d("morning1", "ab", "sun|item:minecraft:bread"),
        d("village1", "aba", "home|heart|check"),
        d("village2", "abab", "question|home|star|smile"),
        d("work1", "abab", "item:minecraft:iron_pickaxe|sweat|dots|laugh"),
        d("work2", "ab", "sweat|item:minecraft:bread"),
        d("hunger1", "aba", "item:minecraft:bread|question|cry"),
        d("joke1", "abab", "question|dots|item:minecraft:creeper_head|laugh"),
        d("joke2", "abab", "question|dots|item:minecraft:bone|laugh"),
        d("joke3", "aba", "item:minecraft:egg|question|laugh"),
        d("dream1", "aba", "moon|question|laugh"),
        d("secret1", "aba", "dots|bang|cross"),
        d("meet1", "abab", "smile|smile|home|heart"),
        d("meet2", "ab", "smile|check"),
        d("friend1", "aba", "heart|smile|hug"),
        d("friend2", "abab", "question|laugh|note|hug"),
        d("love1", "ab", "heart|heart"),
        d("love2", "aba", "item:minecraft:poppy|heart|heart"),
        d("love3", "aba", "home|item:minecraft:cake|heart"),
        d("mourn1", "aba", "cry|sad|hug"),
        d("comfort1", "ab", "broken|hug"),
        d("fight1", "abab", "anger|anger|bang|cross"),
        d("fight2", "aba", "anger|dots|anger"),
        d("kid1", "abab", "laugh|bang|swords|laugh"),
        d("kid2", "ab", "ball|check"),
        d("pk1", "abab", "paw|heart|paw|smile"),
        d("pk2", "aba", "paw|question|laugh"),
        d("pk3", "aba", "star|swords|check"),
        d("pk4", "ab", "note|heart"),
        d("won1", "aba", "swords|star|laugh"),
        d("lost1", "ab", "sad|hug"),
        d("caught1", "aba", "item:cobblemon:poke_ball|bang|star"),
        d("after1", "ab", "check|swords")
    ).collect(Collectors.toMap(Dialog::id, x -> x));

    // uma conversa em andamento, guardada nos dois moradores
    static final class Scene {
        final VillageData.Resident a;
        final VillageData.Resident b;
        final Dialog dialog;
        final boolean drawn;
        final int closing;
        final boolean quarrel;
        final long until;
        // -1 = ainda chegando perto um do outro
        long start = -1L;
        int spoken = -1;
        boolean closed;

        Scene(VillageData.Resident a, VillageData.Resident b, Dialog dialog, boolean drawn, int closing, boolean quarrel, long now) {
            this.a = a;
            this.b = b;
            this.dialog = dialog;
            this.drawn = drawn;
            this.closing = closing;
            this.quarrel = quarrel;
            this.until = now + 200L + length();
        }

        int length() {
            return this.dialog.turns.length() * STEP + (this.closing == ResidentEntity.IDLE ? 0 : CLOSING);
        }
    }

    private Talk() {
    }

    // começo

    /** Começa uma conversa; {@code topic} e {@code closing} forçam o assunto e o gesto do fim (null e -1 = pelo momento). */
    static Scene begin(ServerLevel level, VillageData.Village village, int i, int j, String topic, int closing) {
        VillageData.Resident a = village.residents.get(i);
        VillageData.Resident b = village.residents.get(j);
        Random random = new Random(level.getRandom().nextLong());
        long now = level.getGameTime();
        boolean quarrel = topic == null ? Personality.clash(a.personality, b.personality) && random.nextBoolean() : topic.startsWith("fight");
        Dialog dialog = DIALOGS.get(topic != null ? topic : quarrel ? "fight" + (1 + random.nextInt(2)) : topic(level, village, i, j, now, random));
        int end = closing >= 0 ? closing : gesture(village, i, j, dialog, quarrel, now, random);
        Scene scene = new Scene(a, b, dialog, random.nextInt(100) < DRAWN, end, quarrel, now);
        a.scene = scene;
        b.scene = scene;
        a.chatWith = j;
        b.chatWith = i;
        a.chatUntil = scene.until;
        b.chatUntil = scene.until;
        a.quarrel = quarrel;
        b.quarrel = quarrel;
        return scene;
    }

    private static String topic(ServerLevel level, VillageData.Village village, int i, int j, long now, Random random) {
        VillageData.Resident a = village.residents.get(i);
        VillageData.Resident b = village.residents.get(j);
        int bond = Social.bond(village, i, j);
        if (a.partner == j && random.nextInt(2) == 0) {
            return "love" + (1 + random.nextInt(3));
        } else if (now < a.mournUntil && random.nextInt(2) == 0) {
            return "mourn1";
        } else if ((now < a.heartUntil || a.happiness < 30) && random.nextInt(2) == 0) {
            return "comfort1";
        } else if (a.child() && b.child()) {
            return "kid" + (1 + random.nextInt(2));
        } else if (a.newsUntil > now && !a.news.isEmpty() && random.nextInt(4) != 0) {
            String news = a.news;
            a.news = "";
            return news + "1";
        } else if (a.hunger <= 7 && random.nextInt(2) == 0) {
            return "hunger1";
        } else if (bond < 25) {
            return "meet" + (1 + random.nextInt(2));
        }

        List<String> can = new ArrayList<>(List.of("village1", "village2", "joke1", "joke2", "joke3", "dream1", "meet2"));
        long time = level.getDayTime() % 24000L;
        if (level.isRaining()) {
            can.addAll(List.of("rain1", "rain2", "rain1", "rain2"));
        } else if (time > 1000L && time < 11000L) {
            can.addAll(List.of("sun1", "sun2"));
        }

        if (time < 3000L || time > 23000L) {
            can.addAll(List.of("morning1", "morning1"));
        } else if (time > 11500L) {
            can.addAll(List.of("night1", "night1"));
        }

        if (a.job != Job.NONE && b.job != Job.NONE) {
            can.addAll(List.of("work1", "work2"));
        }

        if (a.personality == Personality.GOSSIP) {
            can.addAll(List.of("secret1", "secret1", "secret1"));
        }

        if (bond >= 60) {
            can.addAll(List.of("friend1", "friend2"));
        }

        if (!pokemon(a).isEmpty() && !pokemon(b).isEmpty()) {
            can.addAll(List.of("pk1", "pk2", "pk3", "pk4", "pk1", "pk2", "pk3", "pk4"));
        }

        return can.get(random.nextInt(can.size()));
    }

    // como a conversa acaba
    private static int gesture(VillageData.Village village, int i, int j, Dialog dialog, boolean quarrel, long now, Random random) {
        if (quarrel) {
            return ResidentEntity.IDLE;
        }

        String id = dialog.id;
        if (id.startsWith("mourn") || id.startsWith("comfort") || id.startsWith("lost") || id.startsWith("friend")) {
            return ResidentEntity.HUGGING;
        } else if (id.startsWith("meet1") || id.startsWith("after")) {
            return ResidentEntity.SHAKING_HANDS;
        } else if (id.startsWith("won") || id.startsWith("caught") || id.startsWith("kid")) {
            return ResidentEntity.HIGH_FIVE;
        } else if (id.startsWith("joke")) {
            return ResidentEntity.LAUGHING;
        }

        int bond = Social.bond(village, i, j);
        VillageData.Resident a = village.residents.get(i);
        if (a.partner == j) {
            return random.nextInt(5) < 3 ? ResidentEntity.HUGGING : ResidentEntity.IDLE;
        } else if (bond >= 60) {
            int roll = random.nextInt(10);
            return roll < 4 ? ResidentEntity.HUGGING : (roll < 7 ? ResidentEntity.HIGH_FIVE : ResidentEntity.IDLE);
        } else if (bond >= 30) {
            int roll = random.nextInt(10);
            return roll < 3 ? ResidentEntity.SHAKING_HANDS : (roll < 5 ? ResidentEntity.HIGH_FIVE : ResidentEntity.IDLE);
        }

        return random.nextInt(3) == 0 ? ResidentEntity.SHAKING_HANDS : ResidentEntity.IDLE;
    }

    // cada tick

    // A conversa deste morador neste tick. Devolve o gesto dele, ou -1 quando a conversa acabou
    static int step(ServerLevel level, VillageData.Resident res, ResidentEntity body, long now) {
        Scene scene = res.scene;
        VillageData.Resident other = scene.a == res ? scene.b : scene.a;
        if (other.scene != scene || now >= scene.until || res.scared || other.scared || res.guardTarget != null || Life.talking(other)
            || !(VillageManager.entity(level, other.entityId) instanceof ResidentEntity with) || !with.isAlive()
            || with.distanceToSqr(body) > 24.0 * 24.0) {
            end(scene, now);
            return -1;
        }

        double dist = Math.sqrt(flat(body, with));
        body.attend(with);
        if (scene.start < 0L) {
            // chegando perto
            boolean seated = body.isPassenger() || with.isPassenger();
            if (dist < 2.3 || seated && dist < 5.0) {
                scene.start = now;
            } else if (now % 10 == 0) {
                Walking.go(body, with.blockPosition(), null);
            }

            return ResidentEntity.IDLE;
        }

        Life.hold(body);
        long t = now - scene.start;
        int line = (int)(t / STEP);
        String turns = scene.dialog.turns;
        if (line < turns.length()) {
            boolean mine = (turns.charAt(line) == 'a') == (res == scene.a);
            String icon = scene.dialog.icons[Math.min(line, scene.dialog.icons.length - 1)];
            if (mine && scene.spoken < line) {
                scene.spoken = line;
                speak(scene, res, other, body, line, icon);
            }

            boolean fun = icon.equals("laugh");
            if (mine) {
                return fun ? ResidentEntity.LAUGHING : (icon.equals("cry") ? ResidentEntity.CRYING : ResidentEntity.TALKING);
            }

            return fun && t % STEP > 12 ? ResidentEntity.LAUGHING : ResidentEntity.IDLE;
        }

        int gesture = scene.closing;
        if (gesture == ResidentEntity.IDLE || t >= scene.length()) {
            end(scene, now);
            return -1;
        }

        boolean seated = body.isPassenger() || with.isPassenger();
        if (gesture == ResidentEntity.LAUGHING) {
            if (t % 28 == 0 && res == scene.a) {
                Speech.draw(with, "laugh");
            }

            return gesture;
        }

        if (seated) {
            // sentados: só acenam
            return ResidentEntity.WAVING;
        }

        return close(level, scene, res, body, with, dist, gesture, t - (long)turns.length() * STEP);
    }

    // abraço, aperto de mão e "toca aqui": os dois chegam bem perto e fazem o gesto juntos
    private static int close(ServerLevel level, Scene scene, VillageData.Resident res, ResidentEntity body, ResidentEntity with, double dist, int gesture, long t) {
        double want = gesture == ResidentEntity.HUGGING ? 0.68 : (gesture == ResidentEntity.HIGH_FIVE ? 1.15 : 1.35);
        if (dist > want + 0.08 && dist > 0.01) {
            Vec3 step = with.position().subtract(body.position()).multiply(1.0, 0.0, 1.0).normalize().scale(Math.min(0.09, (dist - want) / 2.0));
            body.move(MoverType.SELF, step);
        }

        if (dist > want + 0.5) {
            return ResidentEntity.IDLE;
        }

        if (!scene.closed && res == scene.a) {
            scene.closed = true;
            Vec3 middle = body.position().add(with.position()).scale(0.5);
            if (gesture == ResidentEntity.HUGGING) {
                Speech.draw(body, "heart");
                Speech.draw(with, "hug");
                level.sendParticles(ParticleTypes.HEART, middle.x, body.getEyeY() + 0.4, middle.z, 3, 0.3, 0.2, 0.3, 0.0);
            } else if (gesture == ResidentEntity.HIGH_FIVE) {
                level.sendParticles(ParticleTypes.CRIT, middle.x, body.getEyeY() + 0.25, middle.z, 8, 0.1, 0.1, 0.1, 0.2);
                body.playSound(SoundEvents.PLAYER_ATTACK_NODAMAGE, 0.6F, 1.7F);
            } else {
                Speech.draw(with, "smile");
            }
        }

        return gesture;
    }

    private static double flat(ResidentEntity a, ResidentEntity b) {
        double x = a.getX() - b.getX();
        double z = a.getZ() - b.getZ();
        double y = Math.abs(a.getY() - b.getY()) > 1.6 ? 9.0 : 0.0;
        return x * x + z * z + y;
    }

    private static void speak(Scene scene, VillageData.Resident res, VillageData.Resident other, ResidentEntity body, int line, String icon) {
        if (scene.drawn) {
            Speech.draw(body, icon);
            return;
        }

        Component text = Lang.tr("talk." + scene.dialog.id + "." + (line + 1), Names.first(other.first), name(res), name(other), village(res));
        // de vez em quando o desenho vai junto do texto
        boolean both = icon.startsWith("item:") || body.getRandom().nextInt(3) == 0;
        Speech.around(body, text, both ? icon : "", scene.quarrel ? Speech.Style.SHOUT : Speech.Style.SPEECH, 0);
    }

    static void end(Scene scene, long now) {
        for (VillageData.Resident r : new VillageData.Resident[]{scene.a, scene.b}) {
            if (r.scene == scene) {
                r.scene = null;
                r.chatWith = -1;
                r.chatUntil = now;
            }
        }
    }

    private static String pokemon(VillageData.Resident res) {
        return Compat.species(res.species);
    }

    private static Component name(VillageData.Resident res) {
        String species = pokemon(res);
        return species.isEmpty() ? Component.literal("?") : Component.translatable("cobblemon.species." + species + ".name");
    }

    private static String village(VillageData.Resident res) {
        for (VillageData.Village v : VillageData.get(net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer()).villages) {
            if (v.residents.contains(res)) {
                return v.name;
            }
        }

        return "";
    }
}
