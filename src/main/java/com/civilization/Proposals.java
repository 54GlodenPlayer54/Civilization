package com.civilization;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Pedidos de construção: o prefeito (e os moradores, pela boca dele) vê o que falta na vila, escolhe sozinho um
 * lugar livre e plano perto da City Hall e espera o jogador aprovar na aba Pedidos. Aprovado, a obra começa como
 * qualquer outra: os construtores pegam os materiais do armazém e do baú da obra.
 */
final class Proposals {
    static final Proposals INSTANCE = new Proposals();
    // quantos pedidos cabem na lista da aba Pedidos
    static final int MAX_PENDING = 7;
    private static final int CHECK_TICKS = 20 * 10;
    // ordem dos pedidos na vila de jogador: primeiro o básico (guardar, dormir, comer, madeira, pedra)
    private static final List<String> FIRST = List.of("warehouse", "house", Job.FAZENDEIRO.blockId, Job.LENHADOR.blockId, Job.MINERADOR.blockId,
        Job.FERREIRO.blockId, Job.ARTESAO.blockId, Job.ESTALAJADEIRO.blockId, Job.PRACA.blockId);
    // pedidos novos que o prefeito ainda não anunciou no chat, por vila (ele fala de todos de uma vez)
    private final Map<java.util.UUID, List<Proposal>> fresh = new java.util.HashMap<>();
    // construções para as quais já avisou que não achou lugar (vila + bloco)
    private final java.util.Set<String> noSpot = new java.util.HashSet<>();
    private static final long REFUSE_TICKS = 20L * 60 * 20;
    private static final String PROJECT = "Vila Clássica";
    private int ticks;

    static final class Proposal {
        String block;
        String reason;
        String reasonArg = "";
        String by = "";
        String project;
        String plan;
        BlockPos origin;
        BlockPos pivot;
        int sizeX;
        int sizeY;
        int sizeZ;
        // quanto a planta foi girada (Rotation), para ficar de frente para a rua
        int turn;
        long created;

        // a planta do pedido, já girada, ou null se ela não existir mais
        Blueprint plan(MinecraftServer server) {
            Blueprint base = Library.load(server, new Library.Ref(this.project, this.plan));
            return base == null ? null : base.rotated(net.minecraft.world.level.block.Rotation.values()[this.turn & 3]);
        }
    }

    private Proposals() {
    }

    // salvar

    static CompoundTag save(VillageData.Village village) {
        CompoundTag tag = new CompoundTag();
        ListTag list = new ListTag();
        for (Proposal p : village.proposals) {
            CompoundTag t = new CompoundTag();
            t.putString("block", p.block);
            t.putString("reason", p.reason);
            t.putString("arg", p.reasonArg);
            t.putString("by", p.by);
            t.putString("project", p.project);
            t.putString("plan", p.plan);
            t.putLong("origin", p.origin.asLong());
            t.putLong("pivot", p.pivot.asLong());
            t.putIntArray("size", new int[]{p.sizeX, p.sizeY, p.sizeZ});
            t.putInt("turn", p.turn);
            t.putLong("created", p.created);
            list.add(t);
        }

        tag.put("list", list);
        CompoundTag refused = new CompoundTag();
        village.refused.forEach(refused::putLong);
        tag.put("refused", refused);
        return tag;
    }

    static void load(VillageData.Village village, CompoundTag tag) {
        for (net.minecraft.nbt.Tag raw : tag.getList("list", 10)) {
            CompoundTag t = (CompoundTag)raw;
            Proposal p = new Proposal();
            p.block = t.getString("block");
            p.reason = t.getString("reason");
            p.reasonArg = t.getString("arg");
            p.by = t.getString("by");
            p.project = t.getString("project");
            p.plan = t.getString("plan");
            p.origin = BlockPos.of(t.getLong("origin"));
            p.pivot = BlockPos.of(t.getLong("pivot"));
            int[] size = t.getIntArray("size");
            if (size.length == 3) {
                p.sizeX = size[0];
                p.sizeY = size[1];
                p.sizeZ = size[2];
            }

            p.turn = t.getInt("turn") & 3;
            p.created = t.getLong("created");
            village.proposals.add(p);
        }

        CompoundTag refused = tag.getCompound("refused");
        for (String k : refused.getAllKeys()) {
            village.refused.put(k, refused.getLong(k));
        }
    }

    // o que a vila precisa

    @SubscribeEvent
    public void onTick(ServerTickEvent.Post event) {
        if (++this.ticks < CHECK_TICKS) {
            return;
        }

        this.ticks = 0;
        MinecraftServer server = event.getServer();
        VillageData data = VillageData.get(server);
        for (VillageData.Village village : data.villages) {
            if (village.auto) {
                // cidade de NPC: o líder decide e constrói sozinho (CityAutonomy)
                continue;
            }

            try {
                if (think(server, village)) {
                    data.setDirty();
                } else {
                    this.announce(server, village);
                }
            } catch (RuntimeException e) {
                Civilization.LOG.error("Proposals failed for village {}", village.name, e);
            }
        }
    }

    // o prefeito conta no chat os pedidos novos, numa fala só
    private void announce(MinecraftServer server, VillageData.Village village) {
        List<Proposal> list = this.fresh.remove(village.id);
        ServerPlayer player = CityProtection.contact(server, village);
        if (list == null || player == null || village.mayor < 0 || village.mayor >= village.residents.size()) {
            return;
        }

        list.removeIf(p -> !village.proposals.contains(p));
        if (list.isEmpty()) {
            return;
        }

        net.minecraft.network.chat.Component text;
        if (list.size() == 1) {
            text = Lang.tr("say.proposal", Component.translatable("block.civilization." + list.get(0).block), reason(list.get(0)));
        } else {
            MutableComponent names = Component.empty();
            for (int i = 0; i < list.size(); i++) {
                names.append(i == 0 ? "" : ", ").append(Component.translatable("block.civilization." + list.get(i).block));
            }

            text = Lang.tr("say.proposals", list.size(), names);
        }

        VillageManager.say(player, village.residents.get(village.mayor), text);
    }

    private static int priority(Need need) {
        int i = FIRST.indexOf(need.block);
        return i < 0 ? FIRST.size() : i;
    }

    record Need(String block, String reason, String arg, int who) {
    }

    // um pedido novo por vez, o mais urgente que ainda não foi pedido nem recusado há pouco
    static boolean think(MinecraftServer server, VillageData.Village village) {
        ServerLevel level = server.getLevel(village.dimension);
        if (level == null || !level.isLoaded(village.center) || !village.firstBuilt || village.mayor < 0 || village.mayor >= village.residents.size()
            || village.hut == null || VillageManager.hutWaiting(server, village) || village.proposals.size() >= MAX_PENDING) {
            return false;
        }

        long now = level.getGameTime();
        village.refused.values().removeIf(until -> until < now);
        List<Need> needs = needs(server, level, village);
        needs.sort(java.util.Comparator.comparingInt(Proposals::priority));
        for (Need need : needs) {
            if (village.refused.containsKey(need.block) || pending(village, need.block) || building(server, village, need.block)) {
                continue;
            }

            Block block = BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath(Civilization.ID, need.block));
            Library.Ref ref = pickPlan(server, block);
            if (ref == null) {
                continue;
            }

            Blueprint plan = Library.load(server, ref);
            if (plan == null) {
                continue;
            }

            Proposal p = new Proposal();
            p.block = need.block;
            p.reason = need.reason;
            p.reasonArg = need.arg;
            int who = need.who >= 0 && need.who < village.residents.size() ? need.who : village.mayor;
            p.by = village.residents.get(who).fullName();
            p.project = ref.project();
            p.plan = ref.name();
            p.sizeX = plan.sizeX();
            p.sizeY = plan.sizeY();
            p.sizeZ = plan.sizeZ();
            p.created = now;
            if (!place(level, village, plan, block, p)) {
                // sem lugar livre agora: tenta de novo daqui a pouco
                village.refused.put(need.block, now + 20L * 60 * 5);
                ServerPlayer player = CityProtection.contact(server, village);
                if (player != null && INSTANCE.noSpot.add(village.id + need.block)) {
                    VillageManager.say(player, village.residents.get(village.mayor), Lang.tr("say.proposal_no_spot", block.getName()));
                }
                continue;
            }

            village.proposals.add(p);
            INSTANCE.fresh.computeIfAbsent(village.id, k -> new ArrayList<>()).add(p);
            return true;
        }

        return false;
    }

    static List<Need> needs(MinecraftServer server, ServerLevel level, VillageData.Village village) {
        List<Need> out = new ArrayList<>();
        int residents = 0;
        int homeless = -1;
        int hungry = -1;
        int noTool = -1;
        int homelessCount = 0;
        for (int i = 0; i < village.residents.size(); i++) {
            VillageData.Resident r = village.residents.get(i);
            residents++;
            if (r.home == null && !r.child()) {
                homelessCount++;
                homeless = homeless < 0 ? i : homeless;
            }

            if (r.hunger <= 8 && hungry < 0) {
                hungry = i;
            }

            if (r.job.tool != null && !r.has(s -> s.is(r.job.tool)) && noTool < 0) {
                noTool = i;
            }
        }

        if (village.warehouse == null) {
            out.add(new Need("warehouse", "need.warehouse", "", -1));
        }

        int freeBeds = 0;
        for (VillageData.House h : village.houses) {
            if (!h.built) {
                freeBeds += 2;
            }
        }

        if (homelessCount > freeBeds) {
            out.add(new Need("house", "need.house", String.valueOf(homelessCount), homeless));
        }

        // na vila de jogador o prefeito pede toda construção básica que falta, mesmo sem aperto (o jogador escolhe qual aprovar)
        boolean ask = !village.auto;
        if (!village.works.containsKey(Job.ARTESAO)) {
            if (craftableMissing(server, level, village)) {
                out.add(new Need(Job.ARTESAO.blockId, "need.workshop", "", -1));
            } else if (ask) {
                out.add(new Need(Job.ARTESAO.blockId, "need.workshop_new", "", -1));
            }
        }

        if (!village.works.containsKey(Job.ESTALAJADEIRO) && residents >= 3) {
            out.add(new Need(Job.ESTALAJADEIRO.blockId, "need.inn", "", -1));
        }

        if (!village.works.containsKey(Job.FAZENDEIRO)) {
            List<Container> wh = Storage.warehouse(level, village);
            int food = 0;
            for (Container c : wh) {
                for (int i = 0; i < c.getContainerSize(); i++) {
                    ItemStack s = c.getItem(i);
                    if (Storage.food(s) > 0) {
                        food += s.getCount();
                    }
                }
            }

            if (hungry >= 0 || food < residents * 4) {
                out.add(new Need(Job.FAZENDEIRO.blockId, "need.farm", "", hungry));
            } else if (ask) {
                out.add(new Need(Job.FAZENDEIRO.blockId, "need.farm_new", "", -1));
            }
        }

        if (!village.works.containsKey(Job.LENHADOR)) {
            out.add(new Need(Job.LENHADOR.blockId, "need.lumber", "", -1));
        }

        if (!village.works.containsKey(Job.MINERADOR)) {
            out.add(new Need(Job.MINERADOR.blockId, "need.quarry", "", -1));
        }

        if (!village.works.containsKey(Job.FERREIRO) && (noTool >= 0 || ask)) {
            out.add(new Need(Job.FERREIRO.blockId, noTool >= 0 ? "need.smithy" : "need.smithy_new", "", noTool));
        }

        if (!village.works.containsKey(Job.GUARDA) && residents >= 6) {
            out.add(new Need(Job.GUARDA.blockId, "need.barracks", "", -1));
        }

        if (!village.works.containsKey(Job.CURANDEIRO) && residents >= 5) {
            out.add(new Need(Job.CURANDEIRO.blockId, "need.infirmary", "", -1));
        }

        if (!village.works.containsKey(Job.PORTEIRO) && residents >= 5) {
            out.add(new Need(Job.PORTEIRO.blockId, "need.gate", "", -1));
        }

        if (Compat.cobblemon() && !village.works.containsKey(Job.NURSE) && residents >= 5) {
            out.add(new Need(Job.NURSE.blockId, "need.center", "", -1));
        }

        // locais públicos: a praça primeiro (é onde os viajantes esperam), os outros conforme a vila cresce
        place(out, village, Job.PRACA, residents >= 4, "need.plaza");
        place(out, village, Job.MERCADO, residents >= 6 && village.warehouse != null, "need.market");
        place(out, village, Job.TAVERNA, residents >= 7, "need.tavern");
        place(out, village, Job.PARQUE, residents >= 8, "need.park");
        place(out, village, Job.BIBLIOTECA, residents >= 9, "need.library");

        if (ask && Compat.cobblemon() && !village.works.containsKey(Job.APRICORN)) {
            out.add(new Need(Job.APRICORN.blockId, "need.apricorn", "", -1));
        }

        return out;
    }

    private static void place(List<Need> out, VillageData.Village village, Job job, boolean when, String reason) {
        if (when && !village.works.containsKey(job)) {
            out.add(new Need(job.blockId, reason, "", -1));
        }
    }

    private static boolean craftableMissing(MinecraftServer server, ServerLevel level, VillageData.Village village) {
        for (Map.Entry<net.minecraft.world.item.Item, Integer> e : ConstructionManager.INSTANCE.demand(server, village).entrySet()) {
            if (Workshop.plan(level, e.getKey()) != null) {
                return true;
            }
        }

        return false;
    }

    private static boolean pending(VillageData.Village village, String block) {
        return village.proposals.stream().anyMatch(p -> p.block.equals(block));
    }

    static boolean building(MinecraftServer server, VillageData.Village village, String block) {
        Block b = BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath(Civilization.ID, block));
        for (ConstructionData.Site site : ConstructionManager.villageSites(server, village.id)) {
            if (site.plan.pieces().stream().anyMatch(piece -> piece.state().is(b))) {
                return true;
            }
        }

        return false;
    }

    // planta de nível 1 com o bloco: a do último projeto usado, a da Vila Clássica, ou qualquer uma
    static Library.Ref pickPlan(MinecraftServer server, Block block) {
        List<Library.Ref> refs = Library.withBlock(server, block);
        Library.Ref best = null;
        int bestScore = Integer.MIN_VALUE;
        for (Library.Ref ref : refs) {
            Blueprint plan = Library.load(server, ref);
            if (plan == null) {
                continue;
            }

            int score = -plan.level() * 10 + (PROJECT.equals(ref.project()) ? 5 : 0);
            if (plan.level() <= 1 && score > bestScore) {
                bestScore = score;
                best = ref;
            }
        }

        return best;
    }

    // onde construir

    /**
     * Procura um lugar plano e livre (só natureza) no traçado da cidade (CityLayout): alinhado às ruas e de frente para
     * elas, no bairro da construção. plan é a planta sem giro.
     */
    static boolean place(ServerLevel level, VillageData.Village village, Blueprint plan, Block block, Proposal p) {
        // procura espaço para o último nível, não só para o primeiro
        Footprints.Rect room = Footprints.bounds(Footprints.reserve(level.getServer(), plan, BlockPos.ZERO));
        List<Footprints.Taken> taken = occupied(level, village);
        String key = BuiltInRegistries.BLOCK.getKey(block).getPath();
        CityLayout.Spot spot = CityLayout.find(CityLayout.grid(level, village), key, CityLayout.front(plan),
            room.x1() - room.x0() + 1, room.z1() - room.z0() + 1, terrain(level, village, taken, key), level.getRandom());
        if (spot == null) {
            return false;
        }

        // com a planta girada, o canto dela dentro do espaço reservado também muda
        Blueprint turned = plan.rotated(spot.rotation());
        room = Footprints.bounds(Footprints.reserve(level.getServer(), turned, BlockPos.ZERO));
        BlockPos origin = new BlockPos(spot.x0() - room.x0(), spot.ground() - turned.ground(), spot.z0() - room.z0());
        if (origin.getY() < level.getMinBuildHeight() || origin.getY() + turned.sizeY() > level.getMaxBuildHeight()) {
            return false;
        }

        for (Blueprint.Piece piece : turned.pieces()) {
            if (piece.state().is(block)) {
                p.origin = origin;
                p.pivot = origin.offset(piece.pos());
                p.turn = spot.rotation().ordinal();
                p.sizeX = turned.sizeX();
                p.sizeZ = turned.sizeZ();
                return true;
            }
        }

        return false;
    }

    // tudo o que já ocupa terreno em volta da cidade, contando os pedidos que esperam resposta
    static List<Footprints.Taken> occupied(ServerLevel level, VillageData.Village village) {
        List<Footprints.Taken> out = Footprints.taken(level, village.center);
        out.addAll(Footprints.proposed(level.getServer(), village));
        return out;
    }

    // Chão de cada coluna já olhada, para uma procura não ler o mesmo lugar centenas de vezes. Vale só para aquela procura
    static final class Columns {
        private final ServerLevel level;
        private final java.util.Set<Long> roads;
        // enfeites da cidade: contam como chão livre (saem quando a obra começa)
        private final List<BoxArea> decor;
        private final Map<Long, Integer> seen = new java.util.HashMap<>();

        // roads = ruas que contam como chão livre
        Columns(ServerLevel level, java.util.Set<Long> roads, List<BoxArea> decor) {
            this.level = level;
            this.roads = roads;
            this.decor = decor;
        }

        private Integer at(int x, int z) {
            // de 2 em 2 blocos
            int ex = x & ~1;
            int ez = z & ~1;
            int h = this.seen.computeIfAbsent(net.minecraft.world.level.ChunkPos.asLong(ex, ez), k -> {
                for (BoxArea d : this.decor) {
                    if (ex >= d.min().getX() && ex <= d.max().getX() && ez >= d.min().getZ() && ez <= d.max().getZ()) {
                        return d.min().getY() + 1;
                    }
                }

                Integer g = Cities.ready(this.level, ex, ez, ex, ez) ? ground(this.level, ex, ez, this.roads) : null;
                return g == null ? Integer.MIN_VALUE : g;
            });
            return h == Integer.MIN_VALUE ? null : h;
        }
    }

    // Terreno para uma construção nova, pelo id. A praça aceita as ruas que passam no lugar dela (elas dão a volta depois) e mais desnível
    static CityLayout.Ground terrain(ServerLevel level, VillageData.Village village, List<Footprints.Taken> taken, String key) {
        return terrain(level, village, taken, key, CityLayout.SQUARE.equals(key) ? 7 : 4);
    }

    static CityLayout.Ground terrain(ServerLevel level, VillageData.Village village, List<Footprints.Taken> taken, String key, int slope) {
        boolean square = CityLayout.SQUARE.equals(key);
        Columns columns = new Columns(level, square ? village.paved : java.util.Set.of(), village.decor);
        return (x0, z0, sx, sz) -> fits(level, village, taken, x0, z0, sx, sz, slope, columns);
    }

    // altura do chão se a área estiver livre e for plana o bastante (slope = maior desnível), ou null
    static Integer fits(ServerLevel level, VillageData.Village village, List<Footprints.Taken> taken, int x0, int z0, int sx, int sz, int slope,
        Columns columns) {
        int x1 = x0 + sx - 1;
        int z1 = z0 + sz - 1;
        if (!Cities.ready(level, x0, z0, x1, z1)) {
            return null;
        }

        Footprints.Rect foot = new Footprints.Rect(x0 - 2, z0 - 2, x1 + 2, z1 + 2);
        for (Footprints.Taken t : taken) {
            if (t.all().stream().anyMatch(foot::overlaps)) {
                return null;
            }
        }

        for (BlockPos special : specials(village)) {
            if (special.getX() >= x0 - 3 && special.getX() <= x1 + 3 && special.getZ() >= z0 - 3 && special.getZ() <= z1 + 3) {
                return null;
            }
        }

        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        List<Integer> heights = new ArrayList<>();
        for (int x = x0; x <= x1; x += 2) {
            for (int z = z0; z <= z1; z += 2) {
                Integer h = columns.at(x, z);
                if (h == null) {
                    return null;
                }

                heights.add(h);
                min = Math.min(min, h);
                max = Math.max(max, h);
                if (max - min > slope) {
                    return null;
                }
            }
        }

        heights.sort(Integer::compare);
        return heights.get(heights.size() / 2);
    }

    private static List<BlockPos> specials(VillageData.Village village) {
        List<BlockPos> out = new ArrayList<>();
        if (village.center != null) {
            out.add(village.center);
        }

        if (village.hut != null) {
            out.add(village.hut);
        }

        if (village.warehouse != null) {
            out.add(village.warehouse);
        }

        out.addAll(village.works.values());
        village.houses.forEach(h -> out.add(h.pos));
        return out;
    }

    // chão natural na coluna (pula árvores e plantas); null se for água, lava ou coisa feita pelo jogador
    private static Integer ground(ServerLevel level, int x, int z, java.util.Set<Long> roads) {
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
        for (int i = 0; i < 24 && y > level.getMinBuildHeight(); i++) {
            BlockState s = level.getBlockState(new BlockPos(x, y, z));
            if (s.isAir() || s.is(BlockTags.LOGS) || s.is(BlockTags.LEAVES) || s.canBeReplaced() || s.is(BlockTags.FLOWERS)
                || s.is(BlockTags.SAPLINGS) || s.is(BlockTags.SNOW)) {
                if (!s.getFluidState().isEmpty()) {
                    return null;
                }

                y--;
                continue;
            }

            break;
        }

        BlockPos at = new BlockPos(x, y, z);
        BlockState s = level.getBlockState(at);
        if (!s.getFluidState().isEmpty() || !level.getFluidState(at.above()).isEmpty()) {
            return null;
        }

        boolean natural = s.is(BlockTags.DIRT) || s.is(BlockTags.SAND) || s.is(BlockTags.BASE_STONE_OVERWORLD) || s.is(BlockTags.SNOW)
            || s.is(net.minecraft.world.level.block.Blocks.GRAVEL) || s.is(BlockTags.TERRACOTTA) || s.is(net.minecraft.world.level.block.Blocks.CLAY)
            || s.is(BlockTags.NYLIUM) || roads.contains(at.asLong());
        if (!natural) {
            return null;
        }

        // nada feito pelo jogador logo acima do chão (até 5 blocos)
        for (int dy = 1; dy <= 5; dy++) {
            BlockState up = level.getBlockState(at.above(dy));
            if (!(up.isAir() || up.is(BlockTags.LOGS) || up.is(BlockTags.LEAVES) || up.canBeReplaced() || up.is(BlockTags.FLOWERS)
                || up.is(BlockTags.SAPLINGS) || up.is(BlockTags.SNOW) || up.is(BlockTags.REPLACEABLE_BY_TREES))) {
                return null;
            }
        }

        return y;
    }

    // tela e ações

    static MutableComponent reason(Proposal p) {
        return Lang.tr(p.reason, p.reasonArg);
    }

    static ListTag guiTag(ServerPlayer player, VillageData.Village village) {
        ListTag list = new ListTag();
        for (Proposal p : village.proposals) {
            Block block = BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath(Civilization.ID, p.block));
            CompoundTag t = new CompoundTag();
            t.putString("block", p.block);
            t.putString("name", Lang.json(block.getName(), player.registryAccess()));
            t.putString("reason", Lang.json(reason(p), player.registryAccess()));
            t.putString("by", p.by);
            t.putString("plan", p.plan);
            t.putLong("pivot", p.pivot.asLong());
            t.putInt("dist", (int)Math.sqrt(p.pivot.distSqr(village.center)));
            t.putString("size", p.sizeX + "x" + p.sizeY + "x" + p.sizeZ);
            Blueprint plan = p.plan(player.server);
            if (plan != null) {
                int blocks = 0;
                for (Blueprint.Piece piece : plan.pieces()) {
                    if (!piece.state().isAir() && !Blueprint.cost(piece.state()).isEmpty()) {
                        blocks++;
                    }
                }

                t.putInt("blocks", blocks);
            }

            list.add(t);
        }

        return list;
    }

    // `village proposal <prefeitura> <i> show|approve|refuse`
    int command(ServerPlayer player, BlockPos hall, int index, String action) {
        VillageData data = VillageData.get(player.server);
        VillageData.Village village = data.near(player.serverLevel(), hall, 2);
        if (village == null || index < 0 || index >= village.proposals.size()) {
            return 0;
        }

        if (!CityProtection.runs(player, village) && !action.equals("show")) {
            player.sendSystemMessage(Lang.tr("msg.proposal_owner").withStyle(ChatFormatting.RED));
            return 0;
        }

        Proposal p = village.proposals.get(index);
        Blueprint plan = p.plan(player.server);
        switch (action) {
            case "show" -> {
                if (plan != null) {
                    Planner.previewAt(player, plan, p.origin);
                    player.sendSystemMessage(Lang.tr("msg.proposal_shown", Component.translatable("block.civilization." + p.block), p.pivot.toShortString())
                        .withStyle(ChatFormatting.AQUA));
                }
            }
            case "refuse" -> {
                village.proposals.remove(index);
                village.refused.put(p.block, player.serverLevel().getGameTime() + REFUSE_TICKS);
                data.setDirty();
                Planner.clearPreview(player);
                player.sendSystemMessage(Lang.tr("msg.proposal_refused", Component.translatable("block.civilization." + p.block)).withStyle(ChatFormatting.YELLOW));
            }
            case "approve" -> {
                if (plan == null) {
                    village.proposals.remove(index);
                    data.setDirty();
                    return 0;
                }

                village.proposals.remove(index);
                if (!approve(player, village, p, plan)) {
                    village.proposals.add(index, p);
                } else {
                    data.setDirty();
                    Planner.clearPreview(player);
                    ConstructionManager.INSTANCE.showGhost(player);
                }
            }
            default -> {
                return 0;
            }
        }

        VillageManager.INSTANCE.reopenHall(player, village);
        return 1;
    }

    // Registra na vila o bloco de uma construção nova. Devolve como desfazer, ou null se o bloco não for de construção
    static Runnable register(VillageData.Village village, Block block, BlockPos pivot) {
        if (block == Registry.HOUSE.get()) {
            VillageData.House house = new VillageData.House(pivot);
            house.built = false;
            village.houses.add(house);
            return () -> village.houses.remove(house);
        } else if (block == Registry.WAREHOUSE.get()) {
            BlockPos before = village.warehouse;
            village.warehouse = pivot;
            return () -> village.warehouse = before;
        } else if (block instanceof WorkBlock wb) {
            BlockPos before = village.works.get(wb.job());
            village.works.put(wb.job(), pivot);
            return () -> {
                if (before == null) {
                    village.works.remove(wb.job());
                } else {
                    village.works.put(wb.job(), before);
                }
            };
        }

        return null;
    }

    // registra o bloco no lugar escolhido e começa a obra; se não der, desfaz o registro
    private static boolean approve(ServerPlayer player, VillageData.Village village, Proposal p, Blueprint plan) {
        Block block = BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath(Civilization.ID, p.block));
        // o lugar ainda está livre? (algo pode ter sido construído ali depois do pedido)
        Footprints.Rect room = Footprints.bounds(Footprints.reserve(player.server, plan, p.origin));
        Integer ground = terrain(player.serverLevel(), village, occupied(player.serverLevel(), village), p.block).fit(room.x0(), room.z0(),
            room.x1() - room.x0() + 1, room.z1() - room.z0() + 1);
        if (ground == null) {
            Proposal moved = new Proposal();
            if (!place(player.serverLevel(), village, Library.load(player.server, new Library.Ref(p.project, p.plan)), block, moved)) {
                player.sendSystemMessage(Lang.tr("msg.proposal_no_spot").withStyle(ChatFormatting.RED));
                return false;
            }

            p.origin = moved.origin;
            p.pivot = moved.pivot;
            if (p.turn != moved.turn) {
                p.turn = moved.turn;
                plan = p.plan(player.server);
            }

            p.sizeX = plan.sizeX();
            p.sizeZ = plan.sizeZ();
        }

        Runnable undo = register(village, block, p.pivot);
        if (undo == null) {
            return false;
        }

        if (!ConstructionManager.INSTANCE.start(player, plan, p.origin, p.pivot)) {
            undo.run();
            return false;
        }

        VillageManager.say(player, village.residents.get(Math.max(0, Math.min(village.mayor, village.residents.size() - 1))), Lang.tr("say.proposal_thanks", block.getName()));
        return true;
    }

}
