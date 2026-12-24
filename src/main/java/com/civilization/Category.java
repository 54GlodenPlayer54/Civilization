package com.civilization;

import java.util.Locale;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.world.level.block.Block;

enum Category {
    ESSENTIAL,
    HOUSING,
    PRODUCTION,
    DECORATION,
    OTHER;

    String key() {
        return this.name().toLowerCase(Locale.ROOT);
    }

    MutableComponent label() {
        return Lang.tr("category." + this.key());
    }

    static Category byKey(String text) {
        for (Category category : values()) {
            if (category.key().equals(text)) {
                return category;
            }
        }

        return null;
    }

    static Category guess(Iterable<? extends Block> values) {
        Category category = OTHER;

        for (Block block : values) {
            if (block == Registry.TOWN_HALL.get() || block == Registry.BUILDER_HUT.get() || block == Registry.WAREHOUSE.get()) {
                return ESSENTIAL;
            }

            if (block == Registry.HOUSE.get()) {
                category = HOUSING;
            } else if (block instanceof WorkBlock) {
                category = PRODUCTION;
            }
        }

        return category;
    }
}
