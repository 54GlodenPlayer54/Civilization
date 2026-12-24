package com.civilization;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup.Provider;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedData.Factory;

final class VillageData extends SavedData {
    final List<VillageData.Village> villages = new ArrayList<>();
    // vilas do mundo já transformadas em cidade ("dimensão|chunk"), para não refazer
    final Set<String> worldCities = new HashSet<>();

    void watch(VillageData.Resident resident) {
        resident.items.addListener(container -> this.setDirty());
    }

    static VillageData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(new Factory<>(VillageData::new, VillageData::load), "civilization_vilas");
    }

    void watch(VillageData.Village village) {
        village.storage.addListener(container -> this.setDirty());
    }

    VillageData.Village byId(UUID id) {
        return this.villages.stream().filter(village -> village.id.equals(id)).findFirst().orElse(null);
    }

    VillageData.Village near(Level level, BlockPos pos, int n) {
        VillageData.Village village = null;

        for (VillageData.Village town : this.villages) {
            if (town.dimension == level.dimension()
                && town.center.closerThan(pos, n)
                && (village == null || town.center.distSqr(pos) < village.center.distSqr(pos))) {
                village = town;
            }
        }

        return village;
    }

    private static VillageData load(CompoundTag data, Provider registries) {
        VillageData villageData = new VillageData();
        for (Tag done : data.getList("worldCities", 8)) {
            villageData.worldCities.add(done.getAsString());
        }

        for (Tag entry : data.getList("villages", 10)) {
            CompoundTag out = (CompoundTag)entry;
            if (out.hasUUID("id")) {
                VillageData.Village village = new VillageData.Village();
                village.id = out.getUUID("id");
                village.owner = out.getUUID("owner");
                village.name = out.getString("name");
                village.auto = out.getBoolean("auto");
                village.style = out.contains("style") ? out.getString("style") : "oak";
                village.autoNext = out.getLong("autoNext");
                village.autoHire = out.getLong("autoHire");
                village.autoChild = out.getLong("autoChild");
                village.dimension = ResourceKey.create(Registries.DIMENSION, ResourceLocation.parse(out.getString("dimension")));
                village.center = BlockPos.of(out.getLong("center"));
                if (out.contains("hut")) {
                    village.hut = BlockPos.of(out.getLong("hut"));
                }

                village.mayor = out.getInt("mayor");
                village.builder = out.getInt("builder");
                for (int n : out.getIntArray("helpers")) {
                    village.helpers.add(n);
                }
                village.firstBuilt = out.getBoolean("firstBuilt");
                village.hutGiven = out.getBoolean("hutGiven");

                for (Tag nbt : out.getList("residents", 10)) {
                    CompoundTag otherTag = (CompoundTag)nbt;
                    VillageData.Resident resident = new VillageData.Resident();
                    resident.first = otherTag.getString("first");
                    resident.last = otherTag.getString("last");
                    if (otherTag.hasUUID("rid")) {
                        resident.id = otherTag.getUUID("rid");
                    }

                    int[] intArray = otherTag.getIntArray("attrs");
                    // mundos antigos: atributos sorteados sempre iguais para o mesmo nome
                    resident.attrs = intArray.length == Social.ATTRS.length ? intArray : Social.roll(new java.util.Random((resident.first + " " + resident.last).hashCode()));
                    for (Tag tag : otherTag.getList("bonds", 10)) {
                        CompoundTag tag2 = (CompoundTag)tag;
                        if (tag2.hasUUID("id")) {
                            resident.bonds.put(tag2.getUUID("id"), tag2.getInt("v"));
                        }
                    }
                    resident.female = otherTag.getBoolean("female");
                    resident.look = otherTag.getString("look");
                    resident.species = otherTag.getString("species");
                    if (otherTag.hasUUID("entity")) {
                        resident.entityId = otherTag.getUUID("entity");
                    }

                    if (otherTag.hasUUID("pokemon")) {
                        resident.pokemonId = otherTag.getUUID("pokemon");
                    }

                    resident.leadRest = otherTag.getLong("leadRest");
                    resident.pkLevel = otherTag.getInt("pkLevel");
                    resident.pkHp = otherTag.getInt("pkHp");
                    resident.pkMax = otherTag.getInt("pkMax");
                    for (Tag tag : otherTag.getList("team", 10)) {
                        CompoundTag saved = (CompoundTag)tag;
                        Mate mate = new Mate();
                        mate.species = saved.getString("species");
                        mate.pokemon = saved.getCompound("data");
                        mate.level = saved.getInt("level");
                        mate.hp = saved.getInt("hp");
                        mate.max = saved.getInt("max");
                        mate.bond = saved.getInt("bond");
                        mate.restUntil = saved.getLong("rest");
                        resident.team.add(mate);
                    }

                    if (otherTag.contains("pokemonData")) {
                        resident.pokemon = otherTag.getCompound("pokemonData");
                    }

                    if (otherTag.contains("items")) {
                        ContainerHelper.loadAllItems(otherTag.getCompound("items"), resident.items.getItems(), registries);
                    } else if (otherTag.contains("tool")) {
                        resident.items.setItem(0, ItemStack.parseOptional(registries, otherTag.getCompound("tool")));
                    }

                    resident.held = Math.floorMod(otherTag.getInt("held"), 9);
                    resident.personality = Personality.read(otherTag.getString("personality"), resident.id);
                    resident.psycho = otherTag.getBoolean("psycho");
                    resident.killAt = otherTag.getLong("killAt");
                    resident.exposed = otherTag.getBoolean("exposed");
                    resident.exposedUntil = otherTag.getLong("exposedUntil");
                    resident.punished = otherTag.getBoolean("punished");
                    resident.mournUntil = otherTag.getLong("mournUntil");
                    resident.heartUntil = otherTag.getLong("heartUntil");
                    resident.affairUntil = otherTag.getLong("affairUntil");
                    resident.strays = otherTag.getInt("strays");
                    if (otherTag.hasUUID("lover")) {
                        resident.lover = otherTag.getUUID("lover");
                    }

                    if (otherTag.hasUUID("ex")) {
                        resident.ex = otherTag.getUUID("ex");
                    }

                    if (otherTag.contains("home")) {
                        resident.home = BlockPos.of(otherTag.getLong("home"));
                    }

                    if (otherTag.contains("hunger")) {
                        resident.hunger = otherTag.getInt("hunger");
                    }

                    resident.job = Job.byName(otherTag.getString("job"));
                    if (otherTag.contains("partner")) {
                        resident.partner = otherTag.getInt("partner");
                    }

                    if (otherTag.contains("sibling")) {
                        resident.sibling = otherTag.getInt("sibling");
                    }

                    resident.adultAt = otherTag.getLong("adultAt");
                    if (otherTag.hasUUID("mother")) {
                        resident.mother = otherTag.getUUID("mother");
                    }

                    if (otherTag.hasUUID("father")) {
                        resident.father = otherTag.getUUID("father");
                    }

                    villageData.watch(resident);
                    village.residents.add(resident);
                }

                for (Tag tag : out.getList("buildings", 10)) {
                    village.buildings.add(BoxArea.load((CompoundTag)tag));
                }

                for (Tag tag : out.getList("decor", 10)) {
                    village.decor.add(BoxArea.load((CompoundTag)tag));
                }

                for (Tag tag : out.getList("built", 8)) {
                    village.built.add(tag.getAsString());
                }

                CompoundTag compound = out.getCompound("levels");
                for (String text : compound.getAllKeys()) {
                    village.levels.put(text, compound.getInt(text));
                }

                CompoundTag tag3 = out.getCompound("references");
                for (String text : tag3.getAllKeys()) {
                    village.references.put(text, tag3.getString(text));
                }

                for (Tag tag : out.getList("works", 10)) {
                    CompoundTag nbt = (CompoundTag)tag;
                    village.works.put(Job.byName(nbt.getString("job")), BlockPos.of(nbt.getLong("pos")));
                }

                for (long left : out.getLongArray("leftChests")) {
                    village.leftChests.add(BlockPos.of(left));
                }

                if (out.contains("warehouse")) {
                    village.warehouse = BlockPos.of(out.getLong("warehouse"));
                }

                if (out.contains("warehouseBox")) {
                    village.warehouseBox = BoxArea.load(out.getCompound("warehouseBox"));
                }

                CompoundTag zoneTag = out.getCompound("zones");
                for (String zoneKey : zoneTag.getAllKeys()) {
                    village.zones.put(zoneKey, Zones.load(zoneTag.getCompound(zoneKey)));
                }

                int[] permTag = out.getIntArray("perms");
                for (int pi = 0; pi < Math.min(permTag.length, village.perms.length); pi++) {
                    village.perms[pi] = permTag[pi] & 3;
                }

                for (Tag trustedTag : out.getList("trusted", Tag.TAG_INT_ARRAY)) {
                    village.trusted.add(net.minecraft.nbt.NbtUtils.loadUUID(trustedTag));
                }

                village.emptySince = out.contains("emptySince") ? out.getLong("emptySince") : -1L;
                village.pvp = Math.max(0, Math.min(2, out.getInt("pvp")));
                if (out.hasUUID("escort")) {
                    village.escort = out.getUUID("escort");
                }

                Proposals.load(village, out.getCompound("proposals"));
                village.inn = out.getCompound("inn");
                village.psycho.load(out.getCompound("psycho"));
                village.romance.load(out.getCompound("romance"));
                village.market = out.getCompound("market");
                long[] lootTag = out.getLongArray("loot");
                for (int li = 0; li + 1 < lootTag.length; li += 2) {
                    village.lootAt.put(lootTag[li], lootTag[li + 1]);
                }

                village.taughtDay = out.contains("taughtDay") ? out.getLong("taughtDay") : -1L;
                Travelers.load(village, out.getCompound("travelers"));
                village.prison = Prison.Data.load(out.getCompound("prison"));
                Roads.load(village, out.getCompound("roads"));

                ContainerHelper.loadAllItems(out.getCompound("storage"), village.storage.getItems(), registries);
                village.storage.addListener(container -> villageData.setDirty());

                for (Tag tag : out.getList("houses", 10)) {
                    CompoundTag nbt = (CompoundTag)tag;
                    VillageData.House house = new VillageData.House(BlockPos.of(nbt.getLong("pos")));
                    house.built = nbt.getBoolean("built");
                    house.beds = nbt.getInt("beds");
                    house.level = Math.max(1, nbt.getInt("level"));
                    house.loveApple = nbt.getBoolean("loveApple");
                    house.appleAt = nbt.getLong("appleAt");
                    village.houses.add(house);
                }

                if (!out.contains("built") && village.firstBuilt) {
                    if (village.hut != null) {
                        village.built.add("casa_do_construtor");
                    }

                    village.works.keySet().forEach(job -> village.built.add(job.blockId));
                }

                // só mundos muito antigos: se todos se separaram ou ficaram viúvos, ninguém volta a casar sozinho
                boolean ok = !out.contains("romance") && village.residents.stream().allMatch(resident -> resident.partner < 0 && resident.sibling < 0);
                if (ok) {
                    VillageManager.family(village);
                }

                if (out.contains("unturned")) {
                    for (long old : out.getLongArray("unturned")) {
                        village.unturned.add(BlockPos.of(old));
                    }
                } else {
                    OldFacing.collect(village);
                }

                villageData.villages.add(village);
            }
        }

        return villageData;
    }

    @Override
    public CompoundTag save(CompoundTag tag, Provider registries) {
        ListTag list = new ListTag();

        for (VillageData.Village village : this.villages) {
            CompoundTag data = new CompoundTag();
            data.putUUID("id", village.id);
            data.putUUID("owner", village.owner);
            data.putString("name", village.name);
            if (village.auto) {
                data.putBoolean("auto", true);
                data.putString("style", village.style);
                data.putLong("autoNext", village.autoNext);
                data.putLong("autoHire", village.autoHire);
                data.putLong("autoChild", village.autoChild);
            }

            data.putString("dimension", village.dimension.location().toString());
            data.putLong("center", village.center.asLong());
            if (village.hut != null) {
                data.putLong("hut", village.hut.asLong());
            }

            data.putInt("mayor", village.mayor);
            data.putInt("builder", village.builder);
            data.putIntArray("helpers", village.helpers.stream().mapToInt(Integer::intValue).toArray());
            data.putBoolean("firstBuilt", village.firstBuilt);
            data.putBoolean("hutGiven", village.hutGiven);
            ListTag found = new ListTag();

            for (VillageData.Resident resident : village.residents) {
                CompoundTag entry = new CompoundTag();
                entry.putString("first", resident.first);
                entry.putString("last", resident.last);
                entry.putBoolean("female", resident.female);
                entry.putString("look", resident.look);
                entry.putString("species", resident.species);
                if (resident.entityId != null) {
                    entry.putUUID("entity", resident.entityId);
                }

                if (resident.pokemonId != null) {
                    entry.putUUID("pokemon", resident.pokemonId);
                }

                entry.putLong("leadRest", resident.leadRest);
                entry.putInt("pkLevel", resident.pkLevel);
                entry.putInt("pkHp", resident.pkHp);
                entry.putInt("pkMax", resident.pkMax);
                if (!resident.team.isEmpty()) {
                    ListTag team = new ListTag();
                    for (Mate mate : resident.team) {
                        CompoundTag saved = new CompoundTag();
                        saved.putString("species", mate.species);
                        saved.put("data", mate.pokemon);
                        saved.putInt("level", mate.level);
                        saved.putInt("hp", mate.hp);
                        saved.putInt("max", mate.max);
                        saved.putInt("bond", mate.bond);
                        saved.putLong("rest", mate.restUntil);
                        team.add(saved);
                    }

                    entry.put("team", team);
                }

                if (resident.pokemon != null) {
                    entry.put("pokemonData", resident.pokemon);
                }

                entry.put("items", ContainerHelper.saveAllItems(new CompoundTag(), resident.items.getItems(), registries));
                entry.putInt("held", resident.held);
                entry.putString("personality", resident.personality.name());
                entry.putLong("mournUntil", resident.mournUntil);
                entry.putLong("heartUntil", resident.heartUntil);
                entry.putInt("strays", resident.strays);
                if (resident.lover != null) {
                    entry.putUUID("lover", resident.lover);
                    entry.putLong("affairUntil", resident.affairUntil);
                }

                if (resident.ex != null) {
                    entry.putUUID("ex", resident.ex);
                }

                if (resident.psycho) {
                    entry.putBoolean("psycho", true);
                    entry.putLong("killAt", resident.killAt);
                    entry.putBoolean("exposed", resident.exposed);
                    entry.putLong("exposedUntil", resident.exposedUntil);
                    entry.putBoolean("punished", resident.punished);
                }

                if (resident.home != null) {
                    entry.putLong("home", resident.home.asLong());
                }

                entry.putInt("hunger", resident.hunger);
                entry.putString("job", resident.job.name());
                entry.putInt("partner", resident.partner);
                entry.putInt("sibling", resident.sibling);
                entry.putUUID("rid", resident.id);
                entry.putIntArray("attrs", resident.attrs);
                if (resident.adultAt > 0L) {
                    entry.putLong("adultAt", resident.adultAt);
                }

                if (resident.mother != null) {
                    entry.putUUID("mother", resident.mother);
                }

                if (resident.father != null) {
                    entry.putUUID("father", resident.father);
                }
                ListTag otherList = new ListTag();
                resident.bonds.forEach((id, number) -> {
                    CompoundTag out = new CompoundTag();
                    out.putUUID("id", id);
                    out.putInt("v", number);
                    otherList.add(out);
                });
                entry.put("bonds", otherList);
                found.add(entry);
            }

            data.put("residents", found);
            ListTag list2 = new ListTag();
            village.works.forEach((job, pos) -> {
                CompoundTag entry = new CompoundTag();
                entry.putString("job", job.name());
                entry.putLong("pos", pos.asLong());
                list2.add(entry);
            });
            data.put("works", list2);
            ListTag list3 = new ListTag();
            village.buildings.forEach(boxArea -> list3.add(boxArea.save()));
            data.put("buildings", list3);
            ListTag decor = new ListTag();
            village.decor.forEach(b -> decor.add(b.save()));
            data.put("decor", decor);
            ListTag list4 = new ListTag();
            village.built.forEach(text -> list4.add(StringTag.valueOf(text)));
            data.put("built", list4);
            CompoundTag nbt = new CompoundTag();
            village.levels.forEach(nbt::putInt);
            data.put("levels", nbt);
            CompoundTag var19r = new CompoundTag();
            village.references.forEach(var19r::putString);
            data.put("references", var19r);
            data.putLongArray("unturned", village.unturned.stream().mapToLong(BlockPos::asLong).toArray());
            if (!village.leftChests.isEmpty()) {
                data.putLongArray("leftChests", village.leftChests.stream().mapToLong(BlockPos::asLong).toArray());
            }

            if (village.warehouse != null) {
                data.putLong("warehouse", village.warehouse.asLong());
            }

            if (village.warehouseBox != null) {
                data.put("warehouseBox", village.warehouseBox.save());
            }

            CompoundTag zoneTag = new CompoundTag();
            village.zones.forEach((zoneKey, zone) -> zoneTag.put(zoneKey, zone.save()));
            data.put("zones", zoneTag);

            ListTag trustedList = new ListTag();
            village.trusted.forEach(trustedId -> trustedList.add(net.minecraft.nbt.NbtUtils.createUUID(trustedId)));
            data.put("trusted", trustedList);
            if (village.escort != null) {
                data.putUUID("escort", village.escort);
            }
            data.putIntArray("perms", village.perms);
            data.putInt("pvp", village.pvp);
            data.putLong("emptySince", village.emptySince);
            data.put("proposals", Proposals.save(village));
            data.put("inn", village.inn.copy());
            data.put("psycho", village.psycho.save());
            data.put("romance", village.romance.save());
            data.put("market", village.market.copy());
            if (!village.lootAt.isEmpty()) {
                data.putLongArray("loot", village.lootAt.entrySet().stream().flatMapToLong(e -> java.util.stream.LongStream.of(e.getKey(), e.getValue())).toArray());
            }
            data.putLong("taughtDay", village.taughtDay);
            data.put("travelers", Travelers.save(village));
            data.put("prison", village.prison.save());
            data.put("roads", Roads.save(village));
            data.put("storage", ContainerHelper.saveAllItems(new CompoundTag(), village.storage.getItems(), registries));
            ListTag list5 = new ListTag();

            for (VillageData.House house : village.houses) {
                CompoundTag entry = new CompoundTag();
                entry.putLong("pos", house.pos.asLong());
                entry.putBoolean("built", house.built);
                entry.putInt("beds", house.beds);
                entry.putInt("level", house.level);
                if (house.loveApple) {
                    entry.putBoolean("loveApple", true);
                    entry.putLong("appleAt", house.appleAt);
                }
                list5.add(entry);
            }

            data.put("houses", list5);
            list.add(data);
        }

        ListTag done = new ListTag();
        this.worldCities.forEach(k -> done.add(StringTag.valueOf(k)));
        tag.put("worldCities", done);
        tag.put("villages", list);
        return tag;
    }

    static final class House {
        BlockPos pos;
        boolean built;
        int beds = 2;
        int level = 1;
        // maçã Doce colocada na casa e quando (tempo do jogo); o filho nasce depois de Family.BIRTH_TICKS
        boolean loveApple;
        long appleAt;

        House(BlockPos pos) {
            this.pos = pos;
        }
    }

    // Pokémon do time além do parceiro principal (com o Cobblemon, ver Mates). Fica na Poké Ball até o dono soltar
    static final class Mate {
        String species = "";
        CompoundTag pokemon;
        int level;
        int hp;
        int max;
        int bond;
        // desmaiou: descansa na bola até este tempo do jogo
        long restUntil;
        // corpo no mundo enquanto está solto (não salvo)
        UUID entity;
        int gone;
    }

    static final class Resident {
        // id fixo do morador (não muda quando a lista é reordenada)
        UUID id = UUID.randomUUID();
        // força, defesa, inteligência, carisma, agilidade, visão e força de vontade (1 a 20)
        int[] attrs = Social.roll(new java.util.Random());
        // relacionamento (0 a 100) com cada outro morador, pelo id dele
        final Map<UUID, Integer> bonds = new HashMap<>();
        String first;
        String last;
        boolean female;
        // textura da skin (ver Looks); vazia = ainda não escolhida
        String look = "";
        String species;
        CompoundTag pokemon;
        UUID entityId;
        UUID pokemonId;
        // o resto do time: todo mundo começa só com o parceiro e captura os outros pelo caminho
        final List<Mate> team = new ArrayList<>();
        // o parceiro desmaiou numa batalha: volta da bola só depois disto
        long leadRest;
        // não salvo: até quando o time fica solto, próxima vez que solta, brinca e procura um Pokémon selvagem
        long outUntil;
        long outNext;
        long petNext;
        long huntNext;
        final SimpleContainer items = new SimpleContainer(41);
        int held;
        BlockPos home;
        int hunger = 20;
        // Jeito de ser (ver Personality). No psicopata é só a fachada
        Personality personality = Personality.random(new java.util.Random());
        // psicopata (ver Psycho): quando volta a matar, se já foi desmascarado, até quando foge e se já foi preso
        boolean psycho;
        long killAt;
        boolean exposed;
        long exposedUntil;
        boolean punished;
        // caça do psicopata (não salvo): a vítima, até quando tenta, se já deu o primeiro golpe e até quando pode ser flagrado
        UUID prey;
        long preyUntil;
        boolean struck;
        long strikeAt;
        long guiltyUntil;
        // de luto por alguém próximo até este tempo do jogo
        long mournUntil;
        // romance (ver Romance): caso escondido com quem e até quando, o ex, traições já descobertas neste casamento e até quando sofre
        UUID lover;
        long affairUntil;
        UUID ex;
        int strays;
        long heartUntil;
        // não salvo: ocupado num encontro ou briga até quando, e a hora do próximo encontro
        long romanceUntil;
        long dateNext;
        // última fala (não salvo) para cada jogador que abriu a tela dele
        final Map<UUID, Long> spoke = new HashMap<>();
        int happiness = 50;
        Job job = Job.NONE;
        int partner = -1;
        int sibling = -1;
        // trabalho nas zonas (não salvo): alvo, lugar para ficar, progresso e espera
        BlockPos zoneTarget;
        BlockPos zoneSpot;
        // ajuda do Pokémon (não salvo): para onde ele vai, o que faz lá, até quando espera e o bônus de ritmo que deu
        BlockPos pkTask;
        String pkAction;
        int pkTaskTicks;
        long pkNext;
        int pkBoost;
        // tempo de trabalho durante o bônus (0,5 = duas vezes mais rápido), conforme o nível e a evolução do Pokémon
        float pkPace = 0.5F;
        // guarda (não salvo): quem ele está atacando, espera do golpe, ponto da patrulha e até quando fica nele
        UUID guardTarget;
        int guardCooldown;
        BlockPos guardPost;
        long guardPostUntil;
        // guarda (não salvo): jogador que ele escolta agora, ponto da ronda e se foi chamado para ajudar alguém
        UUID escortOf;
        int patrolIndex = -1;
        boolean alerted;
        // guarda muito ferido (não salvo): larga a luta e vai para casa até se recuperar
        boolean retreat;
        // estação do ferreiro (não salvo): alterna entre fornalha e bigorna
        boolean smithAtFurnace;
        int zoneProgress;
        // ida a pé ao armazém ou baú (não salvo, ver Errands): destino, tipo, onde ficar em pé, o que buscar e esperas
        BlockPos errand;
        Errands.Kind errandKind;
        BlockPos errandSpot;
        int errandTicks;
        Predicate<ItemStack> errandNeed;
        int errandCount;
        long fetchNext;
        long storeNext;
        long foodNext;
        long surplusSince;
        // levas de trabalho cujos materiais já estão na mochila (não salvo; ao recarregar, os materiais voltam para o armazém)
        final java.util.ArrayDeque<Errands.Order> orders = Errands.queue();
        int zoneWait;
        final Map<BlockPos, Long> zoneSkip = new HashMap<>();
        int hungerTicks;
        int workTicks;
        int complainTicks;
        BlockPos spot;
        BlockPos spotAnchor;
        int spotTicks;
        int goneEntity;
        long showing;
        int gonePokemon;
        int trainTicks;
        int restTicks;
        int healTicks;
        // ferido indo se tratar na Enfermaria (não salvo; recalculado a cada segundo)
        boolean wounded;
        // tempo tentando chegar ao bloco da estrada (não salvo)
        int roadTicks;
        // sono (não salvo, ver Sleep): cama (cabeceira) ou os dois blocos do chão, desde quando vai para lá e até quando fica acordado depois de um susto
        BlockPos bed;
        BlockPos floor;
        BlockPos floorHead;
        long bedSince;
        long awakeUntil;
        // de manhã, com monstro perto, continua deitado até aqui (não salvo)
        long lingerUntil;
        // assustado com monstro perto (não salvo): corre para casa
        boolean scared;
        int syncTicks;
        int pkHp;
        int pkMax;
        int pkBond;
        int pkLevel;
        // conversa com um jogador (não salvo): quem abriu a tela do morador; ele para e espera
        UUID talkPlayer;
        long talkSince;
        long talkUntil;
        // vida social (não salvo): conversa com outro morador, comendo, acenando
        int chatWith = -1;
        long chatUntil;
        long chatNext;
        // conversa em falas alternadas com outro morador (não salvo, ver Talk) e quando o bate-papo volta a mudar a amizade
        Talk.Scene scene;
        long bondNext;
        // gesto do momento (não salvo, ver Life.pose): qual, até quando e para quem olha
        int pose;
        long poseUntil;
        UUID poseAt;
        // ocupado numa atividade que cuida de onde ele anda (não salvo): pega-pega, carinho no Pokémon, batalha, plateia
        long busyUntil;
        // novidade para contar na próxima conversa: "won", "lost" ou "caught" (não salvo)
        String news = "";
        long newsUntil;
        long thinkNext;
        // a conversa de agora é uma discussão (personalidades que não combinam); espera entre reclamações de quem apanha
        boolean quarrel;
        long ouchNext;
        ItemStack eating = ItemStack.EMPTY;
        long eatUntil;
        long waveUntil;
        final Map<UUID, Long> greeted = new HashMap<>();
        // hora de lazer (não salvo, ver Places): em que lugar público está, banco escolhido ou onde fica em pé, até quando e a próxima
        Job leisure;
        BlockPos seat;
        BlockPos leisureSpot;
        long leisureUntil;
        long leisureNext;
        // última vez (tempo do jogo) que passeou num lugar público; -1 = ainda não
        long leisureLast = -1L;
        // requisições ditas no chat (chave da mensagem -> texto e quando), ver Requests
        final Map<String, Requests.Note> notes = new java.util.LinkedHashMap<>();
        // filhos: tempo do jogo em que vira adulto (0 = adulto) e os ids dos pais
        long adultAt;
        UUID mother;
        UUID father;

        boolean child() {
            return this.adultAt > 0L;
        }

        // o parceiro ou outro Pokémon do time que está solto
        boolean owns(UUID entity) {
            return entity != null && (entity.equals(this.pokemonId) || this.team.stream().anyMatch(m -> entity.equals(m.entity)));
        }

        // corpos deste morador no mundo: ele, o parceiro e os Pokémon soltos
        List<UUID> bodies() {
            List<UUID> out = new ArrayList<>();
            out.add(this.entityId);
            out.add(this.pokemonId);
            this.team.forEach(m -> out.add(m.entity));
            out.removeIf(java.util.Objects::isNull);
            return out;
        }

        String fullName() {
            return this.first + " " + this.last;
        }

        ItemStack hand() {
            return this.items.getItem(this.held);
        }

        boolean has(Predicate<ItemStack> predicate) {
            return Storage.count(this.items, predicate) > 0;
        }

        boolean hold(Predicate<ItemStack> predicate) {
            if (!this.hand().isEmpty() && predicate.test(this.hand())) {
                return true;
            } else {
                for (int i = 0; i < 36; i++) {
                    ItemStack stack = this.items.getItem(i);
                    if (!stack.isEmpty() && predicate.test(stack)) {
                        if (i < 9) {
                            this.held = i;
                        } else {
                            ItemStack held = this.hand();
                            this.items.setItem(this.held, stack);
                            this.items.setItem(i, held);
                        }

                        this.items.setChanged();
                        return true;
                    }
                }

                return false;
            }
        }
    }

    static final class Village {
        UUID id;
        // dono: o jogador que fundou ou, nas cidades de NPC (auto), o id do morador que é o líder
        UUID owner;
        // cidade de NPC: governada pelo próprio líder, sem jogador (ver Cities e CityAutonomy)
        boolean auto;
        // estilo das construções da cidade de NPC (ver CityPlans)
        String style = "oak";
        // cidade de NPC: quando (tempo do jogo) pode começar outra obra, receber gente nova e ter outro filho
        long autoNext;
        long autoHire;
        long autoChild;
        String name;
        ResourceKey<Level> dimension;
        BlockPos center;
        BlockPos hut;
        final List<VillageData.Resident> residents = new ArrayList<>();
        int mayor = -1;
        int builder = -1;
        boolean firstBuilt;
        boolean hutGiven;
        final List<BoxArea> buildings = new ArrayList<>();
        // enfeites das ruas (CityStreets); saem quando uma construção precisa do lugar
        final List<BoxArea> decor = new ArrayList<>();
        final Set<String> built = new HashSet<>();
        // nível de cada construção única (id do bloco especial); as casas guardam o nível em House.level
        final Map<String, Integer> levels = new HashMap<>();
        // item de referência de cada local de trabalho (id do bloco -> id do item): a única semente/muda que o trabalhador usa
        final Map<String, String> references = new HashMap<>();
        final Map<Job, BlockPos> works = new EnumMap<>(Job.class);
        BlockPos warehouse;
        final SimpleContainer storage = new SimpleContainer(54);
        BoxArea warehouseBox;
        final List<VillageData.House> houses = new ArrayList<>();
        // zonas (plantio, quebra, colocação...) de cada construção, pelo id do bloco dela
        final Map<String, Zones> zones = new HashMap<>();
        // jogadores com permissão para interagir na cidade (além do dono e do clã dele)
        final Set<UUID> trusted = new HashSet<>();
        // jogador que os guardas escoltam (null = todos fazem a ronda da cidade)
        UUID escort;
        /**
         * Permissões na cidade por grupo (0 = oficiais do clã, 1 = membros do clã, 2 = jogadores permitidos):
         * bit 1 = construir/quebrar, bit 2 = usar (portas, baús, botões, animais e moradores). O dono e o líder podem tudo.
         */
        final int[] perms = {3, 3, 3};
        // PvP desta cidade: 0 = desligado, 1 = só contra gente de fora, 2 = todos, até entre aliados (ver CityProtection.duel)
        int pvp;
        // Hora do mundo (dayTime) em que o último morador morreu; -1 = a vila tem gente. Ver VillageManager.restart
        long emptySince = -1L;
        // pedidos de construção do prefeito e dos moradores, esperando o jogador aprovar na City Hall (ver Proposals)
        final List<Proposals.Proposal> proposals = new ArrayList<>();
        // pedidos recusados: id do bloco -> até quando (tempo do jogo) o prefeito não pede de novo
        final Map<String, Long> refused = new HashMap<>();
        // estradas (ver Roads): blocos ainda por pavimentar, construções já ligadas, blocos pavimentados e o material atual
        final List<BlockPos> roadQueue = new ArrayList<>();
        // baús de obras prontas com sobras, que alguém ainda vai levar a pé para o armazém
        final List<BlockPos> leftChests = new ArrayList<>();
        // blocos de construção de antes da 0.46.0 que ainda falta virar para o lado certo (ver OldFacing)
        final Set<BlockPos> unturned = new HashSet<>();
        final Set<Long> roadDone = new HashSet<>();
        final java.util.LinkedHashSet<Long> paved = new java.util.LinkedHashSet<>();
        int roadTier = 1;
        // estrada até outra cidade: qual, quantos passos já feitos, e cidades já ligadas por estrada
        UUID roadTo;
        int roadStep;
        final Set<UUID> linked = new HashSet<>();
        // traçado novo (0.30.0): entradas das construções feitas por planta, blocos Entrada postos no mundo e ruas antigas a desfazer
        final Map<BoxArea, List<BlockPos>> entrances = new HashMap<>();
        final Set<BlockPos> marks = new java.util.LinkedHashSet<>();
        final java.util.LinkedHashSet<Long> oldRoad = new java.util.LinkedHashSet<>();
        // entrada da City Hall e saída das estradas quando tudo foi ligado: se mudarem, liga de novo
        long roadRoot;
        long roadStart;
        // estrada entre cidades: onde ela está, cidades já feitas a partir da saída atual, ponto de encontro e por onde chega quem vem de cada uma
        BlockPos roadAt;
        final Set<UUID> traced = new HashSet<>();
        final Map<UUID, BlockPos> meets = new HashMap<>();
        final Map<UUID, BlockPos> arrivals = new HashMap<>();
        // só em memória: pedaço em obra, ruas sem caminho (até quando esperar) e as entradas já achadas
        List<BlockPos> roadPath;
        final Map<Long, Long> roadRetry = new HashMap<>();
        // traçado da cidade (CityLayout.grid), calculado na hora e guardado por um minuto
        CityLayout.Grid grid;
        BlockPos gridAt;
        long gridTime;
        List<Entrances.Stop> stops;
        long stopsAt;
        int stopsSign;
        // vendedor ambulante (ver Merchants): próxima visita (tempo do jogo) e quem está na cidade agora
        long merchantAt;
        UUID merchant;
        UUID merchantCart;
        // viajantes e mendigos na cidade, e quando chega o próximo (tempo do jogo); ver Travelers
        final List<Travelers.Guest> guests = new ArrayList<>();
        // presos nas celas do Quartel e quando vêm os próximos ladrões (ver Prison e Thieves)
        Prison.Data prison = new Prison.Data();
        long guestAt;
        // barraca do Mercado: dia, mercadorias de fora, quanto já foi vendido delas e o que os moradores já compraram hoje (ver Market)
        CompoundTag market = new CompoundTag();
        // último dia em que a Biblioteca ensinou alguém (ver Places.teach)
        long taughtDay = -1L;
        // baús da cidade de NPC já enchidos: posição -> quando pode encher de novo (tempo do jogo); ver Loot
        final Map<Long, Long> lootAt = new HashMap<>();
        // candidatos da Estalagem e o dia em que foram sorteados (ver Inn)
        CompoundTag inn = new CompoundTag();
        // psicopata da vila: sorteio diário e boato do último crime (ver Psycho)
        final Psycho.State psycho = new Psycho.State();
        // traições (ver Romance): último sorteio e descanso
        final Romance.State romance = new Romance.State();
        // inimigos recentes (não salvo): jogador -> até quando (tempo do jogo) os guardas atacam ele
        final Map<UUID, Long> enemies = new HashMap<>();

        BlockPos anchor(int index) {
            VillageData.Resident resident = this.residents.get(index);
            if (resident.healTicks > 0 && this.works.containsKey(Job.NURSE)) {
                return this.works.get(Job.NURSE);
            } else if (resident.wounded && this.works.containsKey(Job.CURANDEIRO)) {
                return this.works.get(Job.CURANDEIRO);
            } else {
                BlockPos pos = this.works.get(resident.job);
                if (pos != null) {
                    return pos;
                } else if (this.isBuilder(index) && this.hut != null) {
                    return this.hut;
                } else if (this.mayor == index) {
                    return this.center;
                } else {
                    return resident.home != null ? resident.home : this.center;
                }
            }
        }

        // construtores além do principal (um por nível da Builder's Hut)
        final List<Integer> helpers = new ArrayList<>();

        boolean isBuilder(int index) {
            return index >= 0 && (this.builder == index || this.helpers.contains(index));
        }

        List<Integer> builders() {
            List<Integer> out = new ArrayList<>();
            if (this.builder >= 0) {
                out.add(this.builder);
            }

            out.addAll(this.helpers);
            return out;
        }

        int maxBuilders() {
            return Math.max(1, Levels.of(this, Levels.HUT));
        }

        void dropBuilder(int index) {
            if (this.builder == index) {
                this.builder = this.helpers.isEmpty() ? -1 : this.helpers.remove(0);
            } else {
                this.helpers.remove(Integer.valueOf(index));
            }
        }

        VillageData.House house(BlockPos pos) {
            return this.houses.stream().filter(house -> house.pos.equals(pos)).findFirst().orElse(null);
        }
    }
}
