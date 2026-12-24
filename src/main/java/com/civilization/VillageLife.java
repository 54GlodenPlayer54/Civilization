package com.civilization;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.ai.village.poi.PoiManager.Occupancy;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ItemLike;

final class VillageLife {
    private static final int HUNGER_EVERY = 2400;
    private static final int WORK_EVERY = 160;
    private static final int COMPLAIN_EVERY = 6000;
    private static final int BATCH = 4;
    private static final List<String> STONE_BASES = List.of(
        "stone",
        "cobblestone",
        "mossy_cobblestone",
        "stone_brick",
        "mossy_stone_brick",
        "smooth_stone",
        "andesite",
        "polished_andesite",
        "diorite",
        "polished_diorite",
        "granite",
        "polished_granite",
        "cobbled_deepslate",
        "polished_deepslate",
        "deepslate_brick",
        "brick"
    );

    static void second(MinecraftServer server, VillageData villageData, VillageData.Village village, ServerLevel level) {
        if (level.isPositionEntityTicking(village.center) || !village.works.values().stream().noneMatch(level::isPositionEntityTicking)) {
            ServerPlayer player = CityProtection.contact(server, village);
            if (server.getTickCount() / 20 % 30 == 0) {
                Social.tick(server, villageData, village, level);
            }

            if (server.getTickCount() / 20 % 5 == 0) {
                GuardWork.recruit(server, villageData, village);
            }

            long time = beds(level, village);
            assignHomes(server, village);
            Errands.Store store = Errands.store(server, level, village);
            BlockPos pos = village.works.containsKey(Job.NURSE) && !VillageManager.waiting(server, village, Registry.WORK_BLOCKS.get(Job.NURSE).get())
                ? village.works.get(Job.NURSE)
                : null;
            boolean healer = healerReady(server, village);
            boolean dark = night(level);

            for (int i = 0; i < village.residents.size(); i++) {
                VillageData.Resident resident = village.residents.get(i);
                if (level.isPositionEntityTicking(village.anchor(i))) {
                    Mob mob = VillageManager.entity(level, resident.entityId) instanceof Mob body ? body : null;
                    resident.hungerTicks += 20;
                    if (resident.hungerTicks >= Stats.hungerEvery(resident, HUNGER_EVERY)) {
                        resident.hungerTicks = 0;
                        if (resident.hunger > 0) {
                            resident.hunger--;
                            villageData.setDirty();
                        }
                    }

                    // o armazém só vale para quem está nele: ninguém pega nem guarda nada à distância (ver Errands)
                    List<Container> containers = store != null && mob != null && store.near(mob) ? store.containers() : List.of();
                    eat(villageData, resident, containers);
                    if (mob != null && mob.getHealth() < mob.getMaxHealth() && resident.hunger >= 7 && (server.getTickCount() / 20 + i) % 4 == 0) {
                        mob.heal(1.0F);
                    }

                    // ferido vai se tratar na Enfermaria; monstro perto = foge para casa
                    resident.wounded = healer && mob != null && resident.job != Job.CURANDEIRO && resident.guardTarget == null
                        && mob.getHealth() < mob.getMaxHealth() * 0.6F;
                    resident.scared = mob != null && resident.job != Job.GUARDA && (Dangers.near(level, mob) || Reputation.menacing(level, village, mob))
                        && (resident.personality != Personality.BRAVE || resident.child() || mob.getHealth() < mob.getMaxHealth() * 0.5F);
                    if (mob != null && resident.personality == Personality.BRAVE && !resident.child() && resident.job != Job.GUARDA) {
                        Dangers.fightBack(level, mob);
                    }
                    care(server, villageData, village, level, player, i, resident, mob, pos);
                    if (resident.job != Job.NONE) {
                        Companion.get().assist(level, village, resident, mob, village.works.get(resident.job));
                    }
                    resident.happiness = happiness(village, i, time, hurt(mob), null);
                    if (resident.complainTicks > 0) {
                        resident.complainTicks -= 20;
                    }

                    resident.zoneSpot = null;
                    if (Prison.jailed(village, resident)) {
                        // preso na cela do Quartel: não trabalha (ver Prison)
                        Errands.cancel(resident);
                        continue;
                    }

                    if (Errands.second(server, villageData, level, village, i, resident, mob, store, dark)) {
                        // andando até o armazém ou o baú da obra para guardar ou buscar alguma coisa
                        continue;
                    }

                    if (resident.job == Job.NONE && !Psycho.busy(resident) && !Romance.busy(resident) && !Life.busy(resident) && !Places.resting(resident) && !resident.child() && mob != null && !Life.talking(resident) && !resident.scared && !resident.wounded
                        && !dark && !ConstructionManager.INSTANCE.busy(server, village, i) && Roads.work(level, village, resident, mob, store)) {
                        // sem emprego (ou construtor parado): pavimenta as ruas da cidade
                        villageData.setDirty();
                    }
                    if (resident.job != Job.NONE && !Psycho.busy(resident) && !Romance.busy(resident) && !Life.busy(resident) && !Places.resting(resident) && !ConstructionManager.INSTANCE.busy(server, village, i) && mob != null && !Life.talking(resident)) {
                        if (Sleep.bedtime(level, village, resident) || resident.job != Job.GUARDA && resident.job != Job.CURANDEIRO && (resident.wounded || resident.scared || dark && resident.home != null)) {
                            // à noite, ferido ou com monstro perto: não trabalha (vai para casa ou para a Enfermaria)
                        } else if (!equip(resident, containers)) {
                            complain(player, resident, Lang.tr("say.need_job_tool", resident.job.toolName()));
                        } else if (resident.hunger == 0) {
                            complain(player, resident, Lang.tr("say.too_hungry"));
                        } else if (VillageManager.waiting(server, village, Registry.WORK_BLOCKS.get(resident.job).get())) {
                            complain(player, resident, Lang.tr("say.work_house_missing", resident.job.place()));
                        } else if (resident.job == Job.GUARDA) {
                            // guarda: patrulha (a luta é no GuardWork, a cada poucos ticks)
                            GuardWork.patrol(level, village, resident, mob);
                        } else {
                            BlockPos spot = village.works.get(resident.job);
                            Zones zones = ZoneWork.zonesFor(village, resident.job);
                            if (zones != null) {
                                float slow = (resident.happiness >= 70 ? 0.75F : (resident.happiness < 35 ? 1.5F : 1.0F)) * Levels.workTime(village, resident.job)
                                    * (resident.pkBoost > 0 ? resident.pkPace : 1.0F) * Stats.work(resident, resident.job);
                                if (ZoneWork.work(level, village, resident, mob, zones, store, slow, said -> complain(player, resident, said))) {
                                    villageData.setDirty();
                                }
                            } else if (zoneJob(resident.job)) {
                                // fazenda, madeireira, pedreira e pomar sem zonas na planta: não há onde trabalhar (nada sai do nada)
                                complain(player, resident, Lang.tr("say.no_work_zone", resident.job.place()));
                            } else if (spot != null && mob.blockPosition().closerThan(spot, resident.job == Job.FERREIRO || resident.job == Job.ARTESAO ? 9.0 : 6.0)) {
                                // o ferreiro trabalha de verdade na fornalha e na bigorna da ferraria, alternando; o artesão no cortador, bancada e fornalha
                                BlockPos at = resident.job == Job.FERREIRO ? smithStation(level, spot, resident.smithAtFurnace)
                                    : (resident.job == Job.ARTESAO ? Workshop.station(level, spot, resident) : null);
                                if (at != null) {
                                    resident.zoneSpot = standNear(level, at);
                                }

                                resident.workTicks += 20;
                                float amount = (resident.happiness >= 70 ? 0.75F : (resident.happiness < 35 ? 1.5F : 1.0F)) * (resident.pkBoost > 0 ? resident.pkPace : 1.0F) * Stats.work(resident, resident.job);
                                if (!(resident.workTicks < 160.0F * amount * Levels.workTime(village, resident.job))) {
                                    resident.workTicks = 0;
                                    boolean ok;
                                    if (Errands.crafter(resident.job)) {
                                        // trabalha com o que trouxe na mochila; sem nada, vai buscar no armazém
                                        final VillageData.Resident crafter = resident;
                                        ok = Errands.craft(level, resident, mob);
                                        if (resident.orders.isEmpty() && !ok && store != null
                                            && !Errands.plan(server, level, village, resident, store.containers(), 1,
                                                () -> complain(player, crafter, Lang.tr("say.need_fuel")), false).isEmpty()) {
                                            Errands.go(resident, Errands.Kind.STORE, store.pos());
                                        }
                                    } else {
                                        ok = produce(level, village, resident);
                                    }

                                    if (ok && at != null && resident.job == Job.ARTESAO) {
                                        Workshop.effect(level, at);
                                        villageData.setDirty();
                                        mob.getLookControl().setLookAt(at.getX() + 0.5, at.getY() + 0.5, at.getZ() + 0.5);
                                        mob.swing(InteractionHand.MAIN_HAND);
                                    } else if (ok && at != null) {
                                        stationEffect(level, at);
                                        resident.smithAtFurnace = !resident.smithAtFurnace;
                                        villageData.setDirty();
                                        mob.getLookControl().setLookAt(at.getX() + 0.5, at.getY() + 0.5, at.getZ() + 0.5);
                                        mob.swing(InteractionHand.MAIN_HAND);
                                    } else if (ok) {
                                        villageData.setDirty();
                                        mob.getLookControl().setLookAt(spot.getX() + 0.5, spot.getY() + 0.5, spot.getZ() + 0.5);
                                        mob.swing(InteractionHand.MAIN_HAND);
                                        level.playSound(null, spot, sound(resident.job), SoundSource.BLOCKS, 0.5F, 1.0F);
                                        level.sendParticles(
                                            ParticleTypes.HAPPY_VILLAGER, spot.getX() + 0.5, spot.getY() + 1.2, spot.getZ() + 0.5, 5, 0.3, 0.2, 0.3, 0.0
                                        );
                                        if (resident.job.tool != null && level.getRandom().nextFloat() < 0.25F) {
                                            resident.hand().hurtAndBreak(1, level, mob, item -> {});
                                            resident.items.setChanged();
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    static List<Container> warehouse(MinecraftServer server, ServerLevel level, VillageData.Village village) {
        return VillageManager.waiting(server, village, Registry.WAREHOUSE.get()) ? List.of() : Storage.warehouse(level, village);
    }

    static boolean hurt(Mob mob) {
        return mob != null && mob.getHealth() < mob.getMaxHealth() / 2.0F;
    }

    static void assignHomes(MinecraftServer server, VillageData.Village village) {
        boolean ok = !village.houses.isEmpty() && Library.hasHouse(server, Registry.HOUSE.get());
        var houses = village.houses.stream().filter(house -> house.built || !ok).toList();

        for (VillageData.Resident resident : village.residents) {
            if (resident.home != null && houses.stream().noneMatch(house -> house.pos.equals(resident.home))) {
                resident.home = null;
            }
        }

        for (VillageData.Resident resident : village.residents) {
            if (resident.home == null) {
                for (int n : new int[]{resident.partner, resident.sibling}) {
                    if (n >= 0 && n < village.residents.size()) {
                        BlockPos pos = village.residents.get(n).home;
                        if (pos != null && room(village, village.house(pos))) {
                            resident.home = pos;
                        }

                        if (resident.home != null) {
                            break;
                        }
                    }
                }

                if (resident.home == null) {
                    houses.stream().filter(house -> room(village, house)).findFirst().ifPresent(house -> resident.home = house.pos);
                }
            }
        }
    }

    private static boolean room(VillageData.Village village, VillageData.House house) {
        return house != null && village.residents.stream().filter(resident -> house.pos.equals(resident.home)).count() < house.beds;
    }

    private static SoundEvent sound(Job job) {
        return switch (job) {
            case FERREIRO -> SoundEvents.SMITHING_TABLE_USE;
            case MINERADOR -> SoundEvents.STONE_BREAK;
            case LENHADOR -> SoundEvents.WOOD_BREAK;
            case APRICORN -> SoundEvents.SWEET_BERRY_BUSH_PICK_BERRIES;
            case NURSE, CURANDEIRO -> SoundEvents.AMETHYST_BLOCK_CHIME;
            case MERCADO -> SoundEvents.EXPERIENCE_ORB_PICKUP;
            case TAVERNA -> SoundEvents.SMOKER_SMOKE;
            case BIBLIOTECA -> SoundEvents.BOOK_PAGE_TURN;
            default -> SoundEvents.CROP_BREAK;
        };
    }

    private static void complain(ServerPlayer player, VillageData.Resident resident, Component text) {
        // vai para a aba Requisições sempre; no chat só de vez em quando
        Requests.note(resident, text, Life.now());
        if (player != null && resident.complainTicks <= 0) {
            resident.complainTicks = 6000;
            VillageManager.say(player, resident, text);
        }
    }

    static int nutrition(ItemStack stack) {
        if (!stack.isEmpty()
            && !stack.is(Items.ROTTEN_FLESH)
            && !stack.is(Items.SPIDER_EYE)
            && !stack.is(Items.POISONOUS_POTATO)
            && !stack.is(Items.PUFFERFISH)
            && !stack.is(Items.CHICKEN)
            && !stack.is(Items.GOLDEN_APPLE)
            && !stack.is(Items.ENCHANTED_GOLDEN_APPLE)
            && !stack.is(Items.GOLDEN_CARROT)
            && !stack.is(Items.CHORUS_FRUIT)) {
            FoodProperties foodProperties = stack.getFoodProperties(null);
            return foodProperties != null && stack.getComponentsPatch().isEmpty() ? foodProperties.nutrition() : 0;
        } else {
            return 0;
        }
    }

    // Come da própria mochila ou, se estiver no armazém, de lá. Comida dos outros moradores não conta
    private static void eat(VillageData villageData, VillageData.Resident resident, List<Container> containers) {
        // quem está dormindo só acorda para comer se estiver com muita fome
        if (resident.hunger <= (resident.bed != null || resident.floor != null ? 4 : 14)) {
            ItemStack stack = Storage.takeOne(List.of(resident.items), s -> Errands.edible(resident, s));
            if (stack.isEmpty() && !containers.isEmpty()) {
                stack = Errands.food(containers, resident.hunger <= 4);
            }

            if (!stack.isEmpty()) {
                Life.eat(resident, stack);
                resident.hunger = Math.min(20, resident.hunger + nutrition(stack));
                villageData.setDirty();
            }
        }
    }

    static long beds(ServerLevel level, VillageData.Village village) {
        return level.getPoiManager().getCountInRange(holder -> holder.is(PoiTypes.HOME), village.center, 64, Occupancy.ANY);
    }

    static int happiness(VillageData.Village village, int index, long time, boolean ok, List<Component> texts) {
        VillageData.Resident resident = village.residents.get(index);
        int n = 50;
        if (resident.hunger >= 14) {
            n += add(texts, 20, "happy.full");
        } else if (resident.hunger >= 7) {
            n += add(texts, 5, "happy.peckish");
        } else if (resident.hunger > 0) {
            n += add(texts, -20, "happy.hungry");
        } else {
            n += add(texts, -40, "happy.starving");
        }

        boolean done = village.mayor == index || village.isBuilder(index) || resident.job != Job.NONE;
        n += done ? add(texts, 10, "happy.has_job") : add(texts, -5, "happy.no_job");
        if (resident.job.tool != null && !resident.has(stack -> stack.is(resident.job.tool))) {
            n += add(texts, -10, "happy.no_tool");
        }

        if (resident.home != null) {
            n += add(texts, 10, "happy.home");
        } else if (time >= village.residents.size()) {
            n += add(texts, 5, "happy.beds");
        } else {
            n += add(texts, -10, "happy.homeless", time, village.residents.size());
        }

        if (ok) {
            n += add(texts, -10, "happy.hurt");
        }

        if (resident.pkMax > 0 && resident.pkHp * 2 < resident.pkMax) {
            n += add(texts, -5, "happy.pokemon_hurt");
        }

        if (resident.pkBond >= 150) {
            n += add(texts, 5, "happy.bond");
        }

        if (village.firstBuilt) {
            n += add(texts, 10, "happy.village_built");
        }

        int places = Places.count(village);
        if (places > 0) {
            n += add(texts, Math.min(10, 2 * places), "happy.places");
        }

        if (resident.leisureLast >= 0L && Life.now() - resident.leisureLast < 24000L) {
            n += add(texts, 5, "happy.leisure");
        }

        if (resident.partner >= 0 || resident.sibling >= 0) {
            n += add(texts, 5, "happy.family");
        }

        if (resident.personality.mood != 0) {
            n += add(texts, resident.personality.mood, "happy.personality", resident.personality.title(resident.female));
        }

        if (Life.now() < resident.mournUntil) {
            n += add(texts, -15, "happy.mourning");
        }

        if (Life.now() < resident.heartUntil) {
            n += add(texts, -15, "happy.heartbroken");
        }

        return Math.max(0, Math.min(100, n));
    }

    private static int add(List<Component> texts, int n, String text, Object... values) {
        if (texts != null) {
            texts.add(Component.literal((n > 0 ? "§a+" : "§c") + n + " §r").append(Lang.tr(text, values)));
        }

        return n;
    }

    private static boolean equip(VillageData.Resident resident, List<Container> containers) {
        if (resident.job.tool == null) {
            return true;
        } else if (resident.hold(stack -> stack.is(resident.job.tool))) {
            return true;
        } else {
            ItemStack stack = Storage.takeOne(containers, held -> held.is(resident.job.tool));
            if (stack.isEmpty()) {
                return false;
            } else {
                Storage.insert(resident.items, stack);
                if (!stack.isEmpty()) {
                    Storage.insert(containers, stack);
                }

                return resident.hold(held -> held.is(resident.job.tool));
            }
        }
    }

    // trabalho no bloco (sem zonas) de quem não mexe com itens: curar e ensinar
    private static boolean produce(ServerLevel level, VillageData.Village village, VillageData.Resident resident) {
        if (resident.job == Job.CURANDEIRO) {
            return heal(level, village);
        } else if (resident.job == Job.BIBLIOTECA) {
            return Places.teach(level, village);
        }

        return resident.job == Job.NURSE && nurse(level, village);
    }

    static boolean night(ServerLevel level) {
        long t = level.getDayTime() % 24000L;
        return t >= 12700L && t < 23300L;
    }

    // a Enfermaria está pronta e tem curandeiro
    static boolean healerReady(MinecraftServer server, VillageData.Village village) {
        return village.works.containsKey(Job.CURANDEIRO)
            && !VillageManager.waiting(server, village, Registry.WORK_BLOCKS.get(Job.CURANDEIRO).get())
            && village.residents.stream().anyMatch(r -> r.job == Job.CURANDEIRO);
    }

    /**
     * Curandeiro na Enfermaria: cura quem estiver ferido a até 12 blocos dela (moradores e jogadores),
     * 2 corações + 1 por nível da Enfermaria por vez, e tira os efeitos ruins (veneno, fraqueza...).
     */
    static boolean heal(ServerLevel level, VillageData.Village village) {
        BlockPos at = village.works.get(Job.CURANDEIRO);
        if (at == null) {
            return false;
        }

        float amount = 4.0F + 2.0F * (Levels.of(village, Job.CURANDEIRO) - 1);
        boolean any = false;
        net.minecraft.world.phys.AABB box = new net.minecraft.world.phys.AABB(at).inflate(12.0, 5.0, 12.0);
        for (VillageData.Resident r : village.residents) {
            if (VillageManager.entity(level, r.entityId) instanceof Mob m && box.contains(m.position())
                && (m.getHealth() < m.getMaxHealth() || hasBadEffect(m))) {
                any |= healOne(level, m, amount);
            }
        }

        for (ServerPlayer p : level.getEntitiesOfClass(ServerPlayer.class, box, p -> p.isAlive() && (p.getHealth() < p.getMaxHealth() || hasBadEffect(p)))) {
            any |= healOne(level, p, amount / 2.0F);
        }

        return any;
    }

    private static boolean hasBadEffect(net.minecraft.world.entity.LivingEntity e) {
        return e.getActiveEffects().stream().anyMatch(fx -> fx.getEffect().value().getCategory() == net.minecraft.world.effect.MobEffectCategory.HARMFUL);
    }

    private static boolean healOne(ServerLevel level, net.minecraft.world.entity.LivingEntity e, float amount) {
        e.heal(amount);
        for (var fx : new ArrayList<>(e.getActiveEffects())) {
            if (fx.getEffect().value().getCategory() == net.minecraft.world.effect.MobEffectCategory.HARMFUL) {
                e.removeEffect(fx.getEffect());
            }
        }

        level.sendParticles(ParticleTypes.HEART, e.getX(), e.getY() + e.getBbHeight() + 0.3, e.getZ(), 3, 0.3, 0.2, 0.3, 0.0);
        level.playSound(null, e.blockPosition(), SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.NEUTRAL, 0.6F, 1.2F);
        return true;
    }

    // profissões que só trabalham dentro das zonas da planta
    private static boolean zoneJob(Job job) {
        return job == Job.FAZENDEIRO || job == Job.LENHADOR || job == Job.MINERADOR || job == Job.APRICORN;
    }

            // fornalha (quando forja) ou bigorna (quando faz ferramenta) perto do bloco da ferraria
    private static BlockPos smithStation(ServerLevel level, BlockPos pos, boolean ok) {
        BlockPos spot = null;
        BlockPos at = null;
        for (BlockPos place : BlockPos.betweenClosed(pos.offset(-7, -2, -7), pos.offset(7, 3, 7))) {
            net.minecraft.world.level.block.state.BlockState state = level.getBlockState(place);
            if (spot == null && state.getBlock() instanceof net.minecraft.world.level.block.AbstractFurnaceBlock) {
                spot = place.immutable();
            } else if (at == null && state.getBlock() instanceof net.minecraft.world.level.block.AnvilBlock) {
                at = place.immutable();
            }
        }

        BlockPos target = ok ? spot : at;
        return target != null ? target : (spot != null ? spot : at);
    }

    // um lugar livre ao lado do bloco para o morador ficar em pé
    private static BlockPos standNear(ServerLevel level, BlockPos pos) {
        for (net.minecraft.core.Direction side : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            BlockPos spot = pos.relative(side);
            if (level.getBlockState(spot).getCollisionShape(level, spot).isEmpty()
                && level.getBlockState(spot.above()).getCollisionShape(level, spot.above()).isEmpty()
                && !level.getBlockState(spot.below()).getCollisionShape(level, spot.below()).isEmpty()) {
                return spot;
            }
        }

        return null;
    }

    // fornalha acende e solta fogo; bigorna faz o som de martelo
    private static void stationEffect(ServerLevel level, BlockPos pos) {
        net.minecraft.world.level.block.state.BlockState state = level.getBlockState(pos);
        double amount = pos.getX() + 0.5, d = pos.getY() + 0.5, f = pos.getZ() + 0.5;
        if (state.getBlock() instanceof net.minecraft.world.level.block.AbstractFurnaceBlock) {
            if (state.hasProperty(net.minecraft.world.level.block.AbstractFurnaceBlock.LIT) && !state.getValue(net.minecraft.world.level.block.AbstractFurnaceBlock.LIT)) {
                level.setBlock(pos, state.setValue(net.minecraft.world.level.block.AbstractFurnaceBlock.LIT, true), 3);
            }

            level.playSound(null, pos, SoundEvents.FURNACE_FIRE_CRACKLE, SoundSource.BLOCKS, 1.0F, 1.0F);
            level.sendParticles(ParticleTypes.FLAME, amount, d + 0.2, f, 8, 0.25, 0.2, 0.25, 0.01);
            level.sendParticles(ParticleTypes.SMOKE, amount, d + 0.6, f, 6, 0.2, 0.2, 0.2, 0.01);
        } else {
            level.playSound(null, pos, SoundEvents.ANVIL_USE, SoundSource.BLOCKS, 0.5F, 1.0F);
            level.sendParticles(ParticleTypes.CRIT, amount, d + 0.6, f, 8, 0.2, 0.1, 0.2, 0.15);
        }
    }

    private static boolean nurse(ServerLevel level, VillageData.Village village) {
        BlockPos pos = village.works.get(Job.NURSE);
        if (pos != null && Companion.get().healPlayers(level, pos)) {
            return true;
        }

        if (Companion.get().healOne(level, village)) {
            return true;
        }

        for (VillageData.Resident resident : village.residents) {
            if (VillageManager.entity(level, resident.entityId) instanceof Mob mob && mob.getHealth() < mob.getMaxHealth()) {
                mob.setHealth(mob.getMaxHealth());
                level.sendParticles(ParticleTypes.HEART, mob.getX(), mob.getY() + mob.getBbHeight() + 0.3, mob.getZ(), 4, 0.3, 0.2, 0.3, 0.0);
                return true;
            }
        }

        return false;
    }

    private static void care(
        MinecraftServer server,
        VillageData villageData,
        VillageData.Village village,
        ServerLevel level,
        ServerPlayer player,
        int index,
        VillageData.Resident resident,
        Mob mob,
        BlockPos pos
    ) {
        Companion.get().care(server, villageData, village, level, player, index, resident, mob, pos);
    }
}
