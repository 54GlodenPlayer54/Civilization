package com.civilization;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup.Provider;
import net.minecraft.core.HolderLookup.RegistryLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.FlowerPotBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.material.Fluids;

record Blueprint(String name, int sizeX, int sizeY, int sizeZ, List<Blueprint.Piece> pieces, int level) {
    Blueprint(String name, int sizeX, int sizeY, int sizeZ, List<Blueprint.Piece> pieces) {
        this(name, sizeX, sizeY, sizeZ, pieces, Levels.parse(name));
    }

    Blueprint withLevel(int level) {
        return new Blueprint(this.name, this.sizeX, this.sizeY, this.sizeZ, this.pieces, Math.max(1, Math.min(Levels.MAX, level)));
    }

    static final int MAX_SIDE = 48;
    static final int MAX_VOLUME = 40000;

    boolean tooBig() {
        return this.sizeX > 48 || this.sizeY > 48 || this.sizeZ > 48 || (long)this.sizeX * this.sizeY * this.sizeZ > 40000L;
    }

    static Blueprint capture(ServerLevel level, BlockPos pos, int sizeX, int sizeY, int sizeZ, String name) {
        ArrayList arrayList = new ArrayList();

        for (int i = 0; i < sizeY; i++) {
            for (int j = 0; j < sizeZ; j++) {
                for (int k = 0; k < sizeX; k++) {
                    BlockPos spot = pos.offset(k, i, j);
                    BlockState state = level.getBlockState(spot);
                    if (!state.is(Blocks.STRUCTURE_VOID) && Marker.of(state) != Marker.CLOUD) {
                        CompoundTag tag = null;
                        BlockEntity blockEntity = level.getBlockEntity(spot);
                        if (blockEntity instanceof SignBlockEntity) {
                            tag = blockEntity.saveWithoutMetadata(level.registryAccess());
                        }

                        arrayList.add(new Blueprint.Piece(new BlockPos(k, i, j), sanitize(state), tag));
                    }
                }
            }
        }

        return new Blueprint(name, sizeX, sizeY, sizeZ, arrayList);
    }

    CompoundTag write() {
        CompoundTag tag = new CompoundTag();
        tag.putInt("DataVersion", SharedConstants.getCurrentVersion().getDataVersion().getVersion());
        ListTag list = new ListTag();
        list.add(IntTag.valueOf(this.sizeX));
        list.add(IntTag.valueOf(this.sizeY));
        list.add(IntTag.valueOf(this.sizeZ));
        tag.put("size", list);
        ArrayList<BlockState> states = new ArrayList<>();
        ListTag found = new ListTag();

        for (Blueprint.Piece piece : this.pieces) {
            int indexOf = states.indexOf(piece.state());
            if (indexOf < 0) {
                indexOf = states.size();
                states.add(piece.state());
            }

            CompoundTag data = new CompoundTag();
            ListTag otherList = new ListTag();
            otherList.add(IntTag.valueOf(piece.pos().getX()));
            otherList.add(IntTag.valueOf(piece.pos().getY()));
            otherList.add(IntTag.valueOf(piece.pos().getZ()));
            data.put("pos", otherList);
            data.putInt("state", indexOf);
            if (piece.nbt() != null) {
                data.put("nbt", piece.nbt());
            }

            found.add(data);
        }

        ListTag list2 = new ListTag();

        for (BlockState state : states) {
            list2.add(NbtUtils.writeBlockState(state));
        }

        tag.put("palette", list2);
        if (this.level > 1) {
            CompoundTag data = new CompoundTag();
            data.putInt("nivel", this.level);
            tag.put("civilization", data);
        }

        tag.put("blocks", found);
        tag.put("entities", new ListTag());
        return tag;
    }

    // planta salva antes da 0.46.0, sem a frente do bloco da construção (ver FacingBlock)
    static boolean faceless(CompoundTag tag) {
        for (net.minecraft.nbt.Tag t : tag.getList("palette", 10)) {
            CompoundTag state = (CompoundTag)t;
            net.minecraft.resources.ResourceLocation id = net.minecraft.resources.ResourceLocation.tryParse(state.getString("Name"));
            if (id != null && net.minecraft.core.registries.BuiltInRegistries.BLOCK.get(id) instanceof FacingBlock && !state.getCompound("Properties").contains("facing")) {
                return true;
            }
        }

        return false;
    }

    static Blueprint read(String name, CompoundTag tag, Provider registries) {
        ListTag list = tag.getList("size", 3);
        ListTag found = tag.getList("palette", 10);
        ArrayList arrayList = new ArrayList();
        RegistryLookup lookupOrThrow = registries.lookupOrThrow(Registries.BLOCK);

        for (int i = 0; i < found.size(); i++) {
            arrayList.add(NbtUtils.readBlockState(lookupOrThrow, found.getCompound(i)));
        }

        // plantas de antes da 0.46.0 nao guardam a frente dos blocos de construção (ver FacingBlock)
        java.util.Set<BlockState> old = new java.util.HashSet<>();
        for (int k = 0; k < found.size(); k++) {
            BlockState st = (BlockState)arrayList.get(k);
            if (st.getBlock() instanceof FacingBlock && !found.getCompound(k).getCompound("Properties").contains("facing")) {
                old.add(st);
            }
        }

        ArrayList<Blueprint.Piece> pieces = new ArrayList<>();
        ListTag otherList = tag.getList("blocks", 10);

        for (int i = 0; i < otherList.size(); i++) {
            CompoundTag compound = otherList.getCompound(i);
            ListTag list2 = compound.getList("pos", 3);
            int state = compound.getInt("state");
            if (state >= 0 && state < arrayList.size() && !((BlockState)arrayList.get(state)).is(Blocks.STRUCTURE_VOID)) {
                pieces.add(
                    new Blueprint.Piece(
                        new BlockPos(list2.getInt(0), list2.getInt(1), list2.getInt(2)),
                        sanitize((BlockState)arrayList.get(state)),
                        compound.contains("nbt") ? compound.getCompound("nbt") : null
                    )
                );
            }
        }

        if (!old.isEmpty()) {
            java.util.Map<BlockPos, BlockState> at = new java.util.HashMap<>();
            pieces.forEach(p -> at.put(p.pos(), p.state()));
            pieces.replaceAll(p -> old.contains(p.state())
                ? new Blueprint.Piece(p.pos(), p.state().setValue(FacingBlock.FACING, FacingBlock.best(p.state().getValue(FacingBlock.FACING), dir -> {
                    BlockState side = at.get(p.pos().relative(dir));
                    BlockState over = at.get(p.pos().relative(dir).above());
                    return side != null && side.canOcclude() && over != null && over.canOcclude();
                }, dir -> {
                    BlockState side = at.get(p.pos().relative(dir));
                    return side == null || side.isAir();
                })), p.nbt())
                : p);
        }

        int nivel = tag.getCompound("civilization").getInt("nivel");
        return new Blueprint(name, list.getInt(0), list.getInt(1), list.getInt(2), pieces, nivel > 0 ? Math.min(Levels.MAX, nivel) : Levels.parse(name));
    }

    int ground() {
        int[] numbers = new int[this.sizeY];

        for (Blueprint.Piece piece : this.pieces) {
            BlockState state = piece.state();
            if (state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT) || state.is(Blocks.DIRT_PATH) || state.is(Blocks.COARSE_DIRT) || state.is(Blocks.PODZOL)) {
                numbers[piece.pos().getY()]++;
            }
        }

        int n = -1;

        for (int i = 0; i < this.sizeY; i++) {
            if (numbers[i] * 5 >= this.sizeX * this.sizeZ * 2) {
                n = i;
            } else if (n >= 0) {
                break;
            }
        }

        return n <= this.sizeY / 2 ? n : -1;
    }

    Blueprint rotated(Rotation rotation) {
        if (rotation == Rotation.NONE) {
            return this;
        } else {
            boolean ok = rotation != Rotation.CLOCKWISE_180;
            ArrayList arrayList = new ArrayList(this.pieces.size());

            for (Blueprint.Piece piece : this.pieces) {
                int n = piece.pos().getX();
                int count = piece.pos().getY();
                int index = piece.pos().getZ();

                BlockPos pos = switch (rotation) {
                    case CLOCKWISE_90 -> new BlockPos(this.sizeZ - 1 - index, count, n);
                    case CLOCKWISE_180 -> new BlockPos(this.sizeX - 1 - n, count, this.sizeZ - 1 - index);
                    case COUNTERCLOCKWISE_90 -> new BlockPos(index, count, this.sizeX - 1 - n);
                    default -> piece.pos();
                };
                arrayList.add(new Blueprint.Piece(pos, piece.state().rotate(rotation), piece.nbt()));
            }

            return new Blueprint(this.name, ok ? this.sizeZ : this.sizeX, this.sizeY, ok ? this.sizeX : this.sizeZ, arrayList, this.level);
        }
    }

    int[] fillCounts() {
        int[] numbers = new int[Fill.values().length];

        for (Blueprint.Piece piece : this.pieces) {
            Fill fill = Fill.of(piece.state());
            if (fill != null) {
                numbers[fill.ordinal()]++;
            }
        }

        return numbers;
    }

    Blueprint filled(Map<Fill, Block> blockByKey) {
        if (blockByKey.isEmpty()) {
            return this;
        } else {
            ArrayList arrayList = new ArrayList(this.pieces.size());

            for (Blueprint.Piece piece : this.pieces) {
                Fill fill = Fill.of(piece.state());
                Block block = fill == null ? null : (Block)blockByKey.get(fill);
                arrayList.add(block == null ? piece : new Blueprint.Piece(piece.pos(), Fill.stateFor(block), null));
            }

            return new Blueprint(this.name, this.sizeX, this.sizeY, this.sizeZ, arrayList, this.level);
        }
    }

    static boolean isSecondHalf(BlockState state) {
        return state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF) && state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER
            || state.hasProperty(BlockStateProperties.BED_PART) && state.getValue(BlockStateProperties.BED_PART) == BedPart.HEAD
            || part(state, "top");
    }

    // blocos de duas partes de mods com a propriedade "part" (ex.: PC do Cobblemon: part=bottom/top)
    static boolean part(BlockState state, String value) {
        for (net.minecraft.world.level.block.state.properties.Property<?> prop : state.getProperties()) {
            if (prop.getName().equals("part")) {
                return value.equals(valueName(state, prop));
            }
        }
        return false;
    }

    private static <T extends Comparable<T>> String valueName(BlockState state, net.minecraft.world.level.block.state.properties.Property<T> prop) {
        return prop.getName(state.getValue(prop));
    }

    static BlockState sanitize(BlockState state) {
        Block block = state.getBlock();
        if (block instanceof CropBlock cropBlock) {
            return cropBlock.getStateForAge(0);
        } else if (block != Blocks.WATER_CAULDRON && block != Blocks.LAVA_CAULDRON && block != Blocks.POWDER_SNOW_CAULDRON) {
            for (IntegerProperty integerProperty : List.of(
                BlockStateProperties.LEVEL_COMPOSTER, BlockStateProperties.RESPAWN_ANCHOR_CHARGES, BlockStateProperties.LEVEL_HONEY
            )) {
                if (state.hasProperty(integerProperty)) {
                    state = state.setValue(integerProperty, 0);
                }
            }

            return state;
        } else {
            return Blocks.CAULDRON.defaultBlockState();
        }
    }

    static boolean isForbidden(BlockState state) {
        Block block = state.getBlock();
        return block.defaultDestroyTime() < 0.0F && !state.isAir() && state.getFluidState().isEmpty()
            || block == Blocks.SPAWNER
            || block == Blocks.TRIAL_SPAWNER
            || block == Blocks.VAULT
            || block == Blocks.BUDDING_AMETHYST
            || block == Blocks.FIRE
            || block == Blocks.SOUL_FIRE
            || !state.getFluidState().isEmpty() && !state.getFluidState().isSource() && block.asItem() == Items.AIR;
    }

    static ItemStack cost(BlockState state) {
        if (!state.isAir() && !isSecondHalf(state)) {
            Block block = state.getBlock();
            if (block == Blocks.LAVA) {
                return new ItemStack(Items.LAVA_BUCKET);
            } else if (block != Blocks.FARMLAND && block != Blocks.DIRT_PATH && block != Blocks.GRASS_BLOCK) {
                if (block instanceof FlowerPotBlock) {
                    return new ItemStack(Items.FLOWER_POT);
                } else {
                    Item item = block.asItem();
                    if (item == Items.AIR) {
                        return ItemStack.EMPTY;
                    } else {
                        int n = 1;
                        if (state.hasProperty(BlockStateProperties.SLAB_TYPE) && state.getValue(BlockStateProperties.SLAB_TYPE) == SlabType.DOUBLE) {
                            n = 2;
                        }

                        for (IntegerProperty integerProperty : List.of(
                            BlockStateProperties.CANDLES, BlockStateProperties.PICKLES, BlockStateProperties.EGGS, BlockStateProperties.LAYERS
                        )) {
                            if (state.hasProperty(integerProperty)) {
                                n = state.getValue(integerProperty);
                            }
                        }

                        return new ItemStack(item, n);
                    }
                }
            } else {
                return new ItemStack(Items.DIRT);
            }
        } else {
            return ItemStack.EMPTY;
        }
    }

    static boolean isWater(BlockState state) {
        return state.getFluidState().is(Fluids.WATER);
    }

    record Piece(BlockPos pos, BlockState state, CompoundTag nbt) {
    }
}
