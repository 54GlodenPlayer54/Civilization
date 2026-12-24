package com.civilization;

import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

/**
 * Falas dos moradores (e dos Pokémon deles) em balões na cabeça de quem fala, com texto, com um desenho ou com os dois.
 * Nenhuma fala de NPC vai pro chat: quem desenha é o SpeechBubbles, no cliente. Se quem fala está longe demais para
 * o balão aparecer, a fala passa uma vez na barra de ação, em cima dos itens.
 */
final class Speech {
    // até onde o jogador vê o balão
    static final double RANGE = 32.0;
    // conversa dos outros: só quem está perto
    static final double NEAR = 24.0;

    // forma do balão
    enum Style {
        SPEECH,
        THOUGHT,
        SHOUT
    }

    private Speech() {
    }

    // fala de um morador pra um jogador só
    static void to(ServerPlayer player, VillageData.Resident who, Component text) {
        Entity body = VillageManager.entity(player.serverLevel(), who.entityId);
        if (body != null && body.distanceToSqr(player) <= RANGE * RANGE) {
            send(player, body, text, "", Style.SPEECH, 0);
        } else {
            player.displayClientMessage(Component.empty()
                .append(Names.show(who.fullName()).append(": ").withStyle(ChatFormatting.YELLOW))
                .append(text), true);
        }

        if (Config.SPEECH_IN_CHAT.get()) {
            player.sendSystemMessage(Component.literal("<").append(Names.show(who.fullName())).append("> ").withStyle(ChatFormatting.YELLOW)
                .append(Component.empty().append(text).withStyle(ChatFormatting.WHITE)));
        }
    }

    // fala que todos os jogadores por perto veem
    static void say(Entity speaker, Component text) {
        around(speaker, text, "", Style.SPEECH, 0);
    }

    static void shout(Entity speaker, Component text) {
        around(speaker, text, "", Style.SHOUT, 0);
    }

    /**
     * Balão só com desenho. {@code icons} é um ou mais nomes separados por espaço: um desenho do balao.png (heart, note, zzz...)
     * ou um item ("item:minecraft:bread").
     */
    static void draw(Entity speaker, String icons) {
        around(speaker, null, icons, Style.SPEECH, 0);
    }

    static void think(Entity speaker, String icons) {
        around(speaker, null, icons, Style.THOUGHT, 0);
    }

    static void around(Entity speaker, Component text, String icons, Style style, int ticks) {
        if (speaker == null || !(speaker.level() instanceof ServerLevel level)) {
            return;
        }

        for (ServerPlayer player : List.copyOf(level.players())) {
            if (player.distanceToSqr(speaker) <= NEAR * NEAR) {
                send(player, speaker, text, icons, style, ticks);
            }
        }
    }

    private static void send(ServerPlayer player, Entity speaker, Component text, String icons, Style style, int ticks) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("entity", speaker.getId());
        if (text != null) {
            tag.putString("text", Lang.json(text, player.registryAccess()));
        }

        if (!icons.isEmpty()) {
            tag.putString("icons", icons);
        }

        tag.putByte("style", (byte)style.ordinal());
        tag.putInt("ticks", ticks);
        ScreenPayload.send(player, "balao", tag);
    }
}
