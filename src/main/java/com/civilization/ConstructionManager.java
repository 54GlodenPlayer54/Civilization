package com.civilization;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.Map.Entry;
import java.util.function.Predicate;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.CrossCollisionBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent.Post;
import net.neoforged.neoforge.items.ItemHandlerHelper;

public final class ConstructionManager {
    static final ConstructionManager INSTANCE = new ConstructionManager();
    private static final int STEP = 2;
    private static final int REACH_SQR = 100;
    private static final int KEEP_FREE = 6;
    private static final Set<String> STRONG = Set.of("fighting", "ground", "rock", "steel");

    boolean start(ServerPlayer player, Blueprint plan, BlockPos origin, BlockPos pivot) {
        return this.start(player, Zones.strip(plan), origin, pivot, Zones.collect(plan, origin));
    }

    // obra de uma cidade de NPC, sem jogador nenhum
    boolean startAuto(ServerLevel level, VillageData.Village village, Blueprint plan, BlockPos origin, BlockPos pivot) {
        return this.start(null, level, village, Zones.strip(plan), origin, pivot, Zones.collect(plan, origin));
    }

    private boolean start(ServerPlayer player, Blueprint blueprint, BlockPos pos, BlockPos spot, Zones zones) {
        BlockPos at = pos.offset(blueprint.sizeX() / 2, 0, blueprint.sizeZ() / 2);
        VillageData.Village near = VillageData.get(player.server).near(player.serverLevel(), at, 96);
        if (near == null || !CityProtection.runs(player, near)) {
            tell(player, Lang.tr("msg.need_village", 96), ChatFormatting.RED);
            return false;
        }

        return this.start(player, player.serverLevel(), near, blueprint, pos, spot, zones);
    }

    // player = quem mandou construir (recebe os avisos), ou null nas cidades de NPC
    private boolean start(ServerPlayer player, ServerLevel level, VillageData.Village village, Blueprint blueprint, BlockPos pos, BlockPos spot, Zones zones) {
        MinecraftServer server = level.getServer();
        ConstructionData constructionData = ConstructionData.get(server);
        if (village.residents.isEmpty()) {
            tell(player, Lang.tr("msg.no_residents"), ChatFormatting.RED);
            return false;
        } else if (!village.firstBuilt && this.hasSite(server, village.id)) {
            tell(player, Lang.tr("msg.site_busy"), ChatFormatting.RED);
            return false;
        } else {
            int[] numbers;
            if (!village.firstBuilt) {
                numbers = new int[village.residents.size()];
                int n = 0;

                while (n < numbers.length) {
                    numbers[n] = n++;
                }
            } else {
                if (village.hut == null || village.builder < 0) {
                    tell(player, Lang.tr("msg.need_builder"), ChatFormatting.RED);
                    return false;
                }

                int spareBuilder = this.spareBuilder(server, village, true);
                if (spareBuilder < 0) {
                    tell(player, Lang.tr("msg.builders_busy"), ChatFormatting.RED);
                    return false;
                }

                numbers = new int[]{spareBuilder};
            }

            if (pos.getY() >= level.getMinBuildHeight() && pos.getY() + blueprint.sizeY() <= level.getMaxBuildHeight()) {
                Component text = houseRule(server, village, blueprint);
                if (text != null) {
                    tell(player, text.copy(), ChatFormatting.RED);
                    return false;
                } else {
                    BlockPos at = null;
                    VillageData.House house = null;
                    if (blueprint.pieces().stream().anyMatch(piece -> piece.state().is(Registry.HOUSE.get()))) {
                        VillageData.House home;
                        if (blueprint.level() > 1) {
                            home = Levels.houseToUpgrade(village, blueprint, spot, pos);
                            if (home == null) {
                                tell(player, Lang.tr("msg.level_no_house", blueprint.level() - 1), ChatFormatting.RED);
                                return false;
                            }
                        } else {
                            home = spot != null ? village.house(spot) : null;
                            if (home == null) {
                                home = village.houses.stream().filter(target -> !target.built).findFirst().orElse(null);
                            }
                        }

                        if (home == null) {
                            tell(player, Lang.tr("msg.place_house_first"), ChatFormatting.RED);
                            return false;
                        }

                        at = home.pos;
                        house = home;
                    }

                    Component check = Levels.check(village, blueprint, house);
                    if (check != null) {
                        tell(player, check.copy(), ChatFormatting.RED);
                        return false;
                    }

                    // nenhuma construção pode ocupar o espaço de outra, contando o último nível das duas
                    MutableComponent overlap = Footprints.check(level, village, blueprint, pos, house);
                    if (overlap != null) {
                        tell(player, overlap, ChatFormatting.RED);
                        return false;
                    }

                    // os enfeites da rua dão lugar à construção
                    CityStreets.clear(level, village, BoxArea.of(pos, blueprint));
                    BlockPos place = chestSpot(level, village, pos, blueprint);
                    if (place == null) {
                        tell(player, Lang.tr("msg.no_chest_spot"), ChatFormatting.RED);
                        return false;
                    } else {
                        level.setBlockAndUpdate(place, Blocks.CHEST.defaultBlockState().setValue(ChestBlock.FACING, Direction.WEST));
                        ConstructionData.Site site = new ConstructionData.Site();
                        site.owner = village.owner;
                        site.dimension = level.dimension();
                        site.origin = pos.immutable();
                        site.chest = place;
                        site.plan = blueprint;
                        site.village = village.id;
                        site.house = at;
                        site.crew = numbers;
                        site.zones = zones;
                        constructionData.sites.put(site.id, site);
                        HashSet<Block> blocks = new HashSet<>();
                        for (Blueprint.Piece piece : blueprint.pieces()) {
                            if (special(piece.state()) && blocks.add(piece.state().getBlock())) {
                                settle(level, site, village, piece, false);
                            }
                        }

                        VillageData.get(server).setDirty();
                        constructionData.setDirty();
                        clearOut(level, site, village);
                        this.ghost(player, site, true);
                        tell(player, Lang.tr("msg.started", Names.plan(blueprint.name())), ChatFormatting.GREEN);
                        VillageManager.say(player, village.residents.get(numbers[0]), Lang.tr("say.chest_placed", place.toShortString()));
                        if (player != null && !player.getInventory().contains(new ItemStack(Registry.MATERIALS.get()))) {
                            ItemHandlerHelper.giveItemToPlayer(player, new ItemStack(Registry.MATERIALS.get()));
                        }

                        return true;
                    }
                }
            } else {
                tell(player, Lang.tr("msg.too_high"), ChatFormatting.RED);
                return false;
            }
        }
    }

    private static Component houseRule(MinecraftServer server, VillageData.Village village, Blueprint blueprint) {
        boolean ok = false;

        for (Blueprint.Piece piece : blueprint.pieces()) {
            Block block = piece.state().getBlock();
            if (block == Registry.BUILDER_HUT.get()) {
                ok = true;
                if (village.hut == null) {
                    return Lang.tr("msg.place_block_first", block.getName());
                }
            } else {
                if (block instanceof WorkBlock workBlock && !village.works.containsKey(workBlock.job())) {
                    return Lang.tr("msg.place_block_first", block.getName());
                }

                if (block == Registry.WAREHOUSE.get() && village.warehouse == null) {
                    return Lang.tr("msg.place_block_first", block.getName());
                }
            }
        }

        return !ok && village.firstBuilt && VillageManager.hutWaiting(server, village) ? Lang.tr("msg.hut_house_first") : null;
    }

    int cancel(ServerPlayer player) {
        return this.cancel(player, siteFor(player));
    }

    // obras de uma vila, sempre na mesma ordem (a tela da cabana e a Lista de Materiais usam essa posição)
    static List<ConstructionData.Site> villageSites(MinecraftServer server, UUID village) {
        List<ConstructionData.Site> out = new ArrayList<>();
        for (ConstructionData.Site site : ConstructionData.get(server).sites.values()) {
            if (site.village.equals(village)) {
                out.add(site);
            }
        }

        out.sort(java.util.Comparator.comparing(site -> site.id.toString()));
        return out;
    }

    // obra pela posição na lista da vila da obra mais perto do jogador (index < 0 = a mais perto)
    static ConstructionData.Site pick(ServerPlayer player, int index) {
        ConstructionData.Site near = siteFor(player);
        if (near == null || index < 0) {
            return near;
        }

        List<ConstructionData.Site> list = villageSites(player.server, near.village);
        return index < list.size() ? list.get(index) : near;
    }

    int cancel(ServerPlayer player, ConstructionData.Site site) {
        ConstructionData constructionData = ConstructionData.get(player.server);
        if (site == null) {
            tell(player, Lang.tr("msg.nothing_to_cancel"), ChatFormatting.GRAY);
            return 0;
        } else if (VillageData.get(player.server).byId(site.village) instanceof VillageData.Village village && !CityProtection.runs(player, village)) {
            tell(player, Lang.tr("msg.only_founder"), ChatFormatting.RED);
            return 0;
        } else {
            this.end(player.server, constructionData, site);
            tell(player, Lang.tr("msg.cancelled"), ChatFormatting.GOLD);
            return 1;
        }
    }

    void cancelVillage(MinecraftServer server, UUID id) {
        ConstructionData constructionData = ConstructionData.get(server);

        for (ConstructionData.Site site : new ArrayList<>(constructionData.sites.values())) {
            if (site.village.equals(id)) {
                this.end(server, constructionData, site);
            }
        }
    }

    void residentRemoved(MinecraftServer server, VillageData.Village village, int n) {
        ConstructionData constructionData = ConstructionData.get(server);

        for (ConstructionData.Site site : constructionData.sites.values()) {
            if (site.village.equals(village.id)) {
                site.crew = Arrays.stream(site.crew).filter(count -> count != n).map(count -> count > n ? count - 1 : count).toArray();
                if (site.crew.length == 0) {
                    int freeBuilder = this.freeBuilder(server, village);
                    if (freeBuilder >= 0) {
                        site.crew = new int[]{freeBuilder};
                    }
                }

                constructionData.setDirty();
            }
        }
    }

    // primeira obra da vila parada porque todos morreram: quem chegou assume
    void resume(MinecraftServer server, VillageData.Village village) {
        if (!village.firstBuilt && !village.residents.isEmpty()) {
            for (ConstructionData.Site site : villageSites(server, village.id)) {
                if (site.crew.length == 0) {
                    site.crew = new int[]{0};
                    ConstructionData.get(server).setDirty();
                }
            }
        }
    }

    boolean orphaned(MinecraftServer server, VillageData.Village village) {
        return ConstructionData.get(server).sites.values().stream().anyMatch(site -> site.village.equals(village.id) && site.crew.length == 0);
    }

    void adopt(MinecraftServer server, VillageData.Village village) {
        ConstructionData constructionData = ConstructionData.get(server);

        for (ConstructionData.Site site : constructionData.sites.values()) {
            if (site.village.equals(village.id) && site.crew.length == 0) {
                int freeBuilder = this.freeBuilder(server, village);
                if (freeBuilder >= 0) {
                    site.crew = new int[]{freeBuilder};
                    constructionData.setDirty();
                }
            }
        }
    }

    // jogadores online que acompanham a obra (fantasma da planta, avisos): os da vila dela, o dono primeiro
    private static List<ServerPlayer> watchers(MinecraftServer server, ConstructionData.Site site) {
        VillageData.Village village = VillageData.get(server).byId(site.village);
        return village == null ? List.of() : CityProtection.people(server, village);
    }

    // obra mais perto do jogador, entre as de todas as vilas de que ele faz parte (a dele e as do clã ou que o permitiram)
    static ConstructionData.Site siteFor(ServerPlayer player) {
        VillageData villages = VillageData.get(player.server);
        ConstructionData.Site best = null;
        double dist = Double.MAX_VALUE;
        for (ConstructionData.Site site : ConstructionData.get(player.server).sites.values()) {
            VillageData.Village village = villages.byId(site.village);
            if (village != null && CityProtection.belongs(player, village)) {
                double d = site.dimension == player.level().dimension() ? site.chest.distSqr(player.blockPosition()) : 1.0E12;
                if (d < dist) {
                    dist = d;
                    best = site;
                }
            }
        }

        return best;
    }

    // construtor da vila que não está em nenhuma obra, ou -1
    int freeBuilder(MinecraftServer server, VillageData.Village village) {
        for (int b : village.builders()) {
            if (b < village.residents.size() && siteOf(server, village, b) == null) {
                return b;
            }
        }

        return -1;
    }

    /**
     * Construtor para começar uma obra nova: um livre ou, se não houver, um que está só ajudando
     * na obra de outro construtor (ele sai de lá). Com take=false só verifica. -1 = todos ocupados.
     */
    int spareBuilder(MinecraftServer server, VillageData.Village village, boolean take) {
        int free = this.freeBuilder(server, village);
        if (free >= 0) {
            return free;
        }

        ConstructionData data = ConstructionData.get(server);
        for (ConstructionData.Site site : data.sites.values()) {
            if (!site.village.equals(village.id)) {
                continue;
            }

            int[] builders = Arrays.stream(site.crew).filter(village::isBuilder).toArray();
            if (builders.length >= 2) {
                int helper = builders[builders.length - 1];
                if (take) {
                    site.crew = Arrays.stream(site.crew).filter(i -> i != helper).toArray();
                    data.setDirty();
                }

                return helper;
            }
        }

        return -1;
    }

    // tira um morador das equipes de obra (foi dispensado ou virou prefeito)
    void release(MinecraftServer server, VillageData.Village village, int index) {
        ConstructionData data = ConstructionData.get(server);
        for (ConstructionData.Site site : data.sites.values()) {
            if (site.village.equals(village.id) && Arrays.stream(site.crew).anyMatch(i -> i == index)) {
                site.crew = Arrays.stream(site.crew).filter(i -> i != index).toArray();
                if (site.crew.length == 0) {
                    int free = this.freeBuilder(server, village);
                    if (free >= 0) {
                        site.crew = new int[]{free};
                    }
                }

                data.setDirty();
            }
        }
    }

    private static final int APPRENTICES = 2;

    /**
     * Junta gente na obra: construtores livres (que não estão em outra obra) vêm ajudar, e o construtor
     * chama até 2 moradores sem emprego como ajudantes. Quem arrumou emprego sai da equipe.
     */
    private void recruit(ConstructionData data, ServerLevel level, ConstructionData.Site site, VillageData.Village village) {
        if (!village.firstBuilt) {
            return;
        }

        MinecraftServer server = level.getServer();
        List<Integer> crew = new ArrayList<>();
        for (int i : site.crew) {
            if (i >= 0 && i < village.residents.size() && (village.isBuilder(i) || (village.mayor != i && village.residents.get(i).job == Job.NONE))) {
                crew.add(i);
            }
        }

        boolean changed = crew.size() != site.crew.length;
        ServerPlayer owner = CityProtection.contact(server, village);
        // construtores livres ajudam a obra da vila que tem menos construtores
        for (int b : village.builders()) {
            if (b < village.residents.size() && !crew.contains(b) && siteOf(server, village, b) == null && this.fewestBuilders(server, village) == site) {
                crew.add(b);
                changed = true;
                if (owner != null) {
                    VillageManager.say(owner, village.residents.get(b), Lang.tr("say.builder_helping", Names.plan(site.plan.name())));
                }
            }
        }

        if (crew.stream().anyMatch(village::isBuilder)) {
            long helpers = crew.stream().filter(i -> !village.isBuilder(i)).count();
            for (int i = 0; i < village.residents.size() && helpers < APPRENTICES; i++) {
                VillageData.Resident r = village.residents.get(i);
                if (!crew.contains(i) && !village.isBuilder(i) && village.mayor != i && r.job == Job.NONE && !r.child() && r.hunger > 0
                    && siteOf(server, village, i) == null && VillageManager.entity(level, r.entityId) instanceof Mob) {
                    crew.add(i);
                    helpers++;
                    changed = true;
                    if (owner != null) {
                        VillageManager.say(owner, r, Lang.tr("say.apprentice_called", Names.plan(site.plan.name())));
                    }
                }
            }
        }

        if (changed) {
            site.crew = crew.stream().mapToInt(Integer::intValue).toArray();
            data.setDirty();
        }
    }

    private ConstructionData.Site fewestBuilders(MinecraftServer server, VillageData.Village village) {
        ConstructionData.Site best = null;
        long min = Long.MAX_VALUE;
        for (ConstructionData.Site site : ConstructionData.get(server).sites.values()) {
            if (site.village.equals(village.id)) {
                long n = Arrays.stream(site.crew).filter(village::isBuilder).count();
                if (n < min) {
                    min = n;
                    best = site;
                }
            }
        }

        return best;
    }

    private static VillageData.Resident lead(ConstructionData.Site site, VillageData.Village village) {
        for (int n : site.crew) {
            if (n >= 0 && n < village.residents.size()) {
                return village.residents.get(n);
            }
        }

        return null;
    }

    boolean hasSite(MinecraftServer server, UUID id) {
        return ConstructionData.get(server).sites.values().stream().anyMatch(site -> site.village.equals(id));
    }

    private static ConstructionData.Site siteOf(MinecraftServer server, VillageData.Village village, int n) {
        for (ConstructionData.Site site : ConstructionData.get(server).sites.values()) {
            if (site.village.equals(village.id) && Arrays.stream(site.crew).anyMatch(count -> count == n)) {
                return site;
            }
        }

        return null;
    }

    boolean busy(MinecraftServer server, VillageData.Village village, int n) {
        return siteOf(server, village, n) != null;
    }

    Predicate<ItemStack> material(MinecraftServer server, VillageData.Village village, int n) {
        ConstructionData.Site site = siteOf(server, village, n);
        ServerLevel level = site == null ? null : server.getLevel(site.dimension);
        if (level == null) {
            return stack -> false;
        } else {
            var costs = work(level, site).costs;
            return stack -> costs.contains(stack.getItem()) && stack.getComponentsPatch().isEmpty();
        }
    }

    Set<ToolKind> toolsFor(MinecraftServer server, VillageData.Village village, int n) {
        ConstructionData.Site site = siteOf(server, village, n);
        ServerLevel level = site != null && !site.free ? server.getLevel(site.dimension) : null;
        return (Set<ToolKind>)(level == null ? EnumSet.noneOf(ToolKind.class) : work(level, site).tools);
    }

    boolean inSite(MinecraftServer server, UUID id, BlockPos pos) {
        return ConstructionData.get(server).sites.values().stream().anyMatch(site -> site.village.equals(id) && area(site).contains(pos));
    }

    private static BoxArea area(ConstructionData.Site site) {
        return BoxArea.of(site.origin, site.plan);
    }

    int free(ServerPlayer player) {
        return this.free(player, -1);
    }

    int free(ServerPlayer player, int index) {
        // criativo pode pular materiais mesmo sem cheats/op ligados (antes o comando exigia op e falhava calado)
        if (!player.isCreative() && !player.hasPermissions(2)) {
            tell(player, Lang.tr("msg.free_creative_only"), ChatFormatting.RED);
            return 0;
        }

        ConstructionData constructionData = ConstructionData.get(player.server);
        ConstructionData.Site site = pick(player, index);
        if (site == null) {
            tell(player, Lang.tr("msg.no_site"), ChatFormatting.GRAY);
            return 0;
        } else {
            site.free = !site.free;
            constructionData.setDirty();
            tell(player, Lang.tr(site.free ? "msg.free_on" : "msg.free_off"), ChatFormatting.AQUA);
            this.materials(player, index);
            return 1;
        }
    }

    // quem pode usar os atalhos de admin: operador do servidor ou dono do mundo
    static boolean admin(ServerPlayer player) {
        return player.hasPermissions(2) || player.server.isSingleplayerOwner(player.getGameProfile());
    }

    /**
     * Botão "Construir agora" (só admin): ergue a obra inteira de uma vez, sem gastar materiais.
     * chest = baú da obra, que identifica a obra; null = a obra do jogador mais perto.
     */
    int finishNow(ServerPlayer player, BlockPos chest) {
        if (!admin(player)) {
            tell(player, Lang.tr("msg.finish_admin_only"), ChatFormatting.RED);
            return 0;
        }

        ConstructionData data = ConstructionData.get(player.server);
        ConstructionData.Site site = chest == null ? siteFor(player) : data.sites.values().stream()
            .filter(s -> s.dimension == player.level().dimension() && s.chest.equals(chest)).findFirst().orElse(null);
        ServerLevel level = site == null ? null : player.server.getLevel(site.dimension);
        VillageData villages = VillageData.get(player.server);
        VillageData.Village village = site == null ? null : villages.byId(site.village);
        if (level == null || village == null) {
            tell(player, Lang.tr("msg.no_site"), ChatFormatting.GRAY);
            return 0;
        }

        // refaz a lista do zero: a da obra em andamento pode já ter pulado flores que faltavam
        if (site.work != null) {
            for (ConstructionManager.Worker w : site.work.workers.values()) {
                w.task = null;
            }

            for (VillageData.Resident r : crew(site, village)) {
                for (UUID id : new UUID[]{r.entityId, r.pokemonId}) {
                    if (id != null && VillageManager.entity(level, id) instanceof Mob mob) {
                        level.destroyBlockProgress(mob.getId(), BlockPos.ZERO, -1);
                    }
                }
            }

            site.work = null;
        }

        clearOut(level, site, village);
        ConstructionManager.Work work = work(level, site);
        for (ConstructionManager.Task task : work.clear) {
            if (!done(level, task)) {
                // sem avisar os vizinhos: senão tochas, lanternas e portas da construção antiga caem como item
                level.setBlock(task.pos(), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                join(level, task.pos());
            }
        }

        work.clear.clear();
        for (List<ConstructionManager.Task> tasks : List.of(work.solid, work.detail)) {
            for (ConstructionManager.Task task : tasks) {
                if (!done(level, task)) {
                    put(level, work, task);
                }
            }

            tasks.clear();
        }

        BoxArea box = area(site);
        BlockPos outside = site.chest;
        String name = site.plan.name();
        boolean owner = CityProtection.belongs(player, village);
        this.complete(data, level, site, village, villages);
        // quem estava dentro da obra e ficou preso numa parede vai para onde estava o baú
        for (ServerPlayer p : level.players()) {
            if (!p.isSpectator() && box.contains(p.blockPosition()) && !level.noCollision(p)) {
                p.teleportTo(outside.getX() + 0.5, outside.getY(), outside.getZ() + 0.5);
            }
        }

        if (!owner) {
            tell(player, Lang.tr("msg.completed", Names.plan(name)), ChatFormatting.GREEN);
        }

        return 1;
    }

    int status(ServerPlayer player) {
        ConstructionData.Site site = siteFor(player);
        if (site == null) {
            tell(player, Lang.tr("msg.no_site"), ChatFormatting.GRAY);
            return 0;
        } else {
            ServerLevel level = player.server.getLevel(site.dimension);
            if (level == null) {
                return 0;
            } else {
                ConstructionManager.Work job = work(level, site);
                prune(level, job);
                int n = job.clear.size() + job.solid.size() + job.detail.size();
                tell(player, Lang.tr("msg.status", Names.plan(site.plan.name()), site.origin.toShortString(), n, site.chest.toShortString()), ChatFormatting.AQUA);
                return 1;
            }
        }
    }

    CompoundTag progress(MinecraftServer server, VillageData.Village village) {
        List<ConstructionData.Site> list = villageSites(server, village.id);
        return list.isEmpty() ? null : this.siteTag(server, village, list.get(0));
    }

    // todas as obras da vila (para a Cabana do Construtor), com progresso, o que falta e quem está construindo
    // obras paradas, para os ícones de pedido (RequestIcons): em cada baú, a ferramenta e os materiais que faltam
    void siteNeeds(MinecraftServer server, VillageData.Village village, java.util.function.Consumer<RequestIcons.Need> out) {
        for (ConstructionData.Site site : villageSites(server, village.id)) {
            ServerLevel level = server.getLevel(site.dimension);
            if (site.free || level == null || !level.isPositionEntityTicking(site.chest)) {
                continue;
            }

            ConstructionManager.Work work = work(level, site);
            for (ToolKind tool : lacking(level, site, work, village)) {
                out.accept(new RequestIcons.Need(site.chest, "site_tool_" + tool.name(), tool.stone == null ? tool.icon : tool.stone,
                    Lang.tr("need.tool", tool.label()), "chest", RequestIcons.URGENT, site.plan.name()));
            }

            if (work.missing) {
                missing(level, site, work, village).entrySet().stream().sorted(Map.Entry.<Item, Integer>comparingByValue().reversed()).limit(5)
                    .forEach(e -> out.accept(new RequestIcons.Need(site.chest, "site_" + BuiltInRegistries.ITEM.getKey(e.getKey()), e.getKey(),
                        Lang.tr("need.material", e.getValue(), e.getKey().getDescription()), "chest", RequestIcons.URGENT, site.plan.name())));
            }
        }
    }

    ListTag sitesTag(MinecraftServer server, VillageData.Village village) {
        ListTag out = new ListTag();
        for (ConstructionData.Site site : villageSites(server, village.id)) {
            CompoundTag tag = this.siteTag(server, village, site);
            if (tag != null) {
                out.add(tag);
            }
        }

        return out;
    }

    CompoundTag siteTag(MinecraftServer server, VillageData.Village village, ConstructionData.Site site) {
        ServerLevel level = server.getLevel(site.dimension);
        if (level == null) {
            return null;
        }

        ConstructionManager.Work job = work(level, site);
        prune(level, job);
        CompoundTag tag = new CompoundTag();
        tag.putString("name", site.plan.name());
        tag.putLong("chest", site.chest.asLong());
        tag.putLong("origin", site.origin.asLong());
        tag.putBoolean("free", site.free);
        tag.putInt("clear", job.clear.size());
        tag.putInt("total", job.placements);
        tag.putInt("done", job.clear.isEmpty() ? Math.max(0, job.placements - job.solid.size() - job.detail.size()) : 0);
        ListTag list = new ListTag();
        if (!site.free) {
            missing(level, site, job, village).forEach((item, number) -> {
                CompoundTag data = new CompoundTag();
                data.putString("item", BuiltInRegistries.ITEM.getKey(item).toString());
                data.putInt("count", number);
                list.add(data);
            });
        }

        tag.put("missing", list);
        ListTag found = new ListTag();
        for (ToolKind toolKind : lacking(level, site, job, village)) {
            found.add(StringTag.valueOf(Lang.json(toolKind.label(), server.registryAccess())));
        }

        tag.put("tools", found);
        ListTag crew = new ListTag();
        for (int i : site.crew) {
            if (i >= 0 && i < village.residents.size()) {
                CompoundTag c = new CompoundTag();
                c.putString("name", village.residents.get(i).fullName());
                c.putBoolean("main", village.isBuilder(i));
                crew.add(c);
            }
        }

        tag.put("crew", crew);
        if (site.house != null) {
            tag.putLong("block", site.house.asLong());
        }

        return tag;
    }

    void materials(ServerPlayer player) {
        this.materials(player, -1);
    }

    void materials(ServerPlayer player, int index) {
        ConstructionData.Site site = pick(player, index);
        if (site == null) {
            tell(player, Lang.tr("msg.no_site"), ChatFormatting.GRAY);
        } else {
            ServerLevel level = player.server.getLevel(site.dimension);
            VillageData.Village byId = VillageData.get(player.server).byId(site.village);
            if (level != null && byId != null) {
                ConstructionManager.Work job = work(level, site);
                prune(level, job);
                job.tools = tools(level, job);
                ListTag list = new ListTag();
                var toolKinds = lacking(level, site, job, byId);

                for (ToolKind toolKind : job.tools) {
                    if (toolKind.required()) {
                        String json = Lang.json(Lang.tr("gui.any_tool", toolKind.label()), player.registryAccess());
                        list.add(entry(toolKind.icon, json, 1, toolKinds.contains(toolKind) ? 1 : 0));
                    }
                }

                LinkedHashMap<Item, Integer> numberByKey = new LinkedHashMap<>();

                for (Blueprint.Piece piece : site.plan.pieces()) {
                    BlockState state = piece.state();
                    if (!state.isAir() && !special(state) && !Blueprint.isForbidden(state) && !optional(state)) {
                        ItemStack stack = Blueprint.cost(state);
                        if (!stack.isEmpty()) {
                            numberByKey.merge(stack.getItem(), stack.getCount(), Integer::sum);
                        }
                    }
                }

                Map<Item, Integer> otherNumberByKey = site.free ? Map.of() : missing(level, site, job, byId);
                numberByKey.entrySet().stream().sorted((entry, e) -> {
                    int compare = Boolean.compare(otherNumberByKey.containsKey(e.getKey()), otherNumberByKey.containsKey(entry.getKey()));
                    return compare != 0 ? compare : (Integer)e.getValue() - (Integer)entry.getValue();
                }).forEach(e -> list.add(entry((Item)e.getKey(), "", (Integer)e.getValue(), otherNumberByKey.getOrDefault(e.getKey(), 0))));
                // o que a Oficina consegue fazer: blocos básicos por item que falta, e o total para entregar no armazém
                LinkedHashMap<Item, Integer> basicsTotal = new LinkedHashMap<>();
                for (int ei = 0; ei < list.size(); ei++) {
                    CompoundTag e = list.getCompound(ei);
                    Item it = BuiltInRegistries.ITEM.get(net.minecraft.resources.ResourceLocation.parse(e.getString("item")));
                    if (!e.getString("label").isEmpty() || Workshop.plan(level, it) == null) {
                        continue;
                    }

                    int miss = e.getInt("missing");
                    Map<Item, Integer> b = Workshop.basicsFor(level, it, Math.max(1, miss));
                    e.put("craft", Workshop.basicsTag(Workshop.basicsFor(level, it, 1)));
                    e.put("craftFor", Workshop.basicsTag(b));
                    if (miss > 0) {
                        b.forEach((bi, bn) -> basicsTotal.merge(bi, bn, Integer::sum));
                    }
                }

                CompoundTag tag = new CompoundTag();
                ListTag basicsList = Workshop.basicsTag(basicsTotal);
                List<Container> wh = Storage.warehouse(level, byId);
                Map<Item, Integer> reserved = this.needs(player.server, byId);
                for (int bi = 0; bi < basicsList.size(); bi++) {
                    CompoundTag bt = basicsList.getCompound(bi);
                    Item it = BuiltInRegistries.ITEM.get(net.minecraft.resources.ResourceLocation.parse(bt.getString("item")));
                    bt.putInt("have", Math.max(0, Storage.count(wh, Storage.plain(it)) - reserved.getOrDefault(it, 0)));
                }

                tag.put("basics", basicsList);
                tag.putBoolean("workshop", Workshop.has(player.server, byId));
                tag.putString("title", site.plan.name());
                tag.putLong("chest", site.chest.asLong());
                tag.put("entries", list);
                tag.putBoolean("free", site.free);
                tag.putBoolean("admin", admin(player));
                // obras da mesma vila, para o botão de trocar de obra
                List<ConstructionData.Site> all = villageSites(player.server, site.village);
                ListTag names = new ListTag();
                for (ConstructionData.Site other : all) {
                    names.add(StringTag.valueOf(other.plan.name()));
                }

                tag.put("sites", names);
                tag.putInt("index", all.indexOf(site));
                if (byId.hut != null) {
                    tag.putLong("hut", byId.hut.asLong());
                }

                ScreenPayload.send(player, "materials", tag);
            }
        }
    }

    private static CompoundTag entry(Item item, String text, int n, int count) {
        CompoundTag tag = new CompoundTag();
        tag.putString("item", BuiltInRegistries.ITEM.getKey(item).toString());
        tag.putString("label", text);
        tag.putInt("total", n);
        tag.putInt("missing", Math.min(n, count));
        return tag;
    }

    @SubscribeEvent
    public void onServerTick(Post event) {
        MinecraftServer server = event.getServer();
        if (server.getTickCount() % 2 == 0) {
            ConstructionData constructionData = ConstructionData.get(server);

            for (ConstructionData.Site site : new ArrayList<>(constructionData.sites.values())) {
                ServerLevel level = server.getLevel(site.dimension);
                if (level != null && level.isPositionEntityTicking(site.chest)) {
                    Civilization.guard("a construction site", () -> this.update(constructionData, level, site));
                }

            }

            // cada jogador da vila vê a planta da obra mais perto dele
            if (server.getTickCount() % 60 == 0 && !constructionData.sites.isEmpty()) {
                for (ServerPlayer player : server.getPlayerList().getPlayers()) {
                    ConstructionData.Site near = siteFor(player);
                    if (near != null) {
                        Civilization.guard("a construction preview", () -> this.ghost(player, near, false));
                    }
                }
            }
        }
    }

    private void update(ConstructionData constructionData, ServerLevel level, ConstructionData.Site site) {
        VillageData villageData = VillageData.get(level.getServer());
        VillageData.Village byId = villageData.byId(site.village);
        if (byId == null) {
            this.end(level.getServer(), constructionData, site);
        } else {
            ConstructionManager.Work job = work(level, site);
            ServerPlayer player = CityProtection.contact(level.getServer(), byId);
            job.chestTimer += 2;
            if (job.chestTimer >= 40) {
                job.chestTimer = 0;
                prune(level, job);
                job.tools = tools(level, job);
                if (!site.free && level.getBlockEntity(site.chest) instanceof Container chest) {
                    // só quem está ao lado do baú pega o que falta; os outros andam até ele ou até o armazém (Errands)
                    for (int i : site.crew) {
                        if (i < byId.residents.size() && VillageManager.entity(level, byId.residents.get(i).entityId) instanceof Mob m
                            && Errands.beside(m.blockPosition(), site.chest) && !Life.talking(byId.residents.get(i))
                            && this.shop(level, byId, i, List.of(chest), true)) {
                            villageData.setDirty();
                        }
                    }
                }
            }

            if (level.getGameTime() % 100L == 0L) {
                this.recruit(constructionData, level, site, byId);
            }

            boolean firstBuilt = byId.firstBuilt;
            ArrayList<ConstructionManager.Active> actives = new ArrayList<>();

            for (int index : site.crew) {
                if (index < byId.residents.size()) {
                    VillageData.Resident resident = byId.residents.get(index);
                    if (Sleep.bedtime(level, byId, resident)) {
                        // à noite os construtores (e os Pokémon deles) param e vão dormir
                        continue;
                    }

                    if (Errands.active(resident)) {
                        // foi buscar ou guardar alguma coisa a pé (o Pokémon vai junto)
                        continue;
                    }

                    if (!Life.talking(resident) && !Life.busy(resident) && VillageManager.entity(level, resident.entityId) instanceof Mob mob) {
                        int n = resident.hunger == 0 ? 2 : 1;
                        // construtor coloca um bloco a cada 4 ticks; ajudante sem emprego a cada 8 (dobro da velocidade da 0.13.0)
                        int count = !firstBuilt ? 10 : (byId.isBuilder(index) ? 4 : 8);
                        // força do morador: 2% por ponto acima/abaixo de 10
                        actives.add(new ConstructionManager.Active(mob, Math.max(1, Math.round(n * count * Stats.work(resident, Job.NONE))), resident, false));
                    }

                    if (VillageManager.entity(level, resident.pokemonId) instanceof Mob body) {
                        actives.add(new ConstructionManager.Active(body, fast(body) ? (firstBuilt ? 3 : 8) : (firstBuilt ? 5 : 12), resident, true));
                    }
                }
            }

            HashSet hashSet = new HashSet();

            for (ConstructionManager.Active active : actives) {
                ConstructionManager.Worker worker = job.workers.get(active.mob().getUUID());
                if (worker != null && worker.task != null) {
                    hashSet.add(worker.task);
                }
            }

            boolean ok = false;

            for (ConstructionManager.Active active : actives) {
                ConstructionManager.Worker worker = job.workers.computeIfAbsent(active.mob().getUUID(), id -> new ConstructionManager.Worker());
                this.drive(constructionData, level, site, byId, job, worker, hashSet, active);
                ok |= worker.task != null;
            }

            if (job.clear.isEmpty() && job.solid.isEmpty() && job.detail.isEmpty()) {
                this.complete(constructionData, level, site, byId, villageData);
            } else {
                if (job.noticeTimer > 0) {
                    job.noticeTimer -= 2;
                } else if (player != null && !ok) {
                    var toolKinds = lacking(level, site, job, byId);
                    MutableComponent text = !toolKinds.isEmpty()
                        ? Lang.tr("say.need_tool", ((ToolKind)toolKinds.iterator().next()).label())
                        : (job.missing && !missing(level, site, job, byId).isEmpty() ? Lang.tr("say.out_of_material", site.chest.toShortString()) : null);
                    if (text != null) {
                        VillageData.Resident resident = lead(site, byId);
                        if (resident != null) {
                            VillageManager.say(player, resident, text);
                            Requests.note(resident, text, Life.now());
                        }

                        job.noticeTimer = 1200;
                    }
                }
            }
        }
    }

    private static Set<ToolKind> tools(ServerLevel level, ConstructionManager.Work work) {
        EnumSet noneOf = EnumSet.noneOf(ToolKind.class);

        for (ConstructionManager.Task task : work.clear) {
            ToolKind forBlock = ToolKind.forBlock(level.getBlockState(task.pos()));
            if (forBlock != null) {
                noneOf.add(forBlock);
            }
        }

        return noneOf;
    }

    private static Set<ToolKind> lacking(ServerLevel level, ConstructionData.Site site, ConstructionManager.Work work, VillageData.Village village) {
        EnumSet noneOf = EnumSet.noneOf(ToolKind.class);
        if (site.free) {
            return noneOf;
        } else {
            for (ToolKind toolKind : work.tools) {
                if (toolKind.required() && crew(site, village).stream().noneMatch(resident -> resident.has(toolKind::matches))
                    && Storage.count(stores(level, site, village), toolKind::matches) == 0) {
                    noneOf.add(toolKind);
                }
            }

            return noneOf;
        }
    }

    private static List<VillageData.Resident> crew(ConstructionData.Site site, VillageData.Village village) {
        ArrayList arrayList = new ArrayList();

        for (int n : site.crew) {
            if (n < village.residents.size()) {
                arrayList.add(village.residents.get(n));
            }
        }

        return arrayList;
    }

    private static List<Container> stores(ServerLevel level, ConstructionData.Site site, VillageData.Village village) {
        ArrayList arrayList = new ArrayList();
        if (level.getBlockEntity(site.chest) instanceof Container container) {
            arrayList.add(container);
        }

        arrayList.addAll(VillageLife.warehouse(level.getServer(), level, village));
        return arrayList;
    }

    // baú da obra em que o morador trabalha (null = não trabalha em obra, ou é de graça)
    BlockPos chestOf(MinecraftServer server, VillageData.Village village, int index) {
        ConstructionData.Site site = siteOf(server, village, index);
        return site == null || site.free ? null : site.chest;
    }

    // o baú de alguma obra da vila, para quando ainda não há armazém
    BlockPos anyChest(ServerLevel level, VillageData.Village village) {
        for (ConstructionData.Site site : villageSites(level.getServer(), village.id)) {
            if (!site.free && site.dimension == level.dimension() && level.isLoaded(site.chest) && level.getBlockEntity(site.chest) instanceof Container) {
                return site.chest;
            }
        }

        return null;
    }

    // o construtor não tem mais nada para fazer com o que carrega
    boolean idle(MinecraftServer server, VillageData.Village village, int index) {
        ConstructionData.Site site = siteOf(server, village, index);
        if (site == null || site.work == null) {
            return true;
        }

        ConstructionManager.Worker worker = site.work.workers.get(village.residents.get(index).entityId);
        return worker != null && worker.idle;
    }

    /**
     * O construtor pega (really = true) ou só confere (false) o que falta para ele em `from`: o baú da obra ou o
     * armazém, onde ele precisa estar. Cada um da equipe carrega a sua parte dos materiais.
     */
    boolean shop(ServerLevel level, VillageData.Village village, int index, List<Container> from, boolean really) {
        ConstructionData.Site site = siteOf(level.getServer(), village, index);
        if (site == null || site.free || site.dimension != level.dimension()) {
            return false;
        }

        VillageData.Resident res = village.residents.get(index);
        ConstructionManager.Work work = work(level, site);
        boolean any = false;
        for (ToolKind kind : work.tools) {
            if (!res.has(kind::matches) && Storage.space(res.items) && Storage.count(from, kind::matches) > 0) {
                if (!really) {
                    return true;
                }

                Storage.insert(res.items, Storage.takeOne(from, kind::matches));
                any = true;
                ServerPlayer owner = CityProtection.contact(level.getServer(), village);
                if (owner != null && kind.required()) {
                    VillageManager.say(owner, res, Lang.tr("say.got_tool", kind.label()));
                }
            }
        }

        if (!really && !this.idle(level.getServer(), village, index)) {
            return false;
        }

        int crew = Math.max(1, crew(site, village).size());
        for (Entry<Item, Integer> e : needed(level, work).entrySet()) {
            Item item = e.getKey();
            int missing = e.getValue() - carried(site, village, item);
            int part = (e.getValue() + crew - 1) / crew - Storage.count(res.items, Storage.plain(item));
            int n = Math.min(Math.min(missing, part), room(res.items, item));
            if (n <= 0 || Storage.count(from, Storage.plain(item)) == 0) {
                continue;
            }

            if (!really) {
                return true;
            }

            int got = Storage.remove(from, Storage.plain(item), n);
            while (got > 0) {
                ItemStack stack = new ItemStack(item, Math.min(got, item.getDefaultMaxStackSize()));
                got -= stack.getCount();
                Storage.insert(res.items, stack);
                if (!stack.isEmpty()) {
                    Storage.insert(from, stack);
                }
            }

            any = true;
        }

        return any;
    }

    private static int room(Container container, Item item) {
        int defaultMaxStackSize = item.getDefaultMaxStackSize();
        int n = Math.max(0, Storage.freeSlots(container) - 6) * defaultMaxStackSize;

        for (int i = 0; i < 36; i++) {
            ItemStack stack = container.getItem(i);
            if (Storage.plain(item).test(stack)) {
                n += Math.max(0, defaultMaxStackSize - stack.getCount());
            }
        }

        return n;
    }

    private static int carried(ConstructionData.Site site, VillageData.Village village, Item item) {
        int n = site.stock.getOrDefault(item, 0);

        for (VillageData.Resident resident : crew(site, village)) {
            n += Storage.count(resident.items, Storage.plain(item));
        }

        return n;
    }

    private static Map<Item, Integer> needed(ServerLevel level, ConstructionManager.Work work) {
        LinkedHashMap<Item, Integer> numberByKey = new LinkedHashMap<>();

        for (List<ConstructionManager.Task> tasks : List.of(work.solid, work.detail)) {
            for (ConstructionManager.Task task : tasks) {
                if (!optional(task.piece().state()) && !matches(level.getBlockState(task.pos()), task.piece().state())
                    && !buried(level.getBlockState(task.pos()), task.piece())) {
                    ItemStack stack = Blueprint.cost(task.piece().state());
                    if (!stack.isEmpty()) {
                        numberByKey.merge(stack.getItem(), stack.getCount(), Integer::sum);
                    }
                }
            }
        }

        return numberByKey;
    }

    // o que falta de verdade: não está com a equipe, nem no baú da obra, nem no armazém
    private static Map<Item, Integer> missing(ServerLevel level, ConstructionData.Site site, ConstructionManager.Work work, VillageData.Village village) {
        var numberByKey = needed(level, work);

        List<Container> stores = stores(level, site, village);
        for (Item item : new ArrayList<>(numberByKey.keySet())) {
            int n = (Integer)numberByKey.get(item) - carried(site, village, item) - Storage.count(stores, Storage.plain(item));
            if (n > 0) {
                numberByKey.put(item, n);
            } else {
                numberByKey.remove(item);
            }
        }

        return numberByKey;
    }

    private void drive(
        ConstructionData constructionData,
        ServerLevel level,
        ConstructionData.Site site,
        VillageData.Village village,
        ConstructionManager.Work work,
        ConstructionManager.Worker worker,
        Set<ConstructionManager.Task> tasks,
        ConstructionManager.Active active
    ) {
        Mob mob = active.mob();
        BoxArea boxArea = area(site);
        boolean contains = boxArea.contains(mob.blockPosition());
        if (worker.cooldown > 0) {
            worker.cooldown -= 2;
        }

        if (worker.task == null) {
            if (worker.cooldown <= 0) {
                worker.task = pick(level, site, village, work, tasks, active);
                worker.idle = worker.task == null;
                worker.waited = 0;
                worker.progress = 0;
                worker.stand = null;
                if (worker.task == null) {
                    worker.cooldown = 20;
                } else {
                    work.missing = false;
                    tasks.add(worker.task);
                }
            }

            if (worker.task == null) {
                if (contains && !Walking.walking(mob)) {
                    BlockPos pos = stand(level, site, mob.blockPosition(), mob);
                    if (pos != null) {
                        Walking.go(mob, pos, boxArea);
                    }
                }

                return;
            }
        }

        BlockPos spot = worker.task.pos();
        double amount = spot.getX() + 0.5 - mob.getX();
        double d = spot.getZ() + 0.5 - mob.getZ();
        if (contains || amount * amount + d * d > 100.0) {
            if (worker.stand == null) {
                worker.stand = stand(level, site, spot, mob);
            }

            if (worker.stand != null && (contains || !mob.blockPosition().closerThan(worker.stand, 2.5))) {
                if (worker.waited % 20 == 0) {
                    Walking.go(mob, worker.stand, boxArea);
                }

                worker.waited += 2;
                if (worker.waited <= 600 || Walking.walking(mob)) {
                    return;
                }

                // não consegue chegar ao lado da obra: trabalha de onde está, se for perto, ou procura outro lugar
                if (amount * amount + d * d > 400.0) {
                    worker.stand = null;
                    worker.waited = 0;
                    return;
                }
            }
        }

        if (worker.cooldown <= 0) {
            Walking.stop(mob);
            mob.getLookControl().setLookAt(spot.getX() + 0.5, spot.getY() + 0.5, spot.getZ() + 0.5);
            if (worker.task.clearing()) {
                this.mine(constructionData, level, site, village, work, worker, active);
            } else {
                ItemStack stack = Blueprint.cost(worker.task.piece().state());
                if (place(level, site, village, work, worker.task, active.trainer())) {
                    work.solid.remove(worker.task);
                    work.detail.remove(worker.task);
                    if (!stack.isEmpty()) {
                        show(level, active, new ItemStack(stack.getItem()));
                    }

                    mob.swing(InteractionHand.MAIN_HAND);
                    constructionData.setDirty();
                }

                worker.task = null;
                worker.cooldown = active.delay();
            }
        }
    }

    private static void show(ServerLevel level, ConstructionManager.Active active, ItemStack stack) {
        if (!active.pokemon()) {
            active.mob().setItemSlot(EquipmentSlot.MAINHAND, stack);
            active.trainer().showing = level.getGameTime() + 40L;
        }
    }

    private void mine(
        ConstructionData constructionData,
        ServerLevel level,
        ConstructionData.Site site,
        VillageData.Village village,
        ConstructionManager.Work work,
        ConstructionManager.Worker worker,
        ConstructionManager.Active active
    ) {
        Mob mob = active.mob();
        BlockPos pos = worker.task.pos();
        BlockState state = level.getBlockState(pos);
        ToolKind forBlock = ToolKind.forBlock(state);
        ItemStack stack = ItemStack.EMPTY;
        if (forBlock != null && !active.pokemon() && active.trainer().hold(forBlock::matches)) {
            stack = active.trainer().hand();
        }

        if (!done(level, worker.task) && (forBlock == null || !forBlock.required() || site.free || !stack.isEmpty())) {
            if (!stack.isEmpty()) {
                show(level, active, stack);
            }

            float hardness = Math.max(0.0F, state.getDestroySpeed(level, pos));
            int n = breakTicks(level, state, hardness, stack);
            if (active.trainer().hunger == 0) {
                n *= 2;
            }

            if (!active.pokemon()) {
                n = Math.max(1, Math.round(n * Stats.work(active.trainer(), Job.NONE)));
            }

            worker.progress += 2;
            if (worker.progress < n) {
                level.destroyBlockProgress(mob.getId(), pos, worker.progress * 10 / n);
                if (worker.progress % 8 == 2) {
                    mob.swing(InteractionHand.MAIN_HAND);
                }
            } else {
                level.destroyBlockProgress(mob.getId(), pos, -1);
                if (state.getFluidState().isEmpty()) {
                    if (!site.free) {
                        for (ItemStack held : Block.getDrops(whole(state), level, pos, null, mob, stack)) {
                            pickUp(level, site, village, active.trainer(), mob.blockPosition(), held);
                        }

                        if (!stack.isEmpty() && hardness > 0.0F) {
                            stack.hurtAndBreak(1, level, mob, item -> {});
                            active.trainer().items.setChanged();
                        }
                    }

                    level.levelEvent(2001, pos, Block.getId(state));
                }

                level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
                mob.swing(InteractionHand.MAIN_HAND);
                work.clear.remove(worker.task);
                constructionData.setDirty();
                worker.task = null;
                worker.cooldown = 2;
            }
        } else {
            if (done(level, worker.task)) {
                work.clear.remove(worker.task);
            }

            level.destroyBlockProgress(mob.getId(), pos, -1);
            worker.task = null;
        }
    }

    /**
     * Tempo para quebrar um bloco igual ao de um jogador segurando a mesma ferramenta:
     * velocidade da ferramenta + Eficiência (nível² + 1), dividido pela dureza; x30 com a ferramenta
     * certa, x100 sem ela. Sem ferramenta é a mão.
     */
    static int breakTicks(ServerLevel level, BlockState state, float hardness, ItemStack tool) {
        if (hardness <= 0.0F) {
            return 2;
        }

        float speed = tool.isEmpty() ? 1.0F : tool.getDestroySpeed(state);
        if (speed > 1.0F && !tool.isEmpty()) {
            int eff = level.registryAccess()
                .lookupOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT)
                .get(net.minecraft.world.item.enchantment.Enchantments.EFFICIENCY)
                .map(h -> tool.getEnchantments().getLevel(h))
                .orElse(0);
            if (eff > 0) {
                speed += eff * eff + 1;
            }
        }

        boolean right = !state.requiresCorrectToolForDrops() || (!tool.isEmpty() && tool.isCorrectToolForDrops(state));
        float perTick = speed / hardness / (right ? 30.0F : 100.0F);
        if (perTick >= 1.0F) {
            return 2;
        }

        return Math.max(2, Math.min(1200, (int)Math.ceil(1.0F / perTick)));
    }

    private static void pickUp(ServerLevel level, ConstructionData.Site site, VillageData.Village village, VillageData.Resident resident, BlockPos at, ItemStack stack) {
        Storage.insert(resident.items, stack);
        if (!stack.isEmpty()) {
            // mochila cheia: cai no chão, ao lado de quem quebrou
            Block.popResource(level, at, stack);
        }
    }

    private static BlockPos stand(ServerLevel level, ConstructionData.Site site, BlockPos pos, Mob mob) {
        BoxArea boxArea = area(site);
        int n = Math.floorMod(mob.getUUID().hashCode(), 5) - 2;
        int count = Math.max(boxArea.min().getX(), Math.min(boxArea.max().getX(), pos.getX()));
        int index = Math.max(boxArea.min().getZ(), Math.min(boxArea.max().getZ(), pos.getZ()));
        ArrayList<BlockPos> poses = new ArrayList<>(
            List.of(
                new BlockPos(boxArea.min().getX() - 2, 0, index + n),
                new BlockPos(boxArea.max().getX() + 2, 0, index + n),
                new BlockPos(count + n, 0, boxArea.min().getZ() - 2),
                new BlockPos(count + n, 0, boxArea.max().getZ() + 2)
            )
        );
        poses.sort(Comparator.comparingDouble(spot -> Math.pow(spot.getX() - pos.getX(), 2.0) + Math.pow(spot.getZ() - pos.getZ(), 2.0)));
        Pathfinder.Terrain terrain = Walking.terrain(level, null);
        int total = floorLevel(site.origin, site.plan);

        for (BlockPos spot : poses) {
            for (int size : new int[]{0, 1, -1, 2, -2, 3, -3}) {
                BlockPos at = new BlockPos(spot.getX(), total + size, spot.getZ());
                if (!at.equals(site.chest) && Pathfinder.standable(terrain, at.getX(), at.getY(), at.getZ())) {
                    return at;
                }
            }
        }

        return null;
    }

    private static int floorLevel(BlockPos pos, Blueprint blueprint) {
        return pos.getY() + blueprint.ground() + 1;
    }

    private static void clearOut(ServerLevel level, ConstructionData.Site site, VillageData.Village village) {
        BoxArea boxArea = area(site);

        for (VillageData.Resident resident : village.residents) {
            for (UUID id : resident.bodies()) {
                if (id != null && VillageManager.entity(level, id) instanceof Mob mob && boxArea.contains(mob.blockPosition())) {
                    Walking.stop(mob);
                    BlockPos pos = stand(level, site, mob.blockPosition(), mob);
                    if (pos != null) {
                        Walking.go(mob, pos, null);
                    }
                }
            }
        }
    }

    private static ConstructionManager.Work work(ServerLevel level, ConstructionData.Site site) {
        if (site.work != null) {
            return site.work;
        } else {
            ConstructionManager.Work work = new ConstructionManager.Work();

            for (Blueprint.Piece piece : site.plan.pieces()) {
                BlockPos pos = site.origin.offset(piece.pos());
                BlockState state = piece.state();
                if (!special(state)) {
                    work.byPos.put(pos, piece);
                    work.clear.add(new ConstructionManager.Task(pos, piece, true));
                    if (!state.isAir() && !Blueprint.isSecondHalf(state) && !Blueprint.isForbidden(state)) {
                        ItemStack stack = Blueprint.cost(state);
                        if (!stack.isEmpty()) {
                            work.costs.add(stack.getItem());
                        }

                        work.placements++;
                        boolean ok = state.isCollisionShapeFullBlock(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                        (ok ? work.solid : work.detail).add(new ConstructionManager.Task(pos, piece, false));
                    }
                }
            }

            Comparator thenComparingInt = Comparator.<ConstructionManager.Task>comparingInt(task -> task.pos().getY())
                .thenComparingInt(task -> task.pos().getZ())
                .thenComparingInt(task -> task.pos().getX());
            work.clear.sort(Comparator.comparingInt(task -> -task.pos().getY()));
            work.solid.sort(thenComparingInt);
            work.detail.sort(thenComparingInt);
            site.work = work;
            prune(level, work);
            work.tools = tools(level, work);
            return work;
        }
    }

    private static boolean special(BlockState state) {
        return state.is(Registry.TOWN_HALL.get())
            || state.is(Registry.BUILDER_HUT.get())
            || state.getBlock() instanceof WorkBlock
            || state.getBlock() instanceof VillageBlock;
    }

    // decoração opcional (flores, grama alta, samambaia, azaleia): só é colocada se o item estiver disponível
    static boolean optional(BlockState state) {
        return state.is(net.minecraft.tags.BlockTags.FLOWERS) || state.is(net.minecraft.tags.BlockTags.SMALL_FLOWERS)
            || state.is(net.minecraft.tags.BlockTags.TALL_FLOWERS) || state.is(Blocks.SHORT_GRASS) || state.is(Blocks.TALL_GRASS)
            || state.is(Blocks.FERN) || state.is(Blocks.LARGE_FERN) || state.is(Blocks.AZALEA) || state.is(Blocks.FLOWERING_AZALEA)
            || state.is(Blocks.DEAD_BUSH);
    }

    // terra e grama contam como o mesmo bloco (a terra vira grama sozinha); caminho e terra arada já prontos também servem
    private static boolean soil(BlockState state) {
        return state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT) || state.is(Blocks.COARSE_DIRT) || state.is(Blocks.PODZOL)
            || state.is(Blocks.MYCELIUM) || state.is(Blocks.ROOTED_DIRT);
    }

    // o mesmo bloco, mas virado para outro lado: degrau de telhado, viga ou alçapão que a obra precisa refazer
    private static boolean turned(BlockState now, BlockState want) {
        Block block = want.getBlock();
        if (block instanceof net.minecraft.world.level.block.StairBlock || block instanceof net.minecraft.world.level.block.TrapDoorBlock) {
            return now.getValue(BlockStateProperties.HORIZONTAL_FACING) != want.getValue(BlockStateProperties.HORIZONTAL_FACING)
                || now.getValue(BlockStateProperties.HALF) != want.getValue(BlockStateProperties.HALF);
        }

        if (block instanceof BedBlock) {
            return now.getValue(BlockStateProperties.HORIZONTAL_FACING) != want.getValue(BlockStateProperties.HORIZONTAL_FACING)
                || now.getValue(BlockStateProperties.BED_PART) != want.getValue(BlockStateProperties.BED_PART);
        }

        return want.is(net.minecraft.tags.BlockTags.LOGS) && want.hasProperty(BlockStateProperties.AXIS)
            && now.getValue(BlockStateProperties.AXIS) != want.getValue(BlockStateProperties.AXIS);
    }

    // terra da camada de baixo da planta: areia, pedra ou cascalho que já estão ali servem (ninguém vê)
    private static boolean buried(BlockState now, Blueprint.Piece piece) {
        return piece.pos().getY() == 0 && piece.state().is(Blocks.DIRT)
            && (now.is(net.minecraft.tags.BlockTags.BASE_STONE_OVERWORLD) || now.is(net.minecraft.tags.BlockTags.SAND)
                || now.is(net.minecraft.tags.BlockTags.TERRACOTTA) || now.is(Blocks.SANDSTONE) || now.is(Blocks.RED_SANDSTONE)
                || now.is(Blocks.GRAVEL) || now.is(Blocks.CLAY) || now.is(Blocks.COBBLESTONE) || now.is(Blocks.SNOW_BLOCK));
    }

    // bloco com dados que a obra não pode tirar: baú com coisas dentro, estante com livro, máquinas de outros mods..
    private static boolean keeps(ServerLevel level, BlockPos pos, BlockState now) {
        BlockEntity be = level.getBlockEntity(pos);
        if (be == null) {
            return false;
        }

        if (be instanceof net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity box && box.getLootTable() != null) {
            return true;
        }

        if (be instanceof Container box) {
            return !box.isEmpty();
        }

        Block block = now.getBlock();
        boolean plain = block instanceof BedBlock || block instanceof net.minecraft.world.level.block.CampfireBlock
            || block instanceof net.minecraft.world.level.block.AbstractBannerBlock || block instanceof net.minecraft.world.level.block.BellBlock
            || block instanceof net.minecraft.world.level.block.LecternBlock && !now.getValue(BlockStateProperties.HAS_BOOK);
        return !plain;
    }

    // portas e camas: as duas metades caem juntas, mas só uma delas solta o item; é essa que conta
    private static BlockState whole(BlockState state) {
        if (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)) {
            return state.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.LOWER);
        }

        return state.hasProperty(BlockStateProperties.BED_PART) ? state.setValue(BlockStateProperties.BED_PART, BedPart.HEAD) : state;
    }

    private static boolean matches(BlockState state, BlockState current) {
        if (soil(current) && (soil(state) || current.is(Blocks.GRASS_BLOCK) && (state.is(Blocks.DIRT_PATH) || state.is(Blocks.FARMLAND)))) {
            return true;
        }

        if (current.is(Blocks.FARMLAND) && state.is(Blocks.FARMLAND) || current.is(Blocks.DIRT_PATH) && state.is(Blocks.DIRT_PATH)) {
            return true;
        }

        return state.getBlock() != current.getBlock() || turned(state, current)
            ? false
            : !current.hasProperty(BlockStateProperties.SLAB_TYPE)
                || state.getValue(BlockStateProperties.SLAB_TYPE) == current.getValue(BlockStateProperties.SLAB_TYPE);
    }

    private static boolean done(ServerLevel level, ConstructionManager.Task task) {
        BlockState state = level.getBlockState(task.pos());
        BlockState current = task.piece().state();
        if (matches(state, current) || buried(state, task.piece())) {
            return true;
        } else {
            return task.clearing()
                ? state.isAir()
                    || special(state)
                    || !current.isAir() && state.canBeReplaced()
                    || keeps(level, task.pos(), state)
                    || state.getBlock().defaultDestroyTime() < 0.0F && state.getFluidState().isEmpty()
                : !state.isAir() && !state.canBeReplaced();
        }
    }

    private static void prune(ServerLevel level, ConstructionManager.Work work) {
        work.clear.removeIf(task -> done(level, task));
        if (work.clear.isEmpty()) {
            work.solid.removeIf(task -> done(level, task));
            work.detail.removeIf(task -> done(level, task));
        }
    }

    private static boolean affordable(ConstructionData.Site site, VillageData.Resident resident, BlockState state) {
        if (site.free) {
            return true;
        } else {
            ItemStack stack = Blueprint.cost(state);
            return stack.isEmpty() || site.stock.getOrDefault(stack.getItem(), 0) + Storage.count(resident.items, Storage.plain(stack.getItem())) >= stack.getCount();
        }
    }

    private static ConstructionManager.Task pick(
        ServerLevel level,
        ConstructionData.Site site,
        VillageData.Village village,
        ConstructionManager.Work work,
        Set<ConstructionManager.Task> tasks,
        ConstructionManager.Active active
    ) {
        var otherTasks = !work.clear.isEmpty() ? work.clear : (!work.solid.isEmpty() ? work.solid : work.detail);
        var iterator = otherTasks.iterator();

        ConstructionManager.Task task;
        while (true) {
            if (!iterator.hasNext()) {
                return null;
            }

            task = (ConstructionManager.Task)iterator.next();
            if (done(level, task)) {
                iterator.remove();
            } else if (!tasks.contains(task)) {
                if (task.clearing()) {
                    ToolKind toolKind = site.free ? null : ToolKind.forBlock(level.getBlockState(task.pos()));
                    if (toolKind == null || !toolKind.required() || !active.pokemon() && active.trainer().has(toolKind::matches)) {
                        break;
                    }
                } else {
                    if (affordable(site, active.trainer(), task.piece().state())) {
                        break;
                    }

                    if (optional(task.piece().state())) {
                        // flores e plantinhas são opcionais: sem o item, a obra segue sem elas
                        ItemStack plant = Blueprint.cost(task.piece().state());
                        if (carried(site, village, plant.getItem()) < plant.getCount()) {
                            iterator.remove();
                        }

                        continue;
                    }

                    work.missing = true;
                }
            }
        }

        return task;
    }

    private static void pay(ConstructionData.Site site, VillageData.Village village, VillageData.Resident resident, ItemStack stack) {
        // cada um gasta só o que está na própria mochila (ver affordable)
        int n = stack.getCount() - Storage.remove(List.of(resident.items), Storage.plain(stack.getItem()), stack.getCount());
        if (n > 0) {
            site.stock.merge(stack.getItem(), -n, Integer::sum);
            if (site.stock.get(stack.getItem()) <= 0) {
                site.stock.remove(stack.getItem());
            }
        }
    }

    private static boolean place(
        ServerLevel level,
        ConstructionData.Site site,
        VillageData.Village village,
        ConstructionManager.Work work,
        ConstructionManager.Task task,
        VillageData.Resident resident
    ) {
        if (done(level, task)) {
            return false;
        } else {
            BlockPos pos = task.pos();
            BlockState state = task.piece().state();
            if (!affordable(site, resident, state)) {
                return false;
            } else {
                if (!site.free) {
                    ItemStack stack = Blueprint.cost(state);
                    if (!stack.isEmpty()) {
                        pay(site, village, resident, stack);
                        if (stack.is(Items.LAVA_BUCKET)) {
                            pickUp(level, site, village, resident, pos, new ItemStack(Items.BUCKET));
                        }
                    }
                }

                put(level, work, task);
                SoundType soundType = state.getSoundType(level, pos, null);
                level.playSound(null, pos, soundType.getPlaceSound(), SoundSource.BLOCKS, (soundType.getVolume() + 1.0F) / 2.0F, soundType.getPitch() * 0.8F);
                return true;
            }
        }
    }

    // coloca o bloco da tarefa e, em portas, camas e plantas altas, a outra metade junto
    private static void put(ServerLevel level, ConstructionManager.Work work, ConstructionManager.Task task) {
        BlockPos pos = task.pos();
        BlockState state = task.piece().state();
        set(level, pos, task.piece());
        BlockPos other = null;
        if (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF) && state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.LOWER) {
            other = pos.above();
        } else if (state.hasProperty(BlockStateProperties.BED_PART) && state.getValue(BlockStateProperties.BED_PART) == BedPart.FOOT) {
            other = pos.relative(state.getValue(BlockStateProperties.HORIZONTAL_FACING));
        } else if (Blueprint.part(state, "bottom")) {
            other = pos.above();
        }

        if (other != null && work.byPos.containsKey(other) && work.byPos.get(other).state().is(state.getBlock())) {
            set(level, other, work.byPos.get(other));
        }
    }

    /**
     * Cercas, vidros, muros e degraus ligam com o que está do lado agora (a obra troca blocos sem avisar os vizinhos,
     * então a cerca que já existia ficaria com a ligação da construção antiga).
     */
    static void join(ServerLevel level, BlockPos pos) {
        for (int i = -1; i < 4; i++) {
            BlockPos at = i < 0 ? pos : pos.relative(Direction.from2DDataValue(i));
            BlockState now = level.getBlockState(at);
            if (now.getBlock() instanceof CrossCollisionBlock || now.getBlock() instanceof WallBlock || now.getBlock() instanceof StairBlock) {
                BlockState joined = Block.updateFromNeighbourShapes(now, level, at);
                if (joined != now && joined.is(now.getBlock())) {
                    level.setBlock(at, joined, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
                }
            }
        }
    }

    static void set(ServerLevel level, BlockPos pos, Blueprint.Piece piece) {
        BlockState below = level.getBlockState(pos.below());
        if ((below.is(Blocks.DIRT_PATH) || below.is(Blocks.FARMLAND)) && !piece.state().canSurvive(level, pos)) {
            // planta não vive em cima de caminho: ele volta a ser terra
            level.setBlock(pos.below(), Blocks.DIRT.defaultBlockState(), 18);
        }

        level.setBlock(pos, piece.state(), 18);
        join(level, pos);
        if (piece.nbt() != null) {
            BlockEntity blockEntity = level.getBlockEntity(pos);
            if (blockEntity != null) {
                blockEntity.loadWithComponents(piece.nbt(), level.registryAccess());
                blockEntity.setChanged();
                level.sendBlockUpdated(pos, piece.state(), piece.state(), 2);
            }
        }
    }

    // tudo o que as obras da vila ainda vão gastar (sem descontar o que já está guardado)
    Map<Item, Integer> needs(MinecraftServer server, VillageData.Village village) {
        LinkedHashMap<Item, Integer> out = new LinkedHashMap<>();
        for (ConstructionData.Site site : ConstructionData.get(server).sites.values()) {
            if (site.village.equals(village.id) && !site.free) {
                ServerLevel level = server.getLevel(site.dimension);
                if (level != null && level.isPositionEntityTicking(site.chest)) {
                    needed(level, work(level, site)).forEach((item, n) -> out.merge(item, n, Integer::sum));
                }
            }
        }

        return out;
    }

    Map<Item, Integer> demand(MinecraftServer server, VillageData.Village village) {
        LinkedHashMap<Item, Integer> numberByKey = new LinkedHashMap<>();
        ArrayList arrayList = new ArrayList();

        for (ConstructionData.Site site : ConstructionData.get(server).sites.values()) {
            if (site.village.equals(village.id) && !site.free) {
                ServerLevel level = server.getLevel(site.dimension);
                if (level != null && level.isPositionEntityTicking(site.chest)) {
                    needed(level, work(level, site)).forEach((item, number) -> numberByKey.merge(item, number, Integer::sum));
                    arrayList.addAll(stores(level, site, village));
                }
            }
        }

        for (VillageData.Resident resident : village.residents) {
            arrayList.add(resident.items);
        }

        for (Item item : new ArrayList<>(numberByKey.keySet())) {
            int n = (Integer)numberByKey.get(item) - Storage.count(arrayList, Storage.plain(item));
            if (n > 0) {
                numberByKey.put(item, n);
            } else {
                numberByKey.remove(item);
            }
        }

        return numberByKey;
    }

    private void complete(ConstructionData constructionData, ServerLevel level, ConstructionData.Site site, VillageData.Village village, VillageData villageData) {
        List<ServerPlayer> people = watchers(level.getServer(), site);
        boolean ok = !village.firstBuilt;
        village.firstBuilt = true;
        BoxArea boxArea = area(site);
        Block block = null;
        HashSet hashSet = new HashSet();
        VillageData.House house = site.house != null ? village.house(site.house) : null;

        for (Blueprint.Piece piece : site.plan.pieces()) {
            Block kind = piece.state().getBlock();
            if (special(piece.state()) && hashSet.add(kind)) {
                settle(level, site, village, piece);
                if (kind != Registry.TOWN_HALL.get()) {
                    block = kind;
                    if (kind != Registry.HOUSE.get()) {
                        village.built.add(BuiltInRegistries.BLOCK.getKey(kind).getPath());
                        if (kind == Registry.WAREHOUSE.get()) {
                            village.warehouseBox = boxArea;
                        }
                    }
                }
            }
        }

        village.buildings.remove(boxArea);
        village.buildings.add(boxArea);
        List<BlockPos> entrances = site.zones.get(Marker.ENTRANCE);
        if (entrances.isEmpty()) {
            village.entrances.remove(boxArea);
        } else {
            village.entrances.put(boxArea, List.copyOf(entrances));
        }

        Roads.built(village, boxArea);
        if (block != null && block != Registry.HOUSE.get()) {
            String zoneKey = BuiltInRegistries.BLOCK.getKey(block).getPath();
            if (site.zones.isEmpty()) {
                village.zones.remove(zoneKey);
            } else {
                village.zones.put(zoneKey, site.zones);
            }
        }
        boolean done = Levels.apply(village, site.plan, house);
        villageData.setDirty();
        this.end(level.getServer(), constructionData, site);
        boolean left = clearChest(level, village, site);
        MayorCall.INSTANCE.refresh(level.getServer());
        for (ServerPlayer player : people) {
            tell(player, Lang.tr("msg.completed", Names.plan(site.plan.name())), ChatFormatting.GREEN);
            tell(player, Lang.tr(left ? "msg.chest_left" : "msg.chest_removed"), ChatFormatting.GRAY);
            if (done) {
                tell(player, Lang.tr("msg.level_up", Levels.name(Levels.target(site.plan)), site.plan.level()), ChatFormatting.GOLD);
            }
            player.playNotifySound(SoundEvents.PLAYER_LEVELUP, SoundSource.PLAYERS, 1.0F, 1.0F);
        }

        if (!people.isEmpty()) {
            MutableComponent text = ok
                ? Lang.tr("say.first_done")
                : (
                    block == Registry.BUILDER_HUT.get()
                        ? Lang.tr("say.hut_done")
                        : (block != null ? Lang.tr("say.house_done", block.getName()) : Lang.tr("say.done"))
                );
            VillageData.Resident resident = lead(site, village);
            if (resident != null) {
                VillageManager.say(people.get(0), resident, text);
            }

            if (ok) {
                for (ServerPlayer player : people) {
                    tell(player, Lang.tr(Compat.cobblemon() ? "msg.work_blocks_unlocked_cobblemon" : "msg.work_blocks_unlocked"), ChatFormatting.AQUA);
                }
            }
        }
    }

    private static void settle(ServerLevel level, ConstructionData.Site site, VillageData.Village village, Blueprint.Piece piece) {
        settle(level, site, village, piece, true);
    }

    /**
     * Leva o bloco da construção (Builder's Hut, Farm, House...) para o lugar dele na planta.
     * Chamado no começo da obra (finish = false), para o bloco nunca ficar fora da construção,
     * e no fim (finish = true), quando a casa também passa a contar como pronta.
     */
    private static void settle(ServerLevel level, ConstructionData.Site site, VillageData.Village village, Blueprint.Piece piece, boolean finish) {
        Block block = piece.state().getBlock();
        BlockPos pos = site.origin.offset(piece.pos());
        BlockPos spot = block == Registry.TOWN_HALL.get()
            ? village.center
            : (
                block == Registry.BUILDER_HUT.get()
                    ? village.hut
                    : (
                        block == Registry.HOUSE.get()
                            ? site.house
                            : (block == Registry.WAREHOUSE.get() ? village.warehouse : village.works.get(((WorkBlock)block).job()))
                    )
            );
        if (spot != null) {
            if (!spot.equals(pos) && level.getBlockState(spot).is(block)) {
                BlockPos at = spot.subtract(site.origin);
                Blueprint.Piece part = site.plan
                    .pieces()
                    .stream()
                    .filter(p -> p.pos().equals(at) && !special(p.state()) && !Blueprint.isForbidden(p.state()))
                    .findFirst()
                    .orElse(null);
                if (part == null) {
                    level.setBlockAndUpdate(spot, Blocks.AIR.defaultBlockState());
                } else {
                    set(level, spot, part);
                }
            }

            set(level, pos, piece);
            if (finish && site.unturned) {
                village.unturned.add(pos.immutable());
            }

            if (block == Registry.TOWN_HALL.get()) {
                village.center = pos.immutable();
            } else if (block == Registry.BUILDER_HUT.get()) {
                village.hut = pos.immutable();
            } else if (block == Registry.WAREHOUSE.get()) {
                village.warehouse = pos.immutable();
            } else if (block == Registry.HOUSE.get()) {
                VillageData.House house = village.house(spot);
                if (house == null) {
                    return;
                }

                house.pos = pos.immutable();
                site.house = house.pos;
                if (!finish) {
                    for (VillageData.Resident resident : village.residents) {
                        if (spot.equals(resident.home)) {
                            resident.home = house.pos;
                        }
                    }

                    return;
                }

                house.built = true;
                int count = (int)site.plan
                    .pieces()
                    .stream()
                    .filter(part -> part.state().getBlock() instanceof BedBlock && part.state().getValue(BlockStateProperties.BED_PART) == BedPart.FOOT)
                    .count();
                house.beds = Math.max(2, count);

                for (VillageData.Resident resident : village.residents) {
                    if (spot.equals(resident.home)) {
                        resident.home = house.pos;
                    }
                }
            } else {
                village.works.put(((WorkBlock)block).job(), pos.immutable());
            }
        }
    }

    // jogadores que esconderam o fantasma da planta durante a obra
    private final Set<UUID> hiddenGhost = new HashSet<>();

    boolean toggleGhost(ServerPlayer player) {
        boolean ok = !this.hiddenGhost.remove(player.getUUID());
        if (ok) {
            this.hiddenGhost.add(player.getUUID());
            PreviewPayloadSender.send(player, PreviewPayload.empty());
        } else {
            ConstructionData.Site site = siteFor(player);
            if (site != null) {
                this.ghost(player, site, true);
            }
        }

        return !ok;
    }

    void showGhost(ServerPlayer player) {
        ConstructionData.Site site = siteFor(player);
        if (site != null) {
            this.ghost(player, site, true);
        }
    }

    boolean ghostShown(ServerPlayer player) {
        return !this.hiddenGhost.contains(player.getUUID());
    }

    /**
     * Mostra aos jogadores da vila a planta (só os blocos que ainda faltam) como fantasma enquanto os
     * moradores constroem. Não atrapalha quando o jogador está planejando outra coisa.
     */
    private void ghost(ServerPlayer player, ConstructionData.Site site, boolean ok) {
        if (player == null || this.hiddenGhost.contains(player.getUUID()) || Planner.INSTANCE.planning(player)) {
            return;
        }

        ServerLevel level = player.serverLevel();
        if (level.dimension() != site.dimension || !ok && player.blockPosition().distSqr(site.origin) > 96 * 96) {
            return;
        }

        Blueprint plan = site.plan;
        ArrayList<Integer> numbers = new ArrayList<>();
        ArrayList<Integer> otherNumbers = new ArrayList<>();
        for (Blueprint.Piece piece : plan.pieces()) {
            BlockState state = piece.state();
            if (!state.isAir() && !Blueprint.isForbidden(state)) {
                BlockPos pos = site.origin.offset(piece.pos());
                if (!level.getBlockState(pos).is(state.getBlock())) {
                    BlockPos spot = piece.pos();
                    numbers.add(spot.getX() + plan.sizeX() * (spot.getZ() + plan.sizeZ() * spot.getY()));
                    otherNumbers.add(Block.getId(state));
                }
            }
        }

        PreviewPayloadSender.send(
            player,
            new PreviewPayload(
                site.origin,
                plan.sizeX(),
                plan.sizeY(),
                plan.sizeZ(),
                numbers.stream().mapToInt(Integer::intValue).toArray(),
                otherNumbers.stream().mapToInt(Integer::intValue).toArray()
            )
        );
    }

    private void end(MinecraftServer server, ConstructionData constructionData, ConstructionData.Site site) {
        for (ServerPlayer player : watchers(server, site)) {
            if (siteFor(player) == site && !Planner.INSTANCE.planning(player)) {
                PreviewPayloadSender.send(player, PreviewPayload.empty());
            }
        }

        ServerLevel level = server.getLevel(site.dimension);
        ConstructionManager.Work job = level == null ? null : work(level, site);
        constructionData.sites.remove(site.id);
        constructionData.setDirty();
        if (level != null) {
            Container container = level.getBlockEntity(site.chest) instanceof Container chest ? chest : null;
            VillageData villageData = VillageData.get(server);
            VillageData.Village byId = villageData.byId(site.village);
            if (byId != null) {
                // o que sobrou fica na mochila de quem trabalhou, que leva a pé para o armazém (Errands)
                for (VillageData.Resident resident : crew(site, byId)) {
                    resident.showing = 0L;
                }

                villageData.setDirty();
            }

            site.stock.forEach((item, number) -> {
                int n = number;

                while (n > 0) {
                    ItemStack stack = new ItemStack(item, Math.min(n, item.getDefaultMaxStackSize()));
                    n -= stack.getCount();
                    if (container != null) {
                        Storage.insert(container, stack);
                    }

                    if (!stack.isEmpty()) {
                        Block.popResource(level, site.chest.above(), stack);
                    }
                }
            });

            for (ConstructionManager.Worker worker : job.workers.values()) {
                worker.task = null;
            }
        }
    }

    private static BlockPos surface(ServerLevel level, int n, int count) {
        return VillageManager.surface(level, n, count);
    }

    /**
     * Obra pronta: o baú da obra some. Se sobrou alguma coisa nele, ele fica até alguém levar tudo a pé para o armazém
     * (ver Errands). Devolve true se ainda ficou com sobras.
     */
    private static boolean clearChest(ServerLevel level, VillageData.Village village, ConstructionData.Site site) {
        BlockPos pos = site.chest;
        if (!level.isLoaded(pos) || !level.getBlockState(pos).is(Blocks.CHEST) || !(level.getBlockEntity(pos) instanceof Container chest)) {
            return false;
        }

        if (village != null && !chest.isEmpty()) {
            if (!village.leftChests.contains(pos)) {
                village.leftChests.add(pos);
            }

            VillageData.get(level.getServer()).setDirty();
            return true;
        }

        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
        level.levelEvent(2001, pos, Block.getId(Blocks.CHEST.defaultBlockState()));
        return false;
    }

    // lugar do baú de materiais: do lado oeste, senão em qualquer lado da planta; dentro de outra construção, só em último caso
    private static BlockPos chestSpot(ServerLevel level, VillageData.Village village, BlockPos origin, Blueprint plan) {
        List<BlockPos> ring = new ArrayList<>();
        for (int d = 1; d <= 3; d++) {
            for (int z = 0; z < plan.sizeZ() + 2; z++) {
                ring.add(new BlockPos(-d, 0, z));
            }
        }

        for (int d = 1; d <= 3; d++) {
            for (int x = 0; x < plan.sizeX(); x++) {
                ring.add(new BlockPos(x, 0, -d));
                ring.add(new BlockPos(x, 0, plan.sizeZ() - 1 + d));
            }

            for (int z = 0; z < plan.sizeZ(); z++) {
                ring.add(new BlockPos(plan.sizeX() - 1 + d, 0, z));
            }
        }

        int floor = plan.ground() + 1;
        BlockPos inside = null;
        for (BlockPos r : ring) {
            for (int dy : new int[]{0, 1, -1, 2, -2, 3, -3}) {
                BlockPos at = origin.offset(r.getX(), floor + dy, r.getZ());
                BlockState below = level.getBlockState(at.below());
                if (level.getBlockState(at).canBeReplaced()
                    && level.getFluidState(at).isEmpty()
                    && level.getBlockState(at.above()).canBeReplaced()
                    && (below.is(Blocks.DIRT_PATH) || below.isFaceSturdy(level, at.below(), Direction.UP))) {
                    if (village.buildings.stream().noneMatch(b -> b.contains(at)) && !INSTANCE.inSite(level.getServer(), village.id, at)) {
                        return at;
                    } else if (inside == null) {
                        inside = at;
                    }
                }
            }
        }

        return inside;
    }

    private static boolean fast(Mob mob) {
        return Companion.get().fastHelper(mob);
    }

    private static void tell(ServerPlayer player, MutableComponent text, ChatFormatting chatFormatting) {
        if (player == null) {
            return;
        }

        player.sendSystemMessage(text.withStyle(chatFormatting));
    }

    private record Active(Mob mob, int delay, VillageData.Resident trainer, boolean pokemon) {
    }

    private record Task(BlockPos pos, Blueprint.Piece piece, boolean clearing) {
    }

    static final class Work {
        private final List<ConstructionManager.Task> clear = new ArrayList<>();
        private final List<ConstructionManager.Task> solid = new ArrayList<>();
        private final List<ConstructionManager.Task> detail = new ArrayList<>();
        private final Map<BlockPos, Blueprint.Piece> byPos = new HashMap<>();
        private final Map<UUID, ConstructionManager.Worker> workers = new HashMap<>();
        private final Set<Item> costs = new HashSet<>();
        private Set<ToolKind> tools = EnumSet.noneOf(ToolKind.class);
        private int placements;
        private int chestTimer;
        private int noticeTimer = 1200;
        private boolean missing;
    }

    private static final class Worker {
        ConstructionManager.Task task;
        int cooldown;
        // nada para fazer com o que tem na mochila
        boolean idle;
        int waited;
        int progress;
        BlockPos stand;
    }
}
