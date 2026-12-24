package com.civilization;

import java.util.List;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.common.ModConfigSpec.BooleanValue;
import net.neoforged.neoforge.common.ModConfigSpec.Builder;
import net.neoforged.neoforge.common.ModConfigSpec.ConfigValue;
import net.neoforged.neoforge.common.ModConfigSpec.DoubleValue;
import net.neoforged.neoforge.common.ModConfigSpec.IntValue;

public final class Config {
    private static final List<String> DEFAULT_ALLOWED = List.of(
        "minecraft:wandering_trader", "minecraft:trader_llama", "minecraft:ender_dragon", "minecraft:wither"
    );
    public static final ModConfigSpec SPEC;
    public static final BooleanValue ENABLED;
    public static final ConfigValue<List<? extends String>> ALLOWED_MOBS;
    public static final BooleanValue MONSTERS_SPAWN;
    public static final BooleanValue RAIDS_ENABLED;
    public static final IntValue RAID_MIN_MINUTES;
    public static final IntValue RAID_MAX_MINUTES;
    public static final IntValue WARNING_SECONDS;
    public static final IntValue REMATCH_MINUTES;
    public static final IntValue STOLEN_STACKS;
    public static final IntValue RAID_DROP_ROLLS;
    public static final BooleanValue RESIDENTS_CAN_DIE;
    public static final IntValue POKEMON_LEVEL_CAP;
    public static final DoubleValue TRAINING_SPEED;
    public static final IntValue CITY_RADIUS;
    public static final BooleanValue CLAN_FRIENDLY_FIRE;
    public static final IntValue INVASION_MIN_MINUTES;
    public static final IntValue INVASION_MAX_MINUTES;
    public static final IntValue INVASION_MINUTES;
    public static final IntValue INVASION_MIN_RESIDENTS;
    public static final IntValue INVASION_STOLEN_STACKS;
    public static final BooleanValue INVASIONS_WITH_COBBLEMON;
    public static final BooleanValue MOBS_ATTACK_RESIDENTS;
    public static final BooleanValue MERCHANTS;
    public static final IntValue MERCHANT_DAYS;
    public static final BooleanValue TRAVELERS;
    public static final IntValue TRAVELER_DAYS;
    public static final BooleanValue THIEVES;
    public static final IntValue THIEF_MIN_RESIDENTS;
    public static final IntValue THIEF_MIN_MINUTES;
    public static final IntValue THIEF_MAX_MINUTES;
    public static final IntValue PRISON_DAYS;

    public static final IntValue LOOT_DAYS;
    public static final IntValue WAR_MIN_MINUTES;
    public static final IntValue WAR_MAX_MINUTES;
    public static final IntValue WAR_MAX_WARRIORS;
    public static final IntValue WAR_MAX_VICTIMS;
    public static final IntValue WAR_STOLEN_STACKS;
    public static final BooleanValue CARAVANS;
    public static final IntValue CARAVAN_AMBUSH;
    public static final IntValue ROMANCE_CHANCE;
    public static final BooleanValue AFFAIRS;
    public static final DoubleValue AFFAIR_CHANCE;
    public static final BooleanValue PSYCHOPATHS;
    public static final IntValue PSYCHOPATH_MIN_RESIDENTS;
    public static final DoubleValue PSYCHOPATH_CHANCE;
    public static final IntValue PSYCHOPATH_KILL_DAYS;
    public static final BooleanValue CONVERT_OLD_VILLAGES;
    public static final IntValue NPC_CITY_MAX_RESIDENTS;
    public static final BooleanValue SPEECH_IN_CHAT;
    public static final IntValue NPC_TEAM_MAX;
    public static final BooleanValue NPC_CAPTURES;
    public static final IntValue NPC_CAPTURE_MINUTES;
    public static final BooleanValue NPC_BATTLES;
    public static final IntValue NPC_BATTLE_MINUTES;
    public static final IntValue NPC_POKEMON_OUT;

    static {
        Builder builder = new Builder();
        ENABLED = builder.comment("With Cobblemon: stops vanilla animals from spawning (monsters have their own option, monstersSpawn)").define("enabled", true);
        ALLOWED_MOBS = builder.comment("Vanilla mobs that keep spawning. Villagers and golems are never blocked.")
            .defineListAllowEmpty("allowedMobs", DEFAULT_ALLOWED, () -> "minecraft:wither", value -> value instanceof String);
        MONSTERS_SPAWN = builder.comment("With Cobblemon: zombies, skeletons, creepers and the other vanilla monsters spawn normally")
            .define("monstersSpawn", true);
        RAIDS_ENABLED = builder.comment("Automatic Pokemon raids (the raid command works even when this is off)").define("raidsEnabled", true);
        RAID_MIN_MINUTES = builder.comment("Shortest time between raids, in minutes played").defineInRange("raidMinMinutes", 20, 2, 600);
        RAID_MAX_MINUTES = builder.comment("Longest time between raids, in minutes played").defineInRange("raidMaxMinutes", 40, 2, 600);
        WARNING_SECONDS = builder.comment("Warning before the raider shows up, in seconds").defineInRange("warningSeconds", 10, 3, 120);
        REMATCH_MINUTES = builder.comment("Minutes for the rematch before the raider leaves with the loot").defineInRange("rematchMinutes", 10, 1, 120);
        STOLEN_STACKS = builder.comment("How many stacks the raider takes").defineInRange("stolenStacks", 3, 0, 36);
        RAID_DROP_ROLLS = builder.comment("Victory: how many times each bandit Pokemon's drops are rolled").defineInRange("raidDropRolls", 2, 1, 10);
        RESIDENTS_CAN_DIE = builder.comment(
                "Residents can be hurt by anyone, players included, and can die. When off they stop at 1 health and players cannot hit them."
            )
            .define("residentsCanDie", true);
        POKEMON_LEVEL_CAP = builder.comment("Residents train their Pokemon up to this level").defineInRange("pokemonLevelCap", 40, 5, 100);
        TRAINING_SPEED = builder.comment("How fast resident Pokemon gain experience while training (1.0 = normal)").defineInRange("trainingSpeed", 1.0, 0.0, 20.0);
        CITY_RADIUS = builder.comment("Radius of each city's protected area, in blocks from the City Hall").defineInRange("cityRadius", 96, 16, 256);
        CLAN_FRIENDLY_FIRE = builder.comment("Members of the same clan can hurt each other").define("clanFriendlyFire", false);
        INVASION_MIN_MINUTES = builder.comment("Night invasions: shortest time between invasions of a city, in game minutes").defineInRange("invasionMinMinutes", 40, 5, 1440);
        INVASION_MAX_MINUTES = builder.comment("Night invasions: longest time between invasions of a city, in game minutes").defineInRange("invasionMaxMinutes", 80, 5, 1440);
        INVASION_MINUTES = builder.comment("How long an invasion lasts before the monsters leave with the loot").defineInRange("invasionMinutes", 8, 2, 60);
        INVASION_MIN_RESIDENTS = builder.comment("Cities with fewer residents than this are not invaded").defineInRange("invasionMinResidents", 3, 0, 100);
        INVASION_STOLEN_STACKS = builder.comment("Warehouse stacks the invaders take if they win").defineInRange("invasionStolenStacks", 3, 0, 54);
        INVASIONS_WITH_COBBLEMON = builder.comment("Vanilla monster invasions also happen with Cobblemon installed").define("invasionsWithCobblemon", false);
        MOBS_ATTACK_RESIDENTS = builder.comment("Common monsters (zombies, skeletons, spiders...) attack residents, who run home while the guards fight")
            .define("mobsAttackResidents", true);
        MERCHANTS = builder.comment("Peddlers visit the cities with their carts").define("merchants", true);
        TRAVELERS = builder.comment("Travelers and beggars arrive asking for food; whoever is fed becomes a resident").define("travelers", true);
        TRAVELER_DAYS = builder.comment("Game days between travelers (each Plaza level shortens it by 10%)")
            .defineInRange("travelerDays", 1, 1, 60);
        MERCHANT_DAYS = builder.comment("Game days between peddler visits (each city connected by road shortens it by 25%)")
            .defineInRange("merchantDays", 2, 1, 30);
        ROMANCE_CHANCE = builder.comment("Chance (%) that two residents have the chemistry to fall in love and marry; the others stay friends")
            .defineInRange("romanceChance", 20, 0, 100);
        AFFAIRS = builder.comment("Rarely, a married resident gets involved with someone else; if found out, the couple may separate, fight or make up")
            .define("affairs", true);
        AFFAIR_CHANCE = builder.comment("Chance (%) per game day that a married resident starts an affair (personality and willpower change it)")
            .defineInRange("affairChance", 2.0, 0.0, 100.0);
        PSYCHOPATHS = builder.comment("Very rare: in a large village, a friendly resident may secretly be a killer")
            .define("psychopaths", true);
        PSYCHOPATH_MIN_RESIDENTS = builder.comment("Residents a village needs before a psychopath can appear; the killing stops when half are left")
            .defineInRange("psychopathMinResidents", 20, 5, 200);
        PSYCHOPATH_CHANCE = builder.comment("Chance (%) per game day of a psychopath appearing in a large village that has none")
            .defineInRange("psychopathChance", 4.0, 0.0, 100.0);
        PSYCHOPATH_KILL_DAYS = builder.comment("Average game days between victims").defineInRange("psychopathKillDays", 3, 1, 60);
        CONVERT_OLD_VILLAGES = builder.comment("Minecraft villages that already exist become NPC cities (unnamed villagers leave)")
            .define("convertOldVillages", true);
        NPC_CITY_MAX_RESIDENTS = builder.comment("How many residents an NPC city grows to on its own").defineInRange("npcCityMaxResidents", 20, 4, 60);
        THIEVES = builder.comment("Thieves enter player villages at night, rob the warehouse and attack residents who are alone").define("thieves", true);
        THIEF_MIN_RESIDENTS = builder.comment("Residents a village needs to attract thieves").defineInRange("thiefMinResidents", 5, 1, 200);
        THIEF_MIN_MINUTES = builder.comment("Shortest time between two groups of thieves in the same village, in game minutes").defineInRange("thiefMinMinutes", 30, 1, 1440);
        THIEF_MAX_MINUTES = builder.comment("Longest time between two groups of thieves in the same village, in game minutes").defineInRange("thiefMaxMinutes", 60, 1, 1440);
        PRISON_DAYS = builder.comment("Game days a thief stays in jail before being banished").defineInRange("prisonDays", 3, 1, 60);
        LOOT_DAYS = builder.comment("Game days until an emptied chest in an NPC city has items again").defineInRange("lootDays", 4, 1, 365);
        WAR_MIN_MINUTES = builder.comment("Shortest time between attacks from a hostile NPC city, in game minutes with someone in the village (40% less at war)")
            .defineInRange("warMinMinutes", 20, 1, 1440);
        WAR_MAX_MINUTES = builder.comment("Longest time between attacks from a hostile NPC city, in game minutes").defineInRange("warMaxMinutes", 40, 1, 1440);
        WAR_MAX_WARRIORS = builder.comment("Most warriors an NPC city sends at once").defineInRange("warMaxWarriors", 10, 2, 30);
        WAR_MAX_VICTIMS = builder.comment("Most residents (not counting guards) the warriors kill per attack").defineInRange("warMaxVictims", 2, 0, 50);
        WAR_STOLEN_STACKS = builder.comment("Warehouse stacks the warriors take if nobody defends").defineInRange("warStolenStacks", 4, 0, 54);
        CARAVANS = builder.comment("Trade caravans between villages that have a deal").define("caravans", true);
        CARAVAN_AMBUSH = builder.comment("Chance (%) of bandits attacking a caravan on its way to a player's village").defineInRange("caravanAmbush", 25, 0, 100);
        SPEECH_IN_CHAT = builder.comment("Residents speak in bubbles over their heads; when on, their lines also go to chat").define("speechInChat", false);
        NPC_TEAM_MAX = builder.comment("With Cobblemon: how many Pokemon each resident can have (they start with 1 and catch the rest)")
            .defineInRange("npcTeamMax", 6, 1, 6);
        NPC_CAPTURES = builder.comment("With Cobblemon: residents battle and catch wild Pokemon nearby").define("npcCaptures", true);
        NPC_CAPTURE_MINUTES = builder.comment("Average game minutes between a resident's captures").defineInRange("npcCaptureMinutes", 12, 1, 1440);
        NPC_BATTLES = builder.comment("With Cobblemon: residents battle each other from time to time").define("npcBattles", true);
        NPC_BATTLE_MINUTES = builder.comment("Average game minutes between practice battles in a village").defineInRange("npcBattleMinutes", 6, 1, 1440);
        NPC_POKEMON_OUT = builder.comment("How many extra Pokemon (besides each resident's partner) can be out at the same time in a village")
            .defineInRange("npcPokemonOut", 16, 0, 60);
        SPEC = builder.build();
    }
}
