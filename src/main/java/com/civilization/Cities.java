package com.civilization;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.TicketType;
import net.minecraft.tags.StructureTags;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.WanderingTrader;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.phys.AABB;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Cidades de NPC (0.27.0): toda vila do mundo é uma cidade do mod, com moradores humanos, líder e clã próprios.
 *
 * - Terreno novo: a CityStructure gera as construções; quando a área carrega, a cidade é registrada aqui.
 * - Vila do Minecraft que já existia: as casas ficam (viram casas dos moradores), os villagers saem e as construções
 *   do mod são erguidas no espaço livre em volta. Villager com nome (etiqueta) nunca é removido, e vila colada numa
 *   cidade de jogador fica como está.
 *
 * Depois de criada, quem cuida dela é a CityAutonomy.
 */
final class Cities {
    static final Cities INSTANCE = new Cities();
    // raio em que villagers não existem numa cidade de NPC
    private static final int NO_VILLAGERS = 100;
    private static final TicketType<ChunkPos> TICKET = TicketType.create("civilization_cidade", Comparator.comparingLong(ChunkPos::toLong), 100);
    static final List<String> PLACES = List.of("Pedra", "Vale", "Monte", "Campo", "Serra", "Ribeira", "Porto", "Fonte", "Colina", "Clareira", "Ponte", "Rocha");
    static final List<String> OF = List.of("do Sol", "da Lua", "do Corvo", "das Flores", "do Vento", "dos Cedros", "da Raposa", "do Trovão", "das Águas",
        "da Coroa", "do Lobo", "da Estrela", "do Carvalho", "da Névoa", "do Ferreiro", "da Aurora");
    static final List<String> CLANS = List.of("Falcão", "Lobo", "Urso", "Cervo", "Raposa", "Coruja", "Leão", "Serpente", "Javali", "Corvo", "Touro", "Lince",
        "Garça", "Tigre", "Aurora", "Tempestade", "Carvalho", "Espinho", "Martelo", "Escudo");
    // vilas achadas em chunks carregados, esperando a área toda carregar
    private final Map<String, Pending> pending = new LinkedHashMap<>();
    private final Map<UUID, UUID> inside = new HashMap<>();

    private record Pending(ServerLevel level, ChunkPos chunk, StructureStart start) {
    }

    private Cities() {
    }

    // achar

    @SubscribeEvent
    public void onChunkLoad(ChunkEvent.Load event) {
        if (!(event.getLevel() instanceof ServerLevel level) || !(event.getChunk() instanceof LevelChunk chunk) || chunk.getAllStarts().isEmpty()) {
            return;
        }

        var registry = level.registryAccess().registryOrThrow(Registries.STRUCTURE);
        chunk.getAllStarts().forEach((structure, start) -> {
            if (!start.isValid()) {
                return;
            }

            boolean ours = CityStructure.ours(start);
            boolean old = !ours && Config.CONVERT_OLD_VILLAGES.get()
                && (registry.wrapAsHolder(structure).is(StructureTags.VILLAGE) || String.valueOf(registry.getKey(structure)).startsWith("minecraft:village_"));
            if (ours || old) {
                String key = level.dimension().location() + "|" + chunk.getPos().toLong();
                if (!VillageData.get(level.getServer()).worldCities.contains(key)) {
                    this.pending.put(key, new Pending(level, chunk.getPos(), start));
                }
            }
        });
    }

    @SubscribeEvent
    public void onStopped(ServerStoppedEvent event) {
        this.pending.clear();
        this.inside.clear();
    }

    @SubscribeEvent
    public void onTick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        if (server.getTickCount() % 20 == 3) {
            this.welcome(server);
        }

        if (server.getTickCount() % 20 != 11 || this.pending.isEmpty()) {
            return;
        }

        for (Map.Entry<String, Pending> e : new ArrayList<>(this.pending.entrySet())) {
            Pending p = e.getValue();
            if (!p.level.hasChunk(p.chunk.x, p.chunk.z)) {
                // descarregou antes de ficar pronta: volta quando o chunk carregar de novo
                this.pending.remove(e.getKey());
                continue;
            }

            BoundingBox box = p.start.getBoundingBox();
            boolean ours = CityStructure.ours(p.start);
            int more = ours ? 8 : 48;
            BlockPos c = box.getCenter();
            int reach = Math.min(128, Math.max(box.getXSpan(), box.getZSpan()) / 2 + more);
            p.level.getChunkSource().addRegionTicket(TICKET, new ChunkPos(c), Math.min(9, (reach >> 4) + 2), new ChunkPos(c));
            if (!ready(p.level, c.getX() - reach, c.getZ() - reach, c.getX() + reach, c.getZ() + reach)) {
                continue;
            }

            this.pending.remove(e.getKey());
            VillageData data = VillageData.get(server);
            data.worldCities.add(e.getKey());
            data.setDirty();
            Civilization.guard("an NPC city", () -> {
                if (ours) {
                    this.fromWorld(p.level, p.start);
                } else {
                    this.convert(p.level, c, p.start);
                }
            });
            // uma por vez, pra não pesar
            return;
        }
    }

    /**
     * A área já está pronta na memória? hasChunksAt e isLoaded dizem que sim assim que o jogo decide carregar, e ler um
     * bloco nessa hora para o servidor até o terreno terminar de ser gerado.
     */
    static boolean ready(ServerLevel level, int x0, int z0, int x1, int z1) {
        for (int x = x0 >> 4; x <= x1 >> 4; x++) {
            for (int z = z0 >> 4; z <= z1 >> 4; z++) {
                if (level.getChunkSource().getChunkNow(x, z) == null) {
                    return false;
                }
            }
        }

        return true;
    }

    // criar

    // tem o mínimo pra uma cidade funcionar
    static boolean enough(List<CityLayout.Placed> placed, boolean houses) {
        long homes = placed.stream().filter(p -> p.block().equals(Levels.HOUSE)).count();
        return placed.stream().anyMatch(p -> p.block().equals(Levels.HALL)) && placed.stream().anyMatch(p -> p.block().equals(Levels.HUT))
            && placed.stream().anyMatch(p -> p.block().equals("warehouse")) && (!houses || homes >= 2);
    }

    // cidade que nasceu com o terreno
    private void fromWorld(ServerLevel level, StructureStart start) {
        List<CityLayout.Placed> placed = new ArrayList<>();
        String style = "oak";
        for (StructurePiece piece : start.getPieces()) {
            if (piece instanceof CityStructure.Piece p) {
                placed.add(p.placed);
                style = p.style;
            }
        }

        if (enough(placed, true)) {
            this.found(level, placed, style, List.of(), null);
        }
    }

    // vila do Minecraft que já estava no mundo
    private VillageData.Village convert(ServerLevel level, BlockPos center, StructureStart start) {
        VillageData data = VillageData.get(level.getServer());
        BlockPos middle = VillageManager.surface(level, center.getX(), center.getZ());
        if (data.near(level, middle, NO_VILLAGERS + 28) != null) {
            // já tem uma cidade em cima dela (de jogador ou de NPC): não mexe
            return null;
        }

        for (ServerPlayer player : start == null ? List.<ServerPlayer>of() : level.players()) {
            BlockPos bed = player.getRespawnPosition();
            if (bed != null && player.getRespawnDimension() == level.dimension() && bed.closerThan(middle, NO_VILLAGERS)) {
                // o jogador mora nesta vila: a proteção da cidade trancaria a casa dele
                Civilization.LOG.info("Old village at {} is the home of {}, left as it was", middle.toShortString(), player.getScoreboardName());
                return null;
            }
        }

        List<VillageData.House> homes = start == null ? List.of() : oldHomes(level, middle);
        int beds = homes.stream().mapToInt(h -> h.beds).sum();
        String style = CityPlans.style(level.getBiome(middle).unwrapKey().map(k -> k.location().getPath()).orElse(""));
        VillageData.Village empty = new VillageData.Village();
        empty.id = UUID.randomUUID();
        Proposals.Columns columns = new Proposals.Columns(level, java.util.Set.of(), List.of());
        CityLayout.Ground ground = (x0, z0, sx, sz) -> Proposals.fits(level, empty, List.of(), x0, z0, sx, sz, 4, columns);
        var random = level.getRandom();
        List<String> wanted = CityLayout.starting(random, beds >= 8 ? 0 : (beds >= 4 ? 2 : 4));
        List<CityLayout.Placed> placed = CityLayout.plan(level.getServer(), middle, ground, random, wanted, 60);
        if (start == null) {
            return enough(placed, true) ? this.found(level, placed, style, homes, start == null ? null : start.getBoundingBox()) : null;
        }

        // vila antiga em morro ou apertada: aceita terreno cada vez mais inclinado pro que é indispensável
        for (int slope = 8; slope <= 16 && !enough(placed, false); slope += 4) {
            int steep = slope;
            CityLayout.Ground rough = (x0, z0, sx, sz) -> Proposals.fits(level, empty, List.of(), x0, z0, sx, sz, steep, columns);
            if (placed.isEmpty()) {
                placed = CityLayout.plan(level.getServer(), middle, rough, random, wanted, 60);
            }

            for (String key : List.of(Levels.HUT, "warehouse", Job.FAZENDEIRO.blockId, Job.LENHADOR.blockId)) {
                if (!placed.isEmpty() && placed.stream().noneMatch(p -> p.block().equals(key))) {
                    CityLayout.Placed p = CityLayout.add(level.getServer(), key, rough, random, placed);
                    if (p != null) {
                        placed.add(p);
                    }
                }
            }
        }

        if (!enough(placed, false)) {
            // sem armazém e sem construtor a cidade morreria de fome: melhor deixar a vila como está
            Civilization.LOG.info("Old village at {} has no room for a city, left as it was", middle.toShortString());
            return null;
        }

        return this.found(level, placed, style, homes, start == null ? null : start.getBoundingBox());
    }

    // camas da vila antiga viram casas: cada grupo de camas próximas é uma casa pronta
    private static List<VillageData.House> oldHomes(ServerLevel level, BlockPos center) {
        List<VillageData.House> out = new ArrayList<>();
        level.getPoiManager().getInRange(h -> h.is(PoiTypes.HOME), center, 96, PoiManager.Occupancy.ANY).map(r -> r.getPos()).sorted().forEach(pos -> {
            var state = level.getBlockState(pos);
            if (!(state.getBlock() instanceof BedBlock) || state.getValue(BedBlock.PART) != BedPart.HEAD) {
                return;
            }

            for (VillageData.House h : out) {
                if (h.pos.closerThan(pos, 6.0)) {
                    h.beds++;
                    return;
                }
            }

            VillageData.House h = new VillageData.House(pos.immutable());
            h.built = true;
            h.beds = 1;
            // sem planta do mod: já conta como evoluída, para ninguém tentar construir por cima
            h.level = Levels.MAX;
            out.add(h);
        });
        return out;
    }

    // ergue o que faltar, registra a cidade e faz nascer os moradores, o líder e o clã
    private VillageData.Village found(ServerLevel level, List<CityLayout.Placed> placed, String style, List<VillageData.House> homes, BoundingBox old) {
        MinecraftServer server = level.getServer();
        VillageData data = VillageData.get(server);
        VillageData.Village v = new VillageData.Village();
        v.id = UUID.randomUUID();
        v.auto = true;
        v.style = style;
        v.dimension = level.dimension();
        v.firstBuilt = true;
        v.hutGiven = true;
        v.houses.addAll(homes);
        for (CityLayout.Placed p : placed) {
            Blueprint plan = p.plan(server, style);
            if (plan == null) {
                continue;
            }

            CityPlans.paste(level, plan, p.origin(), null);
            BlockPos at = pivot(plan, p.origin(), p.block());
            BoxArea box = BoxArea.of(p.origin(), plan);
            v.buildings.add(box);
            Zones all = Zones.collect(plan, p.origin());
            if (!all.get(Marker.ENTRANCE).isEmpty()) {
                v.entrances.put(box, List.copyOf(all.get(Marker.ENTRANCE)));
            }

            v.levels.put(p.block(), 1);
            if (p.block().equals(Levels.HALL)) {
                v.center = at;
                continue;
            } else if (p.block().equals(Levels.HOUSE)) {
                VillageData.House house = new VillageData.House(at);
                house.built = true;
                house.beds = Math.max(2, beds(plan));
                v.houses.add(house);
                v.levels.remove(p.block());
                continue;
            }

            v.built.add(p.block());
            Zones zones = Zones.collect(plan, p.origin());
            if (!zones.isEmpty()) {
                v.zones.put(p.block(), zones);
            }

            if (p.block().equals(Levels.HUT)) {
                v.hut = at;
            } else if (p.block().equals("warehouse")) {
                v.warehouse = at;
                v.warehouseBox = box;
            } else {
                for (Job job : Job.values()) {
                    if (job.blockId.equals(p.block())) {
                        v.works.put(job, at);
                    }
                }
            }
        }

        if (v.center == null) {
            return null;
        }

        v.levels.put(Levels.HALL, 1);
        Random random = new Random(level.getRandom().nextLong());
        v.name = cityName(data, random);
        String sapling = BuiltInRegistries.BLOCK.getKey(CityPlans.sapling(style)).toString();
        v.references.put(Job.LENHADOR.blockId, sapling);
        stock(v, random);
        long now = level.getGameTime();
        v.autoNext = now + 20L * 60 * 3;
        v.autoHire = now + 24000L;
        v.autoChild = now + 24000L;
        data.watch(v);

        // sem villagers na cidade
        AABB area = new AABB(v.center).inflate(NO_VILLAGERS, 128, NO_VILLAGERS);
        if (old != null) {
            // vila antiga comprida: vale até a última casa dela
            area = area.minmax(AABB.of(old).inflate(16));
        }

        for (Villager villager : level.getEntities(EntityType.VILLAGER, area, e -> !e.hasCustomName())) {
            villager.discard();
        }

        int beds = v.houses.stream().mapToInt(h -> h.beds).sum();
        int people = Math.max(4, Math.min(10, beds));
        List<VillageData.Resident> list = new ArrayList<>();
        for (int i = 0; i < people; i++) {
            VillageData.Resident r = VillageManager.makeResident(random, v, i % 2 == 0);
            list.add(r);
            // na lista já aqui pro próximo não repetir o nome; os corpos nascem depois, com o cargo definido
            v.residents.add(r);
        }

        v.residents.clear();
        VillageData.Resident leader = list.stream()
            .max(Comparator.comparingInt(r -> r.attrs[Social.CHARISMA] * 2 + r.attrs[2]))
            .orElseThrow();
        list.remove(leader);
        list.add(0, leader);
        v.owner = leader.id;
        clan(server, v, leader, list, random);
        data.villages.add(v);
        list.forEach(r -> VillageManager.join(server, v, r));
        // famílias: casais sorteados sem olhar o sexo, os dois últimos ficam solteiros
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < people - 2; i++) {
            order.add(i);
        }

        java.util.Collections.shuffle(order, new java.util.Random(random.nextLong()));
        for (int k = 0; k + 1 < order.size(); k += 2) {
            int i = Math.min(order.get(k), order.get(k + 1));
            int j = Math.max(order.get(k), order.get(k + 1));
            VillageData.Resident a = v.residents.get(i);
            VillageData.Resident b = v.residents.get(j);
            a.partner = j;
            b.partner = i;
            b.last = a.last;
            Social.set(v, i, j, 90);
        }

        v.mayor = 0;
        CityAutonomy.staff(server, v);
        Civilization.guard("NPC city streets", () -> CityStreets.dress(level, v, placed));
        CityAutonomy.paveAll(level, v);
        data.setDirty();
        Civilization.LOG.info("NPC city {} founded at {} ({} buildings, {} residents, leader {})", v.name, v.center.toShortString(), placed.size(), people, leader.fullName());
        return v;
    }

    static BlockPos pivot(Blueprint plan, BlockPos origin, String key) {
        Block block = BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath(Civilization.ID, key));
        for (Blueprint.Piece p : plan.pieces()) {
            if (p.state().is(block)) {
                return origin.offset(p.pos()).immutable();
            }
        }

        return null;
    }

    private static int beds(Blueprint plan) {
        return (int)plan.pieces().stream().filter(p -> p.state().getBlock() instanceof BedBlock && p.state().getValue(BedBlock.PART) == BedPart.FOOT).count();
    }

    private static void stock(VillageData.Village v, Random random) {
        Item log = CityPlans.log(v.style).asItem();
        ItemStack[] start = {
            new ItemStack(Items.BREAD, 48 + random.nextInt(16)), new ItemStack(log, 32 + random.nextInt(32)), new ItemStack(Items.COBBLESTONE, 64),
            new ItemStack(CityPlans.sapling(v.style), 16), new ItemStack(Items.WHEAT_SEEDS, 32), new ItemStack(Items.COAL, 16 + random.nextInt(16)),
            new ItemStack(Items.IRON_INGOT, 4 + random.nextInt(8)), new ItemStack(Items.DIRT, 64), new ItemStack(Items.EMERALD, random.nextInt(6))
        };
        for (ItemStack s : start) {
            if (!s.isEmpty()) {
                Storage.insert(v.storage, s);
            }
        }
    }

    private static String cityName(VillageData data, Random random) {
        String name = "";
        for (int i = 0; i < 40; i++) {
            name = PLACES.get(random.nextInt(PLACES.size())) + " " + OF.get(random.nextInt(OF.size()));
            String n = name;
            if (data.villages.stream().noneMatch(v -> v.name.equalsIgnoreCase(n))) {
                return name;
            }
        }

        return name + " " + (data.villages.size() + 1);
    }

    // clã da cidade: o líder manda, os outros moradores são membros
    static ClanData.Clan clan(MinecraftServer server, VillageData.Village v, VillageData.Resident leader, List<VillageData.Resident> people, Random random) {
        ClanData data = ClanData.get(server);
        String base = CLANS.get(random.nextInt(CLANS.size()));
        for (int i = 0; i < 40 && data.byName(base) != null; i++) {
            base = CLANS.get(random.nextInt(CLANS.size()));
        }

        String name = base;
        for (int i = 2; data.byName(name) != null; i++) {
            name = base + " " + i;
        }

        ClanData.Clan clan = new ClanData.Clan(UUID.randomUUID(), name, leader.id);
        clan.auto = true;
        clan.tag = Clans.autoTag(name);
        // cores bem visíveis (sem branco, cinza e preto)
        clan.color = Clans.COLORS.get(3 + random.nextInt(Clans.COLORS.size() - 3));
        people.forEach(r -> clan.members.add(r.id));
        data.clans.put(clan.id, clan);
        data.setDirty();
        return clan;
    }

    // villagers e mascates

    @SubscribeEvent
    public void onJoin(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide()) {
            return;
        }

        if (event.getEntity() instanceof WanderingTrader trader) {
            // aparência humana (HumanTraderRenderer): sem os sons de villager
            trader.setSilent(true);
        } else if (event.getEntity() instanceof Villager villager && !villager.hasCustomName()) {
            for (VillageData.Village v : VillageData.get(event.getLevel().getServer()).villages) {
                if (v.auto && v.dimension == event.getLevel().dimension() && v.center.closerThan(villager.blockPosition(), NO_VILLAGERS)) {
                    event.setCanceled(true);
                    return;
                }
            }
        }
    }

    // chegada do jogador e comando

    // ao entrar numa cidade de NPC, o nome dela, do clã e do líder aparecem na tela
    private void welcome(MinecraftServer server) {
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            VillageData.Village v = VillageData.get(server).near(player.level(), player.blockPosition(), 72);
            UUID before = this.inside.get(player.getUUID());
            if (v == null || !v.auto) {
                // só esquece a cidade quando já está longe, pra não repetir na beirada
                if (before != null && VillageData.get(server).near(player.level(), player.blockPosition(), 96) == null) {
                    this.inside.remove(player.getUUID());
                }
            } else if (!v.id.equals(before)) {
                this.inside.put(player.getUUID(), v.id);
                ClanData.Clan clan = ClanData.get(server).of(v.owner);
                Component leader = Clans.name(server, v.owner);
                boolean foe = Reputation.enemy(player, v);
                MutableComponent sub = foe ? Lang.tr("city.enter_enemy").withStyle(ChatFormatting.RED) : clan == null ? Lang.tr("city.enter_no_clan", leader)
                    : Lang.tr("city.enter", Clans.prefix(clan).append(clan.label()), leader);
                player.connection.send(new ClientboundSetTitlesAnimationPacket(10, 60, 20));
                player.connection.send(new ClientboundSetSubtitleTextPacket(sub));
                player.connection.send(new ClientboundSetTitleTextPacket(Names.show(v.name).withStyle(foe ? ChatFormatting.RED : ChatFormatting.GOLD)));
            }
        }
    }

    // /civilization npc_city (op): cria uma cidade de NPC em volta de quem usou
    @SubscribeEvent
    public void onCommands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("civilization").then(Commands.literal("npc_city").requires(s -> s.hasPermission(2)).executes(c -> {
            VillageData.Village v = this.convert(c.getSource().getLevel(), BlockPos.containing(c.getSource().getPosition()), null);
            if (v == null) {
                c.getSource().sendFailure(Lang.tr("msg.npc_city_no_space"));
                return 0;
            }

            ClanData.Clan clan = ClanData.get(c.getSource().getServer()).of(v.owner);
            c.getSource().sendSuccess(() -> Lang.tr("msg.npc_city_made", v.name, clan == null ? "-" : clan.label(), Clans.name(c.getSource().getServer(), v.owner)), true);
            return 1;
        })));
    }
}
