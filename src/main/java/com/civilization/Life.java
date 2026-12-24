package com.civilization;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

/**
 * Vida dos moradores fora do trabalho: param e olham para o jogador enquanto a tela deles está
 * aberta, comem com animação, conversam entre si e cumprimentam quem passa.
 */
final class Life {
    static final Life INSTANCE = new Life();
    // tela de morador aberta (abas Atributos, Relações, Requisições): espera no máximo 2 min sem resposta
    private static final long TALK_MAX = 20L * 120L;
    private static final long EAT_TICKS = 32L;
    // um cumprimento falado por jogador a cada 10 s: os outros só acenam
    private static final long GREET_CHAT_EVERY = 20L * 10L;
    private static final long GREET_AGAIN = 20L * 600L;
    private final Map<UUID, Long> lastGreetChat = new HashMap<>();

    private Life() {
    }

    static long now() {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        return server == null ? 0L : server.overworld().getGameTime();
    }

    // conversa com o jogador ----------

    // o jogador abriu uma tela deste morador: ele para, olha e espera
    static void talk(VillageData.Resident res, ServerPlayer player) {
        talk(res, player, TALK_MAX);
    }

    // tela com inventário (aba Geral): vale enquanto o menu estiver aberto, mais 2 s
    static void talkMenu(VillageData.Resident res, ServerPlayer player) {
        talk(res, player, 40L);
    }

    private static void talk(VillageData.Resident res, ServerPlayer player, long duration) {
        long now = now();
        if (!player.getUUID().equals(res.talkPlayer) || now >= res.talkUntil) {
            res.talkSince = now;
        }

        res.talkPlayer = player.getUUID();
        res.talkUntil = now + duration;
        res.chatWith = -1;
    }

    // o jogador fechou a tela (ignorado logo depois de abrir, quando ele só trocou de aba)
    static void endTalk(VillageData.Resident res, ServerPlayer player) {
        long now = now();
        if (player.getUUID().equals(res.talkPlayer)) {
            res.talkUntil = now;
        }
    }

    // fala do morador quando o jogador abre a tela dele, do jeito da personalidade (uma a cada 3 min para cada jogador)
    static void speak(VillageData.Village village, VillageData.Resident res, ServerPlayer player) {
        long now = now();
        Long last = res.spoke.get(player.getUUID());
        if (last != null && now - last < 20L * 180L && now >= last) {
            return;
        }

        res.spoke.put(player.getUUID(), now);
        Component line = null;
        if (res.exposed) {
            line = Lang.tr("say.psycho", player.getDisplayName());
        } else if (now < res.mournUntil) {
            line = Lang.tr("say.mourning");
        } else if (now < res.heartUntil) {
            line = Lang.tr("say.heartbroken");
        } else if (res.personality == Personality.GOSSIP) {
            line = Psycho.gossip(village, res);
            if (line == null) {
                line = Romance.gossip(village, res, new java.util.Random(player.getRandom().nextLong()));
            }
        }

        VillageManager.whisper(player, res, line != null ? line : res.personality.talk(player.getDisplayName(), new java.util.Random(player.getRandom().nextLong())));
    }

    // o jogador bateu no morador: ele reclama do jeito dele
    static void struck(VillageData.Resident res, ServerPlayer player) {
        long now = now();
        if (now >= res.ouchNext) {
            res.ouchNext = now + 100L;
            VillageManager.whisper(player, res, res.personality.hurt(player.getDisplayName()));
        }
    }

    private static boolean menuOpen(ServerPlayer player, VillageData.Resident res) {
        return player.containerMenu instanceof ResidentMenu menu && menu.items == res.items;
    }

    static boolean talking(VillageData.Resident res) {
        return res.talkPlayer != null;
    }

    // parado por um motivo da vida social: não anda até o trabalho nem para casa
    static boolean still(VillageData.Resident res) {
        long now = now();
        return res.talkPlayer != null || now < res.eatUntil || (res.chatWith >= 0 && now < res.chatUntil) || res.scene != null || now < res.waveUntil || now < res.poseUntil;
    }

    // numa atividade (pega-pega, brincadeira, batalha...): quem cuida de onde ele anda é ela
    static boolean busy(VillageData.Resident res) {
        long now = now();
        return now < res.busyUntil && res.busyUntil - now < 20L * 60L * 10L;
    }

    // fica no lugar fazendo um gesto, olhando para alguém (ou para ninguém, com null)
    static void pose(VillageData.Resident res, int action, int ticks, Entity at) {
        res.pose = action;
        res.poseUntil = now() + ticks;
        res.poseAt = at == null ? null : at.getUUID();
    }

    // comer ----------

    static void eat(VillageData.Resident res, ItemStack food) {
        res.eating = food.copyWithCount(1);
        res.eatUntil = now() + EAT_TICKS;
    }

    // tick ----------

    @SubscribeEvent
    public void onTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        VillageData data = VillageData.get(server);
        for (VillageData.Village village : data.villages) {
            ServerLevel level = server.getLevel(village.dimension);
            if (level == null) {
                continue;
            }

            long now = level.getGameTime();
            for (int i = 0; i < village.residents.size(); i++) {
                VillageData.Resident res = village.residents.get(i);
                if (!(VillageManager.entity(level, res.entityId) instanceof ResidentEntity body) || !body.isAlive()) {
                    continue;
                }

                body.setAction(this.step(server, level, village, i, res, body, now));
            }

            Civilization.guard("tag", () -> Playtime.tick(level, village, now));
        }

        Civilization.guard("companions", () -> Companion.get().tick(server));
    }

    private int step(MinecraftServer server, ServerLevel level, VillageData.Village village, int i, VillageData.Resident res, ResidentEntity body, long now) {
        // 1) conversando com o jogador: para, olha e espera a tela fechar
        if (res.talkPlayer != null) {
            ServerPlayer player = server.getPlayerList().getPlayer(res.talkPlayer);
            boolean open = player != null && player.level() == level && player.distanceToSqr(body) < 144.0 && (menuOpen(player, res) || now < res.talkUntil);
            if (!open) {
                res.talkPlayer = null;
            } else {
                Sleep.wake(body);
                hold(body);
                body.getLookControl().setLookAt(player, 30.0F, 30.0F);
                return now - res.talkSince < 30 ? ResidentEntity.WAVING : ResidentEntity.IDLE;
            }
        }

        // 2) comendo: comida na mão, mastigando com partículas e som
        if (now < res.eatUntil && !res.eating.isEmpty()) {
            Sleep.wake(body);
            hold(body);
            if (body.getMainHandItem().getItem() != res.eating.getItem()) {
                body.setItemSlot(EquipmentSlot.MAINHAND, res.eating.copy());
            }

            res.showing = Math.max(res.showing, res.eatUntil + 2);
            if (now % 4 == 0) {
                Vec3 look = body.getViewVector(1.0F);
                level.sendParticles(new ItemParticleOption(ParticleTypes.ITEM, res.eating), body.getX() + look.x * 0.4, body.getEyeY() - 0.15, body.getZ() + look.z * 0.4,
                    3, 0.05, 0.05, 0.05, 0.05);
                body.playSound(SoundEvents.GENERIC_EAT, 0.5F, 0.9F + body.getRandom().nextFloat() * 0.2F);
            }

            if (now + 1 >= res.eatUntil) {
                body.playSound(SoundEvents.PLAYER_BURP, 0.4F, 1.0F);
                res.eating = ItemStack.EMPTY;
            }

            return ResidentEntity.EATING;
        }

        // gesto de um momento só (comemorar, bater palmas, carinho...)
        if (now < res.poseUntil && res.poseUntil - now < 1200L) {
            hold(body);
            Entity at = VillageManager.entity(level, res.poseAt);
            if (at != null) {
                body.attend(at);
            }

            return res.pose;
        }

        // 3) conversa com outro morador, em balões (ver Talk)
        if (res.scene != null) {
            int action = Talk.step(level, res, body, now);
            if (action >= 0) {
                return action;
            }
        }

        // encontros e brigas dos casais (ver Romance)
        if (res.chatWith >= 0) {
            ResidentEntity other = res.chatWith < village.residents.size()
                && VillageManager.entity(level, village.residents.get(res.chatWith).entityId) instanceof ResidentEntity o ? o : null;
            if (other == null || now >= res.chatUntil || other.distanceToSqr(body) > 36.0) {
                res.chatWith = -1;
            } else {
                hold(body);
                body.attend(other);
                if ((now + i * 7) % 50 == 0) {
                    level.sendParticles(res.quarrel ? ParticleTypes.ANGRY_VILLAGER : ParticleTypes.HAPPY_VILLAGER, body.getX(), body.getEyeY() + 0.6, body.getZ(), 2, 0.2, 0.1, 0.2, 0.0);
                }

                if (now % 80 == (i % 2) * 40) {
                    Speech.draw(body, res.quarrel ? "anger" : (level.getRandom().nextInt(3) == 0 ? "smile" : "heart"));
                }

                // falam um de cada vez, trocando a cada 2 s
                return ((now / 40) + i) % 2 == 0 ? ResidentEntity.TALKING : ResidentEntity.IDLE;
            }
        }

        // 4) acenando para um jogador que chegou perto
        if (now < res.waveUntil) {
            return ResidentEntity.WAVING;
        }

        if ((now + i) % 20 == 0 && this.free(server, village, i, res, body)) {
            if (!this.greet(level, village, i, res, body, now)) {
                this.startChat(level, village, i, res, body, now);
            }
        }

        this.think(level, village, i, res, body, now);
        return ResidentEntity.IDLE;
    }

    // pensamentos soltos, só com desenho: sono, fome, chuva, tristeza..
    private void think(ServerLevel level, VillageData.Village village, int i, VillageData.Resident res, ResidentEntity body, long now) {
        if ((now + i * 13L) % 40 != 0 || now < res.thinkNext && res.thinkNext - now < 12000L || busy(res)) {
            return;
        }

        RandomSource random = level.getRandom();
        res.thinkNext = now + 900 + random.nextInt(1800);
        if (Sleep.asleep(body)) {
            res.thinkNext = now + 300 + random.nextInt(500);
            Speech.think(body, "zzz");
        } else if (res.scared || Invasions.INSTANCE.active(village)) {
            Speech.think(body, "sweat");
        } else if (res.guardTarget != null || Psycho.busy(res)) {
            // concentrado: nada
        } else if (res.hunger <= 6) {
            Speech.think(body, "item:minecraft:bread");
        } else if (now < res.mournUntil) {
            Speech.think(body, "cry");
        } else if (now < res.heartUntil) {
            Speech.think(body, "broken");
        } else if (res.home == null && random.nextInt(3) == 0) {
            Speech.think(body, "home");
        } else if (level.isRaining() && level.canSeeSky(body.blockPosition().above())) {
            Speech.think(body, "rain");
        } else if (res.happiness >= 60 && random.nextInt(2) == 0) {
            Speech.think(body, "note");
        }
    }

    static void hold(ResidentEntity body) {
        Walking.stop(body);
        body.getNavigation().stop();
        body.setDeltaMovement(0.0, body.getDeltaMovement().y, 0.0);
    }

    private boolean free(MinecraftServer server, VillageData.Village village, int i, VillageData.Resident res, ResidentEntity body) {
        // andar pela vila não impede: quem cumprimenta ou conversa para no lugar (hold)
        return !Sleep.asleep(body)
            && !Psycho.busy(res)
            && !Romance.busy(res)
            && !busy(res)
            && res.scene == null
            && res.guardTarget == null
            && res.zoneSpot == null
            && res.escortOf == null
            && !Prison.jailed(village, res)
            && !Invasions.INSTANCE.active(village)
            && !ConstructionManager.INSTANCE.busy(server, village, i);
    }

    private boolean greet(ServerLevel level, VillageData.Village village, int i, VillageData.Resident res, ResidentEntity body, long now) {
        for (ServerPlayer player : level.players()) {
            double range = res.personality.greetRange();
            if (player.isSpectator() || player.distanceToSqr(body) > range * range) {
                continue;
            }

            Long last = res.greeted.get(player.getUUID());
            if (last != null && now - last < GREET_AGAIN) {
                continue;
            }

            res.greeted.put(player.getUUID(), now);
            if (Reputation.angry(player, village)) {
                // com raiva: nada de aceno
                body.getLookControl().setLookAt(player, 30.0F, 30.0F);
                level.sendParticles(ParticleTypes.ANGRY_VILLAGER, body.getX(), body.getEyeY() + 0.6, body.getZ(), 2, 0.2, 0.1, 0.2, 0.0);
                Reputation.refuses(player, village, res);
                return true;
            }

            if (res.personality.waves()) {
                res.waveUntil = now + 40;
            }

            hold(body);
            body.getLookControl().setLookAt(player, 30.0F, 30.0F);
            Long chat = this.lastGreetChat.get(player.getUUID());
            if (res.personality.greetsAloud() && (chat == null || now - chat >= GREET_CHAT_EVERY)) {
                this.lastGreetChat.put(player.getUUID(), now);
                VillageManager.whisper(player, res, greeting(level, res, player));
            }

            return true;
        }

        return false;
    }

    private static Component greeting(ServerLevel level, VillageData.Resident res, ServerPlayer player) {
        Component name = player.getDisplayName();
        RandomSource random = level.getRandom();
        if (res.hunger <= 6) {
            return Lang.tr("greet.hungry", name);
        } else if (res.happiness < 35) {
            return Lang.tr("greet.sad", name);
        } else if (res.home == null && random.nextBoolean()) {
            return Lang.tr("greet.homeless", name);
        }

        if (random.nextInt(3) != 0) {
            return res.personality.greeting(name, new java.util.Random(random.nextLong()));
        }

        long time = level.getDayTime() % 24000L;
        String part = time < 6000 ? "morning" : (time < 12500 ? "afternoon" : "night");
        if (random.nextInt(3) == 0) {
            String[] extra = {"greet.nice", "greet.weather", "greet.work"};
            return Lang.tr(extra[random.nextInt(extra.length)], name);
        }

        return Lang.tr("greet." + part, name);
    }

    private void startChat(ServerLevel level, VillageData.Village village, int i, VillageData.Resident res, ResidentEntity body, long now) {
        if (now < res.chatNext || level.getRandom().nextInt(2) != 0) {
            return;
        }

        for (int j = 0; j < village.residents.size(); j++) {
            VillageData.Resident other = village.residents.get(j);
            if (j == i || other.chatWith >= 0 || other.talkPlayer != null || now < other.chatNext || now < other.eatUntil) {
                continue;
            }

            if (VillageManager.entity(level, other.entityId) instanceof ResidentEntity ob
                && ob.distanceToSqr(body) <= 16.0
                && this.free(level.getServer(), village, j, other, ob)) {
                Talk.Scene scene = Talk.begin(level, village, i, j, null, -1);
                long until = now + 40L + scene.length();
                // na praça, na taverna... as conversas são mais seguidas
                long next = until + (Places.resting(res) && Places.resting(other) ? 200 + level.getRandom().nextInt(200) : 500 + level.getRandom().nextInt(900));
                res.chatNext = until + (long)((next - until) * res.personality.chatGap);
                other.chatNext = until + (long)((next - until) * other.personality.chatGap);
                if (now >= res.bondNext) {
                    res.bondNext = now + 1500L;
                    Social.set(village, i, j, Social.bond(village, i, j) + Personality.chat(res.personality, other.personality));
                }

                if (res.child() && other.child() && level.getRandom().nextInt(2) == 0) {
                    Playtime.after(res, other, until);
                }

                return;
            }
        }

        res.chatNext = now + 200;
    }
}
