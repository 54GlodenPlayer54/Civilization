package com.civilization;

import java.util.Random;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Filhos: a Maçã Doce colocada numa casa onde mora um casal faz nascer um filho depois de BIRTH_TICKS.
 * O filho herda os atributos dos pais (média com uma pequena variação e chance de talento) e cresce em GROW_TICKS;
 * criança não trabalha, não é contratada e não casa.
 */
final class Family {
    static final Family INSTANCE = new Family();
    // da maçã até o nascimento: 5 minutos de jogo
    static final long BIRTH_TICKS = 20L * 60 * 5;
    // da criança até virar adulto: 2 dias de jogo
    static final long GROW_TICKS = 24000L * 2;
    private int ticks;

    private Family() {
    }

    // pais ou irmãos (filhos dos mesmos pais) não casam entre si
    static boolean related(VillageData.Resident a, VillageData.Resident b) {
        return a.id.equals(b.mother) || a.id.equals(b.father) || b.id.equals(a.mother) || b.id.equals(a.father)
            || a.mother != null && (a.mother.equals(b.mother) || a.mother.equals(b.father))
            || a.father != null && (a.father.equals(b.father) || a.father.equals(b.mother));
    }

    // Índices do casal que mora na casa, ou null. Qualquer casal pode ter filhos; "mother" e "father" são só os dois ids
    static int[] couple(VillageData.Village village, BlockPos house) {
        for (int i = 0; i < village.residents.size(); i++) {
            VillageData.Resident r = village.residents.get(i);
            if (house.equals(r.home) && !r.child() && r.partner >= 0 && r.partner < village.residents.size()) {
                VillageData.Resident p = village.residents.get(r.partner);
                if (house.equals(p.home) && !p.child()) {
                    return r.female ? new int[]{i, r.partner} : new int[]{r.partner, i};
                }
            }
        }

        return null;
    }

    static int living(VillageData.Village village, BlockPos house) {
        int n = 0;
        for (VillageData.Resident r : village.residents) {
            if (house.equals(r.home)) {
                n++;
            }
        }

        return n;
    }

    // Clique com a Maçã Doce no bloco da casa. Devolve true se a maçã foi colocada (e gasta)
    static boolean placeApple(ServerPlayer player, BlockPos pos) {
        VillageData data = VillageData.get(player.server);
        VillageData.Village village = data.near(player.serverLevel(), pos, 96);
        VillageData.House house = village == null ? null : village.house(pos);
        if (house == null) {
            player.sendSystemMessage(Lang.tr("msg.apple_no_house").withStyle(ChatFormatting.RED));
            return false;
        }

        if (!CityProtection.runs(player, village)) {
            player.sendSystemMessage(Lang.tr("msg.apple_not_yours").withStyle(ChatFormatting.RED));
            return false;
        }

        if (!house.built) {
            player.sendSystemMessage(Lang.tr("msg.apple_not_built").withStyle(ChatFormatting.RED));
            return false;
        }

        if (house.loveApple) {
            player.sendSystemMessage(Lang.tr("msg.apple_already").withStyle(ChatFormatting.YELLOW));
            return false;
        }

        int[] c = couple(village, house.pos);
        if (c == null) {
            player.sendSystemMessage(Lang.tr("msg.apple_no_couple").withStyle(ChatFormatting.RED));
            return false;
        }

        if (living(village, house.pos) >= house.beds) {
            player.sendSystemMessage(Lang.tr("msg.apple_no_bed", house.beds).withStyle(ChatFormatting.RED));
            return false;
        }

        house.loveApple = true;
        house.appleAt = player.serverLevel().getGameTime();
        data.setDirty();
        VillageData.Resident mom = village.residents.get(c[0]);
        VillageData.Resident dad = village.residents.get(c[1]);
        player.sendSystemMessage(Lang.tr("msg.apple_placed", mom.fullName(), dad.fullName(), BIRTH_TICKS / 1200).withStyle(ChatFormatting.LIGHT_PURPLE));
        player.sendSystemMessage(preview(mom, dad).withStyle(ChatFormatting.GRAY));
        ServerLevel level = player.serverLevel();
        level.sendParticles(ParticleTypes.HEART, pos.getX() + 0.5, pos.getY() + 1.2, pos.getZ() + 0.5, 8, 0.4, 0.3, 0.4, 0.0);
        level.playSound(null, pos, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS, 1.0F, 1.4F);
        return true;
    }

    // "Herança esperada: Força 9-13, ..." (média dos pais ± 2)
    static MutableComponent preview(VillageData.Resident a, VillageData.Resident b) {
        MutableComponent out = Lang.tr("msg.apple_inherit");
        for (int i = 0; i < Social.ATTRS.length; i++) {
            int avg = Math.round((a.attrs[i] + b.attrs[i]) / 2.0F);
            out.append(i == 0 ? " " : ", ").append(Social.attrName(i)).append(" " + clamp(avg - 2) + "-" + clamp(avg + 2));
        }

        return out;
    }

    private static int clamp(int v) {
        return Math.max(1, Math.min(Social.MAX_ATTR, v));
    }

    // atributos do filho: média dos pais, variação de -2 a +2 e 10% de chance de um talento (+3) num deles
    static int[] inherit(VillageData.Resident a, VillageData.Resident b, Random random) {
        int[] out = new int[Social.ATTRS.length];
        for (int i = 0; i < out.length; i++) {
            double avg = (a.attrs[i] + b.attrs[i]) / 2.0;
            out[i] = clamp((int)Math.round(avg + random.nextGaussian() * 1.2));
        }

        if (random.nextFloat() < 0.10F) {
            int t = random.nextInt(out.length);
            out[t] = clamp(out[t] + 3);
        }

        return out;
    }

    @SubscribeEvent
    public void onTick(ServerTickEvent.Post event) {
        if (++this.ticks < 40) {
            return;
        }

        this.ticks = 0;
        MinecraftServer server = event.getServer();
        VillageData data = VillageData.get(server);
        for (VillageData.Village village : data.villages) {
            ServerLevel level = server.getLevel(village.dimension);
            if (level == null) {
                continue;
            }

            long now = level.getGameTime();
            for (VillageData.House house : village.houses) {
                if (house.loveApple && now - house.appleAt >= BIRTH_TICKS) {
                    int[] c = couple(village, house.pos);
                    if (c != null && living(village, house.pos) < house.beds) {
                        house.loveApple = false;
                        birth(server, level, village, house, c[0], c[1], now);
                        data.setDirty();
                        break;
                    }
                }
            }

            for (int i = 0; i < village.residents.size(); i++) {
                VillageData.Resident r = village.residents.get(i);
                if (r.child() && now >= r.adultAt) {
                    r.adultAt = 0L;
                    data.setDirty();
                    VillageManager.tellAll(server, village, Lang.tr("msg.grew_up", r.fullName()), ChatFormatting.GREEN);
                }

                if (VillageManager.entity(level, r.entityId) instanceof ResidentEntity body) {
                    body.setBaby(r.child());
                }
            }
        }
    }

    private static void birth(MinecraftServer server, ServerLevel level, VillageData.Village village, VillageData.House house, int mom, int dad, long now) {
        VillageData.Resident mother = village.residents.get(mom);
        VillageData.Resident father = village.residents.get(dad);
        Random random = new Random(level.getRandom().nextLong());
        VillageData.Resident child = VillageManager.makeResident(random, village, random.nextBoolean());
        child.last = father.last;
        child.attrs = inherit(mother, father, random);
        child.personality = Personality.inherit(mother.personality, father.personality, random);
        child.mother = mother.id;
        child.father = father.id;
        child.home = house.pos;
        child.adultAt = now + GROW_TICKS;
        // irmão: o filho mais novo dos mesmos pais
        for (int i = village.residents.size() - 1; i >= 0; i--) {
            VillageData.Resident r = village.residents.get(i);
            if (mother.id.equals(r.mother) && father.id.equals(r.father) || mother.id.equals(r.father) && father.id.equals(r.mother)) {
                child.sibling = i;
                break;
            }
        }

        int index = VillageManager.join(server, village, child);
        if (child.sibling >= 0) {
            village.residents.get(child.sibling).sibling = index;
        }

        Social.set(village, mom, index, 90);
        Social.set(village, dad, index, 90);
        level.sendParticles(ParticleTypes.HEART, house.pos.getX() + 0.5, house.pos.getY() + 1.5, house.pos.getZ() + 0.5, 12, 0.6, 0.5, 0.6, 0.0);
        for (ServerPlayer owner : CityProtection.people(server, village)) {
            owner.sendSystemMessage(Lang.tr(child.female ? "msg.born.female" : "msg.born.male", child.fullName(), mother.fullName(), father.fullName())
                .withStyle(ChatFormatting.LIGHT_PURPLE));
            MutableComponent stats = Component.empty();
            for (int i = 0; i < Social.ATTRS.length; i++) {
                stats.append(i == 0 ? "" : ", ").append(Social.attrName(i)).append(" " + child.attrs[i] + " (" + mother.attrs[i] + "/" + father.attrs[i] + ")");
            }

            owner.sendSystemMessage(Lang.tr("msg.born_stats", stats).withStyle(ChatFormatting.GRAY));
            owner.playNotifySound(SoundEvents.PLAYER_LEVELUP, SoundSource.PLAYERS, 0.6F, 1.6F);
        }
    }

    // texto da idade para as telas: "Criança (adulto em 1 dia e 3 h)"
    static Component age(ServerLevel level, VillageData.Resident r) {
        if (!r.child()) {
            return Component.empty();
        }

        long left = Math.max(0L, r.adultAt - level.getGameTime());
        long days = left / 24000L;
        long hours = left % 24000L / 1000L;
        return Lang.tr("gui.child_age", days, hours);
    }
}
