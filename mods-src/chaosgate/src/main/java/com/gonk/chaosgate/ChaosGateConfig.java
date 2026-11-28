package com.gonk.chaosgate;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Server config. Every accessor falls back to its default until the spec is loaded, because the
 * mixins can be reached during world load before config attaches.
 */
public final class ChaosGateConfig {
   private static final int DEF_RAMP = 25000;
   private static final int DEF_RARE_BUFF_GATE = 50000;
   private static final double DEF_TUNED_HEALTH = 100.0D;
   private static final int DEF_TUNED_GATE = 50000;
   private static final int DEF_RARE_RANK_GATE = 5000;
   private static final int DEF_EPIC_RANK_GATE = 20000;
   private static final int DEF_LEGENDARY_RANK_GATE = 50000;

   private static final ModConfigSpec.IntValue RAMP_WIDTH;
   private static final ModConfigSpec.BooleanValue GATE_RARE_BUFFS;
   private static final ModConfigSpec.IntValue RARE_BUFF_GATE;
   private static final ModConfigSpec.BooleanValue PROTECT_TUNED_MOBS;
   private static final ModConfigSpec.DoubleValue TUNED_BASE_HEALTH;
   private static final ModConfigSpec.IntValue TUNED_MOB_GATE;
   private static final ModConfigSpec.BooleanValue CAP_CHAMPION_RANK;
   private static final ModConfigSpec.IntValue RARE_RANK_GATE;
   private static final ModConfigSpec.IntValue EPIC_RANK_GATE;
   private static final ModConfigSpec.IntValue LEGENDARY_RANK_GATE;

   public static final ModConfigSpec SPEC;

   static {
      ModConfigSpec.Builder b = new ModConfigSpec.Builder();

      b.comment("Distance in blocks from world spawn, measured the same way Far From Home measures it.").push("general");
      RAMP_WIDTH = b
         .comment("Width of the fade-in band above each gate. A gate of 50000 with a ramp of 25000 means",
                  "0% at 50000 blocks, 50% at 62500, and full strength at 75000.",
                  "Set to 0 for a hard on/off switch at the gate distance.")
         .defineInRange("rampWidthBlocks", DEF_RAMP, 0, 30000000);
      b.pop();

      b.comment("Far From Home's rare monsters: a flat 3% roll on every monster spawn that grants",
                "infinite Glowing plus up to three infinite beneficial effects, with no chat announcement.",
                "This is the unannounced glowing mob.").push("rare_buffs");
      GATE_RARE_BUFFS = b
         .comment("Gate Far From Home's rare monster roll by distance from spawn.")
         .define("enabled", true);
      RARE_BUFF_GATE = b
         .comment("No rare monsters can spawn within this many blocks of world spawn.")
         .defineInRange("gateBlocks", DEF_RARE_BUFF_GATE, 0, 30000000);
      b.pop();

      b.comment("Far From Home rewrites max_health's BASE value rather than adding a modifier, and applies",
                "it to every Monster with no boss exclusion. On a mod boss that already has several hundred",
                "base health, even the tier-0 multiplier overshoots vanilla's 1024 ceiling, which is why",
                "those mobs read as exactly 1024 no matter how close to spawn they are.").push("tuned_mobs");
      PROTECT_TUNED_MOBS = b
         .comment("Skip Far From Home's scaling, gear and level nametag for mobs whose base max health is",
                  "already above the threshold below, while they are inside the gate distance.")
         .define("enabled", true);
      TUNED_BASE_HEALTH = b
         .comment("Base max health above which a mob counts as hand-tuned and is left alone.",
                  "Vanilla hostiles sit at 20-40; mod bosses in this pack sit at 350-800.")
         .defineInRange("baseHealthThreshold", DEF_TUNED_HEALTH, 1.0D, 1024.0D);
      TUNED_MOB_GATE = b
         .comment("Beyond this many blocks from spawn, hand-tuned mobs scale normally again.")
         .defineInRange("gateBlocks", DEF_TUNED_GATE, 0, 30000000);
      b.pop();

      b.comment("MobChampions rolls its rank off flat weights, so a Legendary champion - +270% of base",
                "health, +15 armor, full knockback immunity, netherite gear - is as likely at spawn as",
                "anywhere. Ranks are capped by distance rather than suppressed, so champions stay a",
                "feature near spawn at a sane power level.").push("champion_ranks");
      CAP_CHAMPION_RANK = b
         .comment("Cap champion rank by distance from spawn. Uncommon is always allowed.")
         .define("enabled", true);
      RARE_RANK_GATE = b
         .comment("Blocks from spawn before Rare champions can appear.")
         .defineInRange("rareGateBlocks", DEF_RARE_RANK_GATE, 0, 30000000);
      EPIC_RANK_GATE = b
         .comment("Blocks from spawn before Epic champions can appear.")
         .defineInRange("epicGateBlocks", DEF_EPIC_RANK_GATE, 0, 30000000);
      LEGENDARY_RANK_GATE = b
         .comment("Blocks from spawn before Legendary champions can appear.")
         .defineInRange("legendaryGateBlocks", DEF_LEGENDARY_RANK_GATE, 0, 30000000);
      b.pop();

      SPEC = b.build();
   }

   private ChaosGateConfig() {
   }

   private static boolean ready() {
      return SPEC.isLoaded();
   }

   public static int rampWidth() {
      return ready() ? RAMP_WIDTH.get() : DEF_RAMP;
   }

   public static boolean gateRareBuffs() {
      return !ready() || GATE_RARE_BUFFS.get();
   }

   public static int rareBuffGate() {
      return ready() ? RARE_BUFF_GATE.get() : DEF_RARE_BUFF_GATE;
   }

   public static boolean protectTunedMobs() {
      return !ready() || PROTECT_TUNED_MOBS.get();
   }

   public static double tunedBaseHealth() {
      return ready() ? TUNED_BASE_HEALTH.get() : DEF_TUNED_HEALTH;
   }

   public static int tunedMobGate() {
      return ready() ? TUNED_MOB_GATE.get() : DEF_TUNED_GATE;
   }

   public static boolean capChampionRank() {
      return !ready() || CAP_CHAMPION_RANK.get();
   }

   public static int rareRankGate() {
      return ready() ? RARE_RANK_GATE.get() : DEF_RARE_RANK_GATE;
   }

   public static int epicRankGate() {
      return ready() ? EPIC_RANK_GATE.get() : DEF_EPIC_RANK_GATE;
   }

   public static int legendaryRankGate() {
      return ready() ? LEGENDARY_RANK_GATE.get() : DEF_LEGENDARY_RANK_GATE;
   }
}
