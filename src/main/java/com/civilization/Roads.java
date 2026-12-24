package com.civilization;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Estradas (0.26.0, traçado refeito na 0.30.0).
 * Dentro da cidade: o prefeito traça um caminho da entrada de cada construção pronta (ver Entrances) até a entrada da
 * City Hall, aproveitando as ruas que já existem (3 de largura pros trabalhos, 1 pras casas). Os moradores sem
 * emprego e os construtores parados vão pavimentando, bloco por bloco.
 * Material pelo nível da City Hall: Nv1-2 caminho de terra (de graça), Nv3-4 cascalho, Nv5 tijolos de pedra
 * (do armazém, só o que sobra das obras); quando a City Hall sobe de nível, as estradas antigas são refeitas.
 * Entre cidades: depois das ruas, a cidade abre uma estrada que sai do Portão da Cidade (sem portão, da City Hall) em
 * direção à cidade mais perto, desviando do que estiver no caminho, até a metade; a outra cidade faz a outra metade. Sobre água faz ponte de tábuas, se houver tábuas no armazém.
 */
final class Roads {
    static final Roads INSTANCE = new Roads();
    // distância máxima pra ligar duas cidades por estrada
    static final int CITY_LINK = 400;
    // 2 = traçado pela entrada das construções (0.30.0)
    private static final int VERSION = 2;
    // tempo até tentar de novo uma rua que não achou caminho
    private static final long RETRY = 20L * 60 * 3;

    private Roads() {
    }

    // salvar ----------

    static CompoundTag save(VillageData.Village v) {
        CompoundTag t = new CompoundTag();
        t.put("queue", new LongArrayTag(v.roadQueue.stream().mapToLong(BlockPos::asLong).toArray()));
        t.put("done", new LongArrayTag(v.roadDone.stream().mapToLong(Long::longValue).toArray()));
        t.put("paved", new LongArrayTag(v.paved.stream().mapToLong(Long::longValue).toArray()));
        t.putLongArray("old", v.oldRoad.stream().mapToLong(Long::longValue).toArray());
        t.putInt("version", VERSION);
        t.putLong("root", v.roadRoot);
        t.putLong("start", v.roadStart);
        if (v.roadAt != null) {
            t.putLong("at", v.roadAt.asLong());
        }

        t.put("meets", points(v.meets));
        t.put("arrivals", points(v.arrivals));
        ListTag traced = new ListTag();
        v.traced.forEach(id -> traced.add(NbtUtils.createUUID(id)));
        t.put("traced", traced);
        t.putLongArray("marks", v.marks.stream().mapToLong(BlockPos::asLong).toArray());
        t.put("entrances", Entrances.save(v));
        t.putInt("tier", v.roadTier);
        if (v.roadTo != null) {
            t.putUUID("to", v.roadTo);
            t.putInt("step", v.roadStep);
        }

        ListTag linked = new ListTag();
        v.linked.forEach(id -> linked.add(NbtUtils.createUUID(id)));
        t.put("linked", linked);
        t.putLong("merchantAt", v.merchantAt);
        if (v.merchant != null) {
            t.putUUID("merchant", v.merchant);
        }

        if (v.merchantCart != null) {
            t.putUUID("merchantCart", v.merchantCart);
        }

        return t;
    }

    private static CompoundTag points(Map<UUID, BlockPos> map) {
        CompoundTag t = new CompoundTag();
        map.forEach((id, p) -> t.putLong(id.toString(), p.asLong()));
        return t;
    }

    private static void points(Map<UUID, BlockPos> map, CompoundTag t) {
        for (String key : t.getAllKeys()) {
            map.put(UUID.fromString(key), BlockPos.of(t.getLong(key)));
        }
    }

    static void load(VillageData.Village v, CompoundTag t) {
        for (long l : t.getLongArray("queue")) {
            v.roadQueue.add(BlockPos.of(l));
        }

        for (long l : t.getLongArray("done")) {
            v.roadDone.add(l);
        }

        for (long l : t.getLongArray("paved")) {
            v.paved.add(l);
        }

        v.roadTier = Math.max(1, t.getInt("tier"));
        if (t.hasUUID("to")) {
            v.roadTo = t.getUUID("to");
            v.roadStep = t.getInt("step");
        }

        for (long l : t.getLongArray("old")) {
            v.oldRoad.add(l);
        }

        v.roadRoot = t.getLong("root");
        v.roadStart = t.getLong("start");
        if (t.contains("at")) {
            v.roadAt = BlockPos.of(t.getLong("at"));
        }

        points(v.meets, t.getCompound("meets"));
        points(v.arrivals, t.getCompound("arrivals"));
        for (Tag l : t.getList("traced", Tag.TAG_INT_ARRAY)) {
            v.traced.add(NbtUtils.loadUUID(l));
        }

        for (long l : t.getLongArray("marks")) {
            v.marks.add(BlockPos.of(l));
        }

        Entrances.load(v, t.getList("entrances", Tag.TAG_COMPOUND));
        if (t.getInt("version") < VERSION) {
            // ruas do traçado antigo: são refeitas pela entrada e as que sobrarem voltam a ser grama no fim
            v.oldRoad.addAll(v.paved);
            v.paved.clear();
            v.roadQueue.clear();
            v.roadDone.clear();
            v.roadTo = null;
            v.roadStep = 0;
        }

        for (Tag l : t.getList("linked", Tag.TAG_INT_ARRAY)) {
            v.linked.add(NbtUtils.loadUUID(l));
        }

        v.merchantAt = t.getLong("merchantAt");
        if (t.hasUUID("merchant")) {
            v.merchant = t.getUUID("merchant");
        }

        if (t.hasUUID("merchantCart")) {
            v.merchantCart = t.getUUID("merchantCart");
        }
    }

    // planejar ----------

    @SubscribeEvent
    public void onServerTick(ServerTickEvent.Post e) {
        MinecraftServer server = e.getServer();
        if (server.getTickCount() % 40 != 13) {
            return;
        }

        VillageData data = VillageData.get(server);
        for (VillageData.Village v : new ArrayList<>(data.villages)) {
            ServerLevel level = server.getLevel(v.dimension);
            if (level != null && v.firstBuilt && level.isLoaded(v.center) && level.isPositionEntityTicking(v.center)) {
                Civilization.guard("roads", () -> {
                    if (plan(level, v)) {
                        data.setDirty();
                    }

                    if (v.roadQueue.isEmpty() && (cityStep(server, level, data, v) || v.roadTo == null && sweep(level, data, v))) {
                        data.setDirty();
                    }
                });
            }
        }
    }

    static int tierFor(VillageData.Village v) {
        int hall = Math.max(1, Levels.of(v, Levels.HALL));
        return hall >= 5 ? 3 : (hall >= 3 ? 2 : 1);
    }

    // traça a próxima rua que falta (uma por vez)
    static boolean plan(ServerLevel level, VillageData.Village v) {
        if (!v.roadQueue.isEmpty()) {
            return false;
        }

        int tier = tierFor(v);
        if (tier > v.roadTier) {
            // City Hall subiu: refaz as estradas antigas com o material novo
            v.roadTier = tier;
            for (long l : v.paved) {
                v.roadQueue.add(BlockPos.of(l));
            }

            return true;
        }

        List<Entrances.Stop> stops = Entrances.stops(level, v);
        if (stops.isEmpty()) {
            return false;
        }

        Entrances.Stop hall = stops.get(0);
        long root = hall.at().get(0).asLong();
        if (v.roadRoot != root) {
            // a entrada da City Hall mudou de lugar: liga tudo de novo
            v.roadRoot = root;
            v.roadDone.clear();
            v.roadDone.add(root);
        }

        long now = level.getGameTime();
        for (Entrances.Stop stop : stops) {
            for (BlockPos at : stop.at()) {
                long key = at.asLong();
                if (v.roadDone.contains(key) || v.roadRetry.getOrDefault(key, 0L) > now) {
                    continue;
                }

                List<BlockPos> path = new RoadFinder(level, v, stop.own(), hall.own()).find(at, hall.at(), 0);
                if (path == null) {
                    v.roadRetry.put(key, now + RETRY);
                } else {
                    v.roadDone.add(key);
                    v.roadRetry.remove(key);
                    enqueue(level, v, path, stop.house() ? 0 : 1);
                }

                return true;
            }
        }

        return false;
    }

    // construção nova na cidade: as ruas que ela cobriu saem e o que ficou desligado ganha outro caminho
    static void built(VillageData.Village v, BoxArea box) {
        v.stops = null;
        v.roadRetry.clear();
        if (v.paved.removeIf(l -> box.contains(BlockPos.of(l)))) {
            v.roadDone.clear();
        }

        v.roadQueue.removeIf(box::contains);
    }

    // chão do caminho e dos lados dele (edge = quantos blocos de cada lado; as ruas do traçado são sempre largas), sem repetir
    private static LinkedHashSet<BlockPos> cells(ServerLevel level, List<Footprints.Taken> taken, List<BlockPos> path, int edge, CityLayout.Grid grid) {
        LinkedHashSet<BlockPos> out = new LinkedHashSet<>();
        for (BlockPos n : path) {
            out.add(n.below());
            int side = grid != null && grid.onStreet(n.getX(), n.getZ()) ? Math.max(1, edge) : edge;
            if (side <= 0 || inside(taken, n.getX(), n.getZ())) {
                continue;
            }

            for (int dx = -side; dx <= side; dx++) {
                for (int dz = -side; dz <= side; dz++) {
                    int x = n.getX() + dx;
                    int z = n.getZ() + dz;
                    if (inside(taken, x, z)) {
                        continue;
                    }

                    for (int dy : new int[]{0, 1, -1}) {
                        BlockPos g = new BlockPos(x, n.getY() - 1 + dy, z);
                        if (!level.getBlockState(g).getCollisionShape(level, g).isEmpty() || !level.getFluidState(g).isEmpty()) {
                            if (level.getBlockState(g.above()).getCollisionShape(level, g.above()).isEmpty()) {
                                out.add(g);
                                break;
                            }
                        }
                    }
                }
            }
        }

        return out;
    }

    private static boolean inside(List<Footprints.Taken> taken, int x, int z) {
        for (Footprints.Taken t : taken) {
            Footprints.Rect r = t.now();
            if (x >= r.x0() && x <= r.x1() && z >= r.z0() && z <= r.z1()) {
                return true;
            }
        }

        return false;
    }

    // põe os blocos do chão do caminho na fila
    private static void enqueue(ServerLevel level, VillageData.Village v, List<BlockPos> path, int side) {
        for (BlockPos p : cells(level, Footprints.taken(level, path.get(0)), path, side, v.auto ? CityLayout.grid(level, v) : null)) {
            if (!v.paved.contains(p.asLong())) {
                v.roadQueue.add(p);
            }
        }
    }

    // desfazer o traçado antigo ----------

    // com todas as ruas novas prontas, os pedaços do traçado antigo que ninguém usa voltam a ser chão comum
    private static boolean sweep(ServerLevel level, VillageData data, VillageData.Village v) {
        if (v.oldRoad.isEmpty()) {
            return false;
        }

        int n = 0;
        for (var it = v.oldRoad.iterator(); it.hasNext() && n < 60;) {
            long l = it.next();
            BlockPos g = BlockPos.of(l);
            if (!level.isLoaded(g)) {
                level.getChunkSource().addRegionTicket(net.minecraft.server.level.TicketType.PORTAL, new net.minecraft.world.level.ChunkPos(g), 2, g);
                break;
            }

            it.remove();
            n++;
            boolean used = false;
            for (VillageData.Village o : data.villages) {
                used |= o.dimension.equals(v.dimension) && (o.paved.contains(l) || o.buildings.stream().anyMatch(b -> b.contains(g)));
            }

            if (!used) {
                restore(level, v, g);
            }
        }

        return true;
    }

    private static void restore(ServerLevel level, VillageData.Village v, BlockPos g) {
        BlockState s = level.getBlockState(g);
        if (!level.getBlockState(g.above()).getCollisionShape(level, g.above()).isEmpty()) {
            return;
        }

        if (s.is(BlockTags.PLANKS)) {
            if (level.getFluidState(g.below()).isSource()) {
                level.setBlock(g, Blocks.WATER.defaultBlockState(), 3);
            }

            return;
        }

        if (!s.is(Blocks.DIRT_PATH) && !s.is(Blocks.GRAVEL) && !s.is(Blocks.STONE_BRICKS) && !s.is(Blocks.SMOOTH_SANDSTONE) && !s.is(Blocks.PACKED_MUD)) {
            return;
        }

        // o chão mais comum em volta
        Map<Block, Integer> votes = new java.util.HashMap<>();
        for (BlockPos p : BlockPos.betweenClosed(g.offset(-3, -1, -3), g.offset(3, 1, 3))) {
            BlockState o = level.getBlockState(p);
            if (natural(o) && !o.is(Blocks.DIRT_PATH) && !v.oldRoad.contains(p.asLong()) && !v.paved.contains(p.asLong())
                && level.getBlockState(p.above()).getCollisionShape(level, p.above()).isEmpty()) {
                votes.merge(o.getBlock(), 1, Integer::sum);
            }
        }

        Block back = votes.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(Blocks.GRASS_BLOCK);
        level.setBlock(g, back.defaultBlockState(), 3);
    }

    // trabalhar ----------

    /**
     * Morador sem emprego (ou construtor parado) pavimenta a rua: vai até o próximo bloco e põe até 2 por segundo.
     * Devolve true se está cuidando da rua (o VillageManager.stay leva ele até lá pelo zoneSpot).
     */
    static boolean work(ServerLevel level, VillageData.Village v, VillageData.Resident r, Mob body, Errands.Store store) {
        if (v.roadQueue.isEmpty() || body == null) {
            return false;
        }

        BlockPos g = v.roadQueue.get(0);
        if (!level.isLoaded(g)) {
            v.roadQueue.remove(0);
            return true;
        }

        if (store != null && level.getGameTime() >= r.fetchNext && supplies(level, v, r, g, store)) {
            return true;
        }

        if (body.position().distanceToSqr(g.getX() + 0.5, g.getY() + 1, g.getZ() + 0.5) <= 20.0) {
            r.roadTicks = 0;
            int done = 0;
            while (done < 2 && !v.roadQueue.isEmpty()) {
                BlockPos p = v.roadQueue.get(0);
                if (body.position().distanceToSqr(p.getX() + 0.5, p.getY() + 1, p.getZ() + 0.5) > 20.0) {
                    break;
                }

                v.roadQueue.remove(0);
                if (pave(level, v, p, List.of(r.items), true)) {
                    done++;
                    body.getLookControl().setLookAt(p.getX() + 0.5, p.getY() + 1.0, p.getZ() + 0.5);
                    body.swing(InteractionHand.MAIN_HAND);
                }
            }

            return true;
        }

        // andando até lá; se não chega em 20 s, pula o bloco
        r.roadTicks += 20;
        if (r.roadTicks > 400) {
            r.roadTicks = 0;
            v.roadQueue.remove(0);
        }

        r.zoneSpot = g.above();
        return true;
    }

    // falta na mochila o cascalho, o tijolo de pedra ou a tábua do próximo bloco, e o armazém tem sobrando: vai buscar
    private static boolean supplies(ServerLevel level, VillageData.Village v, VillageData.Resident r, BlockPos g, Errands.Store store) {
        BlockState s = level.getBlockState(g);
        if (!s.getFluidState().isEmpty()) {
            if (r.has(i -> i.is(ItemTags.PLANKS))) {
                return false;
            }

            Item planks = spare(level, v, store.containers(), ItemTags.PLANKS, false);
            return planks != null && Errands.fetch(level, r, store, Storage.plain(planks), Math.min(32, spareCount(level, v, store.containers(), planks, false)));
        }

        for (int tier = v.roadTier; tier >= 2; tier--) {
            Item item = blockFor(tier).asItem();
            if (r.has(Storage.plain(item))) {
                return false;
            }

            int n = spareCount(level, v, store.containers(), item, false);
            if (n > 0) {
                return Errands.fetch(level, r, store, Storage.plain(item), Math.min(32, n));
            }
        }

        return false;
    }

    static boolean natural(BlockState s) {
        return s.is(Blocks.GRASS_BLOCK) || s.is(Blocks.DIRT) || s.is(Blocks.COARSE_DIRT) || s.is(Blocks.PODZOL) || s.is(Blocks.MYCELIUM)
            || s.is(Blocks.ROOTED_DIRT) || s.is(Blocks.DIRT_PATH) || s.is(Blocks.SAND) || s.is(Blocks.RED_SAND) || s.is(Blocks.GRAVEL)
            || s.is(Blocks.SNOW_BLOCK) || s.is(Blocks.MUD);
    }

    private static Block blockFor(int tier) {
        return tier >= 3 ? Blocks.STONE_BRICKS : (tier == 2 ? Blocks.GRAVEL : Blocks.DIRT_PATH);
    }

    // Pavimenta um bloco do chão. Devolve true se mudou alguma coisa
    static boolean pave(ServerLevel level, VillageData.Village v, BlockPos g, List<Container> warehouse, boolean bag) {
        if (ConstructionManager.INSTANCE.inSite(level.getServer(), v.id, g) || level.getBlockEntity(g) != null) {
            return false;
        }

        BlockState s = level.getBlockState(g);
        BlockPos up = g.above();
        BlockState above = level.getBlockState(up);
        boolean plant = above.getBlock() instanceof BushBlock || above.is(Blocks.SNOW) || above.is(BlockTags.REPLACEABLE);
        if (!above.isAir() && !plant && Marker.of(above) != Marker.ENTRANCE) {
            return false;
        }

        // não arranca plantação, mudas nem frutos
        if (plant && (above.is(BlockTags.SAPLINGS) || above.is(BlockTags.CROPS) || above.getBlock() instanceof net.minecraft.world.level.block.CropBlock
            || above.getBlock() instanceof net.minecraft.world.level.block.StemBlock || above.is(Blocks.SWEET_BERRY_BUSH))) {
            return false;
        }

        boolean water = !s.getFluidState().isEmpty() && s.getFluidState().isSource() && s.canBeReplaced();
        if (water) {
            // ponte de tábuas
            Item planks = spare(level, v, warehouse, ItemTags.PLANKS, bag);
            if (planks == null) {
                return false;
            }

            Storage.remove(warehouse, Storage.plain(planks), 1);
            level.setBlock(g, Block.byItem(planks).defaultBlockState(), 3);
            v.paved.add(g.asLong());
            effect(level, g);
            return true;
        }

        if (!natural(s)) {
            return false;
        }

        Block want = blockFor(v.roadTier);
        if (s.is(want)) {
            v.paved.add(g.asLong());
            return false;
        }

        Block placed = null;
        for (int tier = v.roadTier; tier >= 1 && placed == null; tier--) {
            Block b = blockFor(tier);
            if (b == Blocks.DIRT_PATH) {
                boolean dirty = s.is(Blocks.GRASS_BLOCK) || s.is(Blocks.DIRT) || s.is(Blocks.COARSE_DIRT) || s.is(Blocks.PODZOL)
                    || s.is(Blocks.MYCELIUM) || s.is(Blocks.ROOTED_DIRT);
                if (dirty) {
                    placed = b;
                } else if (v.auto && s.is(BlockTags.SAND)) {
                    // cidade de NPC no deserto: rua de barro
                    placed = Blocks.PACKED_MUD;
                } else if (s.is(Blocks.DIRT_PATH)) {
                    v.paved.add(g.asLong());
                    return false;
                }
            } else if (s.is(b)) {
                v.paved.add(g.asLong());
                return false;
            } else if (spareCount(level, v, warehouse, b.asItem(), bag) > 0) {
                Storage.remove(warehouse, Storage.plain(b.asItem()), 1);
                placed = b;
            }
        }

        if (placed == null) {
            return false;
        }

        if (plant) {
            level.setBlock(up, Blocks.AIR.defaultBlockState(), 3);
        }

        level.setBlock(g, placed.defaultBlockState(), 3);
        v.paved.add(g.asLong());
        effect(level, g);
        return true;
    }

    private static void effect(ServerLevel level, BlockPos g) {
        level.playSound(null, g, SoundEvents.SHOVEL_FLATTEN, SoundSource.BLOCKS, 0.6F, 1.0F);
    }

    private static int spareCount(ServerLevel level, VillageData.Village v, List<Container> warehouse, Item item, boolean bag) {
        return Storage.count(warehouse, Storage.plain(item)) - (bag ? 0 : ConstructionManager.INSTANCE.needs(level.getServer(), v).getOrDefault(item, 0));
    }

    private static Item spare(ServerLevel level, VillageData.Village v, List<Container> warehouse, net.minecraft.tags.TagKey<Item> tag, boolean bag) {
        Map<Item, Integer> needs = bag ? Map.of() : ConstructionManager.INSTANCE.needs(level.getServer(), v);
        for (Container c : warehouse) {
            for (int i = 0; i < c.getContainerSize(); i++) {
                ItemStack s = c.getItem(i);
                if (!s.isEmpty() && s.is(tag) && s.getComponentsPatch().isEmpty()
                    && Storage.count(warehouse, Storage.plain(s.getItem())) > needs.getOrDefault(s.getItem(), 0)) {
                    return s.getItem();
                }
            }
        }

        return null;
    }

    // entre cidades ----------

    // de onde sai a estrada pras outras cidades: do lado de fora do portão ou, sem portão, da entrada da City Hall
    private static BlockPos start(ServerLevel level, VillageData.Village v) {
        BlockPos gate = Entrances.gate(level, v, true);
        if (gate != null) {
            return gate;
        }

        List<Entrances.Stop> stops = Entrances.stops(level, v);
        return stops.isEmpty() ? null : stops.get(0).at().get(0);
    }

    private static BlockPos center(VillageData.Village v) {
        BlockPos gate = v.built.contains(Job.PORTEIRO.blockId) ? v.works.get(Job.PORTEIRO) : null;
        return gate != null ? gate : v.center;
    }

    // um pedaço da estrada até a cidade mais perto
    private static boolean cityStep(MinecraftServer server, ServerLevel level, VillageData data, VillageData.Village v) {
        BlockPos start = start(level, v);
        if (start == null) {
            return false;
        }

        if (v.roadStart != start.asLong()) {
            // portão novo (ou entrada em outro lugar): as estradas passam a sair dele
            v.roadStart = start.asLong();
            v.traced.clear();
            v.arrivals.clear();
            v.roadTo = null;
            v.roadPath = null;
        }

        if (v.roadTo == null) {
            VillageData.Village best = null;
            for (VillageData.Village o : data.villages) {
                if (o != v && o.dimension.equals(v.dimension) && !v.traced.contains(o.id)
                    && o.center.distSqr(v.center) <= (double)CITY_LINK * CITY_LINK
                    && (best == null || o.center.distSqr(v.center) < best.center.distSqr(v.center))) {
                    best = o;
                }
            }

            if (best == null) {
                return false;
            }

            // as duas metades se encontram no mesmo ponto
            if (best.meets.containsKey(v.id)) {
                v.meets.put(best.id, best.meets.get(v.id));
            } else if (!v.meets.containsKey(best.id)) {
                BlockPos a = center(v);
                BlockPos b = center(best);
                v.meets.put(best.id, new BlockPos((a.getX() + b.getX()) / 2, (a.getY() + b.getY()) / 2, (a.getZ() + b.getZ()) / 2));
            }

            v.roadTo = best.id;
            v.roadStep = 0;
            v.roadAt = start;
            v.roadPath = null;
            return true;
        }

        VillageData.Village o = data.byId(v.roadTo);
        BlockPos meet = v.meets.get(v.roadTo);
        if (o == null || meet == null || v.roadAt == null) {
            v.roadTo = null;
            v.roadPath = null;
            return true;
        }

        if (v.roadPath != null) {
            paveCity(server, level, v);
            return true;
        }

        double dx = meet.getX() - v.roadAt.getX();
        double dz = meet.getZ() - v.roadAt.getZ();
        double len = Math.sqrt(dx * dx + dz * dz);
        if (len <= 3 || v.roadStep > 60) {
            boolean fresh = v.linked.add(o.id);
            v.traced.add(o.id);
            v.roadTo = null;
            if (fresh && o.linked.contains(v.id)) {
                announce(server, v, o);
                announce(server, o, v);
            }

            return true;
        }

        // o próximo pedaço, de até 32 blocos; espera o terreno carregar antes de medir
        double f = Math.min(1.0, 32.0 / len);
        BlockPos to = new BlockPos((int)Math.round(v.roadAt.getX() + dx * f), 0, (int)Math.round(v.roadAt.getZ() + dz * f));
        BlockPos mid = new BlockPos((v.roadAt.getX() + to.getX()) / 2, 0, (v.roadAt.getZ() + to.getZ()) / 2);
        level.getChunkSource().addRegionTicket(net.minecraft.server.level.TicketType.PORTAL, new net.minecraft.world.level.ChunkPos(mid), 3, mid);
        if (!Cities.ready(level, mid.getX() - 34, mid.getZ() - 34, mid.getX() + 34, mid.getZ() + 34)) {
            return false;
        }

        to = to.atY(level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, to.getX(), to.getZ()));
        v.roadStep++;
        RoadFinder finder = new RoadFinder(level, v, Entrances.own(level, v, v.roadAt), null);
        List<BlockPos> path = finder.find(v.roadAt, List.of(to), len <= 32 ? 2 : 6);
        if (path == null) {
            path = finder.closest(8);
        }

        if (path == null) {
            // sem passagem (penhasco, mar aberto, base de alguém): pula esse trecho
            v.roadAt = to;
            return true;
        }

        v.roadPath = new ArrayList<>(path);
        if (!v.arrivals.containsKey(o.id) && path.size() >= 12) {
            v.arrivals.put(o.id, path.get(path.size() - 1));
        }

        return true;
    }

    // pavimenta alguns passos (3 de largura) do pedaço já traçado
    private static void paveCity(MinecraftServer server, ServerLevel level, VillageData.Village v) {
        List<Container> warehouse = VillageLife.warehouse(server, level, v);
        int n = Math.min(4, v.roadPath.size());
        List<BlockPos> part = new ArrayList<>(v.roadPath.subList(0, n));
        List<Footprints.Taken> taken = Footprints.taken(level, part.get(0));
        for (BlockPos g : cells(level, taken, part, 1, null)) {
            if (level.isLoaded(g)) {
                pave(level, v, g, warehouse, false);
            }
        }

        BlockPos last = part.get(n - 1);
        v.roadPath.subList(0, n).clear();
        if (v.roadPath.isEmpty()) {
            v.roadPath = null;
            v.roadAt = last;
        }
    }

    private static void announce(MinecraftServer server, VillageData.Village v, VillageData.Village other) {
        VillageManager.tellAll(server, v, Lang.tr("msg.road_linked", v.name, other.name), ChatFormatting.GOLD);
    }

    // cidades ligadas por estrada pronta dos dois lados
    static int connections(VillageData data, VillageData.Village v) {
        int n = 0;
        for (UUID id : v.linked) {
            VillageData.Village o = data.byId(id);
            if (o != null && o.linked.contains(v.id)) {
                n++;
            }
        }

        return n;
    }

    // um ponto da estrada até uma cidade ligada, a `dist` blocos da City Hall (onde o vendedor aparece)
    static BlockPos roadPoint(ServerLevel level, VillageData data, VillageData.Village v, int dist, Random random) {
        List<VillageData.Village> others = new ArrayList<>();
        for (UUID id : v.linked) {
            VillageData.Village o = data.byId(id);
            if (o != null) {
                others.add(o);
            }
        }

        if (others.isEmpty()) {
            return null;
        }

        VillageData.Village o = others.get(random.nextInt(others.size()));
        BlockPos arrival = v.arrivals.get(o.id);
        if (arrival != null) {
            level.getChunk(arrival.getX() >> 4, arrival.getZ() >> 4);
            return arrival;
        }

        double dx = o.center.getX() - v.center.getX();
        double dz = o.center.getZ() - v.center.getZ();
        double len = Math.max(1.0, Math.sqrt(dx * dx + dz * dz));
        int x = (int)Math.floor(v.center.getX() + dx / len * dist);
        int z = (int)Math.floor(v.center.getZ() + dz / len * dist);
        level.getChunk(x >> 4, z >> 4);
        return new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
    }
}
