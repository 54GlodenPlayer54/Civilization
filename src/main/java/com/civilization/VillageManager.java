package com.civilization;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap.Types;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent.Pre;
import net.neoforged.neoforge.event.entity.player.AttackEntityEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.EntityInteract;
import net.neoforged.neoforge.event.level.BlockEvent.BreakEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent.Post;
import net.neoforged.neoforge.items.ItemHandlerHelper;

public final class VillageManager {
    static final VillageManager INSTANCE = new VillageManager();
    static final int SPACING = 100;
    static final int BUILD_RADIUS = 96;
    private static final int RESIDENTS = 4;
    private static final String TAG = "civilization_morador";
    private static final String OLD_TAG = "civilization_obra";
    private static final int[] EQUIPMENT = new int[]{36, 37, 38, 39, 40};

    // posição no inventário do morador da peça usada nesse lugar do corpo (-1 se nao tiver)
    static int equipmentSlot(EquipmentSlot slot) {
        for (int i = 0; i < SLOTS.length; i++) {
            if (SLOTS[i] == slot) {
                return EQUIPMENT[i];
            }
        }

        return 0;
    }
    private static final EquipmentSlot[] SLOTS = new EquipmentSlot[]{
        EquipmentSlot.FEET, EquipmentSlot.LEGS, EquipmentSlot.CHEST, EquipmentSlot.HEAD, EquipmentSlot.OFFHAND
    };
    // cada nome tem uma skin em textures/entity/npc/morador: nome novo aqui precisa de skin lá
    static final List<String> FEMALE = List.of(
        "Ana",
        "Beatriz",
        "Camila",
        "Daniela",
        "Elisa",
        "Fernanda",
        "Gabriela",
        "Helena",
        "Isadora",
        "Júlia",
        "Larissa",
        "Marina",
        "Natália",
        "Olívia",
        "Patrícia",
        "Rafaela",
        "Sofia",
        "Tainá",
        "Valéria",
        "Yara",
        "Brites",
        "Constança",
        "Inês",
        "Leonor",
        "Mafalda",
        "Alda",
        "Aldonça",
        "Branca",
        "Catarina",
        "Cecília",
        "Clara",
        "Dulce",
        "Elvira",
        "Estela",
        "Filipa",
        "Francisca",
        "Guiomar",
        "Isabel",
        "Joana",
        "Lívia",
        "Luzia",
        "Madalena",
        "Margarida",
        "Matilde",
        "Mécia",
        "Rosa",
        "Sancha",
        "Teresa",
        "Urraca",
        "Violante"
    );
    static final List<String> MALE = List.of(
        "André",
        "Bruno",
        "Caio",
        "Diego",
        "Eduardo",
        "Felipe",
        "Gustavo",
        "Heitor",
        "Igor",
        "João",
        "Lucas",
        "Mateus",
        "Nicolas",
        "Otávio",
        "Pedro",
        "Rafael",
        "Samuel",
        "Thiago",
        "Vinícius",
        "Wesley",
        "Afonso",
        "Duarte",
        "Fernão",
        "Gonçalo",
        "Martim",
        "Álvaro",
        "Baltazar",
        "Bento",
        "Damião",
        "Egas",
        "Estêvão",
        "Fradique",
        "Gaspar",
        "Geraldo",
        "Henrique",
        "Inácio",
        "Jorge",
        "Leandro",
        "Lourenço",
        "Manuel",
        "Miguel",
        "Nuno",
        "Paio",
        "Rodrigo",
        "Rui",
        "Sancho",
        "Simão",
        "Tomé",
        "Vasco",
        "Xavier"
    );
    static final List<String> SURNAMES = List.of(
        "Almeida",
        "Andrade",
        "Barbosa",
        "Cardoso",
        "Carvalho",
        "Costa",
        "Dias",
        "Ferreira",
        "Gomes",
        "Lima",
        "Lopes",
        "Martins",
        "Melo",
        "Moraes",
        "Moreira",
        "Nogueira",
        "Oliveira",
        "Pereira",
        "Ramos",
        "Ribeiro",
        "Rocha",
        "Santos",
        "Silva",
        "Souza",
        "Teixeira"
    );

    void useMarker(ServerPlayer player, BlockPos pos) {
        VillageData villageData = VillageData.get(player.server);
        VillageData.Village near = villageData.near(player.serverLevel(), pos, 100);
        if (near == null) {
            CompoundTag tag = new CompoundTag();
            tag.putLong("pos", pos.asLong());
            tag.putString("player", player.getGameProfile().getName());
            ScreenPayload.send(player, "found", tag);
        } else {
            if (!pos.equals(near.center) && CityProtection.runs(player, near)) {
                this.moveMarker(player, villageData, near, pos);
            } else {
                this.open(player, near, Job.NONE, true);
            }
        }
    }

    private void moveMarker(ServerPlayer player, VillageData villageData, VillageData.Village village, BlockPos pos) {
        ServerLevel level = player.serverLevel();
        if (level.getBlockState(village.center).is(Registry.TOWN_HALL.get())) {
            level.setBlockAndUpdate(village.center, Blocks.AIR.defaultBlockState());
            if (!player.isCreative()) {
                ItemHandlerHelper.giveItemToPlayer(player, new ItemStack(Registry.TOWN_HALL_ITEM.get()));
            }
        }

        village.center = pos.immutable();
        villageData.setDirty();
        tell(player, Lang.tr("msg.marker_moved", village.name), ChatFormatting.GREEN);
    }

    private int found(ServerPlayer player, BlockPos pos, String text) {
        ServerLevel level = player.serverLevel();
        VillageData villageData = VillageData.get(player.server);
        String name = text.replaceAll("[\\p{Cntrl}§]", "").strip();
        if (name.isEmpty()) {
            String who = player.getGameProfile().getName();
            name = Names.portuguese(player) ? "Vila de " + who : who + "'s Village";
        }

        if (name.length() > 32) {
            name = name.substring(0, 32);
        }

        if (!level.isLoaded(pos)
            || !level.getBlockState(pos).is(Registry.TOWN_HALL.get())
            || player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) > 144.0) {
            tell(player, Lang.tr("msg.stay_near_hall"), ChatFormatting.RED);
            return 0;
        } else if (villageData.near(level, pos, 100) != null) {
            tell(player, Lang.tr("msg.village_nearby"), ChatFormatting.RED);
            return 0;
        } else {
            VillageData.Village village = new VillageData.Village();
            village.id = UUID.randomUUID();
            village.owner = player.getUUID();
            village.name = name;
            village.dimension = level.dimension();
            village.center = pos.immutable();
            newResidents(player, village);
            village.residents.forEach(villageData::watch);
            villageData.watch(village);
            villageData.villages.add(village);

            for (int i = 0; i < village.residents.size(); i++) {
                spawnResident(level, village, i);
                spawnPokemon(level, village, i);
            }

            villageData.setDirty();
            player.connection.send(new ClientboundSetTitleTextPacket(Component.literal(name).withStyle(ChatFormatting.GOLD)));
            player.playNotifySound(SoundEvents.PLAYER_LEVELUP, SoundSource.PLAYERS, 1.0F, 1.0F);
            tell(player, Lang.tr("msg.founded", name), ChatFormatting.GOLD);
            say(player, village.residents.get(0), Lang.tr("say.arrived"));
            awardRecipes(player);
            if (!player.getInventory().contains(new ItemStack(Registry.PROJECT.get()))) {
                ItemHandlerHelper.giveItemToPlayer(player, new ItemStack(Registry.PROJECT.get()));
            }

            return 1;
        }
    }

    private static void newResidents(ServerPlayer player, VillageData.Village village) {
        RandomSource random = player.getRandom();
        ArrayList arrayList = new ArrayList<>(FEMALE);
        ArrayList otherArrayList = new ArrayList<>(MALE);
        ArrayList arrayList2 = new ArrayList<>(SURNAMES);
        Random otherRandom = new Random(random.nextLong());

        for (List list : List.of(arrayList, otherArrayList, arrayList2)) {
            Collections.shuffle(list, otherRandom);
        }

        ArrayList arrayList3 = new ArrayList();
        // duas mulheres e dois homens em ordem sorteada: o casal e os irmãos do começo podem ser de qualquer sexo
        List<Boolean> women = new ArrayList<>(List.of(true, true, false, false));
        Collections.shuffle(women, otherRandom);

        for (int i = 0; i < 4; i++) {
            VillageData.Resident resident = new VillageData.Resident();
            resident.female = women.get(i);
            resident.first = resident.female ? (String)arrayList.get(i) : (String)otherArrayList.get(i);
            resident.last = (String)arrayList2.get(i);
            resident.species = Companion.get().pickSpecies(otherRandom, arrayList3);
            arrayList3.add(resident.species);
            village.residents.add(resident);
        }

        family(village);
    }

    static void family(VillageData.Village village) {
        var residents = village.residents;
        if (residents.size() >= 2) {
            ((VillageData.Resident)residents.get(0)).partner = 1;
            ((VillageData.Resident)residents.get(1)).partner = 0;
            ((VillageData.Resident)residents.get(1)).last = ((VillageData.Resident)residents.get(0)).last;
        }

        if (residents.size() >= 4) {
            ((VillageData.Resident)residents.get(2)).sibling = 3;
            ((VillageData.Resident)residents.get(3)).sibling = 2;
            ((VillageData.Resident)residents.get(3)).last = ((VillageData.Resident)residents.get(2)).last;
        }
    }

    private static void awardRecipes(ServerPlayer player) {
        player.awardRecipes(player.server.getRecipeManager().getRecipes().stream().filter(recipeHolder -> recipeHolder.id().getNamespace().equals("civilization")).toList());
    }

    @SubscribeEvent
    public void onLogin(PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player) {
            awardRecipes(player);
        }
    }

    static boolean waiting(MinecraftServer server, VillageData.Village village, Block block) {
        String path = BuiltInRegistries.BLOCK.getKey(block).getPath();
        return !village.built.contains(path);
    }

    static boolean hutWaiting(MinecraftServer server, VillageData.Village village) {
        return village.hut != null && waiting(server, village, Registry.BUILDER_HUT.get());
    }

    private static boolean builderReady(ServerPlayer player, VillageData.Village village) {
        if (village.hut == null || village.builder < 0 || !village.firstBuilt) {
            tell(player, Lang.tr("msg.need_builder_first"), ChatFormatting.GOLD);
            return false;
        } else if (hutWaiting(player.server, village)) {
            tell(player, Lang.tr("msg.hut_house_first"), ChatFormatting.GOLD);
            return false;
        } else {
            return true;
        }
    }

    private void buildHouse(ServerPlayer player, VillageData.Village village, BlockPos pos, Block block) {
        if (ConstructionManager.INSTANCE.hasSite(player.server, village.id) && ConstructionManager.INSTANCE.spareBuilder(player.server, village, false) < 0) {
            ConstructionManager.INSTANCE.materials(player);
        } else {
            if (player.containerMenu instanceof ResidentMenu) {
                player.closeContainer();
            }

            Planner.INSTANCE.startHouse(player, pos, block);
        }
    }

    void placedHut(ServerPlayer player, BlockPos pos) {
        VillageData villageData = VillageData.get(player.server);
        VillageData.Village ownVillage = this.ownVillage(player, pos);
        if (ownVillage == null) {
            tell(player, Lang.tr("msg.block_needs_village", Registry.BUILDER_HUT.get().getName(), 96), ChatFormatting.RED);
        } else {
            ownVillage.hut = pos.immutable();
            villageData.setDirty();
            if (ownVillage.builder < 0) {
                tell(player, Lang.tr("msg.hut_placed"), ChatFormatting.GREEN);
                this.openHut(player, ownVillage, false);
            } else if (hutWaiting(player.server, ownVillage)) {
                this.buildHouse(player, ownVillage, pos, Registry.BUILDER_HUT.get());
            } else {
                tell(player, Lang.tr("msg.hut_moved"), ChatFormatting.GREEN);
            }
        }
    }

    void useHut(ServerPlayer player, BlockPos pos) {
        VillageData villageData = VillageData.get(player.server);
        VillageData.Village near = villageData.near(player.serverLevel(), pos, 96);
        if (near == null) {
            tell(player, Lang.tr("msg.no_village_near"), ChatFormatting.GRAY);
        } else {
            boolean runs = CityProtection.runs(player, near);
            if (near.hut == null && runs) {
                near.hut = pos.immutable();
                villageData.setDirty();
            }

            if (runs && near.builder >= 0 && near.hut != null && hutWaiting(player.server, near) && !ConstructionManager.INSTANCE.hasSite(player.server, near.id)) {
                this.buildHouse(player, near, near.hut, Registry.BUILDER_HUT.get());
            } else {
                this.openHut(player, near, false);
            }
        }
    }

    private void openHut(ServerPlayer player, VillageData.Village village, boolean ok) {
        if (player.containerMenu instanceof ResidentMenu) {
            player.closeContainer();
        }

        RegistryAccess registryAccess = player.registryAccess();
        CompoundTag tag = new CompoundTag();
        tag.putBoolean("refresh", ok);
        tag.putLong("pos", village.hut == null ? village.center.asLong() : village.hut.asLong());
        tag.putBoolean("owner", CityProtection.runs(player, village));
        tag.putBoolean("admin", ConstructionManager.admin(player));
        tag.putBoolean("ghost", ConstructionManager.INSTANCE.ghostShown(player));
        tag.putInt("builder", village.builder);
        tag.putInt("mayor", village.mayor);
        tag.putBoolean("firstBuilt", village.firstBuilt);
        tag.putBoolean("hutWaiting", hutWaiting(player.server, village));
        if (village.builder >= 0 && village.builder < village.residents.size()) {
            tag.putString("builderName", village.residents.get(village.builder).fullName());
        }

        ListTag list = new ListTag();

        for (VillageData.Resident resident : village.residents) {
            CompoundTag data = new CompoundTag();
            data.putString("name", resident.fullName());
            data.putBoolean("female", resident.female);
            data.putString("skin", Looks.of(village, resident));
            data.putString("species", Compat.species(resident.species));
            data.putString("role", Lang.json(role(village, village.residents.indexOf(resident)), registryAccess));
            list.add(data);
        }

        tag.put("residents", list);
        tag.put("sites", ConstructionManager.INSTANCE.sitesTag(player.server, village));
        tag.put("buildings", buildingsTag(player.server, village));
        tag.putLong("hall", village.center.asLong());
        tag.putInt("maxBuilders", village.maxBuilders());
        tag.putInt("builders", village.builders().size());
        tag.putBoolean("spare", ConstructionManager.INSTANCE.spareBuilder(player.server, village, false) >= 0);

        ScreenPayload.send(player, "hut", tag);
    }

    private int hutCommand(ServerPlayer player, BlockPos pos, String text, int n) {
        VillageData villageData = VillageData.get(player.server);
        VillageData.Village near = villageData.near(player.serverLevel(), pos, 96);
        if (near != null && near.hut != null && near.hut.equals(pos)) {
            boolean runs = CityProtection.runs(player, near);
            switch (text) {
                case "open":
                    this.openHut(player, near, false);
                    break;
                case "refresh":
                    this.openHut(player, near, true);
                    break;
                case "builder":
                    return this.appoint(player, near.center, n, false, true);
                case "house":
                    if (runs && near.builder >= 0 && hutWaiting(player.server, near)) {
                        this.buildHouse(player, near, near.hut, Registry.BUILDER_HUT.get());
                    }
                    break;
                case "ghost":
                    ConstructionManager.INSTANCE.toggleGhost(player);
                    this.openHut(player, near, true);
                    break;
                case "cancel":
                    if (runs) {
                        java.util.List<ConstructionData.Site> list = ConstructionManager.villageSites(player.server, near.id);
                        if (n >= 0 && n < list.size()) {
                            ConstructionManager.INSTANCE.cancel(player, list.get(n));
                        }

                        this.openHut(player, near, true);
                    }
                    break;
                default:
                    return 0;
            }

            return 1;
        } else {
            return 0;
        }
    }

    private VillageData.Village ownVillage(ServerPlayer player, BlockPos pos) {
        VillageData.Village near = VillageData.get(player.server).near(player.serverLevel(), pos, 96);
        return near != null && CityProtection.runs(player, near) ? near : null;
    }

    // vila perto onde o jogador tem a permissão Usar, ou null
    private VillageData.Village usedVillage(ServerPlayer player, BlockPos pos) {
        VillageData.Village near = VillageData.get(player.server).near(player.serverLevel(), pos, 96);
        return near != null && CityProtection.uses(player, near) ? near : null;
    }

    private static boolean houseWaiting(MinecraftServer server, VillageData.House house) {
        return !house.built;
    }

    void placedHouse(ServerPlayer player, BlockPos pos) {
        VillageData villageData = VillageData.get(player.server);
        VillageData.Village ownVillage = this.ownVillage(player, pos);
        if (ownVillage == null) {
            tell(player, Lang.tr("msg.block_needs_village", Registry.HOUSE.get().getName(), 96), ChatFormatting.RED);
        } else {
            VillageData.House house = ownVillage.house(pos);
            if (house == null) {
                house = new VillageData.House(pos.immutable());
                ownVillage.houses.add(house);
            }

            house.built = false;
            villageData.setDirty();
            if (house.built) {
                tell(player, Lang.tr("msg.house_placed", house.beds), ChatFormatting.GREEN);
            } else if (builderReady(player, ownVillage)) {
                this.buildHouse(player, ownVillage, pos, Registry.HOUSE.get());
            }
        }
    }

    void useHouse(ServerPlayer player, BlockPos pos) {
        VillageData villageData = VillageData.get(player.server);
        VillageData.Village near = villageData.near(player.serverLevel(), pos, 96);
        if (near == null) {
            tell(player, Lang.tr("msg.no_village_near"), ChatFormatting.GRAY);
        } else {
            VillageData.House house = near.house(pos);
            if (house == null && CityProtection.runs(player, near)) {
                house = new VillageData.House(pos.immutable());
                house.built = false;
                near.houses.add(house);
                villageData.setDirty();
            }

            if (house != null) {
                boolean runs = CityProtection.runs(player, near);
                if (runs && houseWaiting(player.server, house)) {
                    if (builderReady(player, near)) {
                        this.buildHouse(player, near, pos, Registry.HOUSE.get());
                    }
                } else {
                    MutableComponent empty = Component.empty();
                    int n = 0;

                    for (VillageData.Resident resident : near.residents) {
                        if (pos.equals(resident.home)) {
                            if (n++ > 0) {
                                empty.append(", ");
                            }

                            empty.append(Names.show(resident.fullName()));
                        }
                    }

                    tell(player, n == 0 ? Lang.tr("msg.house_empty", house.beds) : Lang.tr("msg.house_living", empty, n, house.beds), ChatFormatting.AQUA);
                }
            }
        }
    }

    void placedWarehouse(ServerPlayer player, BlockPos pos) {
        VillageData villageData = VillageData.get(player.server);
        VillageData.Village ownVillage = this.ownVillage(player, pos);
        if (ownVillage == null) {
            tell(player, Lang.tr("msg.block_needs_village", Registry.WAREHOUSE.get().getName(), 96), ChatFormatting.RED);
        } else {
            ServerLevel level = player.serverLevel();
            boolean ok = ownVillage.warehouse != null && !ownVillage.warehouse.equals(pos);
            if (ok && level.getBlockState(ownVillage.warehouse).is(Registry.WAREHOUSE.get())) {
                level.setBlockAndUpdate(ownVillage.warehouse, Blocks.AIR.defaultBlockState());
                if (!player.isCreative()) {
                    ItemHandlerHelper.giveItemToPlayer(player, new ItemStack(Registry.WAREHOUSE_ITEM.get()));
                }
            }

            ownVillage.warehouse = pos.immutable();
            villageData.setDirty();
            if (waiting(player.server, ownVillage, Registry.WAREHOUSE.get())) {
                if (builderReady(player, ownVillage)) {
                    this.buildHouse(player, ownVillage, pos, Registry.WAREHOUSE.get());
                }
            } else {
                tell(player, Lang.tr(ok ? "msg.warehouse_moved" : "msg.warehouse_placed"), ChatFormatting.GREEN);
            }
        }
    }

    void useWarehouse(ServerPlayer player, BlockPos pos) {
        VillageData villageData = VillageData.get(player.server);
        VillageData.Village near = villageData.near(player.serverLevel(), pos, 96);
        if (near == null) {
            tell(player, Lang.tr("msg.no_village_near"), ChatFormatting.GRAY);
        } else if (pos.equals(near.warehouse) && Reputation.loots(player, near, pos)) {
            // armazém de uma cidade de NPC: dá pra saquear o estoque dela (ver Reputation)
            player.openMenu(
                new SimpleMenuProvider((id, inv, p) -> new StorageMenu(id, inv, near.storage), Component.translatable("block.civilization.warehouse")), buf -> {}
            );
        } else if (!CityProtection.uses(player, near)) {
            tell(player, Lang.tr("msg.only_owner", near.name), ChatFormatting.RED);
        } else {
            if (!pos.equals(near.warehouse)) {
                near.warehouse = pos.immutable();
                villageData.setDirty();
            }

            if (waiting(player.server, near, Registry.WAREHOUSE.get())) {
                if (builderReady(player, near)) {
                    this.buildHouse(player, near, pos, Registry.WAREHOUSE.get());
                }
            } else {
                player.openMenu(
                    new SimpleMenuProvider(
                        (n, inventory, who) -> new StorageMenu(n, inventory, near.storage), Component.translatable("block.civilization.warehouse")
                    ),
                    buf -> {}
                );
            }
        }
    }

    private static int worker(VillageData.Village village, Job job) {
        for (int i = 0; i < village.residents.size(); i++) {
            if (village.residents.get(i).job == job) {
                return i;
            }
        }

        return -1;
    }

    private static boolean someoneFree(VillageData.Village village) {
        for (int i = 0; i < village.residents.size(); i++) {
            if (village.mayor != i && !village.isBuilder(i) && village.residents.get(i).job == Job.NONE && !village.residents.get(i).child()) {
                return true;
            }
        }

        return false;
    }

    void placedWork(ServerPlayer player, BlockPos pos, Job job) {
        VillageData.Village ownVillage = this.ownVillage(player, pos);
        if (ownVillage == null) {
            tell(player, Lang.tr("msg.block_needs_village", job.place(), 96), ChatFormatting.RED);
        } else {
            ownVillage.works.put(job, pos.immutable());
            VillageData.get(player.server).setDirty();
            if (!job.staffed()) {
                this.usePlace(player, ownVillage, pos, job);
                return;
            }

            int n = worker(ownVillage, job);
            if (n >= 0) {
                tell(player, Lang.tr("msg.work_moved", job.place()), ChatFormatting.GREEN);
            } else {
                this.staff(player, ownVillage, job);
            }
        }
    }

    // marca a semente/muda da mão como referência do local de trabalho (o item não é gasto)
    void setReference(ServerPlayer player, BlockPos pos, Job job, net.minecraft.world.item.ItemStack stack) {
        VillageData.Village usedVillage = this.usedVillage(player, pos);
        if (usedVillage == null) {
            tell(player, Lang.tr("msg.work_not_yours", job.place()), ChatFormatting.GRAY);
            return;
        }

        String toString = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        if (toString.equals(usedVillage.references.get(job.blockId))) {
            usedVillage.references.remove(job.blockId);
            tell(player, Lang.tr("msg.reference_cleared", job.place()), ChatFormatting.YELLOW);
        } else {
            usedVillage.references.put(job.blockId, toString);
            tell(player, Lang.tr("msg.reference_set", job.place(), stack.getHoverName()), ChatFormatting.GREEN);
        }

        VillageData.get(player.server).setDirty();
    }

    // slot da tela do local de trabalho: escolhe (ou limpa, com id vazio/"none") a semente/muda de referência
    // botões do Quartel: guardas fazem a ronda ou escoltam quem apertou
    private int guardsCommand(ServerPlayer player, BlockPos pos, String text) {
        VillageData.Village near = VillageData.get(player.server).near(player.serverLevel(), pos, 96);
        if (near == null) {
            return 0;
        }

        boolean order = GuardWork.order(player, near, text.equals("escort"));
        if (CityProtection.belongs(player, near) && near.works.containsKey(Job.GUARDA)) {
            this.openWork(player, near, Job.GUARDA);
        }

        return order ? 1 : 0;
    }

    private int referenceCommand(ServerPlayer player, BlockPos pos, Job job, String text) {
        VillageData.Village usedVillage = this.usedVillage(player, pos);
        if (usedVillage == null || job == Job.NONE || !usedVillage.works.containsKey(job)) {
            tell(player, Lang.tr("msg.work_not_yours", job.place()), ChatFormatting.GRAY);
            return 0;
        }

        if (text.isEmpty() || text.equals("none")) {
            usedVillage.references.remove(job.blockId);
            tell(player, Lang.tr("msg.reference_cleared", job.place()), ChatFormatting.YELLOW);
        } else {
            net.minecraft.resources.ResourceLocation tryParse = net.minecraft.resources.ResourceLocation.tryParse(text);
            net.minecraft.world.item.Item item = tryParse == null ? net.minecraft.world.item.Items.AIR : BuiltInRegistries.ITEM.get(tryParse);
            net.minecraft.world.item.ItemStack stack = new net.minecraft.world.item.ItemStack(item);
            if (stack.isEmpty() || !Reference.accepts(job, stack)) {
                return 0;
            }

            usedVillage.references.put(job.blockId, tryParse.toString());
            tell(player, Lang.tr("msg.reference_set", job.place(), stack.getHoverName()), ChatFormatting.GREEN);
        }

        VillageData.get(player.server).setDirty();
        this.openWork(player, usedVillage, job);
        return 1;
    }

    // Praça e Parque: sem trabalhador. Falta construir = começa a obra; pronto = conta quem está lá
    private void usePlace(ServerPlayer player, VillageData.Village village, BlockPos pos, Job job) {
        if (!waiting(player.server, village, Registry.WORK_BLOCKS.get(job).get())) {
            tell(player, Places.describe(player.serverLevel(), village, job), ChatFormatting.AQUA);
        } else if (CityProtection.runs(player, village) && builderReady(player, village)) {
            this.buildHouse(player, village, pos, Registry.WORK_BLOCKS.get(job).get());
        }
    }

    void useWork(ServerPlayer player, BlockPos pos, Job job) {
        VillageData.Village usedVillage = this.usedVillage(player, pos);
        if (job == Job.MERCADO && (usedVillage == null || !CityProtection.belongs(player, usedVillage)) && Market.visit(player, pos)) {
            // quem é de fora compra direto na barraca
            return;
        }

        if (usedVillage != null && !job.staffed()) {
            if (!pos.equals(usedVillage.works.get(job)) && CityProtection.runs(player, usedVillage)) {
                usedVillage.works.put(job, pos.immutable());
                VillageData.get(player.server).setDirty();
            }

            this.usePlace(player, usedVillage, pos, job);
            return;
        }

        if (usedVillage == null) {
            tell(player, Lang.tr("msg.work_not_yours", job.place()), ChatFormatting.GRAY);
        } else if (!CityProtection.runs(player, usedVillage)) {
            // só a permissão Usar: olha o local de trabalho, sem contratar nem começar obra
            if (pos.equals(usedVillage.works.get(job))) {
                if (job != Job.ESTALAJADEIRO || Inn.open(player, pos) == 0) {
                    this.openWork(player, usedVillage, job);
                }
            }
        } else {
            if (!pos.equals(usedVillage.works.get(job))) {
                usedVillage.works.put(job, pos.immutable());
                VillageData.get(player.server).setDirty();
            }

            int n = worker(usedVillage, job);
            Block block = Registry.WORK_BLOCKS.get(job).get();
            if (job == Job.ESTALAJADEIRO && !waiting(player.server, usedVillage, block) && !player.isShiftKeyDown()) {
                // Estalagem pronta: abre a tela dos candidatos (agachado abre o local de trabalho, pra trocar o estalajadeiro)
                Inn.open(player, pos);
                return;
            }

            if (n < 0) {
                if (someoneFree(usedVillage)) {
                    this.openWork(player, usedVillage, job);
                } else {
                    this.staff(player, usedVillage, job);
                }
            } else if (!waiting(player.server, usedVillage, block)) {
                this.openWork(player, usedVillage, job);
            } else if (usedVillage.hut != null && usedVillage.builder >= 0 && !hutWaiting(player.server, usedVillage)) {
                this.buildHouse(player, usedVillage, pos, block);
            } else {
                tell(player, Lang.tr("msg.work_needs_house", job.place()), ChatFormatting.GOLD);
            }
        }
    }

    private void staff(ServerPlayer player, VillageData.Village village, Job job) {
        if (someoneFree(village)) {
            this.open(player, village, job);
        } else if (job != Job.ESTALAJADEIRO) {
            // moradores novos agora vêm só da Estalagem, contratados com recursos (o estalajadeiro chega junto com ela)
            tell(player, Inn.ready(player.server, village) ? Lang.tr("msg.hire_at_inn") : Lang.tr("msg.build_inn_first"), ChatFormatting.GOLD);
        } else {
            ServerLevel level = player.server.getLevel(village.dimension);
            if (level != null) {
                VillageData villageData = VillageData.get(player.server);
                VillageData.Resident resident = newcomer(player, village);
                resident.job = job;
                villageData.watch(resident);
                village.residents.add(resident);
                int n = village.residents.size() - 1;
                spawnResident(level, village, n);
                spawnPokemon(level, village, n);
                villageData.setDirty();
                say(player, resident, Lang.tr("say.newcomer", job.place(), need(job)));
            }
        }
    }

    private static Component need(Job job) {
        return job.tool == null ? Component.empty() : Lang.tr("say.need_only", job.toolName());
    }

    private static VillageData.Resident newcomer(ServerPlayer player, VillageData.Village village) {
        Random random = new Random(player.getRandom().nextLong());
        VillageData.Resident resident = new VillageData.Resident();
        resident.female = village.residents.size() % 2 == 0;
        resident.first = unused(random, resident.female ? FEMALE : MALE, village.residents.stream().map(person -> person.first).toList());
        resident.last = unused(random, SURNAMES, village.residents.stream().map(person -> person.last).toList());
        resident.species = Companion.get().pickSpecies(random, village.residents.stream().map(person -> person.species).toList());
        return resident;
    }

    // morador novo (nome e sobrenome que ninguém da vila usa, Pokémon se tiver Cobblemon) sem entrar na vila ainda
    static VillageData.Resident makeResident(java.util.Random random, VillageData.Village village, boolean female) {
        VillageData.Resident r = new VillageData.Resident();
        r.female = female;
        r.first = unused(random, female ? FEMALE : MALE, village.residents.stream().map(x -> x.first).toList());
        r.last = unused(random, SURNAMES, village.residents.stream().map(x -> x.last).toList());
        r.species = Companion.get().pickSpecies(random, village.residents.stream().map(x -> x.species).toList());
        r.attrs = Social.roll(random);
        return r;
    }

    // Coloca o morador na vila e faz o corpo (e o Pokémon) nascer. Devolve o índice dele
    static int join(MinecraftServer server, VillageData.Village village, VillageData.Resident r) {
        VillageData data = VillageData.get(server);
        data.watch(r);
        village.residents.add(r);
        int index = village.residents.size() - 1;
        ServerLevel level = server.getLevel(village.dimension);
        if (level != null) {
            spawnResident(level, village, index);
            spawnPokemon(level, village, index);
        }

        data.setDirty();
        return index;
    }

    // um viajante recebido vira morador com o corpo que já tem (o Pokémon, se houver, nasce agora)
    static int adopt(MinecraftServer server, VillageData.Village village, VillageData.Resident r, ResidentEntity body) {
        VillageData data = VillageData.get(server);
        data.watch(r);
        village.residents.add(r);
        int index = village.residents.size() - 1;
        ServerLevel level = server.getLevel(village.dimension);
        if (level != null) {
            refresh(body, village, index, level.getGameTime());
            spawnPokemon(level, village, index);
        }

        data.setDirty();
        return index;
    }

    private static String unused(Random random, List<String> texts, List<String> otherTexts) {
        var texts2 = texts.stream().filter(text -> !otherTexts.contains(text)).toList();
        var texts3 = texts2.isEmpty() ? texts : texts2;
        return (String)texts3.get(random.nextInt(texts3.size()));
    }

    private int hire(ServerPlayer player, BlockPos pos, Job job, int index) {
        VillageData villageData = VillageData.get(player.server);
        VillageData.Village near = villageData.near(player.serverLevel(), pos, 2);
        if (near != null && job.staffed() && near.works.containsKey(job) && index >= 0 && index < near.residents.size()) {
            if (near.residents.get(index).child()) {
                tell(player, Lang.tr("msg.child_cant_work", near.residents.get(index).fullName()), ChatFormatting.RED);
                return 0;
            }

            if (CityProtection.runs(player, near) && near.mayor != index && !near.isBuilder(index)) {
                int n = worker(near, job);
                if (n >= 0) {
                    near.residents.get(n).job = Job.NONE;
                }

                VillageData.Resident resident = near.residents.get(index);
                resident.job = job;
                resident.workTicks = 0;
                starterKit(resident, job);
                villageData.setDirty();
                say(player, resident, Lang.tr("say.now_job", job.title(resident.female), need(job)));
                return 1;
            } else {
                return 0;
            }
        } else {
            return 0;
        }
    }

    /**
     * Kit inicial ao contratar, pra profissão já funcionar: a ferramenta de madeira do emprego (se o morador não
     * tiver uma) e algumas sementes/mudas pra quem planta.
     */
    static void starterKit(VillageData.Resident res, Job job) {
        java.util.List<net.minecraft.world.item.ItemStack> kit = new java.util.ArrayList<>();
        switch (job) {
            case FAZENDEIRO -> {
                kit.add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.WOODEN_HOE));
                kit.add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.WHEAT_SEEDS, 16));
            }
            case LENHADOR -> {
                kit.add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.WOODEN_AXE));
                kit.add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.OAK_SAPLING, 8));
            }
            case GUARDA -> {
                kit.add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.WOODEN_SWORD));
                kit.add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.LEATHER_HELMET));
                kit.add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.LEATHER_CHESTPLATE));
            }
            case MINERADOR -> {
                kit.add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.WOODEN_PICKAXE));
                kit.add(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.COBBLESTONE, 32));
            }
            case APRICORN -> {
                for (String color : new String[]{"red", "blue", "yellow"}) {
                    net.minecraft.world.item.Item sapling = net.minecraft.core.registries.BuiltInRegistries.ITEM
                        .get(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("cobblemon", color + "_apricorn_sapling"));
                    if (sapling != net.minecraft.world.item.Items.AIR) {
                        kit.add(new net.minecraft.world.item.ItemStack(sapling, 2));
                    }
                }
            }
            default -> {
            }
        }

        for (net.minecraft.world.item.ItemStack stack : kit) {
            boolean tool = job.tool != null && stack.is(job.tool);
            boolean has = false;
            for (int i = 0; i < res.items.getContainerSize(); i++) {
                net.minecraft.world.item.ItemStack own = res.items.getItem(i);
                if (tool ? own.is(job.tool) : own.is(stack.getItem())) {
                    has = true;
                    break;
                }
            }

            if (!has) {
                Storage.insert(res.items, stack);
            }
        }
    }

    void openResident(ServerPlayer player, VillageData.Village village, int n) {
        final VillageData.Resident resident = village.residents.get(n);
        ServerLevel level = player.server.getLevel(village.dimension);
        if (level != null) {
            Life.talkMenu(resident, player);
            Life.speak(village, resident, player);
            RegistryAccess registryAccess = player.registryAccess();
            long beds = VillageLife.beds(level, village);
            ArrayList<Component> texts = new ArrayList<>();
            final Entity target = entity(level, resident.entityId);
            Companion.get().refresh(level, resident);

            resident.happiness = VillageLife.happiness(village, n, beds, VillageLife.hurt(target instanceof Mob mob ? mob : null), texts);
            CompoundTag tag = new CompoundTag();
            tag.putBoolean("owner", CityProtection.uses(player, village));
            tag.putInt("index", n);
            tag.putLong("village", village.center.asLong());
            tag.putString("name", resident.fullName());
            tag.putString("species", Compat.species(resident.species));
            tag.putString("job", Lang.json(role(village, n), registryAccess));
            tag.putString("personality", Lang.json(nature(resident), registryAccess));
            tag.putString("personalityHint", Lang.json(natureHint(resident), registryAccess));
            tag.putString("toolHint", Lang.json(toolHint(village, n), registryAccess));
            ListTag list = new ListTag();
            if (resident.partner >= 0 && resident.partner < village.residents.size()) {
                list.add(
                    StringTag.valueOf(Lang.json(Lang.tr(resident.female ? "family.wife" : "family.husband", village.residents.get(resident.partner).fullName()), registryAccess))
                );
            }

            if (resident.sibling >= 0 && resident.sibling < village.residents.size()) {
                list.add(
                    StringTag.valueOf(Lang.json(Lang.tr(resident.female ? "family.sister" : "family.brother", village.residents.get(resident.sibling).fullName()), registryAccess))
                );
            }

            if (list.isEmpty()) {
                list.add(StringTag.valueOf(Lang.json(Lang.tr("family.none"), registryAccess)));
            }

            tag.put("family", list);
            ListTag found = new ListTag();
            texts.forEach(text -> found.add(StringTag.valueOf(Lang.json(text, registryAccess))));
            tag.put("reasons", found);
            ContainerData containerData = new ContainerData() {
                @Override
                public int get(int count) {
                    return switch (count) {
                        case 0 -> resident.hunger;
                        case 1 -> resident.happiness;
                        case 2 -> {
                            if (target instanceof LivingEntity living && !living.isRemoved()) {
                                yield (int)Math.ceil(living.getHealth());
                            }

                            yield 0;
                        }
                        case 3 -> target instanceof LivingEntity otherLiving ? (int)otherLiving.getMaxHealth() : 20;
                        case 4 -> resident.held;
                        case 5 -> resident.pkHp;
                        case 6 -> resident.pkMax;
                        case 7 -> resident.pkBond;
                        default -> resident.pkLevel;
                    };
                }

                @Override
                public void set(int count, int index) {
                }

                @Override
                public int getCount() {
                    return 9;
                }
            };
            player.openMenu(
                new SimpleMenuProvider(
                    (count, inventory, who) -> new ResidentMenu(
                        count,
                        inventory,
                        resident.items,
                        containerData,
                        tag,
                        owner -> village.residents.contains(resident)
                            && VillageData.get(player.server).villages.contains(village)
                            && resident.bodies().stream().anyMatch(id -> near(level, id, owner))
                    ),
                    Names.show(resident.fullName())
                ),
                buf -> buf.writeNbt(tag)
            );
        }
    }

    // abas Atributos e Relações do menu do morador
    int residentInfo(ServerPlayer player, BlockPos pos, int index, String text) {
        VillageData.Village village = VillageData.get(player.server).near(player.serverLevel(), pos, 2);
        if (village == null || index < 0 || index >= village.residents.size()) {
            return 0;
        }

        ServerLevel level = player.server.getLevel(village.dimension);
        VillageData.Resident resident = village.residents.get(index);
        if (level == null || !CityProtection.belongs(player, village) && !near(level, resident.entityId, player)) {
            return 0;
        }

        if (text.equals("close")) {
            // a tela do morador fechou: ele volta ao que estava fazendo
            Life.endTalk(resident, player);
            return 1;
        }

        if (text.equals("general")) {
            if (player.containerMenu instanceof ResidentMenu) {
                player.closeContainer();
            }

            this.openResident(player, village, index);
            return 1;
        }

        RegistryAccess registryAccess = player.registryAccess();
        CompoundTag tag = new CompoundTag();
        tag.putString("tab", text);
        tag.putLong("village", village.center.asLong());
        tag.putInt("index", index);
        tag.putString("name", resident.fullName());
        tag.putBoolean("female", resident.female);
        tag.putString("skin", Looks.of(village, resident));
        tag.putString("role", Lang.json(role(village, index).append(" · ").append(nature(resident)), registryAccess));
        tag.putString("personalityHint", Lang.json(natureHint(resident), registryAccess));
        tag.putIntArray("attrs", resident.attrs);
        if (Compat.cobblemon()) {
            CompoundTag details = Companion.get().details(level, resident);
            if (details != null) {
                tag.put("pokemon", details);
            }
        }

        ListTag list = new ListTag();
        for (int i = 0; i < village.residents.size(); i++) {
            if (i != index) {
                VillageData.Resident person = village.residents.get(i);
                int bond = Social.bond(village, index, i);
                CompoundTag data = new CompoundTag();
                data.putInt("index", i);
                data.putString("name", person.fullName());
                data.putBoolean("female", person.female);
                data.putString("skin", Looks.of(village, person));
                data.putInt("value", bond);
                data.putString("label", Social.label(village, index, i, bond));
                data.putString("role", Lang.json(role(village, i).append(" · ").append(nature(person)), registryAccess));
                list.add(data);
            }
        }

        tag.put("relations", list);
        tag.putInt("marry", Social.MARRY);
        tag.put("requests", Requests.tag(village, index, Life.now(), registryAccess));
        if (resident.job == Job.GUARDA) {
            tag.put("combat", GuardWork.combat(level, village, resident));
        }
        Life.talk(resident, player);
        if (player.containerMenu instanceof ResidentMenu) {
            player.closeContainer();
        }

        ScreenPayload.send(player, "resident_info", tag);
        return 1;
    }

    private static boolean near(ServerLevel level, UUID id, Entity target) {
        Entity found = entity(level, id);
        return found != null && target.distanceToSqr(found) < 256.0;
    }

    private static MutableComponent role(VillageData.Village village, int index) {
        VillageData.Resident resident = village.residents.get(index);
        if (resident.child()) {
            return Lang.tr("role.child." + (resident.female ? "female" : "male"));
        } else if (village.auto && village.mayor == index) {
            return Lang.tr("role.leader." + (resident.female ? "female" : "male"));
        } else if (village.mayor == index) {
            return Lang.tr("role.mayor." + (resident.female ? "female" : "male"));
        } else {
            return village.isBuilder(index) ? Lang.tr("role.builder." + (resident.female ? "female" : "male")) : resident.job.title(resident.female);
        }
    }

    // Personalidade mostrada ao jogador. O psicopata só aparece como tal depois de desmascarado
    private static MutableComponent nature(VillageData.Resident res) {
        return res.exposed ? Lang.tr("personality.psycho") : res.personality.title(res.female);
    }

    private static MutableComponent natureHint(VillageData.Resident res) {
        return res.exposed ? Lang.tr("personality.psycho.desc") : res.personality.description();
    }

    private static Component toolHint(VillageData.Village village, int index) {
        VillageData.Resident resident = village.residents.get(index);
        if (resident.job == Job.FERREIRO) {
            return Lang.tr("hint.smith");
        } else if (resident.job == Job.APRICORN) {
            return Lang.tr("hint.apricorn");
        } else if (resident.job == Job.NURSE) {
            return Lang.tr("hint.nurse");
        } else if (resident.job == Job.CURANDEIRO) {
            return Lang.tr("hint.healer");
        } else if (resident.job == Job.MERCADO) {
            return Lang.tr("hint.marketer");
        } else if (resident.job == Job.TAVERNA) {
            return Lang.tr("hint.tavernkeeper");
        } else if (resident.job == Job.BIBLIOTECA) {
            return Lang.tr("hint.librarian");
        } else if (resident.job.tool != null) {
            return Lang.tr("hint.tool", resident.job.toolName());
        } else {
            return !village.isBuilder(index) && village.firstBuilt ? Lang.tr("hint.free") : Lang.tr("hint.builder");
        }
    }

    void open(ServerPlayer player, VillageData.Village village) {
        this.open(player, village, Job.NONE);
    }

    void reopenHall(ServerPlayer player, VillageData.Village village) {
        this.open(player, village, Job.NONE);
    }

    private void open(ServerPlayer player, VillageData.Village village, Job job) {
        this.open(player, village, job, false);
    }

    // choose = abre já na escolha do prefeito, se a vila está esperando um e o jogador pode escolher
    private void open(ServerPlayer player, VillageData.Village village, Job job, boolean choose) {
        if (player.containerMenu instanceof ResidentMenu) {
            player.closeContainer();
        }

        CompoundTag tag = new CompoundTag();
        tag.putString("hiring", job.name());
        tag.putLong("pos", village.center.asLong());
        tag.putString("name", village.name);
        tag.putInt("mayor", village.mayor);
        tag.putInt("builder", village.builder);
        tag.putIntArray("builders", village.builders().stream().mapToInt(Integer::intValue).toArray());
        tag.putInt("maxBuilders", village.maxBuilders());
        tag.putBoolean("hut", village.hut != null);
        tag.putBoolean("hutWaiting", hutWaiting(player.server, village));
        tag.putBoolean("firstBuilt", village.firstBuilt);
        tag.putBoolean("owner", CityProtection.runs(player, village));
        tag.putBoolean("needsMayor", MayorCall.needsMayor(village));
        tag.putBoolean("choosing", choose && MayorCall.needsMayor(village) && CityProtection.runs(player, village));
        tag.putInt("houses", village.houses.size());
        tag.putBoolean("warehouse", village.warehouse != null);
        tag.putBoolean("cobblemon", ModList.get().isLoaded("cobblemon"));
        ListTag list = new ListTag();
        village.works.forEach((work, pos) -> {
            CompoundTag data = new CompoundTag();
            data.putString("job", work.name());
            data.putLong("pos", pos.asLong());
            data.putString("place", Lang.json(work.place(), player.registryAccess()));
            list.add(data);
        });
        tag.put("works", list);
        tag.put("buildings", buildingsTag(player.server, village));
        tag.put("clan", Clans.guiTag(player, village));
        tag.put("proposals", Proposals.guiTag(player, village));
        if (village.hut != null) {
            tag.putLong("hutPos", village.hut.asLong());
        }
        ListTag found = new ListTag();
        ServerLevel level = player.server.getLevel(village.dimension);

        for (int i = 0; i < village.residents.size(); i++) {
            found.add(residentTag(player, level, village, i));
        }

        tag.put("residents", found);
        ScreenPayload.send(player, "village", tag);
    }


    // construções da vila com o nível de cada uma, pra aba Construções da prefeitura
    private static ListTag buildingsTag(MinecraftServer server, VillageData.Village village) {
        ListTag list = buildingsList(village);
        java.util.Map<String, Integer> cache = new java.util.HashMap<>();
        for (int i = 0; i < list.size(); i++) {
            CompoundTag t = list.getCompound(i);
            t.putInt("plans", cache.computeIfAbsent(t.getString("key"), k -> planLevels(server, k)));
        }

        return list;
    }

    // bits 1..5 ligados pra cada nível que tem planta salva pro bloco dessa construção
    private static int planLevels(MinecraftServer server, String key) {
        Block block = BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath(Civilization.ID, key));
        int bits = 0;
        for (Library.Ref ref : Library.withBlock(server, block)) {
            Blueprint plan = Library.load(server, ref);
            if (plan != null) {
                bits |= 1 << plan.level();
            }
        }

        return bits;
    }

    private static ListTag buildingsList(VillageData.Village village) {
        ListTag list = new ListTag();
        list.add(building(Levels.HALL, village.center, Levels.of(village, Levels.HALL), -1));
        if (village.hut != null) {
            list.add(building(Levels.HUT, village.hut, Levels.of(village, Levels.HUT), village.builder));
        }

        if (village.warehouse != null) {
            list.add(building("warehouse", village.warehouse, Levels.of(village, "warehouse"), -1));
        }

        for (Job job : Job.values()) {
            BlockPos pos = village.works.get(job);
            if (pos != null && job.available()) {
                list.add(building(job.blockId, pos, Levels.of(village, job), worker(village, job)));
            }
        }

        for (VillageData.House house : village.houses) {
            CompoundTag tag = building(Levels.HOUSE, house.pos, house.built ? house.level : 0, -1);
            tag.putInt("beds", house.beds);
            list.add(tag);
        }

        return list;
    }

    private static CompoundTag building(String text, BlockPos pos, int n, int count) {
        CompoundTag tag = new CompoundTag();
        tag.putString("key", text);
        tag.putLong("pos", pos.asLong());
        tag.putInt("level", n);
        tag.putInt("worker", count);
        return tag;
    }

    // tudo o que as telas da prefeitura e dos locais de trabalho mostram sobre um morador
    private static CompoundTag residentTag(ServerPlayer player, ServerLevel level, VillageData.Village village, int index) {
        VillageData.Resident resident = village.residents.get(index);
        RegistryAccess registryAccess = player.registryAccess();
        CompoundTag tag = new CompoundTag();
        tag.putInt("index", index);
        tag.putString("job", resident.job.name());
        tag.putString("name", resident.fullName());
        tag.putString("first", resident.first);
        tag.putString("last", resident.last);
        tag.putBoolean("female", resident.female);
        tag.putString("skin", Looks.of(village, resident));
        tag.putString("species", Compat.species(resident.species));
        tag.putBoolean("home", resident.home != null);
        if (resident.home != null) {
            tag.putLong("homePos", resident.home.asLong());
        }

        tag.putString("role", Lang.json(role(village, index), registryAccess));
        tag.putString("personality", Lang.json(nature(resident), registryAccess));
        // primeiro pedido do morador, mostrado no canto do rosto dele
        java.util.List<Requests.Need> needs = Requests.list(village, index, Life.now());
        if (!needs.isEmpty()) {
            tag.putString("need", BuiltInRegistries.ITEM.getKey(needs.get(0).icon()).toString());
            tag.putBoolean("needUrgent", needs.get(0).urgent());
        }

        if (resident.child() && level != null) {
            tag.putString("age", Lang.json(Family.age(level, resident), registryAccess));
        }

        for (VillageData.Resident parent : village.residents) {
            if (parent.id.equals(resident.mother) || parent.id.equals(resident.father)) {
                tag.putString(parent.id.equals(resident.mother) ? "mother" : "father", parent.fullName());
            }
        }

        tag.putInt("hunger", resident.hunger);
        tag.putInt("happiness", resident.happiness);
        BlockPos pos = resident.job == Job.NONE ? null : village.works.get(resident.job);
        if (pos != null) {
            tag.putLong("workPos", pos.asLong());
            tag.putString("workPlace", Lang.json(resident.job.place(), registryAccess));
        }

        if (!resident.hand().isEmpty()) {
            tag.put("tool", resident.hand().save(registryAccess));
        }

        Entity target = level == null ? null : entity(level, resident.entityId);
        if (target instanceof LivingEntity living && !living.isRemoved()) {
            tag.putInt("health", (int)Math.ceil(living.getHealth()));
            tag.putInt("maxHealth", (int)living.getMaxHealth());
        }

        if (resident.partner >= 0 && resident.partner < village.residents.size()) {
            tag.putString("partner", village.residents.get(resident.partner).fullName());
        }

        if (ModList.get().isLoaded("cobblemon")) {
            tag.put("team", team(level, resident));
        }

        return tag;
    }

    // o time Cobblemon do morador: o parceiro primeiro e depois os que ele capturou
    private static ListTag team(ServerLevel level, VillageData.Resident resident) {
        ListTag list = new ListTag();
        if (resident.species == null || resident.species.isEmpty() || !Compat.cobblemon()) {
            return list;
        } else {
            Companion.get().refresh(level, resident);

            CompoundTag data = new CompoundTag();
            data.putString("species", Compat.species(resident.species));
            data.putInt("level", resident.pkLevel);
            data.putInt("hp", resident.pkHp);
            data.putInt("maxHp", resident.pkMax);
            data.putInt("bond", resident.pkBond);
            list.add(data);
            for (VillageData.Mate mate : resident.team) {
                CompoundTag tag = new CompoundTag();
                tag.putString("species", mate.species);
                tag.putInt("level", mate.level);
                tag.putInt("hp", mate.hp);
                tag.putInt("maxHp", mate.max);
                tag.putInt("bond", mate.bond);
                list.add(tag);
            }

            return list;
        }
    }

    // tela do local de trabalho: quem trabalha ali e quem está livre para assumir
    void openWork(ServerPlayer player, VillageData.Village village, Job job) {
        BlockPos pos = village.works.get(job);
        if (pos != null) {
            if (player.containerMenu instanceof ResidentMenu) {
                player.closeContainer();
            }

            ServerLevel level = player.server.getLevel(village.dimension);
            CompoundTag tag = new CompoundTag();
            tag.putLong("pos", pos.asLong());
            tag.putString("job", job.name());
            tag.putString("place", Lang.json(job.place(), player.registryAccess()));
            tag.putString("village", village.name);
            if (Inn.ready(player.server, village)) {
                tag.putLong("inn", village.works.get(Job.ESTALAJADEIRO).asLong());
            }
            tag.putInt("level", Levels.of(village, job));
            tag.putBoolean("owner", CityProtection.runs(player, village));
            tag.putBoolean("items", CityProtection.uses(player, village));
            tag.putBoolean("cobblemon", ModList.get().isLoaded("cobblemon"));
            if (job.tool != null) {
                tag.putString("toolName", Lang.json(job.toolName(), player.registryAccess()));
            }

            tag.putBoolean("stall", job == Job.MERCADO && Market.ready(player.server, village));
            if (job == Job.GUARDA) {
                tag.putBoolean("guards", true);
                tag.putInt("guardCount", GuardWork.guards(village));
                tag.putBoolean("canOrder", GuardWork.commands(player, village));
                tag.putInt("prisoners", village.prison.list.size());
                tag.putInt("cells", Prison.capacity(level, village));
                if (village.escort != null) {
                    ServerPlayer who = player.server.getPlayerList().getPlayer(village.escort);
                    tag.putString("escort", who != null ? who.getGameProfile().getName() : "?");
                    tag.putBoolean("escortMe", village.escort.equals(player.getUUID()));
                }
            }

            if (Reference.uses(job)) {
                tag.putBoolean("refSlot", true);
                tag.putString("reference", village.references.getOrDefault(job.blockId, ""));
            }

            int n = worker(village, job);
            tag.putInt("worker", n);
            ListTag list = new ListTag();

            for (int i = 0; i < village.residents.size(); i++) {
                VillageData.Resident resident = village.residents.get(i);
                if (i == n || village.mayor != i && !village.isBuilder(i) && resident.job == Job.NONE && !Prison.jailed(village, resident) && !resident.child()) {
                    list.add(residentTag(player, level, village, i));
                }
            }

            tag.put("residents", list);
            ScreenPayload.send(player, "work", tag);
        }
    }

    // botão Evoluir da prefeitura: mostra a planta do próximo nível no lugar da construção
    private int upgradeCommand(ServerPlayer player, BlockPos pos, BlockPos spot) {
        VillageData.Village near = VillageData.get(player.server).near(player.serverLevel(), pos, 2);
        if (near == null) {
            return 0;
        } else if (!CityProtection.runs(player, near)) {
            tell(player, Lang.tr("msg.only_founder"), ChatFormatting.RED);
            return 0;
        }

        ListTag list = buildingsTag(player.server, near);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag compound = list.getCompound(i);
            if (compound.getLong("pos") == spot.asLong()) {
                int level = compound.getInt("level");
                if (level <= 0 || level >= Levels.MAX) {
                    return 0;
                }

                player.closeContainer();
                Planner.INSTANCE.startHouse(player, spot, player.serverLevel().getBlockState(spot).getBlock(), level + 1);
                return 1;
            }
        }

        return 0;
    }

    private int workCommand(ServerPlayer player, BlockPos pos, Job job, String text, int index) {
        VillageData villageData = VillageData.get(player.server);
        VillageData.Village near = villageData.near(player.serverLevel(), pos, 2);
        if (near != null && text.equals("fire_hall")) {
            if (!CityProtection.runs(player, near) || index < 0 || index >= near.residents.size()) {
                return 0;
            }

            VillageData.Resident resident = near.residents.get(index);
            if (near.isBuilder(index)) {
                near.dropBuilder(index);
                ConstructionManager.INSTANCE.release(player.server, near, index);
                villageData.setDirty();
                say(player, resident, Lang.tr("say.fired", Levels.name(Levels.HUT)));
            } else if (resident.job != Job.NONE) {
                Job work = resident.job;
                resident.job = Job.NONE;
                resident.workTicks = 0;
                villageData.setDirty();
                say(player, resident, Lang.tr("say.fired", work.place()));
            }

            this.open(player, near);
            return 1;
        } else if (near == null || !job.staffed() || !near.works.containsKey(job)) {
            return 0;
        } else if (!(text.equals("inventory") ? CityProtection.uses(player, near) : CityProtection.runs(player, near))) {
            tell(player, Lang.tr("msg.only_founder"), ChatFormatting.RED);
            return 0;
        } else {
            int n = worker(near, job);
            switch (text) {
                case "hire":
                    if (this.hire(player, pos, job, index) == 0) {
                        return 0;
                    }
                    break;
                case "hire_hall":
                    if (this.hire(player, pos, job, index) == 0) {
                        return 0;
                    }

                    this.open(player, near);
                    return 1;
                case "fire":
                    if (n < 0) {
                        return 0;
                    }

                    VillageData.Resident resident = near.residents.get(n);
                    resident.job = Job.NONE;
                    resident.workTicks = 0;
                    villageData.setDirty();
                    say(player, resident, Lang.tr("say.fired", job.place()));
                    break;
                case "inventory":
                    if (n < 0) {
                        return 0;
                    }

                    this.openResident(player, near, n);
                    return 1;
                case "newcomer":
                    if (n >= 0 || someoneFree(near)) {
                        return 0;
                    }

                    this.staff(player, near, job);
                    break;
                default:
                    return 0;
            }

            this.openWork(player, near, job);
            return 1;
        }
    }

    private int appoint(ServerPlayer player, BlockPos pos, int index, boolean ok, boolean done) {
        VillageData villageData = VillageData.get(player.server);
        VillageData.Village near = villageData.near(player.serverLevel(), pos, 2);
        if (near != null && index >= 0 && index < near.residents.size()) {
            if (!CityProtection.runs(player, near)) {
                tell(player, Lang.tr("msg.only_founder"), ChatFormatting.RED);
                return 0;
            } else {
                VillageData.Resident resident = near.residents.get(index);
                if (resident.child()) {
                    tell(player, Lang.tr("msg.child_cant_work", resident.fullName()), ChatFormatting.RED);
                    return 0;
                }

                if (ok) {
                    if (!near.firstBuilt) {
                        tell(player, Lang.tr("msg.first_build_first"), ChatFormatting.RED);
                        return 0;
                    }

                    if (near.isBuilder(index)) {
                        near.dropBuilder(index);
                        ConstructionManager.INSTANCE.release(player.server, near, index);
                    }

                    resident.job = Job.NONE;
                    near.mayor = index;
                    MayorCall.INSTANCE.refresh(player.server);
                    say(
                        player,
                        resident,
                        Lang.tr(resident.female ? "say.thanks_mayor.female" : "say.thanks_mayor.male", Lang.tr(near.hut == null ? "say.need_hut" : "say.will_care"))
                    );
                    if (!near.hutGiven && near.hut == null) {
                        near.hutGiven = true;
                        ItemHandlerHelper.giveItemToPlayer(player, new ItemStack(Registry.BUILDER_HUT_ITEM.get()));
                    }
                } else {
                    if (near.hut == null) {
                        tell(player, Lang.tr("msg.place_hut_first"), ChatFormatting.RED);
                        return 0;
                    }

                    if (near.mayor == index) {
                        tell(player, Lang.tr("msg.mayor_busy", resident.fullName()), ChatFormatting.RED);
                        return 0;
                    }

                    boolean orphaned = ConstructionManager.INSTANCE.orphaned(player.server, near);
                    if (near.isBuilder(index)) {
                        return 0;
                    } else if (near.builder >= 0 && near.builders().size() >= near.maxBuilders()) {
                        tell(player, Lang.tr("msg.builder_limit", near.maxBuilders()), ChatFormatting.RED);
                        return 0;
                    }

                    if (near.builder < 0) {
                        near.builder = index;
                    } else {
                        near.helpers.add(index);
                    }

                    resident.job = Job.NONE;
                    if (orphaned) {
                        ConstructionManager.INSTANCE.adopt(player.server, near);
                    }

                    say(player, resident, Lang.tr("say.builder_ready"));
                }

                villageData.setDirty();
                if (!ok && hutWaiting(player.server, near)) {
                    this.buildHouse(player, near, near.hut, Registry.BUILDER_HUT.get());
                } else if (done) {
                    this.openHut(player, near, false);
                } else if (ok) {
                    this.open(player, near);
                } else {
                    tell(player, Lang.tr("msg.builder_chosen", resident.fullName()), ChatFormatting.GREEN);
                    this.open(player, near);
                }

                return 1;
            }
        } else {
            return 0;
        }
    }

    private static Component title(VillageData.Village village, int index, LivingEntity living) {
        VillageData.Resident resident = village.residents.get(index);
        MutableComponent text;
        if (village.mayor != index && !village.isBuilder(index) && resident.job == Job.NONE) {
            text = Names.show(resident.fullName());
        } else {
            ChatFormatting chatFormatting = village.mayor == index ? ChatFormatting.GOLD : (village.isBuilder(index) ? ChatFormatting.AQUA : ChatFormatting.GREEN);
            text = Lang.tr("title", role(village, index), resident.fullName()).withStyle(chatFormatting);
        }

        if (village.auto && living.getServer() != null) {
            // moradores das cidades de NPC mostram a sigla do clã deles
            ClanData.Clan clan = ClanData.get(living.getServer()).of(village.owner);
            if (clan != null) {
                return Clans.prefix(clan).append(text);
            }
        }

        return text;
    }

    // fala de um morador, num balão na cabeça dele (ver Speech): ouvem o jogador com quem ele fala e todos os jogadores da vila dele
    static void say(ServerPlayer who, VillageData.Resident resident, Component text) {
        if (who == null) {
            return;
        }

        java.util.Set<ServerPlayer> heard = new java.util.LinkedHashSet<>(List.of(who));
        for (VillageData.Village village : VillageData.get(who.server).villages) {
            if (village.residents.contains(resident)) {
                heard.addAll(CityProtection.people(who.server, village));
            }
        }

        heard.forEach(player -> whisper(player, resident, text));
    }

    // fala só pra um jogador (cumprimentos, que levam o nome dele)
    static void whisper(ServerPlayer player, VillageData.Resident resident, Component text) {
        Speech.to(player, resident, text);
    }

    // aviso da vila no chat, para todos os jogadores dela que estão online
    static void tellAll(MinecraftServer server, VillageData.Village village, MutableComponent text, ChatFormatting color) {
        CityProtection.people(server, village).forEach(player -> tell(player, text.copy(), color));
    }

    static Entity entity(ServerLevel level, UUID id) {
        return id == null ? null : level.getEntity(id);
    }

    static BlockPos surface(ServerLevel level, int n, int count) {
        return new BlockPos(n, level.getHeight(Types.MOTION_BLOCKING_NO_LEAVES, n, count), count);
    }

    private static BlockPos home(ServerLevel level, VillageData.Village village, int n) {
        BlockPos pos = village.anchor(n);
        boolean ok = village.residents.get(n).job != Job.NONE;
        Random random = new Random(pos.asLong() * 31L + n);
        BlockPos spot = Spots.find(level, village, pos, 1, ok ? 3 : 6, random, ok);
        if (spot == null) {
            spot = Spots.find(level, village, pos, 7, 18, random, false);
        }

        return spot != null ? spot : surface(level, pos.getX() + 2, pos.getZ());
    }

    private static void spawnResident(ServerLevel level, VillageData.Village village, int n) {
        VillageData.Resident resident = village.residents.get(n);
        ResidentEntity body = Registry.RESIDENT.get().create(level);
        if (body == null) {
            Civilization.LOG.error("Could not create the resident entity");
        } else {
            BlockPos pos = home(level, village, n);
            body.moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 0.0F, 0.0F);
            body.setPersistenceRequired();
            Walking.calm(body, Stats.speed(resident));
            body.setCustomName(title(village, n, body));
            body.setLook(ResidentEntity.skinKey(resident.fullName(), resident.female), Looks.of(village, resident));
            body.getPersistentData().putString("civilization_morador", village.id.toString());

            for (EquipmentSlot equipmentSlot : EquipmentSlot.values()) {
                body.setDropChance(equipmentSlot, 0.0F);
            }

            dress(body, resident, 0L);
            resident.entityId = body.getUUID();
            level.addFreshEntity(body);
        }
    }

    private static void dress(Mob mob, VillageData.Resident resident, long time) {
        for (int i = 0; i < SLOTS.length; i++) {
            ItemStack stack = resident.items.getItem(EQUIPMENT[i]);
            if (mob.getItemBySlot(SLOTS[i]) != stack) {
                mob.setItemSlot(SLOTS[i], stack);
            }
        }

        ItemStack held = resident.hand();
        if (time >= resident.showing && mob.getMainHandItem() != held) {
            mob.setItemSlot(EquipmentSlot.MAINHAND, held);
        }
    }

    private static void spawnPokemon(ServerLevel level, VillageData.Village village, int index) {
        Companion companion = Companion.get();
        if (companion.present()) {
            companion.spawn(level, village, index, home(level, village, index));
        }
    }

    @SubscribeEvent
    public void onServerTick(Post event) {
        MinecraftServer server = event.getServer();
        if (server.getTickCount() % 20 == 7) {
            VillageData villageData = VillageData.get(server);

            for (VillageData.Village village : new ArrayList<>(villageData.villages)) {
                ServerLevel level = server.getLevel(village.dimension);
                if (level != null) {
                    Civilization.guard("a village", () -> this.tick(server, villageData, village, level));
                }
            }
        }
    }

    // dias de jogo sem ninguém até um morador novo aparecer na vila
    private static final int RESTART_DAYS = 3;

    /**
     * Vila em que todos morreram: depois de RESTART_DAYS dias (dormir conta) chega um morador, pra ela recomeçar.
     * Vale também pras cidades de NPC, onde ele vira o líder (CityAutonomy.succession).
     */
    private static void restart(MinecraftServer server, VillageData data, VillageData.Village village, ServerLevel level) {
        long time = level.getDayTime();
        if (!village.residents.isEmpty()) {
            if (village.emptySince >= 0L) {
                village.emptySince = -1L;
                data.setDirty();
            }

            return;
        }

        if (village.emptySince < 0L || time < village.emptySince) {
            // acabou de esvaziar, ou alguém voltou o relógio com /time set
            village.emptySince = time;
            data.setDirty();
            tellAll(server, village, Lang.tr("msg.village_empty", village.name, RESTART_DAYS), ChatFormatting.GOLD);
        } else if (time - village.emptySince >= RESTART_DAYS * 24000L && !night(level) && level.isPositionEntityTicking(village.center)
            && !Invasions.INSTANCE.active(village)) {
            RandomSource random = level.getRandom();
            VillageData.Resident newcomer = makeResident(new Random(random.nextLong()), village, random.nextBoolean());
            join(server, village, newcomer);
            village.emptySince = -1L;
            ConstructionManager.INSTANCE.resume(server, village);
            say(CityProtection.contact(server, village), newcomer, Lang.tr("say.restart", village.name));
        }
    }

    private void tick(MinecraftServer server, VillageData villageData, VillageData.Village village, ServerLevel level) {
        restart(server, villageData, village, level);
        for (int i = 0; i < village.residents.size(); i++) {
            VillageData.Resident resident = village.residents.get(i);
            BlockPos pos = village.anchor(i);
            if (level.isPositionEntityTicking(pos)) {
                Entity target = entity(level, resident.entityId);
                Entity found = entity(level, resident.pokemonId);
                resident.goneEntity = target == null ? resident.goneEntity + 1 : 0;
                resident.gonePokemon = found == null && Companion.get().present() && !Companion.get().resting(resident) ? resident.gonePokemon + 1 : 0;
                if (resident.goneEntity >= 4) {
                    resident.goneEntity = 0;
                    spawnResident(level, village, i);
                    villageData.setDirty();
                }

                if (resident.gonePokemon >= 4) {
                    resident.gonePokemon = 0;
                    spawnPokemon(level, village, i);
                    villageData.setDirty();
                }

                if (target instanceof ResidentEntity otherBody) {
                    refresh(otherBody, village, i, level.getGameTime());
                }

                if (found instanceof Mob mob) {
                    Walking.calm(mob, 0.28);
                }

                // na hora de dormir a obra espera
                boolean ok = ConstructionManager.INSTANCE.busy(server, village, i) && !Sleep.bedtime(level, village, resident)
                    && !Errands.active(resident);
                if (target instanceof ResidentEntity stuck && (Walking.sliding(stuck) || stuck.isInWall() && !Prison.jailed(village, resident) && Walking.free(level, stuck))) {
                    // puseram um bloco em cima dele: sai pro lugar livre mais perto
                } else if (Prison.jailed(village, resident)) {
                    // preso ou a caminho da cela: não senta nem passeia (quem move é o Prison)
                    resident.leisure = null;
                    resident.seat = null;
                } else if (target instanceof ResidentEntity sleeper && Sleep.step(level, village, resident, sleeper, village.center)) {
                    // dormindo ou indo deitar (quem move é o Sleep)
                } else if (target instanceof ResidentEntity body && (Places.leisure(level, village, i, body, ok || Errands.active(resident)) || Life.still(resident) || Psycho.busy(resident) || Romance.busy(resident) || Life.busy(resident))) {
                    // na praça, na taverna, no parque... (quem move é o Places); conversando sentado, continua sentado
                } else if (!ok && target instanceof Mob otherMob) {
                    stay(level, village, i, otherMob);
                }

                if (!ok && target != null && found instanceof Mob mob2 && !Life.busy(resident)) {
                    double distanceToSqr = mob2.distanceToSqr(target);
                    if (resident.pkTask != null) {
                        // o Pokémon foi ajudar em alguma coisa (ver PokemonHelp): vai até lá em vez de seguir o dono
                        if (mob2.blockPosition().distSqr(resident.pkTask) > 4) {
                            Walking.go(mob2, resident.pkTask, null);
                        }
                    } else if (distanceToSqr > 9.0) {
                        Walking.go(mob2, target.blockPosition(), null);
                    }
                }
            }
        }

        Travelers.second(server, villageData, village, level);
        VillageLife.second(server, villageData, village, level);
        Civilization.guard("companions", () -> Companion.get().second(server, villageData, village, level));
    }

    private static void refresh(ResidentEntity body, VillageData.Village village, int n, long time) {
        Component text = title(village, n, body);
        if (!text.equals(body.getCustomName())) {
            body.setCustomName(text);
        }

        VillageData.Resident resident = village.residents.get(n);
        Walking.calm(body, Stats.speed(resident));
        body.setLook(ResidentEntity.skinKey(resident.fullName(), resident.female), Looks.of(village, resident));
        dress(body, resident, time);
    }

    private static boolean night(ServerLevel level) {
        long time = level.getDayTime() % 24000L;
        return time >= 12700L && time < 23300L;
    }

    private static void stay(ServerLevel level, VillageData.Village village, int n, Mob mob) {
        VillageData.Resident resident = village.residents.get(n);
        if (resident.guardTarget != null) {
            // guarda em combate: quem move é o GuardWork
            return;
        }

        if (resident.escortOf != null) {
            // escoltando o líder: quem move é o GuardWork
            return;
        }

        if (Prison.jailed(village, resident)) {
            // preso: fica na cela (ver Prison)
            return;
        }

        if (Life.still(resident)) {
            // conversando, comendo ou acenando: fica parado (ver Life)
            return;
        }

        if (resident.errand != null && !resident.scared && !resident.wounded) {
            // indo a pé ao armazém ou ao baú da obra (ver Errands)
            if (resident.errandSpot != null && mob.blockPosition().distManhattan(resident.errandSpot) > 1) {
                Walking.go(mob, resident.errandSpot, null);
            }

            return;
        }

        if (resident.zoneSpot != null) {
            // Trabalhando numa zona (mina, plantação...): vai até o lugar do trabalho.
            if (mob.blockPosition().distManhattan(resident.zoneSpot) > 1) {
                Walking.go(mob, resident.zoneSpot, null);
            }
            return;
        }

        BlockPos pos = village.anchor(n);
        boolean ok = resident.job != Job.NONE && village.works.containsKey(resident.job);
        boolean shelter = false;
        if (resident.job != Job.GUARDA && resident.home != null && Invasions.INSTANCE.active(village)) {
            // invasão: quem não é guarda se esconde em casa
            pos = resident.home;
            ok = false;
            shelter = true;
        } else if (resident.wounded && village.works.containsKey(Job.CURANDEIRO)) {
            // ferido: vai pra Enfermaria se tratar
            pos = village.works.get(Job.CURANDEIRO);
            ok = false;
        } else if (resident.job != Job.GUARDA && resident.job != Job.CURANDEIRO && resident.home != null && (night(level) || resident.scared)) {
            // à noite ou com monstro perto: todos (menos guardas e curandeiro) ficam dentro de casa
            pos = resident.home;
            ok = false;
            shelter = true;
        }

        resident.spotTicks -= 20;
        boolean done = resident.spot == null || !pos.equals(resident.spotAnchor) || resident.spotTicks <= 0
            || ConstructionManager.INSTANCE.inSite(level.getServer(), village.id, resident.spot)
            || shelter && resident.spotTicks < 20 * 55 && level.canSeeSky(resident.spot);
        if (done) {
            Random random = new Random(level.getRandom().nextLong());
            resident.spot = shelter ? Spots.indoor(level, village, pos, random) : (ok ? home(level, village, n) : Spots.find(level, village, pos, 3, 14, random, false));
            if (resident.spot == null) {
                resident.spot = home(level, village, n);
            }

            resident.spotAnchor = pos;
            resident.spotTicks = 20 * (ok || shelter ? 60 : 15 + level.getRandom().nextInt(20));
        }

        if (mob.blockPosition().distManhattan(resident.spot) > 1) {
            Walking.go(mob, resident.spot, null);
        }
    }

    @SubscribeEvent
    public void onInteract(EntityInteract entityInteract) {
        // batalha dos moradores: clicar em qualquer um deles abre a batalha pra assistir
        if (entityInteract.getEntity() instanceof ServerPlayer watcher && entityInteract.getHand() == InteractionHand.MAIN_HAND && Companion.get().watch(watcher, entityInteract.getTarget())) {
            entityInteract.setCanceled(true);
            entityInteract.setCancellationResult(InteractionResult.SUCCESS);
            return;
        }

        String text = entityInteract.getTarget().getPersistentData().getString("civilization_morador");
        if (!text.isEmpty()) {
            entityInteract.setCanceled(true);
            entityInteract.setCancellationResult(InteractionResult.SUCCESS);
            if (entityInteract.getHand() == InteractionHand.MAIN_HAND && entityInteract.getEntity() instanceof ServerPlayer player) {
                VillageData.Village byId = VillageData.get(player.server).byId(UUID.fromString(text));
                if (byId == null) {
                    return;
                }

                UUID uuid = entityInteract.getTarget().getUUID();
                for (VillageData.Resident person : byId.residents) {
                    // cidade de NPC com raiva do jogador: ninguém conversa nem vende
                    if ((uuid.equals(person.entityId) || person.owns(uuid)) && Reputation.refuses(player, byId, person)) {
                        return;
                    }
                }

                if (Travelers.interact(player, byId, entityInteract.getTarget()) || Market.interact(player, byId, entityInteract.getTarget())) {
                    return;
                }

                for (int i = 0; i < byId.residents.size(); i++) {
                    VillageData.Resident resident = byId.residents.get(i);
                    if (uuid.equals(resident.entityId) || resident.owns(uuid)) {
                        this.openResident(player, byId, i);
                        return;
                    }
                }
            }
        }
    }

    @SubscribeEvent
    public void onDamage(LivingIncomingDamageEvent event) {
        LivingEntity living = event.getEntity();
        if (living.getPersistentData().contains("civilization_morador") && !event.getSource().is(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
            if (!(living instanceof ResidentEntity)) {
                event.setCanceled(true);
            } else if (!Config.RESIDENTS_CAN_DIE.get() && event.getSource().getEntity() instanceof Player) {
                event.setCanceled(true);
            }
        }
    }

    @SubscribeEvent
    public void onHurt(Pre event) {
        if (event.getEntity() instanceof ResidentEntity body
            && body.getPersistentData().contains("civilization_morador")
            && !event.getSource().is(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
            if (!Config.RESIDENTS_CAN_DIE.get()) {
                float amount = Math.max(0.0F, body.getHealth() - 1.0F);
                if (event.getNewDamage() > amount) {
                    event.setNewDamage(amount);
                }
            }

            if (body.level().getServer() != null) {
                if (event.getSource().getEntity() instanceof ServerPlayer hitter) {
                    VillageData.get(hitter.server).villages.stream().flatMap(v -> v.residents.stream())
                        .filter(r -> body.getUUID().equals(r.entityId)).findFirst().ifPresent(r -> Life.struck(r, hitter));
                }

                VillageData.get(body.level().getServer()).setDirty();
            }
        }
    }

    @SubscribeEvent
    public void onAttack(AttackEntityEvent event) {
        Entity entity = event.getTarget();
        if (entity.getPersistentData().contains("civilization_morador")) {
            if (!(entity instanceof ResidentEntity) || !Config.RESIDENTS_CAN_DIE.get()) {
                event.setCanceled(true);
            }
        }
    }

    @SubscribeEvent
    public void onDeath(LivingDeathEvent event) {
        if (event.getEntity() instanceof ResidentEntity body && body.level() instanceof ServerLevel level && body.getPersistentData().contains("civilization_morador")
            )
         {
            MinecraftServer server = level.getServer();
            VillageData villageData = VillageData.get(server);

            for (VillageData.Village village : villageData.villages) {
                if (Travelers.died(server, villageData, village, body)) {
                    return;
                }

                for (int i = 0; i < village.residents.size(); i++) {
                    if (body.getUUID().equals(village.residents.get(i).entityId)) {
                        died(server, level, villageData, village, i, body);
                        return;
                    }
                }
            }
        }
    }

    private static void died(MinecraftServer server, ServerLevel level, VillageData villageData, VillageData.Village village, int dead, ResidentEntity body) {
        VillageData.Resident resident = village.residents.get(dead);
        drop(level, body.blockPosition(), resident.items);
        pokemon(level, resident);

        Social.mourn(village, dead, level.getGameTime());
        MutableComponent news = Psycho.deathMessage(resident, body);
        removeResident(server, villageData, village, dead);
        tellAll(server, village, news != null ? news : Lang.tr("msg.resident_died", resident.fullName()), ChatFormatting.RED);
    }

    // os Pokémon do morador somem junto com ele
    static void pokemon(ServerLevel level, VillageData.Resident res) {
        for (UUID id : res.bodies()) {
            Entity body = entity(level, id);
            if (body != null && !id.equals(res.entityId)) {
                body.discard();
            }
        }
    }

    static void removeResident(MinecraftServer server, VillageData villageData, VillageData.Village village, int n) {
        village.residents.remove(n);
        village.mayor = shift(village.mayor, n);
        village.builder = shift(village.builder, n);
        java.util.List<Integer> numbers = new java.util.ArrayList<>();
        for (int count : village.helpers) {
            int index = shift(count, n);
            if (index >= 0) {
                numbers.add(index);
            }
        }

        village.helpers.clear();
        village.helpers.addAll(numbers);

        for (VillageData.Resident resident : village.residents) {
            resident.partner = shift(resident.partner, n);
            resident.sibling = shift(resident.sibling, n);
        }

        ConstructionManager.INSTANCE.residentRemoved(server, village, n);
        villageData.setDirty();
    }

    private static int shift(int n, int count) {
        return n == count ? -1 : (n > count ? n - 1 : n);
    }

    @SubscribeEvent
    public void onJoin(EntityJoinLevelEvent event) {
        Entity entity = event.getEntity();
        if (!event.getLevel().isClientSide()) {
            if (entity.getPersistentData().contains("civilization_obra") || !Companion.get().allowed(entity)) {
                event.setCanceled(true);
            } else if (entity.getPersistentData().contains("civilization_morador")) {
                boolean anyMatch = VillageData.get(event.getLevel().getServer())
                    .villages
                    .stream()
                    .flatMap(village -> village.residents.stream())
                    .anyMatch(resident -> entity.getUUID().equals(resident.entityId) && entity instanceof ResidentEntity || resident.owns(entity.getUUID()));
                if (!anyMatch && !Travelers.known(VillageData.get(event.getLevel().getServer()), entity)) {
                    event.setCanceled(true);
                }
            }
        }
    }

    private static void drop(ServerLevel level, BlockPos pos, Container container) {
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.removeItemNoUpdate(i);
            if (!stack.isEmpty()) {
                Block.popResource(level, pos, stack);
            }
        }
    }

    @SubscribeEvent
    public void onBreak(BreakEvent event) {
        if (event.getPlayer() instanceof ServerPlayer player && event.getLevel() instanceof ServerLevel level) {
            BlockPos pos = event.getPos();
            VillageData villageData = VillageData.get(player.server);
            if (event.getState().is(Registry.BUILDER_HUT.get())) {
                villageData.villages.stream().filter(village -> village.dimension == level.dimension() && pos.equals(village.hut)).forEach(village -> {
                    village.hut = null;
                    villageData.setDirty();
                });
            } else if (event.getState().is(Registry.HOUSE.get())) {
                for (VillageData.Village village : villageData.villages) {
                    if (village.dimension == level.dimension() && village.house(pos) != null) {
                        village.houses.removeIf(house -> house.pos.equals(pos));
                        village.residents.stream().filter(resident -> pos.equals(resident.home)).forEach(resident -> resident.home = null);
                        villageData.setDirty();
                    }
                }
            } else if (event.getState().is(Registry.WAREHOUSE.get())) {
                for (VillageData.Village village : villageData.villages) {
                    if (village.dimension == level.dimension() && pos.equals(village.warehouse)) {
                        drop(level, pos.above(), village.storage);
                        village.warehouse = null;
                        villageData.setDirty();
                    }
                }
            } else if (event.getState().getBlock() instanceof WorkBlock) {
                for (VillageData.Village village : villageData.villages) {
                    if (village.dimension == level.dimension()) {
                        village.works.entrySet().removeIf(entry -> {
                            if (!entry.getValue().equals(pos)) {
                                return false;
                            } else {
                                int n = worker(village, entry.getKey());
                                if (n >= 0) {
                                    village.residents.get(n).job = Job.NONE;
                                }

                                villageData.setDirty();
                                return true;
                            }
                        });
                    }
                }
            } else if (event.getState().is(Registry.TOWN_HALL.get())) {
                VillageData.Village village = villageData.villages
                    .stream()
                    .filter(town -> town.dimension == level.dimension() && pos.equals(town.center))
                    .findFirst()
                    .orElse(null);
                if (village != null) {
                    if (village.owner.equals(player.getUUID()) && player.isShiftKeyDown()) {
                        ConstructionManager.INSTANCE.cancelVillage(player.server, village.id);

                        for (VillageData.Resident resident : village.residents) {
                            for (UUID id : resident.bodies()) {
                                Entity target = entity(level, id);
                                if (target != null) {
                                    target.discard();
                                }
                            }

                            drop(level, pos.above(), resident.items);
                        }

                        Travelers.dismiss(level, village);
                        drop(level, pos.above(), village.storage);
                        villageData.villages.remove(village);
                        villageData.setDirty();
                        tell(player, Lang.tr("msg.village_disbanded", village.name), ChatFormatting.GOLD);
                    } else {
                        event.setCanceled(true);
                        tell(player, Lang.tr("msg.hall_protected", village.name), ChatFormatting.RED);
                    }
                }
            }
        }
    }

    @SubscribeEvent
    public void onCommands(RegisterCommandsEvent event) {
        LiteralArgumentBuilder<CommandSourceStack> then = Commands.literal("village")
            .then(
                Commands.literal("found")
                    .then(
                        Commands.argument("pos", BlockPosArgument.blockPos())
                            .then(
                                Commands.argument("name", StringArgumentType.string())
                                    .executes(
                                        context -> this.found(
                                            context.getSource().getPlayerOrException(),
                                            BlockPosArgument.getBlockPos(context, "pos"),
                                            StringArgumentType.getString(context, "name")
                                        )
                                    )
                            )
                    )
            );

        for (String text : Arrays.asList("mayor", "builder")) {
            then.then(
                Commands.literal(text)
                    .then(
                        Commands.argument("pos", BlockPosArgument.blockPos())
                            .then(
                                Commands.argument("resident", IntegerArgumentType.integer(0))
                                    .executes(
                                        context -> this.appoint(
                                            context.getSource().getPlayerOrException(),
                                            BlockPosArgument.getBlockPos(context, "pos"),
                                            IntegerArgumentType.getInteger(context, "resident"),
                                            text.equals("mayor"),
                                            false
                                        )
                                    )
                            )
                    )
            );
        }

        // tecla do ícone da coroa (MayorIcon)
        then.then(Commands.literal("choose_mayor").then(Commands.argument("pos", BlockPosArgument.blockPos()).executes(ctx -> {
            ServerPlayer player = ctx.getSource().getPlayerOrException();
            VillageData.Village village = VillageData.get(player.server).near(player.serverLevel(), BlockPosArgument.getBlockPos(ctx, "pos"), 2);
            if (village == null) {
                return 0;
            }

            this.open(player, village, Job.NONE, true);
            return 1;
        })));
        then.then(Commands.literal("open").then(Commands.argument("pos", BlockPosArgument.blockPos()).executes(context -> {
            ServerPlayer player = context.getSource().getPlayerOrException();
            VillageData.Village near = VillageData.get(player.server).near(player.serverLevel(), BlockPosArgument.getBlockPos(context, "pos"), 2);
            if (near == null) {
                return 0;
            } else {
                this.open(player, near);
                return 1;
            }
        })));
        then.then(
            Commands.literal("job")
                .then(
                    Commands.argument("pos", BlockPosArgument.blockPos())
                        .then(
                            Commands.argument("job", StringArgumentType.word())
                                .then(
                                    Commands.argument("resident", IntegerArgumentType.integer(0))
                                        .executes(
                                            context -> this.hire(
                                                context.getSource().getPlayerOrException(),
                                                BlockPosArgument.getBlockPos(context, "pos"),
                                                Job.byName(StringArgumentType.getString(context, "job")),
                                                IntegerArgumentType.getInteger(context, "resident")
                                            )
                                        )
                                )
                        )
                )
        );
        then.then(
            Commands.literal("resident")
                .then(
                    Commands.argument("pos", BlockPosArgument.blockPos())
                        .then(
                            Commands.argument("resident", IntegerArgumentType.integer(0))
                                .then(
                                    Commands.argument("tab", StringArgumentType.word())
                                        .executes(
                                            context -> this.residentInfo(
                                                context.getSource().getPlayerOrException(),
                                                BlockPosArgument.getBlockPos(context, "pos"),
                                                IntegerArgumentType.getInteger(context, "resident"),
                                                StringArgumentType.getString(context, "tab")
                                            )
                                        )
                                )
                        )
                )
        );
        then.then(
            Commands.literal("upgrade")
                .then(
                    Commands.argument("pos", BlockPosArgument.blockPos())
                        .then(
                            Commands.argument("building", BlockPosArgument.blockPos())
                                .executes(
                                    context -> this.upgradeCommand(
                                        context.getSource().getPlayerOrException(),
                                        BlockPosArgument.getBlockPos(context, "pos"),
                                        BlockPosArgument.getBlockPos(context, "building")
                                    )
                                )
                        )
                )
        );
        then.then(
            Commands.literal("work")
                .then(
                    Commands.argument("pos", BlockPosArgument.blockPos())
                        .then(
                            Commands.argument("job", StringArgumentType.word())
                                .then(
                                    Commands.argument("action", StringArgumentType.word())
                                        .executes(
                                            context -> this.workCommand(
                                                context.getSource().getPlayerOrException(),
                                                BlockPosArgument.getBlockPos(context, "pos"),
                                                Job.byName(StringArgumentType.getString(context, "job")),
                                                StringArgumentType.getString(context, "action"),
                                                -1
                                            )
                                        )
                                        .then(
                                            Commands.argument("resident", IntegerArgumentType.integer(0))
                                                .executes(
                                                    context -> this.workCommand(
                                                        context.getSource().getPlayerOrException(),
                                                        BlockPosArgument.getBlockPos(context, "pos"),
                                                        Job.byName(StringArgumentType.getString(context, "job")),
                                                        StringArgumentType.getString(context, "action"),
                                                        IntegerArgumentType.getInteger(context, "resident")
                                                    )
                                                )
                                        )
                                )
                        )
                )
        );
        // pedidos de construção do prefeito (aba Pedidos da City Hall)
        then.then(
            Commands.literal("proposal")
                .then(Commands.argument("pos", BlockPosArgument.blockPos())
                    .then(Commands.argument("index", IntegerArgumentType.integer(0))
                        .then(Commands.argument("action", StringArgumentType.word())
                            .executes(c -> Proposals.INSTANCE.command(c.getSource().getPlayerOrException(), BlockPosArgument.getBlockPos(c, "pos"),
                                IntegerArgumentType.getInteger(c, "index"), StringArgumentType.getString(c, "action"))))))
        );
        // Estalagem: abrir, contratar candidato e trocar candidatos
        then.then(
            Commands.literal("inn")
                .then(Commands.argument("pos", BlockPosArgument.blockPos())
                    .then(Commands.literal("open").executes(c -> Inn.open(c.getSource().getPlayerOrException(), BlockPosArgument.getBlockPos(c, "pos"))))
                    .then(Commands.literal("hire").then(Commands.argument("index", IntegerArgumentType.integer(0))
                        .executes(c -> Inn.hire(c.getSource().getPlayerOrException(), BlockPosArgument.getBlockPos(c, "pos"), IntegerArgumentType.getInteger(c, "index"))))))
        );
        // Mercado: abre a barraca do feirante
        then.then(
            Commands.literal("market")
                .then(Commands.argument("pos", BlockPosArgument.blockPos())
                    .executes(c -> Market.visit(c.getSource().getPlayerOrException(), BlockPosArgument.getBlockPos(c, "pos")) ? 1 : 0))
        );
        then.then(
            Commands.literal("guards")
                .then(
                    Commands.argument("pos", BlockPosArgument.blockPos())
                        .then(
                            Commands.argument("mode", StringArgumentType.word())
                                .executes(
                                    context -> this.guardsCommand(
                                        context.getSource().getPlayerOrException(),
                                        BlockPosArgument.getBlockPos(context, "pos"),
                                        StringArgumentType.getString(context, "mode")
                                    )
                                )
                        )
                )
        );
        then.then(
            Commands.literal("reference")
                .then(
                    Commands.argument("pos", BlockPosArgument.blockPos())
                        .then(
                            Commands.argument("job", StringArgumentType.word())
                                .then(
                                    Commands.argument("item", StringArgumentType.greedyString())
                                        .executes(
                                            context -> this.referenceCommand(
                                                context.getSource().getPlayerOrException(),
                                                BlockPosArgument.getBlockPos(context, "pos"),
                                                Job.byName(StringArgumentType.getString(context, "job")),
                                                StringArgumentType.getString(context, "item").trim()
                                            )
                                        )
                                )
                        )
                )
        );
        LiteralArgumentBuilder<CommandSourceStack> literal = Commands.literal("hut");

        for (String text : Arrays.asList("open", "refresh", "house", "cancel", "ghost")) {
            literal.then(
                Commands.literal(text)
                    .then(
                        Commands.argument("pos", BlockPosArgument.blockPos())
                            .executes(context -> this.hutCommand(context.getSource().getPlayerOrException(), BlockPosArgument.getBlockPos(context, "pos"), text, 0))
                            .then(Commands.argument("site", IntegerArgumentType.integer(0))
                                .executes(context -> this.hutCommand(context.getSource().getPlayerOrException(), BlockPosArgument.getBlockPos(context, "pos"), text,
                                    IntegerArgumentType.getInteger(context, "site"))))
                    )
            );
        }

        literal.then(
            Commands.literal("builder")
                .then(
                    Commands.argument("pos", BlockPosArgument.blockPos())
                        .then(
                            Commands.argument("resident", IntegerArgumentType.integer(0))
                                .executes(
                                    context -> this.hutCommand(
                                        context.getSource().getPlayerOrException(),
                                        BlockPosArgument.getBlockPos(context, "pos"),
                                        "builder",
                                        IntegerArgumentType.getInteger(context, "resident")
                                    )
                                )
                        )
                )
        );
        event.getDispatcher().register(Commands.literal("civilization").then(then).then(literal));
    }

    static void tell(ServerPlayer player, MutableComponent text, ChatFormatting chatFormatting) {
        player.sendSystemMessage(text.withStyle(chatFormatting));
    }
}
