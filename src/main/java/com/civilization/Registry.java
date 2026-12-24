package com.civilization;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.ItemLike;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour.Properties;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.neoforged.neoforge.registries.DeferredRegister.Blocks;
import net.neoforged.neoforge.registries.DeferredRegister.Items;

final class Registry {
    private static final Blocks BLOCKS = DeferredRegister.createBlocks("civilization");
    private static final Items ITEMS = DeferredRegister.createItems("civilization");
    static final DeferredBlock<TownHallBlock> TOWN_HALL = BLOCKS.register(
        "marco_da_vila", () -> new TownHallBlock(Properties.of().mapColor(MapColor.WOOD).strength(2.5F).sound(SoundType.WOOD))
    );
    static final DeferredItem<BlockItem> TOWN_HALL_ITEM = ITEMS.registerSimpleBlockItem(TOWN_HALL);
    static final DeferredItem<ScannerItem> SCANNER = ITEMS.register(
        "prancheta", () -> new ScannerItem(new net.minecraft.world.item.Item.Properties().stacksTo(1))
    );
    static final DeferredItem<ProjectItem> PROJECT = ITEMS.register(
        "projeto", () -> new ProjectItem(new net.minecraft.world.item.Item.Properties().stacksTo(1))
    );
    static final DeferredBlock<BuilderHutBlock> BUILDER_HUT = BLOCKS.register(
        "casa_do_construtor", () -> new BuilderHutBlock(Properties.of().mapColor(MapColor.WOOD).strength(2.5F).sound(SoundType.WOOD))
    );
    static final DeferredItem<BlockItem> BUILDER_HUT_ITEM = ITEMS.registerSimpleBlockItem(BUILDER_HUT);
    // maçã Doce: colocada numa casa com um casal, faz nascer um filho (ver Family)
    static final DeferredItem<net.minecraft.world.item.Item> LOVE_APPLE = ITEMS.register(
        "maca_do_amor", () -> new LoveAppleItem(new net.minecraft.world.item.Item.Properties().stacksTo(16).rarity(net.minecraft.world.item.Rarity.UNCOMMON))
    );
    // carroças dos níveis 1 a 4 (ver CartEntity): o item põe a carroça no chão
    static final java.util.List<DeferredItem<CartItem>> CARTS = new java.util.ArrayList<>();

    static String cartId(int level) {
        return level <= 1 ? "carroca" : "carroca_nv" + level;
    }

    static {
        for (int lv = 1; lv <= 4; lv++) {
            final int level = lv;
            CARTS.add(ITEMS.register(cartId(level), () -> new CartItem(level, new net.minecraft.world.item.Item.Properties().stacksTo(1)
                .rarity(level >= 4 ? net.minecraft.world.item.Rarity.RARE : (level >= 3 ? net.minecraft.world.item.Rarity.UNCOMMON : net.minecraft.world.item.Rarity.COMMON)))));
        }
    }

    static final DeferredItem<MaterialsItem> MATERIALS = ITEMS.register(
        "lista_materiais", () -> new MaterialsItem(new net.minecraft.world.item.Item.Properties().stacksTo(1))
    );
    static final DeferredBlock<VillageBlock> HOUSE = BLOCKS.register(
        "house",
        () -> new VillageBlock(
            "house",
            Properties.of().mapColor(MapColor.WOOD).strength(2.5F).sound(SoundType.WOOD).lightLevel(s -> 5),
            VillageManager.INSTANCE::placedHouse,
            VillageManager.INSTANCE::useHouse
        )
    );
    static final DeferredItem<BlockItem> HOUSE_ITEM = ITEMS.registerSimpleBlockItem(HOUSE);
    static final DeferredBlock<VillageBlock> WAREHOUSE = BLOCKS.register(
        "warehouse",
        () -> new VillageBlock(
            "warehouse",
            Properties.of().mapColor(MapColor.WOOD).strength(2.5F).sound(SoundType.WOOD),
            VillageManager.INSTANCE::placedWarehouse,
            VillageManager.INSTANCE::useWarehouse
        )
    );
    static final DeferredItem<BlockItem> WAREHOUSE_ITEM = ITEMS.registerSimpleBlockItem(WAREHOUSE);
    // luz dos blocos que têm fogo, vela ou lampião no modelo
    private static int glow(Job job) {
        return switch (job) {
            case FERREIRO, ESTALAJADEIRO -> 9;
            case MINERADOR, BIBLIOTECA -> 7;
            case PORTEIRO, NURSE -> 5;
            default -> 0;
        };
    }

    static final Map<Job, DeferredBlock<WorkBlock>> WORK_BLOCKS = new EnumMap<>(Job.class);
    private static final DeferredRegister<MenuType<?>> MENUS;
    private static final DeferredRegister<EntityType<?>> ENTITIES = DeferredRegister.create(Registries.ENTITY_TYPE, "civilization");
    static final DeferredHolder<EntityType<?>, EntityType<ResidentEntity>> RESIDENT = ENTITIES.register(
        "resident",
        () -> EntityType.Builder.<ResidentEntity>of(ResidentEntity::new, MobCategory.MISC)
            .sized(0.6F, 1.8F)
            .eyeHeight(1.62F)
            .clientTrackingRange(10)
            .build("civilization:resident")
    );
    static final DeferredHolder<EntityType<?>, EntityType<CartEntity>> CART = ENTITIES.register(
        "carroca",
        () -> EntityType.Builder.<CartEntity>of(CartEntity::new, MobCategory.MISC)
            .sized(1.6F, 1.1F)
            .clientTrackingRange(10)
            .build("civilization:carroca")
    );
    // assento invisível: quem está sentado num banco ou numa cadeira vai montado nele (ver Places)
    static final DeferredHolder<EntityType<?>, EntityType<SeatEntity>> SEAT = ENTITIES.register(
        "assento",
        () -> EntityType.Builder.<SeatEntity>of(SeatEntity::new, MobCategory.MISC)
            .sized(0.25F, 0.25F)
            .noSummon()
            .fireImmune()
            .clientTrackingRange(10)
            .updateInterval(20)
            .build("civilization:assento")
    );
    static final DeferredHolder<MenuType<?>, MenuType<ResidentMenu>> RESIDENT_MENU;
    static final DeferredHolder<MenuType<?>, MenuType<StorageMenu>> STORAGE_MENU;
    static final List<DeferredBlock<Block>> FILLERS;

    // blocos de referência das plantas (só do criativo, não dropam nada)
    static final java.util.Map<Marker, DeferredBlock<Block>> MARKERS = new java.util.EnumMap<>(Marker.class);

    private static DeferredBlock<Block> marker(Marker m) {
        DeferredBlock<Block> block = BLOCKS.register(
            m.blockId, () -> new MarkerBlock(m, m == Marker.ENTRANCE
                ? Properties.of().mapColor(m.color).strength(0.3F).sound(SoundType.WOOD).noCollission().noOcclusion()
                : Properties.of().mapColor(m.color).strength(0.3F).sound(SoundType.WOOD).noLootTable())
        );
        ITEMS.register(m.blockId, () -> new MarkerItem((MarkerBlock)block.get(), new net.minecraft.world.item.Item.Properties()));
        return block;
    }

    private static final DeferredRegister<net.minecraft.world.item.CreativeModeTab> TABS = DeferredRegister.create(Registries.CREATIVE_MODE_TAB, "civilization");
    // aba própria do mod no inventário criativo (como a do Cobblemon)
    static final DeferredHolder<net.minecraft.world.item.CreativeModeTab, net.minecraft.world.item.CreativeModeTab> TAB = TABS.register(
        "civilization",
        () -> net.minecraft.world.item.CreativeModeTab.builder()
            .title(net.minecraft.network.chat.Component.translatable("itemGroup.civilization"))
            .icon(() -> new net.minecraft.world.item.ItemStack(TOWN_HALL_ITEM.get()))
            .withTabsBefore(net.minecraft.world.item.CreativeModeTabs.SPAWN_EGGS)
            .displayItems((params, out) -> {
                out.accept(TOWN_HALL_ITEM.get());
                out.accept(BUILDER_HUT_ITEM.get());
                out.accept(HOUSE_ITEM.get());
                out.accept(WAREHOUSE_ITEM.get());
                WORK_BLOCKS.forEach((job, block) -> {
                    if (job.available()) {
                        out.accept(block.get());
                    }
                });
                out.accept(SCANNER.get());
                out.accept(PROJECT.get());
                out.accept(MATERIALS.get());
                out.accept(LOVE_APPLE.get());
                CARTS.forEach(c -> out.accept(c.get()));
                for (DeferredBlock<?> marker : Registry.MARKERS.values()) {
                    out.accept(marker.get());
                }
            })
            .build()
    );

    static void register(IEventBus iEventBus) {
        BLOCKS.register(iEventBus);
        ITEMS.register(iEventBus);
        MENUS.register(iEventBus);
        ENTITIES.register(iEventBus);
        iEventBus.addListener(EntityAttributeCreationEvent.class, event -> {
            event.put(RESIDENT.get(), ResidentEntity.createAttributes().build());
            event.put(CART.get(), CartEntity.createAttributes().build());
        });
        TABS.register(iEventBus);
    }

    static {
        for (Job job : Job.values()) {
            if (job != Job.NONE) {
                boolean ok = job == Job.FERREIRO || job == Job.MINERADOR || job == Job.NURSE || job == Job.GUARDA || job == Job.ARTESAO
                    || job == Job.PORTEIRO || job == Job.PRACA;
                DeferredBlock register = BLOCKS.register(
                    job.blockId,
                    () -> new WorkBlock(
                        job, Properties.of().mapColor(ok ? MapColor.STONE : MapColor.WOOD).strength(2.5F).sound(ok ? SoundType.STONE : SoundType.WOOD)
                            .lightLevel(s -> glow(job))
                    )
                );
                ITEMS.registerSimpleBlockItem(register);
                WORK_BLOCKS.put(job, register);
            }
        }

        MENUS = DeferredRegister.create(Registries.MENU, "civilization");
        RESIDENT_MENU = MENUS.register("morador", () -> IMenuTypeExtension.create(ResidentMenu::new));
        STORAGE_MENU = MENUS.register("warehouse", () -> IMenuTypeExtension.create(StorageMenu::new));
        for (Marker m : Marker.values()) {
            MARKERS.put(m, marker(m));
        }
        FILLERS = List.of(MARKERS.get(Marker.PLANT), MARKERS.get(Marker.PLACE), MARKERS.get(Marker.BREAK));
    }
}
