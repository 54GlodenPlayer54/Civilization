package com.civilization;

import com.mojang.serialization.MapCodec;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceType;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

/**
 * A cidade de NPC na geração do mundo. Fica no lugar das vilas do Minecraft (data/minecraft/worldgen/structure_set/villages.json)
 * e é feita com as plantas do mod. Os blocos nascem com o terreno; os moradores, o líder e o clã entram quando a área termina
 * de carregar (ver Cities).
 */
final class CityStructure extends Structure {
    private static final DeferredRegister<StructureType<?>> TYPES = DeferredRegister.create(Registries.STRUCTURE_TYPE, Civilization.ID);
    private static final DeferredRegister<StructurePieceType> PIECES = DeferredRegister.create(Registries.STRUCTURE_PIECE, Civilization.ID);
    static final MapCodec<CityStructure> CODEC = simpleCodec(CityStructure::new);
    static final DeferredHolder<StructureType<?>, StructureType<CityStructure>> TYPE = TYPES.register("cidade", () -> () -> CODEC);
    static final DeferredHolder<StructurePieceType, StructurePieceType> PIECE = PIECES.register("cidade", () -> Piece::new);
    static final DeferredHolder<StructurePieceType, StructurePieceType> STREET = PIECES.register("rua", () -> Street::new);

    static void register(IEventBus bus) {
        TYPES.register(bus);
        PIECES.register(bus);
    }

    CityStructure(StructureSettings settings) {
        super(settings);
    }

    @Override
    public StructureType<?> type() {
        return TYPE.get();
    }

    // este começo de estrutura é uma cidade do mod? (as vilas geradas pelo Minecraft têm o mesmo nome e outras peças)
    static boolean ours(StructureStart start) {
        return start.getPieces().stream().anyMatch(p -> p instanceof Piece);
    }

    @Override
    protected Optional<GenerationStub> findGenerationPoint(GenerationContext c) {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) {
            return Optional.empty();
        }

        int x = c.chunkPos().getMiddleBlockX();
        int z = c.chunkPos().getMiddleBlockZ();
        int y = c.chunkGenerator().getFirstOccupiedHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, c.heightAccessor(), c.randomState());
        // confere o bioma antes de medir o terreno inteiro
        Holder<Biome> biome = c.biomeSource().getNoiseBiome(QuartPos.fromBlock(x), QuartPos.fromBlock(y), QuartPos.fromBlock(z), c.randomState().sampler());
        if (!c.validBiome().test(biome)) {
            return Optional.empty();
        }

        String style = CityPlans.style(biome.unwrapKey().map(k -> k.location().getPath()).orElse(""));
        RandomSource random = RandomSource.create(c.random().nextLong());
        BlockPos center = new BlockPos(x, y, z);
        List<CityLayout.Placed> placed = CityLayout.plan(server, center, new Terrain(c), random, CityLayout.starting(random, 6 + random.nextInt(3)), 36);
        // encosta de morro: melhor não ter cidade aqui do que ter uma em degraus
        if (!Cities.enough(placed, true) || CityLayout.uneven(placed) > 4.5) {
            return Optional.empty();
        }

        return Optional.of(new GenerationStub(center, builder -> {
            placed.forEach(p -> builder.addPiece(new Piece(p, style)));
            streets(CityLayout.grid(server, placed.get(0)), placed, new Terrain(c)).forEach(builder::addPiece);
        }));
    }

    // pedaços das ruas, na altura do terreno: servem só pro chão em volta delas já nascer nivelado (quem faz a rua é o CityStreets)
    private static List<Street> streets(CityLayout.Grid grid, List<CityLayout.Placed> placed, Terrain terrain) {
        List<Street> out = new ArrayList<>();
        for (CityStreets.Arm arm : CityStreets.arms(grid, placed)) {
            int last = grid.y();
            for (int i = arm.from(); i <= arm.to(); i += 6) {
                int j = Math.min(arm.to(), i + 5);
                BlockPos a = arm.at(grid, i, -CityStreets.HALF);
                BlockPos b = arm.at(grid, j, CityStreets.HALF);
                BlockPos mid = arm.at(grid, (i + j) / 2, 0);
                int h = terrain.height(mid.getX(), mid.getZ());
                if (h == Terrain.WATER || Math.abs(h - last) > 12) {
                    continue;
                }

                last += Math.max(-3, Math.min(3, h - last));
                BoundingBox box = new BoundingBox(Math.min(a.getX(), b.getX()), last + 1, Math.min(a.getZ(), b.getZ()), Math.max(a.getX(), b.getX()), last + 6,
                    Math.max(a.getZ(), b.getZ()));
                if (placed.stream().noneMatch(p -> p.overlaps(box.minX(), box.minZ(), box.getXSpan(), box.getZSpan(), 0))) {
                    out.add(new Street(box));
                }
            }
        }

        return out;
    }

    // alturas do terreno que ainda vai ser gerado, medidas de 4 em 4 blocos
    private static final class Terrain implements CityLayout.Ground {
        private static final int WATER = Integer.MIN_VALUE;
        // de onde a procura pela superfície começa a descer
        private static final int TOP = 256;
        private final GenerationContext c;
        private final Map<Long, Integer> heights = new HashMap<>();
        // densidade do terreno, ou null se o mundo não usa o gerador normal (superplano, por exemplo)
        private final DensityFunction density;
        private final DensityFunction rough;

        Terrain(GenerationContext c) {
            this.c = c;
            if (c.chunkGenerator() instanceof NoiseBasedChunkGenerator noise && noise.generatorSettings().value().noiseSettings().getCellWidth() == 4
                && noise.generatorSettings().value().noiseSettings().getCellHeight() == 8) {
                DensityFunction.Visitor flat = Column::wrap;
                this.density = c.randomState().router().finalDensity().mapAll(flat);
                this.rough = c.randomState().router().initialDensityWithoutJaggedness().mapAll(flat);
            } else {
                this.density = null;
                this.rough = null;
            }
        }

        private int height(int x, int z) {
            return this.heights.computeIfAbsent(ChunkPos.asLong(x >> 2, z >> 2), k -> {
                int h = this.density == null ? this.exact(x, z) : this.quick(x >> 2 << 2, z >> 2 << 2);
                // superfície no nível do mar ou abaixo = água ou margem
                return h < this.c.chunkGenerator().getSeaLevel() ? WATER : h;
            });
        }

        private int exact(int x, int z) {
            return this.c.chunkGenerator().getFirstOccupiedHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, this.c.heightAccessor(), this.c.randomState());
        }

        /**
         * O jeito normal monta um gerador inteiro pra cada coluna (uns 2 ms) e uma cidade precisa de mais de mil. Aqui a
         * densidade do terreno é lida direto nos pontos em que o jogo a calcula (de 4 em 4 blocos, e de 8 em 8 na altura) e
         * a altura sai da mesma média que ele faz entre dois pontos. A conta simplificada, sem o ruído 3D, diz de onde
         * começar a descer.
         */
        private int quick(int x, int z) {
            int bottom = this.c.chunkGenerator().getSeaLevel() - 16;
            int y = TOP;
            while (y > bottom && this.rough.compute(new DensityFunction.SinglePointContext(x, y, z)) < 0.390625) {
                y -= 8;
            }

            double above = -1;
            for (y = Math.min(TOP, y + 40); y >= bottom; y -= 8) {
                double d = this.density.compute(new DensityFunction.SinglePointContext(x, y, z));
                if (d > 0) {
                    return y == TOP ? this.exact(x, z) : (int)Math.ceil(y + 8 * d / (d - above)) - 1;
                }

                above = d;
            }

            return Integer.MIN_VALUE;
        }

        @Override
        public Integer fit(int x0, int z0, int sx, int sz) {
            List<Integer> all = new ArrayList<>();
            int min = Integer.MAX_VALUE;
            int max = Integer.MIN_VALUE;
            for (int x = x0; x < x0 + sx + 3; x += 4) {
                for (int z = z0; z < z0 + sz + 3; z += 4) {
                    int h = this.height(Math.min(x, x0 + sx - 1), Math.min(z, z0 + sz - 1));
                    if (h == WATER) {
                        return null;
                    }

                    min = Math.min(min, h);
                    max = Math.max(max, h);
                    // construção maior aceita mais desnível (o terreno em volta é nivelado na geração)
                    if (max - min > 4 + Math.max(sx, sz) / 4) {
                        return null;
                    }

                    all.add(h);
                }
            }

            all.sort(Integer::compare);
            return all.get(all.size() / 2);
        }
    }

    // guarda o último valor das partes da densidade que não mudam com a altura (as que o jogo também guarda)
    static final class Column implements DensityFunction.SimpleFunction {
        private final DensityFunction of;
        private long at = Long.MIN_VALUE;
        private double value;

        private Column(DensityFunction of) {
            this.of = of;
        }

        static DensityFunction wrap(DensityFunction f) {
            ResourceLocation id;
            try {
                id = BuiltInRegistries.DENSITY_FUNCTION_TYPE.getKey(f.codec().codec());
            } catch (UnsupportedOperationException e) {
                // referência a outra função: o que importa está dentro dela, que já passou por aqui
                return f;
            }

            return id != null && (id.getPath().equals("flat_cache") || id.getPath().equals("cache_2d")) ? new Column(f) : f;
        }

        @Override
        public double compute(FunctionContext context) {
            long key = ChunkPos.asLong(context.blockX(), context.blockZ());
            if (key != this.at) {
                this.value = this.of.compute(context);
                this.at = key;
            }

            return this.value;
        }

        @Override
        public double minValue() {
            return this.of.minValue();
        }

        @Override
        public double maxValue() {
            return this.of.maxValue();
        }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() {
            return this.of.codec();
        }
    }

    // pedaço de rua: não põe nada, só marca o chão que o jogo nivela (beard_thin)
    static final class Street extends StructurePiece {
        Street(BoundingBox box) {
            super(STREET.get(), 0, box);
        }

        Street(StructurePieceSerializationContext context, CompoundTag tag) {
            super(STREET.get(), tag);
        }

        @Override
        protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
        }

        @Override
        public void postProcess(WorldGenLevel level, StructureManager manager, ChunkGenerator generator, RandomSource random, BoundingBox box, ChunkPos chunk,
            BlockPos pivot) {
        }
    }

    // uma construção da cidade
    static final class Piece extends StructurePiece {
        final CityLayout.Placed placed;
        final String style;

        Piece(CityLayout.Placed p, String style) {
            // a caixa começa logo acima do chão: é por ela que o terreno em volta é nivelado (beard_thin)
            super(PIECE.get(), 0, new BoundingBox(p.origin().getX(), p.ground() + 1, p.origin().getZ(), p.origin().getX() + p.sizeX() - 1,
                p.origin().getY() + p.sizeY() - 1, p.origin().getZ() + p.sizeZ() - 1));
            this.placed = p;
            this.style = style;
        }

        Piece(StructurePieceSerializationContext context, CompoundTag tag) {
            super(PIECE.get(), tag);
            int[] size = tag.getIntArray("size");
            this.placed = new CityLayout.Placed(tag.getString("block"), Rotation.values()[tag.getInt("turn") & 3], BlockPos.of(tag.getLong("origin")),
                size[0], size[1], size[2], tag.getInt("ground"), tag.getInt("variant"));
            this.style = tag.getString("style");
        }

        @Override
        protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
            tag.putString("block", this.placed.block());
            tag.putInt("turn", this.placed.rotation().ordinal());
            tag.putLong("origin", this.placed.origin().asLong());
            tag.putIntArray("size", new int[]{this.placed.sizeX(), this.placed.sizeY(), this.placed.sizeZ()});
            tag.putInt("ground", this.placed.ground());
            tag.putInt("variant", this.placed.variant());
            tag.putString("style", this.style);
        }

        @Override
        public void postProcess(WorldGenLevel level, StructureManager manager, ChunkGenerator generator, RandomSource random, BoundingBox box, ChunkPos chunk,
            BlockPos pivot) {
            Blueprint plan = this.placed.plan(level.getLevel().getServer(), this.style);
            if (plan != null) {
                CityPlans.paste(level, plan, this.placed.origin(), box);
            }
        }
    }
}
