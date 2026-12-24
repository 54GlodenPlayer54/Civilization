package com.civilization;

import com.cobblemon.mod.common.api.net.NetworkPacket;
import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import com.cobblemon.mod.common.net.messages.client.animation.PlayPosableAnimationPacket;
import com.cobblemon.mod.common.net.messages.client.effect.SpawnSnowstormEntityParticlePacket;
import com.cobblemon.mod.common.net.messages.client.effect.SpawnSnowstormParticlePacket;
import com.cobblemon.mod.common.net.messages.client.sound.UnvalidatedPlaySoundS2CPacket;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import kotlin.Unit;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * Efeitos do Cobblemon para os Pokémon dos moradores: animações do próprio modelo (grito, golpe, recuo), as partículas
 * dos golpes e os sons de cada espécie e de cada golpe. São os mesmos arquivos que o Cobblemon usa nas batalhas.
 */
final class Fx {
    private static final double FAR = 48.0;

    private Fx() {
    }

    static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath("cobblemon", path);
    }

    private static void send(NetworkPacket<?> packet, ServerLevel level, Vec3 at) {
        packet.sendToPlayersAround(at.x, at.y, at.z, FAR, level.dimension(), player -> false);
    }

    // toca a primeira animação que o modelo da espécie tiver
    static void animate(Entity entity, String... names) {
        if (entity.level() instanceof ServerLevel level) {
            Set<String> wanted = new LinkedHashSet<>(List.of(names));
            send(new PlayPosableAnimationPacket(entity.getId(), wanted, List.of()), level, entity.position());
        }
    }

    // o grito da espécie: som e animação
    static void cry(PokemonEntity pk) {
        if (!pk.isSilent()) {
            animate(pk, "cry");
        }
    }

    // o som baixinho do dia a dia da espécie
    static void murmur(PokemonEntity pk) {
        pk.playAmbientSound();
    }

    static void particle(ServerLevel level, String effect, Vec3 at) {
        send(new SpawnSnowstormParticlePacket(id(effect), at), level, at);
    }

    // Brilhos de cura. São do Minecraft porque a "heal_sparkles" do Cobblemon 1.8.4 tem uma expressão inválida que derruba o cliente
    static void sparkles(ServerLevel level, Vec3 at) {
        level.sendParticles(net.minecraft.core.particles.ParticleTypes.HAPPY_VILLAGER, at.x, at.y, at.z, 8, 0.4, 0.4, 0.4, 0.0);
    }

    // partícula presa no corpo da entidade (some junto com ela)
    static void particle(PokemonEntity pk, String effect) {
        if (pk.level() instanceof ServerLevel level) {
            send(new SpawnSnowstormEntityParticlePacket(id(effect), pk.getId(), List.of("target", "middle", "root"), null, null), level, pk.position());
        }
    }

    static void sound(ServerLevel level, String sound, Vec3 at, float volume, float pitch) {
        send(new UnvalidatedPlaySoundS2CPacket(id(sound), SoundSource.NEUTRAL, at.x, at.y, at.z, volume, pitch), level, at);
    }

    /**
     * Golpe de verdade usado no trabalho: o Pokémon grita ou se prepara, faz a animação e, meio segundo depois, o efeito
     * aparece no lugar.
     */
    static void cast(PokemonEntity pk, Vec3 at, String move, boolean special, String... impacts) {
        if (!(pk.level() instanceof ServerLevel level)) {
            return;
        }

        pk.getLookControl().setLookAt(at.x, at.y, at.z);
        if (special) {
            animate(pk, move, "special", "physical", "cry");
        } else {
            animate(pk, move, "physical", "special", "cry");
        }

        sound(level, "move." + move + ".actor", pk.position(), 0.7F, 1.0F);
        pk.after(0.55F, () -> {
            for (String impact : impacts) {
                particle(level, impact, at);
            }

            sound(level, "move." + move + ".target", at, 0.7F, 1.0F);
            return Unit.INSTANCE;
        });
    }

    // alegria: grito, corações e, às vezes, um pulinho
    static void joy(PokemonEntity pk) {
        cry(pk);
        if (pk.level() instanceof ServerLevel level) {
            level.sendParticles(net.minecraft.core.particles.ParticleTypes.HEART, pk.getX(), pk.getY() + pk.getBbHeight() + 0.3, pk.getZ(), 3, 0.3, 0.2, 0.3, 0.0);
        }

        hop(pk);
    }

    static void hop(PokemonEntity pk) {
        if (pk.onGround()) {
            pk.setDeltaMovement(pk.getDeltaMovement().add(0.0, 0.36, 0.0));
            pk.hasImpulse = true;
        }
    }
}
