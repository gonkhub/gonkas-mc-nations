package com.gonk.omnifix;

import java.util.List;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * omnifix's own settings, in {@code config/omnifix-common.toml}.
 *
 * <p>Until 1.7.0 omnifix had no config: every patch was a plain bug fix with nothing to tune.
 * The Far From Home band curve (see {@link com.gonk.omnifix.support.FarFromHomeBands}) is the
 * first patch that is a balance decision rather than a fix, and balance is exactly what the pack
 * owner wants to be able to override without a rebuild. So the numbers live here, as defaults.
 */
public final class OmniFixConfig {
   public static final ModConfigSpec SPEC;

   public static final ModConfigSpec.BooleanValue FFH_BANDS_ENABLED;
   public static final ModConfigSpec.ConfigValue<List<? extends String>> FFH_LEVEL_CURVE;
   public static final ModConfigSpec.IntValue FFH_LEVEL_SPREAD;
   public static final ModConfigSpec.IntValue FFH_BOSS_MAX_LEVEL;
   public static final ModConfigSpec.ConfigValue<List<? extends String>> FFH_GEAR_BANDS;
   public static final ModConfigSpec.IntValue FFH_BENCHMARK_LEVEL;
   public static final ModConfigSpec.DoubleValue FFH_MIN_MULTIPLIER;
   public static final ModConfigSpec.BooleanValue FFH_REBASE_EXISTING;
   public static final ModConfigSpec.BooleanValue STARTER_NO_CHAMPIONS;
   public static final ModConfigSpec.BooleanValue THAUM_SCALING_ENABLED;
   public static final ModConfigSpec.ConfigValue<List<? extends String>> THAUM_HEALTH_CURVE;
   public static final ModConfigSpec.ConfigValue<List<? extends String>> THAUM_DAMAGE_CURVE;
   public static final ModConfigSpec.BooleanValue NO_DOUBLE_CHAMPIONS;
   public static final ModConfigSpec.IntValue IDLE_MINUTES;
   public static final ModConfigSpec.DoubleValue IDLE_RADIUS;
   public static final ModConfigSpec.IntValue IDLE_RANGE;
   public static final ModConfigSpec.DoubleValue IDLE_CHAMPION_MULTIPLIER;
   public static final ModConfigSpec.BooleanValue WINDMILL_ALTITUDE_ENABLED;
   public static final ModConfigSpec.IntValue WINDMILL_BONUS_START_Y;
   public static final ModConfigSpec.IntValue WINDMILL_BONUS_FULL_Y;
   public static final ModConfigSpec.DoubleValue WINDMILL_MAX_MULTIPLIER;
   public static final ModConfigSpec.BooleanValue FFH_MOD_ORES;
   public static final ModConfigSpec.BooleanValue FFH_NO_SILK_TOUCH_BONUS;
   public static final ModConfigSpec.BooleanValue FFH_TOOL_WEAR;
   public static final ModConfigSpec.BooleanValue ARENA_DISTANCE_ENABLED;
   public static final ModConfigSpec.ConfigValue<List<? extends String>> ARENA_MIN_DISTANCE;
   public static final ModConfigSpec.IntValue TICK_RATE_MAX;
   public static final ModConfigSpec.BooleanValue TICK_RATE_RESET_WHEN_EMPTY;

   static {
      final ModConfigSpec.Builder b = new ModConfigSpec.Builder();

      b.comment("Far From Home: replaces its monster level curve and monster gear with distance",
            "bands that follow the gear players realistically have at each distance from spawn.",
            "Distance is straight-line blocks from the world spawn point, as Far From Home measures",
            "it. Far From Home's own healthScalingPerLevel, damageScalingPerLevel and",
            "showVisualIndicators still apply; its chunksPerTier and gear settings no longer drive",
            "monsters (they still drive loot bags, ore scaling and boss encounters).")
            .push("farfromhome");

      FFH_BANDS_ENABLED = b
            .comment("Use the bands below. false hands monsters back to Far From Home's own linear",
                  "curve and its own gear table, unchanged.")
            .define("enabled", true);

      FFH_LEVEL_CURVE = b
            .comment("Monster base level by distance: \"blocks=level\" anchor points, in increasing",
                  "distance. Between two anchors the level rises in a straight line; past the last",
                  "one it keeps rising at the last segment's slope. The base level is rounded down.",
                  "Level benchmarkLevel (6) is a stock Minecraft monster. Defaults (1.12.0, #45): easier",
                  "than vanilla across the starter continent, vanilla at its coast (4.8k); the first",
                  "ring of continents (14-30k) only 8-11, about x1.2-1.5; a steady climb after that.",
                  "Before 1.12.0 the first ring was 11-17 on a curve that also counted from level 0,",
                  "and geared monsters there two-shot players through diamond.")
            .defineList("levelCurve",
                  List.of("0=1", "4800=6", "14000=8", "30000=11", "45000=14", "60000=18", "75000=23",
                        "90000=32", "120000=50", "200000=120"),
                  () -> "0=1",
                  o -> o instanceof String s && s.matches("\\s*\\d+\\s*=\\s*\\d+\\s*"));

      FFH_LEVEL_SPREAD = b
            .comment("Each monster gets base level + a random 0..spread on top. Far From Home's own",
                  "spread was its maxMonsterLevelPerTier (2).")
            .defineInRange("levelSpread", 2, 0, 50);

      FFH_BOSS_MAX_LEVEL = b
            .comment("Monsters in the c:bosses tag (every Cataclysm boss, the Wither) never go above",
                  "this level, and never get gear. A boss is a fixed fight players gear up for; at",
                  "the far-out levels its health would sit on the 1024 max-health cap and its",
                  "damage would one-shot anything. A boss is also never below benchmarkLevel, so it",
                  "is never weaker than stock. 0 leaves bosses unscaled.")
            .defineInRange("bossMaxLevel", 10, 0, 10000);

      FFH_GEAR_BANDS = b
            .comment("Monster gear by distance, one band per entry, in increasing distance:",
                  "\"fromBlocks,chance,leather,chain,gold,iron,diamond,netherite\".",
                  "chance is the chance a monster gets gear at all; it is interpolated between one",
                  "band and the next. The six numbers are relative weights for the material of",
                  "EACH piece, rolled per piece, so a geared monster usually wears a mixed set.",
                  "Only zombies, skeletons and piglins (and their variants) get armor, because",
                  "those are the monsters whose models show it; anything else would wear invisible",
                  "armor. A weapon is only given to a monster with an empty hand, so a skeleton",
                  "keeps its bow and a piglin its crossbow.")
            .defineList("gearBands",
                  List.of(
                        "0,0.05,100,0,0,0,0,0",
                        "4800,0.11,0,50,50,0,0,0",
                        "9600,0.13,0,40,30,30,0,0",
                        "14000,0.16,0,30,10,60,0,0",
                        "30000,0.22,0,15,5,78,2,0",
                        "40000,0.26,0,5,0,85,10,0",
                        "50000,0.30,0,0,0,70,30,0",
                        "60000,0.36,0,0,0,35,60,5",
                        "75000,0.45,0,0,0,10,65,25",
                        "90000,0.60,0,0,0,0,40,60",
                        "120000,0.75,0,0,0,0,0,100"),
                  () -> "0,0.05,100,0,0,0,0,0",
                  o -> o instanceof String s && s.split(",").length == 8);

      FFH_BENCHMARK_LEVEL = b
            .comment("The level at which a monster has exactly its stock Minecraft health and damage.",
                  "Each level away from it changes health by Far From Home's healthScalingPerLevel",
                  "and damage by its damageScalingPerLevel (0.1 and 0.08 in this pack), so with the",
                  "defaults level 1 has half the health and 60% of the damage, level 11 x1.5 / x1.4.",
                  "Far From Home itself counted from level 0, so its level 6 was already x1.6 health.")
            .defineInRange("benchmarkLevel", 6, 0, 1000);

      FFH_MIN_MULTIPLIER = b
            .comment("Health and damage are never scaled below this fraction of stock.")
            .defineInRange("minMultiplier", 0.5, 0.05, 1.0);

      FFH_REBASE_EXISTING = b
            .comment("Monsters already in the world (they do not despawn: outpost pillagers, champions,",
                  "anything name-tagged) were scaled by the old rules - and those saved before omnifix",
                  "1.7.0 were re-scaled on every chunk load, some to 5x their health. With this on,",
                  "each one is scaled again from its stock stats by the current curve and benchmark,",
                  "once, the next time it loads. Each change is logged.")
            .define("rebaseExisting", true);

      b.pop();

      // 1.12.0 (gonkhub/gonkas-mc-nations#45): champions near spawn.
      b.comment("Champions. Two mods make champion monsters and neither looks at distance from spawn:",
            "Thaumaturge champions get a flat +100 max health and triple attack damage anywhere,",
            "and Mob Champions multiplies a monster's health by its rank. The two stacked on one",
            "zombie gave a ~300 hp monster 500 blocks from spawn. Distance is straight-line",
            "blocks from the world spawn point, as for the Far From Home bands above.")
            .push("champions");

      STARTER_NO_CHAMPIONS = b
            .comment("No Thaumaturge or Mob Champions champions on the starter continent (atlas plate",
                  "0,0 and its waters; without atlas, within 4800 blocks of spawn). Neither mod rolls",
                  "there, and a champion already there loses its champion bonuses when it next loads.")
            .define("starterContinentNoChampions", true);

      THAUM_SCALING_ENABLED = b
            .comment("Scale Thaumaturge champion bonuses by distance with the two curves below.",
                  "false gives Thaumaturge's own +100 health and x3 damage everywhere.")
            .define("scaleThaumaturgeChampions", true);

      THAUM_HEALTH_CURVE = b
            .comment("Thaumaturge champion max health bonus (flat hit points, added before any",
                  "multiplier) by distance: \"blocks=bonus\" anchor points, a straight line between",
                  "them, flat past the last. Thaumaturge's own bonus is 100. A monster keeps the",
                  "bonus it was first given, so walking does not change it.")
            .defineList("thaumaturgeHealthBonus",
                  List.of("0=20", "14000=30", "30000=50", "60000=100"),
                  () -> "0=20",
                  o -> o instanceof String s && s.matches("\\s*\\d+\\s*=\\s*[\\d.]+\\s*"));

      THAUM_DAMAGE_CURVE = b
            .comment("Thaumaturge champion attack damage bonus by distance, as a multiplier added on",
                  "top: 0.5 means x1.5 damage, Thaumaturge's own 2.0 means x3. Same format as",
                  "above. Also scales the extra damage of Thaumaturge's 'warrior' champion type in",
                  "the same proportion.")
            .defineList("thaumaturgeDamageBonus",
                  List.of("0=0.5", "14000=0.75", "30000=1.5", "60000=2.0"),
                  () -> "0=0.5",
                  o -> o instanceof String s && s.matches("\\s*\\d+\\s*=\\s*[\\d.]+\\s*"));

      NO_DOUBLE_CHAMPIONS = b
            .comment("A monster is a Thaumaturge champion or a Mob Champions champion, never both.",
                  "Whichever rolls first wins; the other one is skipped for that monster.")
            .define("noDoubleChampions", true);

      // 1.13.0 (gonkhub/gonkas-mc-nations#50): AFK farms. See IdlePlayers and Champions.
      IDLE_MINUTES = b
            .comment("Champions near idle players. A monster that spawns with its nearest player",
                  "(within idleRange blocks) having stayed within idleRadius blocks of one spot for",
                  "idleMinutes or longer becomes a champion of either mod only idleChampionMultiplier",
                  "as often. Aimed at AFK mob farms. Turning, swinging and eating do not reset the",
                  "clock; walking out of the radius does. 0 turns this off.")
            .defineInRange("idleMinutes", 3, 0, 120);

      IDLE_RADIUS = b
            .comment("How far (blocks) a player may wander and still count as idle.")
            .defineInRange("idleRadius", 4.0, 0.5, 64.0);

      IDLE_RANGE = b
            .comment("Only a player within this many blocks of the new monster is asked. 128 is the",
                  "farthest any player can be from a naturally spawning monster.")
            .defineInRange("idleRange", 128, 8, 256);

      IDLE_CHAMPION_MULTIPLIER = b
            .comment("Champion chance multiplier next to an idle player: 0.1 is a tenth, 0 is none,",
                  "1 changes nothing.")
            .defineInRange("idleChampionMultiplier", 0.1, 0.0, 1.0);

      b.pop();

      // 1.10.0 (#34): not a fix, a balance tweak. See WindmillAltitudeBonusMixin.
      b.comment("Create windmills turn faster the higher their Windmill Bearing sits.",
            "Create's own speed (1 RPM per windmillSailsPerRPM sail blocks, 1..16 RPM) is",
            "multiplied by a factor that rises in a straight line from 1.0 at startY to",
            "maxMultiplier at fullY, and stays at maxMultiplier above that. Stress capacity",
            "follows speed, as it always does for a Create generator, so a high windmill also",
            "supplies more SU. Read on the server; takes effect when a windmill is (re)assembled.")
            .push("windmillAltitude");

      WINDMILL_ALTITUDE_ENABLED = b
            .comment("false gives windmills Create's own speed at every height, unchanged.")
            .define("enabled", true);

      WINDMILL_BONUS_START_Y = b
            .comment("Bearing Y at and below which there is no bonus. Default is sea level.")
            .defineInRange("startY", 63, -64, 320);

      WINDMILL_BONUS_FULL_Y = b
            .comment("Bearing Y at which the full bonus is reached. Default is the build height.")
            .defineInRange("fullY", 320, -64, 2048);

      WINDMILL_MAX_MULTIPLIER = b
            .comment("Speed multiplier at fullY. 2.0 means a 16 RPM windmill turns at 32 RPM at the",
                  "top of the world (and 24 RPM about halfway up, around Y 190).")
            .defineInRange("maxMultiplier", 2.0, 1.0, 16.0);

      b.pop();

      // 1.14.0 (#51): see FarFromHomeOresMixin.
      b.comment("Far From Home's distance ore bonus (more drops and XP the further from spawn).",
            "Far From Home only gives it to the vanilla ores on its own hard-coded list.")
            .push("farfromhomeOres");

      FFH_MOD_ORES = b
            .comment("Also give the bonus to every block in the c:ores tag (Create zinc and every other",
                  "mod's ores) and in omnifix:far_from_home_extra_ores, at the same tier and rates as",
                  "vanilla ores, with the ore's own XP scaled. Blocks in",
                  "omnifix:far_from_home_excluded_ores never get it, vanilla ones included. false",
                  "gives Far From Home's own vanilla-only list.")
            .define("modOres", true);

      FFH_NO_SILK_TOUCH_BONUS = b
            .comment("No bonus when the tool has Silk Touch. Far From Home multiplied the ore block",
                  "itself, and the copies could be placed and mined again for another multiplier.")
            .define("noSilkTouchBonus", true);

      FFH_TOOL_WEAR = b
            .comment("Wear the tool, count the block as mined and use hunger on a bonus ore, as on any",
                  "other block. Far From Home cancels the break to drop its own loot, which skipped all three.")
            .define("toolWear", true);

      b.pop();

      // 1.17.0 (gonkhub/gonkas-mc-nations#117): see CataclysmArenaDistanceMixin.
      b.comment("Cataclysm's boss arenas only generate far from the middle of the world, so the",
            "hardest fights in the pack are a journey and not a short walk from spawn. Land that",
            "is already generated never changes: an arena somebody has found stays where it is.")
            .push("arenas");

      ARENA_DISTANCE_ENABLED = b
            .comment("Use the distances below. false leaves every arena to Cataclysm's own placement.")
            .define("enabled", true);

      ARENA_MIN_DISTANCE = b
            .comment("\"structure set=blocks\": that Cataclysm structure set does not generate nearer",
                  "x=0, z=0 of its own dimension than this many blocks. 30000 is where the first",
                  "frontier tier starts. The two Nether arenas are at an eighth of that, which is the",
                  "same line seen from the Nether. A set not listed generates anywhere, as do",
                  "Cataclysm's small ruins and the End's citadel. Read when a world loads: restart",
                  "to change it.")
            .defineList("minDistance",
                  List.of("cataclysm:acropolis=30000", "cataclysm:ancient_factory=30000",
                        "cataclysm:cursed_pyramid=30000", "cataclysm:frosted_prison=30000",
                        "cataclysm:sunken_city=30000", "cataclysm:burning_arena=3750",
                        "cataclysm:soul_black_smith=3750"),
                  () -> "cataclysm:cursed_pyramid=30000",
                  o -> o instanceof String s && s.matches("\\s*[a-z0-9_.-]+:[a-z0-9_./-]+\\s*=\\s*\\d+\\s*"));

      b.pop();

      // 1.18.0 (gonkhub/gonkas-mc-nations#143): see TickRateGuard.
      b.comment("The /tick command on a dedicated server. A rate the server cannot reach leaves it",
            "forever behind its own clock: the watchdog stops it after max-tick-time, or it runs",
            "flat out with nobody able to log in while the world clock races ahead.")
            .push("tickRate");

      TICK_RATE_MAX = b
            .comment("The highest rate /tick rate accepts. 20 is normal speed. /tick sprint is not",
                  "limited: it is the safe way to run fast. 0 leaves the command alone.")
            .defineInRange("max", 100, 0, 10000);

      TICK_RATE_RESET_WHEN_EMPTY = b
            .comment("When nobody is online, put a raised rate back to 20 and end a sprint.")
            .define("resetWhenEmpty", true);

      b.pop();
      SPEC = b.build();
   }

   private OmniFixConfig() {
   }
}
