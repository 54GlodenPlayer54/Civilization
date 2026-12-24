package com.civilization;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * Plantas usadas pelas cidades de NPC: as da Vila Clássica, com a madeira trocada conforme o bioma.
 * Também roda nas threads da geração do mundo, por isso não passa pela Library (que lê a pasta config).
 */
final class CityPlans {
    // bloco da construção -> arquivo da planta (os outros níveis terminam em _nvN)
    private static final Map<String, String> FILES = Map.of(
        "marco_da_vila", "prefeitura", "casa_do_construtor", "cabana_do_construtor", "house", "casa", "warehouse", "armazem",
        "pokemon_center", "centro_pokemon", "apricorn_collector", "coletor_apricorn"
    );
    // estilo -> trocas de prefixo do nome do bloco
    private static final Map<String, String[][]> STYLES = Map.of(
        "oak", new String[0][],
        "spruce", new String[][]{{"oak_", "spruce_"}, {"spruce_", "dark_oak_"}},
        "acacia", new String[][]{{"oak_", "acacia_"}, {"spruce_", "dark_oak_"}, {"deepslate_tiles", "bricks"}, {"deepslate_tile_", "brick_"},
            {"deepslate_brick_", "granite_"}, {"white_concrete", "white_terracotta"}},
        "desert", new String[][]{{"oak_planks", "smooth_sandstone"}, {"birch_planks", "smooth_sandstone"}, {"oak_", "acacia_"},
            {"spruce_", "jungle_"}, {"cobblestone", "sandstone"},
            {"mossy_cobblestone", "sandstone"}, {"andesite", "smooth_sandstone"}, {"polished_andesite", "smooth_sandstone"},
            {"chiseled_stone_bricks", "chiseled_sandstone"}, {"cracked_stone_bricks", "cut_sandstone"}, {"mossy_stone_bricks", "cut_sandstone"},
            {"mossy_stone_brick_", "sandstone_"}, {"stone_bricks", "cut_sandstone"}, {"stone_brick_", "sandstone_"},
            {"deepslate_tiles", "mud_bricks"}, {"deepslate_tile_", "mud_brick_"}, {"deepslate_bricks", "mud_bricks"}, {"deepslate_brick_", "mud_brick_"},
            {"white_concrete", "smooth_sandstone"}, {"grass_block", "sand"}, {"coarse_dirt", "packed_mud"}, {"gravel", "sandstone"},
            {"dirt_path", "packed_mud"}, {"short_grass", "dead_bush"}, {"fern", "dead_bush"}}
    );
    private static final Map<String, Blueprint> CACHE = new ConcurrentHashMap<>();
    private static volatile Object cacheFor;

    // modelos de casa (casa.nbt, casa_b.nbt...), todos com a mesma caixa, camas e entrada
    static final int HOUSES = 5;

    private CityPlans() {
    }

    static String style(String biome) {
        if (biome.contains("desert") || biome.contains("badlands")) {
            return "desert";
        } else if (biome.contains("savanna")) {
            return "acacia";
        }

        return biome.contains("taiga") || biome.contains("snowy") || biome.contains("grove") ? "spruce" : "oak";
    }

    static Block sapling(String style) {
        return switch (style) {
            case "spruce" -> Blocks.SPRUCE_SAPLING;
            case "acacia" -> Blocks.ACACIA_SAPLING;
            case "desert" -> Blocks.ACACIA_SAPLING;
            default -> Blocks.OAK_SAPLING;
        };
    }

    // começo do nome dos blocos de madeira do estilo
    static String wood(String style) {
        return switch (style) {
            case "spruce" -> "spruce";
            case "acacia" -> "acacia";
            case "desert" -> "acacia";
            default -> "oak";
        };
    }

    // tronco que combina com o estilo (o deserto usa acácia, como as casas)
    static Block log(String style) {
        return switch (style) {
            case "spruce" -> Blocks.SPRUCE_LOG;
            case "acacia" -> Blocks.ACACIA_LOG;
            case "desert" -> Blocks.ACACIA_LOG;
            default -> Blocks.OAK_LOG;
        };
    }

    // planta da construção (pelo id do bloco dela) no nível, estilo e rotação pedidos; null se não existir
    static Blueprint get(MinecraftServer server, String block, int level, String style, Rotation rotation) {
        return get(server, block, 0, level, style, rotation);
    }

    // o mesmo, escolhendo o modelo da casa (de 0 a HOUSES - 1)
    static Blueprint get(MinecraftServer server, String block, int variant, int level, String style, Rotation rotation) {
        String file = FILES.getOrDefault(block, block) + (variant > 0 && variant < HOUSES && block.equals(Levels.HOUSE) ? "_" + (char)('a' + variant) : "");
        return cached(server, "plantas/vila_classica/" + file + (level > 1 ? "_nv" + level : ""), style, rotation);
    }

    // enfeite de rua (data/civilization/decoracao), com a frente no sul
    static Blueprint decor(MinecraftServer server, String name, String style, Rotation rotation) {
        return cached(server, "decoracao/" + name, style, rotation);
    }

    private static Blueprint cached(MinecraftServer server, String file, String style, Rotation rotation) {
        Object resources = server.getResourceManager();
        if (cacheFor != resources) {
            synchronized (CityPlans.class) {
                if (cacheFor != resources) {
                    CACHE.clear();
                    cacheFor = resources;
                }
            }
        }

        String key = file + "/" + style + "/" + rotation;
        Blueprint plan = CACHE.get(key);
        if (plan == null) {
            if (rotation != Rotation.NONE) {
                Blueprint base = cached(server, file, style, Rotation.NONE);
                plan = base == null ? null : base.rotated(rotation);
            } else {
                plan = read(server, file, style);
            }

            if (plan != null) {
                CACHE.put(key, plan);
            }
        }

        return plan;
    }

    private static Blueprint read(MinecraftServer server, String file, String style) {
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(Civilization.ID, file + ".nbt");
        var resource = server.getResourceManager().getResource(id);
        if (resource.isEmpty()) {
            return null;
        }

        try (InputStream in = resource.get().open()) {
            var tag = NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap());
            String name = tag.getCompound("civilization").getString("nome");
            return restyle(Blueprint.read(name.isEmpty() ? file : name, tag, server.registryAccess()), style);
        } catch (java.io.IOException | RuntimeException e) {
            Civilization.LOG.warn("City plan {} has a problem", id, e);
            return null;
        }
    }

    private static Blueprint restyle(Blueprint plan, String style) {
        String[][] swaps = STYLES.getOrDefault(style, new String[0][]);
        if (swaps.length == 0) {
            return plan;
        }

        List<Blueprint.Piece> out = new ArrayList<>(plan.pieces().size());
        boolean dry = style.equals("desert");
        for (Blueprint.Piece p : plan.pieces()) {
            BlockState s = p.state();
            // na areia não nasce flor nem arbusto de pé no chão
            boolean gone = dry && p.pos().getY() == 2 && (s.is(BlockTags.FLOWERS) || s.is(Blocks.AZALEA) || s.is(Blocks.FLOWERING_AZALEA)
                || (s.is(Blocks.SHORT_GRASS) || s.is(Blocks.FERN)) && (p.pos().getX() * 7 + p.pos().getZ() * 3) % 4 != 0);
            out.add(new Blueprint.Piece(p.pos(), gone ? Blocks.AIR.defaultBlockState() : swap(s, swaps), p.nbt()));
        }

        return new Blueprint(plan.name(), plan.sizeX(), plan.sizeY(), plan.sizeZ(), out, plan.level());
    }

    private static BlockState swap(BlockState state, String[][] swaps) {
        ResourceLocation id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (!id.getNamespace().equals("minecraft")) {
            return state;
        }

        String path = id.getPath();
        String head = path.startsWith("stripped_") ? "stripped_" : "";
        String rest = path.substring(head.length());
        for (String[] s : swaps) {
            if (rest.startsWith(s[0])) {
                Block to = BuiltInRegistries.BLOCK.get(ResourceLocation.withDefaultNamespace(head + s[1] + rest.substring(s[0].length())));
                if (to == Blocks.AIR) {
                    return state;
                }

                BlockState out = to.defaultBlockState();
                for (Property<?> prop : state.getProperties()) {
                    out = copy(state, out, prop);
                }

                return out;
            }
        }

        return state;
    }

    private static <T extends Comparable<T>> BlockState copy(BlockState from, BlockState to, Property<T> prop) {
        return to.hasProperty(prop) ? to.setValue(prop, from.getValue(prop)) : to;
    }

    /**
     * Põe a planta pronta no mundo (só dentro de box, se houver), com terra embaixo para não ficar no ar.
     * Os marcadores viram ar. Só mexe no que está diferente, então pode ser chamado de novo para tirar
     * árvores e capim que nasceram por cima.
     */
    static void paste(WorldGenLevel level, Blueprint plan, BlockPos origin, BoundingBox box) {
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (Blueprint.Piece p : plan.pieces()) {
            at.setWithOffset(origin, p.pos());
            if (box != null && !box.isInside(at)) {
                continue;
            }

            Marker marker = Marker.of(p.state());
            if (marker == Marker.CLOUD) {
                continue;
            }

            BlockState want = marker != null ? Blocks.AIR.defaultBlockState() : p.state();
            BlockState now = level.getBlockState(at);
            if (now == want || want.isAir() && (now.isAir() || now.is(Blocks.SNOW))) {
                continue;
            }

            level.setBlock(at, want, 2 | 16);
            if (p.nbt() != null) {
                BlockEntity be = level.getBlockEntity(at);
                if (be != null) {
                    be.loadWithComponents(p.nbt(), level.registryAccess());
                }
            }
        }

        support(level, plan, origin, box);
    }

    // terra embaixo da planta inteira, até o chão, para ela não ficar no ar numa ladeira; na beirada, muro de pedra
    static void support(WorldGenLevel level, Blueprint plan, BlockPos origin, BoundingBox box) {
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        boolean dry = plan.pieces().stream().limit(plan.sizeX() * plan.sizeZ() * 2L).anyMatch(p -> p.state().is(Blocks.SAND));
        for (int x = 0; x < plan.sizeX(); x++) {
            for (int z = 0; z < plan.sizeZ(); z++) {
                boolean edge = x == 0 || z == 0 || x == plan.sizeX() - 1 || z == plan.sizeZ() - 1;
                for (int d = 1; d <= 14; d++) {
                    at.set(origin.getX() + x, origin.getY() - d, origin.getZ() + z);
                    if (box != null && !box.isInside(at) || at.getY() <= level.getMinBuildHeight()) {
                        break;
                    }

                    BlockState s = level.getBlockState(at);
                    if (!s.isAir() && !s.canBeReplaced() && !s.is(BlockTags.LEAVES) && !s.is(BlockTags.LOGS)) {
                        break;
                    }

                    level.setBlock(at, (edge ? wall(dry, at) : Blocks.DIRT).defaultBlockState(), 2 | 16);
                }
            }
        }
    }

    // bloco do muro de arrimo: pedras misturadas, ou arenito no deserto
    static Block wall(boolean dry, BlockPos at) {
        if (dry) {
            return Blocks.SANDSTONE;
        }

        int h = Math.floorMod(at.getX() * 31 + at.getY() * 17 + at.getZ() * 7 ^ at.getX() * at.getZ(), 10);
        return h < 5 ? Blocks.COBBLESTONE : (h < 7 ? Blocks.MOSSY_COBBLESTONE : (h < 9 ? Blocks.ANDESITE : Blocks.STONE));
    }
}
