package com.gonk.atlas;

import java.util.List;

import net.neoforged.neoforge.common.ModConfigSpec;

// config/atlas-common.toml. COMMON rather than SERVER so it lives in the pack's config folder
// (tracked in git, identical on every install) instead of inside each world's serverconfig.
//
// Changing anything under [world], [ores], [stone], [plants] or [trees] only affects chunks
// generated afterwards; changing plateSpacing or landChance on an existing world moves every
// continent, the starter continent included, and must never be done to a live world.
public final class AtlasConfig {
    public static final ModConfigSpec SPEC;

    public static final ModConfigSpec.IntValue PLATE_SPACING;
    public static final ModConfigSpec.DoubleValue LAND_CHANCE;
    public static final ModConfigSpec.IntValue SEA_LAYOUT;
    public static final ModConfigSpec.BooleanValue DISABLE_ORE_VEINS;
    public static final ModConfigSpec.BooleanValue LOCK_BIOME_LAYOUT;
    public static final ModConfigSpec.BooleanValue SEA_DEPTH;

    public static final ModConfigSpec.BooleanValue PLANTS_ENABLED;
    public static final ModConfigSpec.ConfigValue<List<? extends String>> PLANTS;
    public static final ModConfigSpec.IntValue PLANTS_MIN;
    public static final ModConfigSpec.IntValue PLANTS_MAX;
    public static final ModConfigSpec.DoubleValue PLANT_ABUNDANT_CHANCE;
    public static final ModConfigSpec.IntValue PLANT_ABUNDANT_MULTIPLIER;
    public static final ModConfigSpec.BooleanValue PLANTS_SUPPLY;

    public static final ModConfigSpec.BooleanValue TREES_ENABLED;
    public static final ModConfigSpec.ConfigValue<List<? extends String>> TREES_UNIVERSAL;
    public static final ModConfigSpec.ConfigValue<List<? extends String>> TREES;
    public static final ModConfigSpec.IntValue TREES_MIN;
    public static final ModConfigSpec.IntValue TREES_MAX;

    public static final ModConfigSpec.ConfigValue<List<? extends String>> ORE_DEFINITIONS;
    public static final ModConfigSpec.ConfigValue<List<? extends String>> TIER1;
    public static final ModConfigSpec.ConfigValue<List<? extends String>> TIER2;
    public static final ModConfigSpec.ConfigValue<List<? extends String>> EXTRA;
    public static final ModConfigSpec.IntValue EXTRA_MIN;
    public static final ModConfigSpec.IntValue EXTRA_MAX;
    public static final ModConfigSpec.IntValue ORE_ROLLED_MULTIPLIER;
    public static final ModConfigSpec.DoubleValue ORE_ABUNDANT_CHANCE;
    public static final ModConfigSpec.IntValue ORE_ABUNDANT_MULTIPLIER;
    public static final ModConfigSpec.DoubleValue ORE_ABSENT_CHANCE;

    public static final ModConfigSpec.BooleanValue STONE_ENABLED;
    public static final ModConfigSpec.ConfigValue<List<? extends String>> STONES;

    public static final ModConfigSpec.ConfigValue<List<? extends String>> MONSTERS;
    public static final ModConfigSpec.ConfigValue<List<? extends String>> CREATURES;
    public static final ModConfigSpec.IntValue MONSTERS_MIN;
    public static final ModConfigSpec.IntValue MONSTERS_MAX;
    public static final ModConfigSpec.IntValue CREATURES_MIN;
    public static final ModConfigSpec.IntValue CREATURES_MAX;
    public static final ModConfigSpec.DoubleValue MOB_ABUNDANT_CHANCE;
    public static final ModConfigSpec.IntValue MOB_ABUNDANT_MULTIPLIER;
    public static final ModConfigSpec.DoubleValue MONSTER_CAP_SCALE;
    public static final ModConfigSpec.BooleanValue CURRENTS;
    public static final ModConfigSpec.DoubleValue CURRENT_SPEED;
    public static final ModConfigSpec.DoubleValue BOTTLE_CHANCE_NEAR;
    public static final ModConfigSpec.DoubleValue BOTTLE_CHANCE_FAR;
    public static final ModConfigSpec.IntValue BOTTLE_FAR_DISTANCE;
    public static final ModConfigSpec.IntValue BOTTLE_AWAY_MIN;
    public static final ModConfigSpec.IntValue BOTTLE_AWAY_MAX;
    public static final ModConfigSpec.BooleanValue REACH;
    public static final ModConfigSpec.IntValue REACH_STEP;
    public static final ModConfigSpec.IntValue REACH_MINIMUM;
    public static final ModConfigSpec.BooleanValue NAME_FILTER;
    public static final ModConfigSpec.ConfigValue<List<? extends String>> NAME_BLOCKED;
    public static final ModConfigSpec.BooleanValue REGION_TITLES;
    public static final ModConfigSpec.IntValue REGION_TITLE_COOLDOWN;

    static {
        final ModConfigSpec.Builder b = new ModConfigSpec.Builder();

        b.push("world");
        PLATE_SPACING = b.comment(
                "The world's scale. The starter continent (around 0,0) is laid out exactly as in",
                "atlas 1.2 with this spacing; every other continent is placed on cells 0.4 of it",
                "across, varying from islets to continents larger than the starter one.",
                "NEVER change on an existing world.")
                .defineInRange("plateSpacing", 14000, 3000, 60000);
        LAND_CHANCE = b.comment(
                "Kept for the starter continent: its coastline was shaped by which of its atlas",
                "1.2 neighbours existed, and this decides that. It no longer sets how much of the",
                "rest of the world is land. NEVER change on an existing world.")
                .defineInRange("landChance", 0.72, 0.1, 1.0);
        SEA_LAYOUT = b.comment(
                "How the sea is divided into sea regions. 1: even cells, as every world before atlas",
                "1.21 has. 2: irregular seas (wide basins, small seas, long channels) with island",
                "chains. NEVER change on a world whose seas have been explored, unless its oceans are",
                "being regenerated at the same time.")
                .defineInRange("seaLayout", 1, 1, 2);
        DISABLE_ORE_VEINS = b.comment(
                "Turn off vanilla's large copper and iron veins (the noise-driven ones, not the",
                "ore features). They ignore regions entirely, so with them on every region has",
                "copper and iron underground.")
                .define("disableOreVeins", true);
        LOCK_BIOME_LAYOUT = b.comment(
                "Give each region ONE TerraBlender layout (vanilla, Biomes O' Plenty, ...) instead",
                "of letting TerraBlender's own patchwork switch between them every few hundred",
                "blocks. The region's climate is already pinned, so with this on a region draws",
                "its biomes from one family. Picked by the layouts' TerraBlender weights. Only",
                "chunks generated afterwards change; on an existing world the old/new border shows",
                "as a biome seam, and region names (which come from the main biome) can change.")
                .define("lockBiomeLayout", true);
        SEA_DEPTH = b.comment(
                "Cut the floor of seas nobody has reached deeper the farther they are from land,",
                "with rare trenches (#59). Seas with chunks the first time this runs keep their",
                "floor for good (data/atlas_depth.dat). Only chunks generated afterwards change.",
                "Once a world has used this, never turn it off and never lose atlas_depth.dat: seas",
                "explored meanwhile would be recorded as shallow beside their deep chunks (walls).")
                .define("seaDepth", true);
        b.pop();

        b.push("ores");
        ORE_DEFINITIONS = b.comment(
                "One ore per entry: name=icon item=placed feature,placed feature,...",
                "The placed features are the ones the region roll switches on, off, or multiplies.",
                "Ores not listed here generate as normal everywhere.")
                .defineListAllowEmpty("definitions", List.of(
                        "coal=minecraft:coal=minecraft:ore_coal_upper,minecraft:ore_coal_lower",
                        "copper=minecraft:raw_copper=minecraft:ore_copper,minecraft:ore_copper_large",
                        "iron=minecraft:raw_iron=minecraft:ore_iron_upper,minecraft:ore_iron_middle,minecraft:ore_iron_small",
                        "gold=minecraft:raw_gold=minecraft:ore_gold,minecraft:ore_gold_lower,minecraft:ore_gold_extra",
                        "lapis=minecraft:lapis_lazuli=minecraft:ore_lapis,minecraft:ore_lapis_buried",
                        "redstone=minecraft:redstone=minecraft:ore_redstone,minecraft:ore_redstone_lower",
                        "diamond=minecraft:diamond=minecraft:ore_diamond,minecraft:ore_diamond_medium,minecraft:ore_diamond_large,minecraft:ore_diamond_buried",
                        "emerald=minecraft:emerald=atlas:ore_emerald",
                        "zinc=create:raw_zinc=create:zinc_ore",
                        "lead=tfmg:raw_lead=tfmg:lead_ore",
                        "nickel=tfmg:raw_nickel=tfmg:nickel_ore",
                        "lithium=tfmg:raw_lithium=tfmg:lithium_ore",
                        "bort=silentgear:bort=silentgear:bort_ore",
                        "cinnabar=thaumaturge:raw_cinnabar=thaumaturge:ore_cinnabar",
                        "amber=thaumaturge:amber=thaumaturge:ore_amber",
                        "arcane_quartz=thaumaturge:ore_quartz=thaumaturge:ore_quartz"),
                        () -> "", o -> o instanceof String s && s.split("=").length == 3);
        TIER1 = b.comment("Tier 1 ores. A region takes 0 to 2 of these.")
                .defineListAllowEmpty("tier1", List.of("coal", "copper", "iron", "gold"),
                        () -> "", o -> o instanceof String);
        TIER2 = b.comment("Tier 2 ores. A region takes 0 to 2 of these.")
                .defineListAllowEmpty("tier2", List.of("lapis", "redstone", "diamond", "emerald"),
                        () -> "", o -> o instanceof String);
        EXTRA = b.comment(
                "Modded ores. Rolled separately from the two tiers above, on a random stream of",
                "its own, so adding or removing one never changes a region's vanilla ore or mob",
                "roll. A region takes extraMin to extraMax of these.")
                .defineListAllowEmpty("extra", List.of("zinc", "lead", "nickel", "lithium", "bort",
                        "cinnabar", "amber", "arcane_quartz"), () -> "", o -> o instanceof String);
        EXTRA_MIN = b.defineInRange("extraMin", 1, 0, 10);
        EXTRA_MAX = b.defineInRange("extraMax", 2, 0, 10);
        ORE_ROLLED_MULTIPLIER = b.comment(
                "How many times over an ore a region rolled generates. Above 1 because a region",
                "only has a few ores, and at vanilla rates its caves look empty.")
                .defineInRange("rolledMultiplier", 2, 1, 10);
        ORE_ABUNDANT_CHANCE = b.comment("Chance each rolled ore comes up abundant.")
                .defineInRange("abundantChance", 0.15, 0.0, 1.0);
        ORE_ABUNDANT_MULTIPLIER = b.comment("How many times over an abundant ore generates.")
                .defineInRange("abundantMultiplier", 5, 1, 10);
        ORE_ABSENT_CHANCE = b.comment(
                "Chance that an ore a region did NOT roll still places on a given chunk. 0 means",
                "it is simply not there. Iron stays obtainable everywhere through Create washing",
                "and the Minecolonies sifter.")
                .defineInRange("absentChance", 0.0, 0.0, 1.0);
        b.pop();

        b.push("stone");
        STONE_ENABLED = b.comment(
                "Each region replaces the overworld's plain stone with one stone type it rolls.",
                "Only affects chunks generated afterwards. Deepslate is left alone.")
                .define("enabled", true);
        STONES = b.comment(
                "Stone pool: block,weight[,tag...]. Tags as for mobs: hot, cold, temperate, dry,",
                "wet. Blocks that do not exist (mod not installed) are skipped. minecraft:stone",
                "is a valid entry and means the region keeps plain stone.")
                .defineListAllowEmpty("pool", List.of(
                        "minecraft:stone,2",
                        "minecraft:granite,3",
                        "minecraft:diorite,3",
                        "minecraft:andesite,3",
                        "minecraft:tuff,2",
                        "minecraft:calcite,1",
                        "create:limestone,2",
                        "create:scoria,1,hot",
                        "create:scorchia,1,hot,dry",
                        "create:asurine,1",
                        "create:crimsite,1",
                        "create:ochrum,1,dry",
                        "create:veridium,1,wet",
                        "quark:jasper,2,hot",
                        "quark:shale,2",
                        "quark:limestone,2",
                        "quark:permafrost,2,cold"),
                        () -> "", o -> o instanceof String);
        b.pop();

        b.push("plants");
        PLANTS_ENABLED = b.comment(
                "Each region rolls which wild plants grow in it. A plant the region did not roll",
                "does not generate there at all; one it did roll generates even where the",
                "region's biomes would not normally carry it (see supply). Seeds and crops from",
                "anywhere else - grass, loot, mob drops, trades - are untouched, and anything",
                "planted by a player grows anywhere. Only affects chunks generated afterwards.")
                .define("enabled", true);
        PLANTS = b.comment(
                "One plant per entry: name=icon item=placed feature,placed feature,...[=tag,tag]",
                "Tags limit which regions can roll it, as for mobs: hot, cold, temperate, dry,",
                "wet, nothot, notcold (all must hold). Entries whose features are all missing",
                "(mod not installed) are skipped. Plants not listed here generate as normal.",
                "Sugar cane is deliberately not listed: paper and books stay available everywhere.")
                .defineListAllowEmpty("pool", List.of(
                        "onion=farmersdelight:onion=farmersdelight:patch_wild_onions",
                        "cabbage=farmersdelight:cabbage=farmersdelight:patch_wild_cabbages",
                        "tomato=farmersdelight:tomato=farmersdelight:patch_wild_tomatoes=notcold",
                        "carrot=minecraft:carrot=farmersdelight:patch_wild_carrots",
                        "potato=minecraft:potato=farmersdelight:patch_wild_potatoes",
                        "beetroot=minecraft:beetroot=farmersdelight:patch_wild_beetroots",
                        "rice=farmersdelight:rice_panicle=farmersdelight:patch_wild_rice=wet",
                        "pumpkin=minecraft:pumpkin=minecraft:patch_pumpkin",
                        "melon=minecraft:melon_slice=minecraft:patch_melon,minecraft:patch_melon_sparse=notcold",
                        "sweet_berries=minecraft:sweet_berries=minecraft:patch_berry_common,minecraft:patch_berry_rare=nothot",
                        "bamboo=minecraft:bamboo=minecraft:bamboo,minecraft:bamboo_light=notcold,wet",
                        "flax=supplementaries:flax=supplementaries:wild_flax",
                        "silent_flax=silentgear:flax_fiber=silentgear:wild_flax",
                        "fluffy=silentgear:fluffy_puff=silentgear:wild_fluffy",
                        "sichuan_pepper=kaleidoscope_grilling:sichuan_pepper=kaleidoscope_grilling:pepper_tree"),
                        () -> "", o -> o instanceof String s && (s.split("=").length == 3 || s.split("=").length == 4));
        PLANTS_MIN = b.defineInRange("plantsMin", 3, 0, 20);
        PLANTS_MAX = b.defineInRange("plantsMax", 5, 0, 20);
        PLANT_ABUNDANT_CHANCE = b.comment("Chance each rolled plant comes up abundant.")
                .defineInRange("abundantChance", 0.15, 0.0, 1.0);
        PLANT_ABUNDANT_MULTIPLIER = b.comment("How many times over an abundant plant generates.")
                .defineInRange("abundantMultiplier", 3, 1, 10);
        PLANTS_SUPPLY = b.comment(
                "Place a rolled plant in chunks whose biome would not carry it (wild cabbages are",
                "beach-only, wild rice wet-only, wild onions mid-temperature only), at the plant's",
                "own rate. Without this a region can roll a plant that never appears in it. The",
                "plant's own ground checks still apply: wild cabbages need sand and wild rice",
                "needs shallow water, so those turn up on the region's beaches and riverbanks.")
                .define("supply", true);
        b.pop();

        b.push("trees");
        TREES_ENABLED = b.comment(
                "Each region rolls which tree types grow in it. A tree the region did not roll is",
                "swapped, where worldgen would have placed it, for one the region did roll or a",
                "universal one, so forests keep their density. Bush-sized trees of a type the",
                "region lacks are dropped instead. Saplings planted by players grow anywhere.",
                "Only affects chunks generated afterwards.")
                .define("enabled", true);
        TREES_UNIVERSAL = b.comment(
                "Tree types every region has, in the same format as the pool (weight and tags are",
                "ignored). Keeps basic wood - and the saplings Tree Physics and the Minecolonies",
                "lumberjack depend on - obtainable everywhere.")
                .defineListAllowEmpty("universal", List.of("oak=minecraft:oak_log=minecraft:oak=1"),
                        () -> "", o -> o instanceof String s && s.split("=").length >= 3);
        TREES = b.comment(
                "Tree pool: name=trunk block,trunk block,...=configured feature=weight[=tag,tag].",
                "A tree is recognised by its trunk block, so every vanilla and modded variant of",
                "a type is covered at once. The configured feature is what is grown in its place",
                "elsewhere in the region. Tags as for plants. Trees whose trunk is in neither",
                "list (Thaumaturge greatwood and silverwood, mushrooms) are left alone.")
                .defineListAllowEmpty("pool", List.of(
                        "spruce=minecraft:spruce_log=minecraft:spruce=6=nothot",
                        "birch=minecraft:birch_log=minecraft:birch=6=nothot",
                        "dark_oak=minecraft:dark_oak_log=minecraft:dark_oak=3=temperate",
                        "jungle=minecraft:jungle_log=minecraft:jungle_tree=4=hot,wet",
                        "acacia=minecraft:acacia_log=minecraft:acacia=5=hot",
                        "cherry=minecraft:cherry_log=minecraft:cherry=2=temperate",
                        "mangrove=minecraft:mangrove_log=minecraft:mangrove=2=notcold,wet",
                        "fir=biomesoplenty:fir_log=biomesoplenty:fir_tree=5=nothot",
                        "pine=biomesoplenty:pine_log=biomesoplenty:pine_tree=4=nothot",
                        "maple=biomesoplenty:maple_log=biomesoplenty:red_maple_tree=4=nothot",
                        "redwood=biomesoplenty:redwood_log,biomesoplenty:redwood_wood=biomesoplenty:redwood_tree=2=temperate",
                        "mahogany=biomesoplenty:mahogany_log=biomesoplenty:mahogany_tree=3=notcold,wet",
                        "jacaranda=biomesoplenty:jacaranda_log=biomesoplenty:jacaranda_tree=3=notcold",
                        "palm=biomesoplenty:palm_log=biomesoplenty:palm_tree=3=hot",
                        "willow=biomesoplenty:willow_log=biomesoplenty:willow_tree=3=wet",
                        "dead=biomesoplenty:dead_log=biomesoplenty:dying_tree=2",
                        "magic=biomesoplenty:magic_log=biomesoplenty:magic_tree=1",
                        "umbran=biomesoplenty:umbran_log=biomesoplenty:umbran_tree=1"),
                        () -> "", o -> o instanceof String s && s.split("=").length >= 4);
        TREES_MIN = b.comment("How many pool trees a region rolls, on top of the universal ones.")
                .defineInRange("treesMin", 2, 0, 20);
        TREES_MAX = b.defineInRange("treesMax", 3, 0, 20);
        b.pop();

        b.push("mobs");
        MONSTERS = b.comment(
                "Monster pool: entity,weight,minGroup,maxGroup[,tag...]. Tags limit where a mob",
                "can be rolled: hot, cold, temperate, dry, wet. A region rolls a handful of these;",
                "the rest do not spawn naturally there. Monsters not in this list (modded ones)",
                "are left alone.")
                .defineListAllowEmpty("monsters", List.of(
                        "minecraft:zombie,95,4,4",
                        "minecraft:skeleton,100,4,4",
                        "minecraft:creeper,100,4,4",
                        "minecraft:spider,100,4,4",
                        "minecraft:enderman,10,1,4",
                        "minecraft:witch,5,1,1",
                        "minecraft:slime,100,4,4",
                        "minecraft:husk,80,4,4,hot",
                        "minecraft:stray,80,4,4,cold",
                        "minecraft:bogged,50,4,4,wet"),
                        () -> "", o -> o instanceof String);
        CREATURES = b.comment("Animal pool, same format as monsters.")
                .defineListAllowEmpty("creatures", List.of(
                        "minecraft:cow,8,4,4",
                        "minecraft:pig,10,4,4",
                        "minecraft:sheep,12,4,4",
                        "minecraft:chicken,10,4,4",
                        "minecraft:rabbit,4,2,3",
                        "minecraft:horse,5,2,6,temperate",
                        "minecraft:donkey,1,1,3",
                        "minecraft:llama,5,4,6",
                        "minecraft:goat,5,1,3,cold",
                        "minecraft:fox,8,2,4",
                        "minecraft:wolf,8,4,4",
                        "minecraft:polar_bear,1,1,2,cold",
                        "minecraft:armadillo,10,1,2,hot",
                        "minecraft:camel,1,1,1,hot,dry",
                        "minecraft:frog,10,2,5,wet",
                        "minecraft:parrot,40,1,2,hot,wet",
                        "minecraft:ocelot,2,1,3,hot,wet",
                        "minecraft:panda,1,1,2,wet"),
                        () -> "", o -> o instanceof String);
        MONSTERS_MIN = b.defineInRange("monstersMin", 3, 1, 20);
        MONSTERS_MAX = b.defineInRange("monstersMax", 5, 1, 20);
        CREATURES_MIN = b.defineInRange("creaturesMin", 3, 1, 20);
        CREATURES_MAX = b.defineInRange("creaturesMax", 4, 1, 20);
        MOB_ABUNDANT_CHANCE = b.comment("Chance each rolled mob comes up abundant.")
                .defineInRange("abundantChance", 0.12, 0.0, 1.0);
        MOB_ABUNDANT_MULTIPLIER = b.comment("Spawn weight multiplier for an abundant mob.")
                .defineInRange("abundantMultiplier", 4, 1, 20);
        MONSTER_CAP_SCALE = b.comment(
                "Scales the overworld's natural monster cap everywhere, on top of a region's own",
                "spawn rate. 1 = vanilla. By day the whole cap fills the caves around a miner, so",
                "this is how many monsters a cave holds at once. Mob farms scale with it too.")
                .defineInRange("monsterCapScale", 0.5, 0.05, 1.0);
        b.pop();

        b.push("currents");
        CURRENTS = b.comment(
                "Ocean currents: bands of moving water that circle the open oceans and run along",
                "coasts, keeping clear of land, islands and ice. They push ships and boats, drift",
                "foam on the water and are drawn on the world map. Nothing in the world changes.")
                .define("enabled", true);
        CURRENT_SPEED = b.comment("Blocks a second in the middle of a current.")
                .defineInRange("speed", 3.0, 0.5, 10.0);
        b.pop();

        b.push("bottles");
        BOTTLE_CHANCE_NEAR = b.comment(
                "Message in a bottle: the chance that one fishing-rod or trawl-net catch is also a",
                "sealed bottle, at the world's centre. 0.0033 is about one catch in 300.")
                .defineInRange("chanceNear", 0.0033, 0.0, 1.0);
        BOTTLE_CHANCE_FAR = b.comment("The same chance at farDistance blocks from the centre and beyond;",
                "straight between the two in between.")
                .defineInRange("chanceFar", 0.02, 0.0, 1.0);
        BOTTLE_FAR_DISTANCE = b.defineInRange("farDistance", 100000, 1000, 1000000);
        BOTTLE_AWAY_MIN = b.comment(
                "How much farther from the centre than where it was opened a bottle's cache lies.")
                .defineInRange("cacheFartherMin", 1000, 100, 20000);
        BOTTLE_AWAY_MAX = b.defineInRange("cacheFartherMax", 3000, 100, 20000);
        b.pop();

        b.push("reach");
        REACH = b.comment(
                "Farthest reach: the world keeps each player's farthest point from the middle of the",
                "overworld (the Nether does not count), shows the ten farthest on the web map and in",
                "/atlas reach, and says in chat when someone sets a new record for the server or is",
                "the first across 30,000, 60,000 or 100,000 blocks.")
                .define("enabled", true);
        REACH_STEP = b.comment("How far past the last record said in chat a player must go for a new one to be said.")
                .defineInRange("recordStep", 1000, 100, 100000);
        REACH_MINIMUM = b.comment("No record is said in chat below this many blocks out.")
                .defineInRange("recordMinimum", 5000, 0, 1000000);
        b.pop();

        b.push("names");
        NAME_FILTER = b.comment(
                "Refuse slurs and the like in the names players give places. The words are in the jar;",
                "operators renaming with /atlas rename are not checked.")
                .define("filter", true);
        NAME_BLOCKED = b.comment(
                "More words to refuse, in plain letters. word or =word is refused as a whole word (and its",
                "plural), *word anywhere inside one. Capitals, accents, digits for letters, dots and",
                "spelling it out with spaces make no difference.")
                .defineListAllowEmpty("blockedWords", List.of(), () -> "", o -> o instanceof String);
        b.pop();

        // Experimental features, each off-switchable here and kept in the proto package.
        b.push("prototypes");
        REGION_TITLES = b.comment(
                "PROTOTYPE. Crossing into a region puts its name up as a title, with the continent and",
                "preset under it. Not again for the same region within regionTitleCooldown seconds.")
                .define("regionTitles", false);
        REGION_TITLE_COOLDOWN = b.defineInRange("regionTitleCooldown", 600, 0, 86400);
        b.pop();

        SPEC = b.build();
    }

    private AtlasConfig() {
    }
}
