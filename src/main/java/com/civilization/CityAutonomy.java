package com.civilization;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Rotation;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * O governo das cidades de NPC: faz sozinho o que o jogador faz na cidade dele. A cada 10 s o líder (e o clã) é
 * conferido, os empregos vagos são preenchidos, uma obra nova ou evolução começa quando não há nenhuma, chega gente
 * nova quando há cama e nascem filhos. O trabalho em si (plantar, minerar, construir, comer, brigar) é o mesmo dos
 * moradores do jogador. O que a cidade não produz para as obras chega aos poucos, como comércio.
 */
final class CityAutonomy {
    static final CityAutonomy INSTANCE = new CityAutonomy();
    private static final int EVERY = 200;
    // descanso entre o fim de uma obra e o começo da outra
    private static final long BREAK = 20L * 60 * 4;
    // quantos itens que faltam nas obras chegam por minuto de comércio
    private static final int TRADE = 64;

    private CityAutonomy() {
    }

    @SubscribeEvent
    public void onTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (server.getTickCount() % EVERY != 77) {
            return;
        }

        VillageData data = VillageData.get(server);
        for (VillageData.Village v : new ArrayList<>(data.villages)) {
            ServerLevel level = v.auto ? server.getLevel(v.dimension) : null;
            if (level != null && level.isPositionEntityTicking(v.center)) {
                Civilization.guard("NPC city government", () -> this.govern(server, level, data, v));
            }
        }
    }

    private void govern(MinecraftServer server, ServerLevel level, VillageData data, VillageData.Village v) {
        long now = level.getGameTime();
        this.settlers(server, level, v, now);
        if (v.residents.isEmpty()) {
            return;
        }

        succession(server, v);
        staff(server, v);
        this.build(server, level, v, now);
        if (server.getTickCount() / EVERY % 6 == 0) {
            this.trade(server, level, v);
        }

        this.children(level, v, now);
        data.setDirty();
    }

    // líder, clã e empregos

    // se o líder morreu, o clã escolhe outro; quem chegou entra no clã e quem se foi sai
    static void succession(MinecraftServer server, VillageData.Village v) {
        VillageData.Resident leader = v.residents.stream().filter(r -> r.id.equals(v.owner)).findFirst().orElse(null);
        ClanData clans = ClanData.get(server);
        ClanData.Clan clan = clans.of(v.owner);
        if (leader == null) {
            leader = v.residents.stream().max(Comparator.comparingInt(r -> (r.child() ? -100 : 0) + r.attrs[Social.CHARISMA] * 2 + r.attrs[2])).orElseThrow();
            v.owner = leader.id;
            for (ConstructionData.Site site : ConstructionManager.villageSites(server, v.id)) {
                site.owner = leader.id;
            }

            ConstructionData.get(server).setDirty();
        }

        int index = v.residents.indexOf(leader);
        if (v.mayor != index) {
            if (v.isBuilder(index)) {
                v.dropBuilder(index);
                ConstructionManager.INSTANCE.release(server, v, index);
            }

            leader.job = Job.NONE;
            v.mayor = index;
        }

        if (clan == null) {
            Cities.clan(server, v, leader, v.residents, new Random());
            return;
        }

        boolean changed = !clan.leader.equals(leader.id);
        clan.leader = leader.id;
        for (VillageData.Resident r : v.residents) {
            changed |= clan.members.add(r.id);
        }

        // só moradores saem da lista: um jogador que entrou no clã continua
        changed |= clan.members.removeIf(id -> v.residents.stream().noneMatch(r -> r.id.equals(id)) && server.getProfileCache() != null
            && server.getProfileCache().get(id).isEmpty() && server.getPlayerList().getPlayer(id) == null);
        if (changed) {
            clans.setDirty();
        }
    }

    // preenche construtores e empregos vagos com quem está livre
    static void staff(MinecraftServer server, VillageData.Village v) {
        if (v.hut != null) {
            // guarda uma pessoa para cada trabalho antes de chamar o segundo construtor
            while (v.builder < 0 || v.builders().size() < v.maxBuilders() && free(v).size() > 2) {
                int i = best(v, 0);
                if (i < 0) {
                    break;
                }

                if (v.builder < 0) {
                    v.builder = i;
                } else {
                    v.helpers.add(i);
                }

                ConstructionManager.INSTANCE.adopt(server, v);
            }
        }

        Job[] order = {Job.FAZENDEIRO, Job.LENHADOR, Job.GUARDA, Job.ARTESAO, Job.MINERADOR, Job.FERREIRO, Job.CURANDEIRO, Job.NURSE, Job.ESTALAJADEIRO, Job.PORTEIRO, Job.MERCADO, Job.TAVERNA, Job.BIBLIOTECA, Job.APRICORN};
        for (Job job : order) {
            if (!job.available() || !v.works.containsKey(job) || !v.built.contains(job.blockId) || v.residents.stream().anyMatch(r -> r.job == job)) {
                continue;
            }

            int skill = job == Job.GUARDA || job == Job.MINERADOR || job == Job.LENHADOR ? 0 : (job == Job.ESTALAJADEIRO || job == Job.PORTEIRO || job == Job.MERCADO || job == Job.TAVERNA ? Social.CHARISMA : 2);
            int i = best(v, skill);
            if (i < 0) {
                break;
            }

            v.residents.get(i).job = job;
            v.residents.get(i).workTicks = 0;
        }

        for (int i = 0; i < v.residents.size(); i++) {
            VillageData.Resident r = v.residents.get(i);
            if (r.job.tool != null && !r.has(s -> s.is(r.job.tool))) {
                VillageManager.starterKit(r, r.job);
            }

            if (v.isBuilder(i)) {
                for (ToolKind kind : ToolKind.values()) {
                    if (kind.stone != null && !r.has(kind::matches)) {
                        Storage.insert(r.items, new ItemStack(kind.stone));
                    }
                }
            }
        }
    }

    private static List<Integer> free(VillageData.Village v) {
        List<Integer> out = new ArrayList<>();
        for (int i = 0; i < v.residents.size(); i++) {
            VillageData.Resident r = v.residents.get(i);
            if (r.job == Job.NONE && !r.child() && v.mayor != i && !v.isBuilder(i)) {
                out.add(i);
            }
        }

        return out;
    }

    private static int best(VillageData.Village v, int attr) {
        return free(v).stream().max(Comparator.comparingInt(i -> v.residents.get(i).attrs[attr])).orElse(-1);
    }

    // obras

    private void build(MinecraftServer server, ServerLevel level, VillageData.Village v, long now) {
        if (ConstructionManager.INSTANCE.hasSite(server, v.id)) {
            v.autoNext = now + BREAK;
            return;
        }

        if (now < v.autoNext || v.hut == null || v.builder < 0 || Invasions.INSTANCE.active(v)) {
            return;
        }

        v.autoNext = now + BREAK;
        // o que falta na cidade, na mesma ordem dos pedidos do prefeito; casa nova quando acabam as camas
        List<String> wants = new ArrayList<>();
        Proposals.needs(server, level, v).forEach(n -> wants.add(n.block()));
        if (Inn.freeBeds(v) == 0 && v.residents.size() < Config.NPC_CITY_MAX_RESIDENTS.get() && !wants.contains(Levels.HOUSE)) {
            wants.add(Math.min(1, wants.size()), Levels.HOUSE);
        }

        for (String block : wants) {
            if (this.raise(server, level, v, block)) {
                return;
            }
        }

        this.upgrade(server, level, v);
    }

    // maior desnível de um terreno onde a cidade ainda constrói
    private static final int SLOPE = 8;

    // começa uma construção nova num lugar livre perto da City Hall
    boolean raise(MinecraftServer server, ServerLevel level, VillageData.Village v, String key) {
        List<Footprints.Taken> taken = Proposals.occupied(level, v);
        CityLayout.Grid grid = CityLayout.grid(level, v);
        CityLayout.Placed p = CityLayout.place(server, grid, key, Proposals.terrain(level, v, taken, key), level.getRandom());
        if (p == null) {
            // sem lugar plano: aceita a mesma ladeira de quando a cidade nasce, com terra embaixo
            p = CityLayout.place(server, grid, key, Proposals.terrain(level, v, taken, key, SLOPE), level.getRandom());
        }

        if (p != null && key.equals(Levels.HOUSE)) {
            p = p.as(v.houses.size() % CityPlans.HOUSES);
        }

        Blueprint plan = p == null ? null : p.plan(server, v.style);
        BlockPos pivot = plan == null ? null : Cities.pivot(plan, p.origin(), key);
        if (pivot == null) {
            return false;
        }

        Runnable undo = Proposals.register(v, BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath(Civilization.ID, key)), pivot);
        if (undo == null) {
            return false;
        } else if (!ConstructionManager.INSTANCE.startAuto(level, v, plan, p.origin(), pivot)) {
            undo.run();
            return false;
        }

        CityPlans.support(level, plan, p.origin(), null);
        return true;
    }

    private record Building(String key, BlockPos pos, int level) {
    }

    // evolui a construção mais atrasada; quando todas alcançam a City Hall, evolui a própria City Hall
    boolean upgrade(MinecraftServer server, ServerLevel level, VillageData.Village v) {
        int hall = Levels.of(v, Levels.HALL);
        List<Building> list = new ArrayList<>();
        list.add(new Building(Levels.HUT, v.hut, Levels.of(v, Levels.HUT)));
        if (v.warehouse != null && v.built.contains("warehouse")) {
            list.add(new Building("warehouse", v.warehouse, Levels.of(v, "warehouse")));
        }

        v.works.forEach((job, pos) -> {
            if (v.built.contains(job.blockId)) {
                list.add(new Building(job.blockId, pos, Levels.of(v, job)));
            }
        });
        for (VillageData.House h : v.houses) {
            if (h.built) {
                list.add(new Building(Levels.HOUSE, h.pos, h.level));
            }
        }

        // a Builder's Hut vem primeiro (as outras não passam do nível dela)
        list.sort(Comparator.comparingInt((Building b) -> b.level).thenComparingInt(b -> b.key.equals(Levels.HUT) ? 0 : 1));
        for (Building b : list) {
            if (b.level < hall && this.upgrade(server, level, v, b)) {
                return true;
            }
        }

        return hall < Levels.MAX && this.upgrade(server, level, v, new Building(Levels.HALL, v.center, hall));
    }

    private boolean upgrade(MinecraftServer server, ServerLevel level, VillageData.Village v, Building b) {
        Standing now = standing(server, level, v, b);
        Blueprint next = now == null ? null : CityPlans.get(server, b.key, now.variant, b.level + 1, v.style, now.rotation);
        BlockPos offset = next == null ? null : Cities.pivot(next, BlockPos.ZERO, b.key);
        return offset != null && ConstructionManager.INSTANCE.startAuto(level, v, next, b.pos.subtract(offset), b.pos);
    }

    private record Standing(Rotation rotation, int variant) {
    }

    // para que lado a construção está virada e qual o modelo dela, comparando as plantas com o mundo; null se não for uma planta do mod
    private static Standing standing(MinecraftServer server, ServerLevel level, VillageData.Village v, Building b) {
        Standing best = null;
        double bestScore = 0.5;
        for (int variant = 0; variant < (b.key.equals(Levels.HOUSE) ? CityPlans.HOUSES : 1); variant++) {
            for (Rotation rotation : Rotation.values()) {
                Blueprint plan = CityPlans.get(server, b.key, variant, b.level, v.style, rotation);
                BlockPos offset = plan == null ? null : Cities.pivot(plan, BlockPos.ZERO, b.key);
                if (offset == null) {
                    return null;
                }

                BlockPos origin = b.pos.subtract(offset);
                int same = 0;
                int all = 0;
                for (Blueprint.Piece p : plan.pieces()) {
                    // só o que tem parede: chão e fundação são iguais em qualquer lado
                    if (p.pos().getY() > plan.ground() && !p.state().isAir() && Marker.of(p.state()) == null && !ConstructionManager.optional(p.state())) {
                        all++;
                        if (level.getBlockState(origin.offset(p.pos())).is(p.state().getBlock())) {
                            same++;
                        }
                    }
                }

                double score = all == 0 ? 0 : same / (double)all;
                if (score > bestScore) {
                    bestScore = score;
                    best = new Standing(rotation, variant);
                }
            }
        }

        if (best == null) {
            // feita com a planta de uma versão antiga do mod: a área e o lugar do bloco dizem o lado
            Footprints.Match match = Footprints.standingAt(level, b.pos);
            if (match != null) {
                best = new Standing(match.rotation(), b.key.equals(Levels.HOUSE) ? Math.floorMod(b.pos.hashCode(), CityPlans.HOUSES) : 0);
            }
        }

        return best;
    }

    // comércio e gente nova

    // uma vez por minuto: chega parte do que falta nas obras, comida, troncos e pedregulho se estiverem acabando, e sai o que está sobrando demais
    private void trade(MinecraftServer server, ServerLevel level, VillageData.Village v) {
        List<Container> store = VillageLife.warehouse(server, level, v);
        if (store.isEmpty()) {
            return;
        }

        // vende o excesso para o armazém não entupir
        while (Storage.freeSlots(v.storage) < 10) {
            ItemStack most = ItemStack.EMPTY;
            int count = 0;
            for (int i = 0; i < v.storage.getContainerSize(); i++) {
                ItemStack s = v.storage.getItem(i);
                int n = s.isEmpty() ? 0 : Storage.count(v.storage, Storage.plain(s.getItem()));
                if (n > count) {
                    count = n;
                    most = s;
                }
            }

            if (most.isEmpty() || Storage.remove(List.of(v.storage), Storage.plain(most.getItem()), 64) == 0) {
                break;
            }
        }

        int left = TRADE;
        for (Map.Entry<Item, Integer> e : ConstructionManager.INSTANCE.demand(server, v).entrySet()) {
            int n = Math.min(left, e.getValue());
            left -= n;
            while (n > 0) {
                ItemStack s = new ItemStack(e.getKey(), Math.min(n, e.getKey().getDefaultMaxStackSize()));
                n -= s.getCount();
                Storage.insert(store, s);
            }

            if (left <= 0) {
                break;
            }
        }

        if (Storage.count(store, s -> Storage.food(s) > 0) < v.residents.size() * 2) {
            Storage.insert(store, new ItemStack(Items.BREAD, 8));
        }

        // o mínimo para pagar um morador novo na Estalagem, mesmo sem pedreira ou madeireira
        if (Storage.count(store, s -> Inn.matches(2, s)) < 32) {
            Storage.insert(store, new ItemStack(Items.COBBLESTONE, 8));
        }

        if (Storage.count(store, s -> Inn.matches(1, s)) < 16) {
            Storage.insert(store, new ItemStack(CityPlans.log(v.style), 4));
        }
    }

    // um candidato da Estalagem por dia, pago com o armazém; cidade quase vazia recebe gente nova mesmo sem ela
    private void settlers(MinecraftServer server, ServerLevel level, VillageData.Village v, long now) {
        if (now < v.autoHire) {
            return;
        }

        v.autoHire = now + 24000L;
        if (v.residents.size() < 4) {
            Random random = new Random(level.getRandom().nextLong());
            VillageManager.join(server, v, VillageManager.makeResident(random, v, true));
            VillageManager.join(server, v, VillageManager.makeResident(random, v, false));
            return;
        }

        if (!Inn.ready(server, v) || Inn.freeBeds(v) == 0 || v.residents.size() >= Config.NPC_CITY_MAX_RESIDENTS.get()) {
            return;
        }

        Inn.refresh(level, v);
        ListTag list = v.inn.getList("list", 10);
        List<Container> store = VillageLife.warehouse(server, level, v);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag c = list.getCompound(i);
            int[] price = c.getIntArray("price");
            boolean pays = true;
            // as esmeraldas ficam por conta do clã
            for (int k = 0; k < 3; k++) {
                int kind = k;
                pays &= Storage.count(store, s -> Inn.matches(kind, s)) >= price[k];
            }

            if (pays) {
                for (int k = 0; k < 3; k++) {
                    int kind = k;
                    Storage.remove(store, s -> Inn.matches(kind, s), price[k]);
                }

                VillageData.Resident r = new VillageData.Resident();
                r.first = c.getString("first");
                r.last = c.getString("last");
                r.female = c.getBoolean("female");
                Looks.keep(v, r, c.getString("skin"));
                r.species = c.getString("species");
                int[] attrs = c.getIntArray("attrs");
                if (attrs.length == Social.ATTRS.length) {
                    r.attrs = attrs;
                }

                list.remove(i);
                v.inn.put("list", list);
                VillageManager.join(server, v, r);
                return;
            }
        }
    }

    // casais com cama sobrando em casa têm um filho de tempos em tempos (o mesmo nascimento da Maçã Doce)
    private void children(ServerLevel level, VillageData.Village v, long now) {
        if (now < v.autoChild || v.residents.size() >= Config.NPC_CITY_MAX_RESIDENTS.get()) {
            return;
        }

        v.autoChild = now + 24000L * 3;
        for (VillageData.House h : v.houses) {
            if (h.built && !h.loveApple && Family.living(v, h.pos) < h.beds && Family.couple(v, h.pos) != null) {
                h.loveApple = true;
                h.appleAt = now;
                return;
            }
        }
    }

    // ruas

    // na fundação as ruas de terra já ficam prontas; as próximas os moradores fazem
    static void paveAll(ServerLevel level, VillageData.Village v) {
        for (int i = 0; i < 120 && Roads.plan(level, v); i++) {
            for (BlockPos p : new ArrayList<>(v.roadQueue)) {
                Roads.pave(level, v, p, List.of(), true);
            }

            v.roadQueue.clear();
        }
    }
}
