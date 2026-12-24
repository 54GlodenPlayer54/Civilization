package com.civilization;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.ToIntFunction;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ArmorMaterials;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.TieredItem;
import net.minecraft.world.item.Tiers;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

/**
 * Idas a pé (0.42.0). Nenhum item passa de um morador para outro, nem entre um morador e o armazém, à distância:
 * quem produz anda até o armazém pra guardar e quem precisa anda até lá pra buscar.
 * Sem armazém pronto, o ponto de entrega é o baú da obra.
 * Cada morador tem no máximo uma ida por vez (Resident.errand); quem anda é o VillageManager.stay.
 */
final class Errands {
    enum Kind {
        // armazém (ou o baú da obra, sem armazém): guarda o que sobra e pega tudo o que precisa
        STORE,
        // baú da obra em que o construtor trabalha
        SITE,
        // baú de uma obra pronta: leva o que sobrou pro armazém
        LEFTOVERS,
        // leva comida pra um viajante (cidades de NPC)
        GUEST
    }

    // uma peça de trabalho do ferreiro, artesão, taverneiro ou feirante: o que gasta e o que sai
    record Order(List<ItemStack> in, List<ItemStack> out) {
    }

    // onde a vila guarda as coisas
    record Store(BlockPos pos, BoxArea box, List<Container> containers) {
        boolean near(Mob mob) {
            BlockPos at = mob.blockPosition();
            return beside(at, this.pos)
                || this.box != null && at.getX() >= this.box.min().getX() && at.getX() <= this.box.max().getX()
                    && at.getY() >= this.box.min().getY() && at.getY() <= this.box.max().getY()
                    && at.getZ() >= this.box.min().getZ() && at.getZ() <= this.box.max().getZ();
        }
    }

    // levas de trabalho buscadas de uma vez
    private static final int ORDERS = 4;
    // comida que cada um carrega
    static final int FOOD = 8;
    private static final int GIVE_UP = 20 * 90;
    private static final int LONG = 20 * 300;

    private Errands() {
    }

    static boolean active(VillageData.Resident res) {
        return res.errand != null;
    }

    static boolean beside(BlockPos a, BlockPos b) {
        int dx = a.getX() - b.getX(), dz = a.getZ() - b.getZ();
        return dx * dx + dz * dz <= 12 && Math.abs(a.getY() - b.getY()) <= 3;
    }

    // O armazém pronto ou, sem ele, o baú de uma obra. null = não há onde guardar nem buscar
    static Store store(MinecraftServer server, ServerLevel level, VillageData.Village village) {
        List<Container> depot = VillageLife.warehouse(server, level, village);
        if (!depot.isEmpty()) {
            return new Store(village.warehouse, village.warehouseBox, depot);
        }

        BlockPos chest = ConstructionManager.INSTANCE.anyChest(level, village);
        return chest != null && level.getBlockEntity(chest) instanceof Container c ? new Store(chest, null, List.of(c)) : null;
    }

    static void cancel(VillageData.Resident res) {
        res.errand = null;
        res.errandSpot = null;
        res.errandKind = null;
        res.errandNeed = null;
        res.errandTicks = 0;
    }

    static void go(VillageData.Resident res, Kind kind, BlockPos to) {
        res.errand = to.immutable();
        res.errandKind = kind;
        res.errandSpot = null;
        res.errandTicks = 0;
    }

    /**
     * Pede para o morador ir buscar `n` itens no armazém. Devolve true se ele vai (ou já está indo).
     * false = o armazém não tem, ou ele acabou de voltar de lá sem conseguir.
     */
    static boolean fetch(ServerLevel level, VillageData.Resident res, Store store, Predicate<ItemStack> need, int n) {
        if (res.errand != null) {
            return true;
        }

        if (store == null || level.getGameTime() < res.fetchNext || !Storage.space(res.items) || Storage.count(store.containers(), need) == 0) {
            return false;
        }

        go(res, Kind.STORE, store.pos());
        res.errandNeed = need;
        res.errandCount = n;
        return true;
    }

    private static boolean allowed(ServerLevel level, VillageData.Village village, VillageData.Resident res, Mob mob, boolean dark) {
        return mob != null && mob.isAlive() && !Prison.jailed(village, res) && !Psycho.busy(res) && !Romance.busy(res) && !Life.busy(res)
            && !res.scared && !res.wounded && res.guardTarget == null && res.escortOf == null && !res.retreat
            && !Invasions.INSTANCE.active(village) && !Sleep.bedtime(level, village, res)
            && !(dark && res.home != null && res.job != Job.GUARDA && res.job != Job.CURANDEIRO);
    }

    // Uma vez por segundo. Devolve true se o morador está numa ida (e então não trabalha)
    static boolean second(
        MinecraftServer server, VillageData data, ServerLevel level, VillageData.Village village, int index, VillageData.Resident res, Mob mob,
        Store store, boolean dark
    ) {
        if (!allowed(level, village, res, mob, dark)) {
            cancel(res);
            return false;
        }

        if (Life.talking(res)) {
            return res.errand != null;
        }

        if (res.errand == null) {
            start(server, level, village, index, res, mob, store);
            if (res.errand == null) {
                return false;
            }
        }

        // o lugar pode ter sumido no caminho (armazém mudado, obra pronta)
        boolean gone = !level.isLoaded(res.errand)
            || res.errandKind == Kind.STORE && (store == null || !store.pos().equals(res.errand))
            || (res.errandKind == Kind.SITE || res.errandKind == Kind.LEFTOVERS) && !(level.getBlockEntity(res.errand) instanceof Container);
        if (gone) {
            cancel(res);
            return false;
        }

        boolean there = res.errandKind == Kind.STORE ? store.near(mob) : beside(mob.blockPosition(), res.errand);
        if (!there) {
            if (res.errandSpot == null) {
                res.errandSpot = spot(level, res.errand, mob);
            }

            res.errandTicks += 20;
            if (res.errandTicks > (Walking.walking(mob) ? GIVE_UP * 3 : GIVE_UP)) {
                // caminho impossível: desiste e tenta mais tarde
                Walking.stop(mob);
                cancel(res);
                res.fetchNext = level.getGameTime() + LONG;
                res.storeNext = level.getGameTime() + LONG;
                res.foodNext = level.getGameTime() + LONG;
                return false;
            }

            return true;
        }

        if (Life.still(res)) {
            return true;
        }

        Walking.stop(mob);
        mob.getLookControl().setLookAt(res.errand.getX() + 0.5, res.errand.getY() + 0.5, res.errand.getZ() + 0.5);
        mob.swing(InteractionHand.MAIN_HAND);
        level.playSound(null, res.errand, SoundEvents.BARREL_OPEN, SoundSource.BLOCKS, 0.4F, 1.1F);
        switch (res.errandKind) {
            case STORE -> atStore(server, level, village, index, res, store);
            case SITE -> atSite(server, level, village, index, res);
            case LEFTOVERS -> atLeftovers(level, village, res);
            case GUEST -> Travelers.feed(level, village, res, mob);
        }

        cancel(res);
        data.setDirty();
        return true;
    }

    // um lugar em pé ao lado do armazém ou baú
    private static BlockPos spot(ServerLevel level, BlockPos at, Mob mob) {
        Pathfinder.Terrain terrain = Walking.terrain(level, null);
        BlockPos best = null;
        double score = Double.MAX_VALUE;
        for (int dy = -2; dy <= 2; dy++) {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    if (dx == 0 && dz == 0 || dx * dx + dz * dz > 12 || !Pathfinder.standable(terrain, at.getX() + dx, at.getY() + dy, at.getZ() + dz)) {
                        continue;
                    }

                    BlockPos p = at.offset(dx, dy, dz);
                    double s = dx * dx + dz * dz + 4 * Math.abs(dy) + Math.sqrt(mob.blockPosition().distSqr(p)) * 0.05;
                    if (s < score) {
                        score = s;
                        best = p;
                    }
                }
            }
        }

        return best;
    }

    // por que ir

    private static void start(MinecraftServer server, ServerLevel level, VillageData.Village village, int index, VillageData.Resident res, Mob mob, Store store) {
        long now = level.getGameTime();
        boolean crew = ConstructionManager.INSTANCE.busy(server, village, index);
        Zones zones = ZoneWork.zonesFor(village, res.job);
        // o fazendeiro planta antes de qualquer entrega
        boolean planting = !crew && res.job == Job.FAZENDEIRO && zones != null && res.hunger > 0 && res.has(s -> s.is(res.job.tool))
            && ZoneWork.planting(level, village, res, zones, store);

        // 1) fome: busca comida no armazém
        if (store != null && res.hunger <= (planting ? 6 : 14) && now >= res.foodNext && !res.has(s -> edible(res, s))
            && Storage.count(store.containers(), s -> VillageLife.nutrition(s) > 0) > 0) {
            go(res, Kind.STORE, store.pos());
            return;
        }

        if (Places.resting(res)) {
            return;
        }

        // 2) ferramenta ou armadura que está no armazém
        boolean noTool = res.job.tool != null && !res.has(s -> s.is(res.job.tool));
        if (store != null && !res.child() && now >= res.fetchNext && (noTool || !planting && !crew) && gear(village, index, res, store.containers(), false)) {
            go(res, Kind.STORE, store.pos());
            return;
        }

        // 3) obra: ferramentas e materiais, primeiro no baú dela e depois no armazém
        if (crew) {
            if (now >= res.fetchNext) {
                BlockPos chest = ConstructionManager.INSTANCE.chestOf(server, village, index);
                if (chest != null && level.getBlockEntity(chest) instanceof Container c
                    && ConstructionManager.INSTANCE.shop(level, village, index, List.of(c), false)) {
                    go(res, Kind.SITE, chest);
                    return;
                }

                if (store != null && !store.pos().equals(chest) && ConstructionManager.INSTANCE.shop(level, village, index, store.containers(), false)) {
                    go(res, Kind.STORE, store.pos());
                    return;
                }
            }
        }

        if (planting) {
            if (Storage.freeSlots(res.items) > 0) {
                return;
            }
        } else if (!crew && !res.child() && (res.job == Job.NONE || village.isBuilder(index)) && !village.leftChests.isEmpty() && Storage.freeSlots(res.items) >= 8
            && village.warehouse != null && store != null && store.pos().equals(village.warehouse)) {
            // 4) sobras de uma obra pronta
            village.leftChests.removeIf(p -> level.isLoaded(p) && !level.getBlockState(p).is(Blocks.CHEST));
            for (BlockPos p : village.leftChests) {
                if (level.isLoaded(p) && village.residents.stream().noneMatch(r -> p.equals(r.errand))) {
                    go(res, Kind.LEFTOVERS, p);
                    return;
                }
            }
        }

        // 5) entregar o que produziu
        if (store == null || now < res.storeNext || !res.orders.isEmpty()) {
            return;
        }

        int extra = 0;
        for (int n : surplus(server, village, index, res)) {
            extra += n;
        }

        if (extra == 0) {
            res.surplusSince = 0L;
            return;
        }

        if (res.surplusSince == 0L || res.surplusSince > now) {
            res.surplusSince = now;
        }

        boolean full = Storage.freeSlots(res.items) < 4;
        boolean idle = crew ? ConstructionManager.INSTANCE.idle(server, village, index)
            : zones == null || ZoneWork.idle(level, village, res, zones);
        boolean lots = !crew && extra >= (res.job == Job.MINERADOR ? 192 : 128);
        if (full || lots || idle && (crafter(res.job) || extra >= 16 || now - res.surplusSince > 1200L) || !crew && now - res.surplusSince > LONG) {
            go(res, Kind.STORE, store.pos());
        }
    }

    static boolean crafter(Job job) {
        return job == Job.FERREIRO || job == Job.ARTESAO || job == Job.TAVERNA || job == Job.MERCADO;
    }

    // o que guardar

    // quanto de cada espaço da mochila deve ir pro armazém
    static int[] surplus(MinecraftServer server, VillageData.Village village, int index, VillageData.Resident res) {
        if (!res.orders.isEmpty()) {
            return new int[36];
        }

        Predicate<ItemStack> site = ConstructionManager.INSTANCE.material(server, village, index);
        Item ref = Reference.of(village, res.job);
        boolean roads = res.job == Job.NONE && !village.roadQueue.isEmpty();
        ToIntFunction<ItemStack> keep = s -> {
            if (site.test(s)) {
                return Integer.MAX_VALUE;
            }

            boolean plain = s.getComponentsPatch().isEmpty();
            return switch (res.job) {
                // a semente e a muda do próprio trabalho ficam com ele
                case FAZENDEIRO -> s.is(Items.BONE_MEAL) ? 64 : Compost.carries(village, res, s) ? 64 : plain && (ref != null ? s.is(ref) : Reference.seed(s)) ? VillageLife.nutrition(s) > 0 ? 64 : 128 : 0;
                case LENHADOR -> s.is(Items.BONE_MEAL) ? 16 : plain && (ref != null ? s.is(ref) : Reference.sapling(s)) ? 32 : 0;
                case APRICORN -> plain && (ref != null ? s.is(ref) : Reference.apricornSapling(s)) ? 16 : 0;
                case MINERADOR -> plain && (s.is(Items.COBBLESTONE) || s.is(Items.COBBLED_DEEPSLATE) || s.is(Items.COBBLESTONE_STAIRS)) ? 64 : 0;
                case NONE -> roads && plain && (s.is(Items.GRAVEL) || s.is(Items.STONE_BRICKS) || s.is(ItemTags.PLANKS)) ? 32 : 0;
                default -> 0;
            };
        };
        return Storage.surplus(res, keep, FOOD, res.job != Job.FERREIRO);
    }

    // comida da própria mochila: não come a semente que vai plantar nem o que é do trabalho, a não ser com muita fome
    static boolean edible(VillageData.Resident res, ItemStack s) {
        if (VillageLife.nutrition(s) <= 0) {
            return false;
        }

        if (res.orders.stream().anyMatch(o -> o.in().stream().anyMatch(i -> i.is(s.getItem())))) {
            return false;
        }

        return res.job != Job.FAZENDEIRO || res.hunger <= 4 || !Reference.seed(s) || Storage.count(res.items, x -> x.is(s.getItem())) > 32;
    }

    // tira uma comida do armazém: primeiro o que não serve de semente; semente só o que passa de 16, a não ser com muita fome
    static ItemStack food(List<Container> store, boolean starving) {
        ItemStack best = Storage.takeOne(store, s -> VillageLife.nutrition(s) > 1 && !Reference.seed(s));
        if (best.isEmpty()) {
            best = Storage.takeOne(store, s -> VillageLife.nutrition(s) > 0 && !Reference.seed(s));
        }

        if (best.isEmpty()) {
            best = Storage.takeOne(store, s -> VillageLife.nutrition(s) > 0 && (starving || Storage.count(store, x -> x.is(s.getItem())) > 16));
        }

        return best;
    }

    // no destino

    private static void atStore(MinecraftServer server, ServerLevel level, VillageData.Village village, int index, VillageData.Resident res, Store store) {
        long now = level.getGameTime();
        List<Container> depot = store.containers();
        int[] extra = surplus(server, village, index, res);
        boolean left = false;
        for (int i = 0; i < extra.length; i++) {
            if (extra[i] > 0) {
                ItemStack out = res.items.removeItem(i, extra[i]);
                Storage.insert(depot, out);
                if (!out.isEmpty()) {
                    Storage.insert(res.items, out);
                    left = true;
                }
            }
        }

        res.surplusSince = 0L;
        // armazém cheio: só tenta de novo daqui a um minuto
        res.storeNext = left ? now + 1200L : now;

        if (!res.child()) {
            gear(village, index, res, depot, true);
        }

        if (res.errandNeed != null) {
            move(res, depot, res.errandNeed, res.errandCount);
        }

        ConstructionManager.INSTANCE.shop(level, village, index, depot, true);
        if (crafter(res.job) && res.orders.isEmpty() && !ConstructionManager.INSTANCE.busy(server, village, index)
            && !VillageManager.waiting(server, village, Registry.WORK_BLOCKS.get(res.job).get())) {
            List<Order> orders = plan(server, level, village, res, depot, ORDERS, () -> {
            }, true);
            take(res, depot, orders);
        }

        // enche a mochila de comida
        int pack = Storage.count(res.items, s -> edible(res, s));
        boolean hungry = res.hunger <= 14;
        while (pack < FOOD && (hungry || pack < FOOD / 2) && Storage.space(res.items)) {
            ItemStack bite = food(depot, res.hunger <= 4);
            if (bite.isEmpty()) {
                break;
            }

            Storage.insert(res.items, bite);
            pack++;
        }

        res.foodNext = pack == 0 ? now + 600L : 0L;
        if (res.errandNeed != null || ConstructionManager.INSTANCE.busy(server, village, index)) {
            res.fetchNext = now + 200L;
        }

        res.items.setChanged();
    }

    private static void atSite(MinecraftServer server, ServerLevel level, VillageData.Village village, int index, VillageData.Resident res) {
        if (level.getBlockEntity(res.errand) instanceof Container chest && !ConstructionManager.INSTANCE.shop(level, village, index, List.of(chest), true)) {
            res.fetchNext = level.getGameTime() + 200L;
        }
    }

    private static void atLeftovers(ServerLevel level, VillageData.Village village, VillageData.Resident res) {
        BlockPos pos = res.errand;
        if (!(level.getBlockEntity(pos) instanceof Container chest)) {
            return;
        }

        for (int i = 0; i < chest.getContainerSize() && Storage.freeSlots(res.items) > 2; i++) {
            ItemStack s = chest.removeItemNoUpdate(i);
            Storage.insert(res.items, s);
            if (!s.isEmpty()) {
                chest.setItem(i, s);
            }
        }

        chest.setChanged();
        // leva logo, sem esperar juntar mais
        res.surplusSince = 1L;
        res.storeNext = 0L;
        if (chest.isEmpty()) {
            village.leftChests.remove(pos);
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
            level.levelEvent(2001, pos, Block.getId(Blocks.CHEST.defaultBlockState()));
        }
    }

    // passa até n itens do armazém pra mochila
    private static void move(VillageData.Resident res, List<Container> from, Predicate<ItemStack> need, int n) {
        while (n-- > 0) {
            ItemStack one = Storage.takeOne(from, need);
            if (one.isEmpty()) {
                return;
            }

            Storage.insert(res.items, one);
            if (!one.isEmpty()) {
                Storage.insert(from, one);
                return;
            }
        }
    }

    // ferramentas e armaduras

    private static boolean iron(ItemStack s) {
        return s.getItem() instanceof TieredItem t && t.getTier() == Tiers.IRON && s.getComponentsPatch().isEmpty();
    }

    private static boolean weak(ItemStack s) {
        return s.getItem() instanceof TieredItem t && (t.getTier() == Tiers.WOOD || t.getTier() == Tiers.STONE || t.getTier() == Tiers.GOLD);
    }

    // Pega no armazém a ferramenta que falta, troca a fraca por uma de ferro e veste o guarda. really = false só confere
    private static boolean gear(VillageData.Village village, int index, VillageData.Resident res, List<Container> depot, boolean really) {
        List<TagKey<Item>> tags = res.job.tool != null ? List.of(res.job.tool)
            : (village.isBuilder(index) ? List.of(ItemTags.PICKAXES, ItemTags.AXES, ItemTags.SHOVELS) : List.of());
        boolean any = false;
        for (TagKey<Item> tag : tags) {
            boolean has = res.has(s -> s.is(tag));
            if (has && res.has(s -> s.is(tag) && !weak(s))) {
                continue;
            }

            boolean better = Storage.count(depot, s -> s.is(tag) && iron(s)) > 0;
            if (!better && (has || Storage.count(depot, s -> s.is(tag)) == 0) || !has && !Storage.space(res.items)) {
                continue;
            }

            if (!really) {
                return true;
            }

            ItemStack got = Storage.takeOne(depot, s -> s.is(tag) && (!better || iron(s)));
            if (has) {
                for (int slot = 0; slot < 36; slot++) {
                    ItemStack old = res.items.getItem(slot);
                    if (old.is(tag)) {
                        res.items.setItem(slot, got);
                        Storage.insert(depot, old);
                        if (!old.isEmpty()) {
                            Storage.insert(res.items, old);
                        }

                        break;
                    }
                }
            } else {
                Storage.insert(res.items, got);
            }

            any = true;
        }

        if (res.job == Job.LENHADOR && Storage.space(res.items) && !res.has(ToolKind.SHEARS::matches) && Storage.count(depot, ToolKind.SHEARS::matches) > 0) {
            if (!really) {
                return true;
            }

            Storage.insert(res.items, Storage.takeOne(depot, ToolKind.SHEARS::matches));
            any = true;
        }

        if (res.job == Job.GUARDA && Storage.space(res.items)) {
            for (EquipmentSlot slot : Smithy.PIECES) {
                if (!Smithy.wantsArmor(res, slot)) {
                    continue;
                }

                boolean bare = res.items.getItem(VillageManager.equipmentSlot(slot)).isEmpty();
                Predicate<ItemStack> metal = s -> piece(s, slot) && ((ArmorItem)s.getItem()).getMaterial().is(ArmorMaterials.IRON);
                Predicate<ItemStack> want = Storage.count(depot, metal) > 0 ? metal
                    : s -> bare && piece(s, slot) && ((ArmorItem)s.getItem()).getMaterial().is(ArmorMaterials.LEATHER);
                if (Storage.count(depot, want) > 0) {
                    if (!really) {
                        return true;
                    }

                    Storage.insert(res.items, Storage.takeOne(depot, want));
                    any = true;
                }
            }
        }

        return any;
    }

    private static boolean piece(ItemStack s, EquipmentSlot slot) {
        return s.getItem() instanceof ArmorItem a && a.getEquipmentSlot() == slot && s.getComponentsPatch().isEmpty();
    }

    // trabalho na bancada

    private record Key(ItemStack stack) {
        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && ItemStack.isSameItemSameComponents(this.stack, k.stack);
        }

        @Override
        public int hashCode() {
            return ItemStack.hashItemAndComponents(this.stack);
        }
    }

    private static Map<Key, Integer> tally(List<Container> all) {
        Map<Key, Integer> out = new LinkedHashMap<>();
        for (Container c : all) {
            for (int i = 0; i < c.getContainerSize(); i++) {
                ItemStack s = c.getItem(i);
                if (!s.isEmpty()) {
                    out.merge(new Key(s.copyWithCount(1)), s.getCount(), Integer::sum);
                }
            }
        }

        return out;
    }

    /**
     * Planeja o trabalho numa cópia do armazém: a diferença entre antes e depois é o que o morador vai carregar e o que
     * vai produzir. Com commit = false só confere se há trabalho (combustível e vendas do dia voltam a ser o que eram).
     */
    static List<Order> plan(
        MinecraftServer server, ServerLevel level, VillageData.Village village, VillageData.Resident res, List<Container> depot, int max, Runnable noFuel,
        boolean commit
    ) {
        List<Container> sim = new ArrayList<>();
        for (Container c : depot) {
            SimpleContainer copy = new SimpleContainer(c.getContainerSize());
            for (int i = 0; i < c.getContainerSize(); i++) {
                copy.setItem(i, c.getItem(i).copy());
            }

            sim.add(copy);
        }

        // com o armazém cheio o produto ainda tem para onde ir na conta
        sim.add(new SimpleContainer(27));
        int fuel = Workshop.fuelLeft(res);
        Market.newDay(level, village);
        int sold = village.market.getInt("sold");
        Map<Item, Integer> needs = ConstructionManager.INSTANCE.needs(server, village);
        Map<Item, Integer> demand = res.job == Job.ARTESAO ? new HashMap<>(ConstructionManager.INSTANCE.demand(server, village)) : new HashMap<>();
        List<Order> out = new ArrayList<>();
        Map<Key, Integer> before = tally(sim);
        int slots = Storage.freeSlots(res.items) - 2;
        while (out.size() < max) {
            int fuelNow = Workshop.fuelLeft(res);
            int soldNow = village.market.getInt("sold");
            boolean ok = switch (res.job) {
                case FERREIRO -> Smithy.work(server, village, res, sim, needs, noFuel);
                case ARTESAO -> Workshop.work(level, village, res, sim, demand, needs, noFuel);
                case TAVERNA -> Tavern.cook(level, village, res, sim);
                case MERCADO -> Market.sellSurplus(level, village, sim);
                default -> false;
            };
            Map<Key, Integer> earlier = before;
            Map<Key, Integer> after = tally(sim);
            List<ItemStack> in = new ArrayList<>();
            List<ItemStack> made = new ArrayList<>();
            earlier.forEach((k, n) -> add(in, k, n - after.getOrDefault(k, 0)));
            after.forEach((k, n) -> add(made, k, n - earlier.getOrDefault(k, 0)));
            if (!ok || made.isEmpty() || (slots -= in.size() + made.size()) < 0) {
                Workshop.fuelSet(res, fuelNow);
                village.market.putInt("sold", soldNow);
                break;
            }

            for (ItemStack s : made) {
                demand.computeIfPresent(s.getItem(), (i, n) -> n > s.getCount() ? n - s.getCount() : null);
            }

            out.add(new Order(in, made));
            before = after;
        }

        if (!commit) {
            Workshop.fuelSet(res, fuel);
            village.market.putInt("sold", sold);
        }

        return out;
    }

    private static void add(List<ItemStack> list, Key k, int n) {
        while (n > 0) {
            int part = Math.min(n, k.stack().getMaxStackSize());
            list.add(k.stack().copyWithCount(part));
            n -= part;
        }
    }

    // tira do armazém o que as levas gastam (menos o que uma leva faz pra seguinte) e põe na mochila
    private static void take(VillageData.Resident res, List<Container> depot, List<Order> orders) {
        Map<Key, Integer> made = new HashMap<>();
        for (Order o : orders) {
            for (ItemStack s : o.in()) {
                Key k = new Key(s);
                int own = Math.min(made.getOrDefault(k, 0), s.getCount());
                made.merge(k, -own, Integer::sum);
                int got = Storage.remove(depot, x -> ItemStack.isSameItemSameComponents(x, s), s.getCount() - own);
                if (got > 0) {
                    ItemStack carry = s.copyWithCount(got);
                    Storage.insert(res.items, carry);
                    if (!carry.isEmpty()) {
                        Storage.insert(depot, carry);
                    }
                }
            }

            o.out().forEach(s -> made.merge(new Key(s), s.getCount(), Integer::sum));
            res.orders.add(o);
        }
    }

    // Termina uma leva com o que está na mochila. Devolve true se fez algo
    static boolean craft(ServerLevel level, VillageData.Resident res, Mob mob) {
        Order o = res.orders.poll();
        if (o == null) {
            return false;
        }

        List<Container> bag = List.of(res.items);
        for (ItemStack s : o.in()) {
            if (Storage.count(bag, x -> ItemStack.isSameItemSameComponents(x, s)) < total(o.in(), s)) {
                // alguém mexeu na mochila: larga o trabalho e devolve o resto ao armazém
                res.orders.clear();
                return false;
            }
        }

        for (ItemStack s : o.in()) {
            Storage.remove(bag, x -> ItemStack.isSameItemSameComponents(x, s), s.getCount());
        }

        for (ItemStack s : o.out()) {
            ItemStack made = s.copy();
            Storage.insert(res.items, made);
            if (!made.isEmpty()) {
                Block.popResource(level, mob.blockPosition(), made);
            }
        }

        return true;
    }

    private static int total(List<ItemStack> list, ItemStack like) {
        return list.stream().filter(s -> ItemStack.isSameItemSameComponents(s, like)).mapToInt(ItemStack::getCount).sum();
    }

    static ArrayDeque<Order> queue() {
        return new ArrayDeque<>();
    }
}
