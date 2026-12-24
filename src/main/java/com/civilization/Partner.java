package com.civilization;

import com.cobblemon.mod.common.api.moves.BenchedMove;
import com.cobblemon.mod.common.api.moves.MoveTemplate;
import com.cobblemon.mod.common.api.pokemon.PokemonProperties;
import com.cobblemon.mod.common.api.pokemon.PokemonSpecies;
import com.cobblemon.mod.common.api.pokemon.evolution.Evolution;
import com.cobblemon.mod.common.api.pokemon.experience.SidemodExperienceSource;
import com.cobblemon.mod.common.entity.pokemon.PokemonEntity;
import com.cobblemon.mod.common.net.messages.client.animation.PlayPosableAnimationPacket;
import com.cobblemon.mod.common.pokemon.AddExperienceResult;
import com.cobblemon.mod.common.pokemon.Pokemon;
import com.cobblemon.mod.common.pokemon.Species;
import com.cobblemon.mod.common.pokemon.ai.WalkBehaviour;
import com.cobblemon.mod.common.pokemon.evolution.variants.LevelUpEvolution;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import kotlin.Unit;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityDimensions;

final class Partner {
    static final SidemodExperienceSource SOURCE = new SidemodExperienceSource("civilization");
    static final int MAX_FRIENDSHIP = 255;
    static final List<String> STARTERS = List.of(
        "bulbasaur",
        "charmander",
        "squirtle",
        "chikorita",
        "cyndaquil",
        "totodile",
        "treecko",
        "torchic",
        "mudkip",
        "turtwig",
        "chimchar",
        "piplup",
        "snivy",
        "tepig",
        "oshawott",
        "chespin",
        "fennekin",
        "froakie",
        "rowlet",
        "litten",
        "popplio",
        "grookey",
        "scorbunny",
        "sobble",
        "sprigatito",
        "fuecoco",
        "quaxly"
    );
    private static final Set<String> PSEUDO = Set.of("dratini", "larvitar", "bagon", "beldum", "gible", "deino", "goomy", "jangmoo", "dreepy", "frigibax");
    private static final Set<String> BANNED_LABELS = Set.of("legendary", "mythical", "ultra_beast", "paradox", "restricted", "sub_legendary");
    private static final int START_MIN = 5;
    private static final int START_MAX = 12;
    private static List<String> basics;

    private Partner() {
    }

    static synchronized List<String> basics() {
        if (basics != null) {
            return basics;
        } else {
            ArrayList arrayList = new ArrayList();

            try {
                for (Species species : PokemonSpecies.getImplemented()) {
                    if (species.getPreEvolution() == null) {
                        String path = species.getResourceIdentifier().getPath();
                        if (!PSEUDO.contains(path) && !STARTERS.contains(path) && !species.getLabels().stream().anyMatch(BANNED_LABELS::contains)) {
                            WalkBehaviour walk = species.getBehaviour().getMoving().getWalk();
                            if (walk.getCanWalk() && !walk.getAvoidsLand()) {
                                EntityDimensions hitbox = species.getHitbox();
                                float baseScale = species.getBaseScale();
                                if (!(hitbox.width() * baseScale > 1.6F) && !(hitbox.height() * baseScale > 2.2F)) {
                                    arrayList.add(path);
                                }
                            }
                        }
                    }
                }
            } catch (RuntimeException exception) {
                Civilization.LOG.warn("Could not list the Pokemon species: {}", exception.toString());
                return List.of();
            }

            if (!arrayList.isEmpty()) {
                basics = List.copyOf(arrayList);
            }

            return arrayList;
        }
    }

    static String pick(Random random, List<String> texts) {
        var otherTexts = basics();
        boolean ok = otherTexts.isEmpty() || random.nextInt(3) == 0;
        var texts2 = ok ? STARTERS : otherTexts;
        var texts3 = texts2.stream().filter(text -> !texts.contains(text)).toList();
        var texts4 = texts3.isEmpty() ? texts2 : texts3;
        return (String)texts4.get(random.nextInt(texts4.size()));
    }

    static Pokemon create(ServerLevel level, VillageData.Resident resident) {
        Pokemon pokemon;
        if (resident.pokemon != null) {
            pokemon = new Pokemon();
            pokemon.loadFromNBT(level.registryAccess(), resident.pokemon);
            PokemonProperties.Companion.parse("uncatchable=true").apply(pokemon);
        } else {
            int n = 5 + level.getRandom().nextInt(8);
            pokemon = PokemonProperties.Companion.parse(resident.species + " level=" + n + " uncatchable=true").create();
            pokemon.setFriendship(60, true);
            resident.pokemon = pokemon.saveToNBT(level.registryAccess(), new CompoundTag());
        }

        return pokemon;
    }

    static void save(ServerLevel level, VillageData.Resident resident, PokemonEntity pokemonEntity) {
        Pokemon pokemon = pokemonEntity.getPokemon();
        resident.species = pokemon.getSpecies().getResourceIdentifier().getPath();
        resident.pokemon = pokemon.saveToNBT(level.registryAccess(), new CompoundTag());
    }

    static int levelOf(PokemonEntity pokemonEntity) {
        return pokemonEntity.getPokemon().getLevel();
    }

    static int hp(PokemonEntity pokemonEntity) {
        return pokemonEntity.getPokemon().getCurrentHealth();
    }

    static int maxHp(PokemonEntity pokemonEntity) {
        return Math.max(1, pokemonEntity.getPokemon().getMaxHealth());
    }

    static boolean hurt(PokemonEntity pokemonEntity) {
        return hp(pokemonEntity) < maxHp(pokemonEntity);
    }

    static int bond(PokemonEntity pokemonEntity) {
        return pokemonEntity.getPokemon().getFriendship();
    }

    static void heal(PokemonEntity pokemonEntity) {
        pokemonEntity.getPokemon().heal();
    }

    static void rest(PokemonEntity pokemonEntity, int n) {
        Pokemon pokemon = pokemonEntity.getPokemon();
        pokemon.setCurrentHealth(Math.min(pokemon.getMaxHealth(), pokemon.getCurrentHealth() + n));
    }

    static void befriend(PokemonEntity pokemonEntity, int n) {
        pokemonEntity.getPokemon().incrementFriendship(n, true);
    }

    static int experienceFor(int n, double amount) {
        return (int)Math.max(1L, Math.round((n * n / 3.0 + 10.0) * amount));
    }

    static boolean train(PokemonEntity pokemonEntity, int n, double amount) {
        Pokemon pokemon = pokemonEntity.getPokemon();
        int level = pokemon.getLevel();
        if (level >= n) {
            befriend(pokemonEntity, 1);
            return false;
        } else {
            AddExperienceResult addExperience = pokemon.addExperience(SOURCE, experienceFor(level, amount));
            int count = Math.max(1, pokemon.getMaxHealth() / 5 * (1 + pokemonEntity.getRandom().nextInt(2)) / 2);
            pokemon.setCurrentHealth(Math.max(Math.max(1, pokemon.getMaxHealth() / 5), pokemon.getCurrentHealth() - count));
            befriend(pokemonEntity, 1);
            return addExperience.getNewLevel() > level;
        }
    }

    /**
     * Evolui o parceiro, se puder. Não usa Evolution.forceEvolve: no fim da animação ele avisa que o DONO ganhou um
     * Pokémon, e o parceiro de um morador não tem dono (getOwnerUUID() nulo), o que derrubava o servidor.
     *
     * @param done chamado quando a nova forma já foi aplicada, para salvar o morador
     * @return a espécie nova, ou null se não há evolução agora
     */
    static String evolve(PokemonEntity entity, Runnable done) {
        if (entity.isEvolving()) {
            return null;
        }

        Pokemon pokemon = entity.getPokemon();

        for (Evolution evolution : pokemon.getEvolutions()) {
            if (evolution instanceof LevelUpEvolution && evolution.test(pokemon)) {
                String result = evolution.getResult().getSpecies();
                animateEvolution(entity, evolution, done);
                if (result == null) {
                    return pokemon.getSpecies().getResourceIdentifier().getPath();
                }

                return result.contains(":") ? result.substring(result.indexOf(58) + 1).toLowerCase() : result.toLowerCase();
            }
        }

        return null;
    }

    // mesmos tempos e animações do Cobblemon (1 s, 11,2 s e 12 s), sem os avisos que exigem um jogador dono
    private static void animateEvolution(PokemonEntity entity, Evolution evolution, Runnable done) {
        entity.getEntityData().set(PokemonEntity.getEVOLUTION_STARTED(), true);
        entity.getNavigation().stop();
        entity.after(1.0F, () -> {
            animate(entity, "q.bedrock_stateful('evolution', 'evolution', 'endures_primary_animations');");
            return Unit.INSTANCE;
        });
        entity.after(11.2F, () -> {
            Pokemon pokemon = entity.getPokemon();
            evolution.applyTo(pokemon);
            for (MoveTemplate move : evolution.getLearnableMoves()) {
                if (pokemon.getMoveSet().hasSpace()) {
                    pokemon.getMoveSet().add(move.create());
                } else {
                    pokemon.getBenchedMoves().add(new BenchedMove(move, 0));
                }
            }

            done.run();
            return Unit.INSTANCE;
        });
        entity.after(12.0F, () -> {
            animate(entity, "cry");
            entity.getEntityData().set(PokemonEntity.getEVOLUTION_STARTED(), false);
            return Unit.INSTANCE;
        });
    }

    private static void animate(PokemonEntity entity, String expression) {
        new PlayPosableAnimationPacket(entity.getId(), Set.of(expression), List.of())
            .sendToPlayersAround(entity.getX(), entity.getY(), entity.getZ(), 128.0, entity.level().dimension(), player -> false);
    }
}
