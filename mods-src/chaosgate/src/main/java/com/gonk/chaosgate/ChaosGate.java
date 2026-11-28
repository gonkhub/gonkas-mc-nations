package com.gonk.chaosgate;

import java.util.Random;

import mobchampions.network.MobChampion;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;

/**
 * Keeps the pack's distance-independent mob buffs away from spawn, so that the only route to a
 * genuinely absurd mob is Far From Home's distance scaling.
 *
 * Three things in the pack can hand an ordinary mob extreme stats with no regard for how far
 * from spawn it is:
 *
 * <ul>
 * <li>Far From Home's {@code RareBuffSystem} rolls a flat {@code rareBuffChance} on every
 * monster spawn and grants infinite Glowing plus up to three infinite beneficial effects. That
 * is the unannounced glowing mob.</li>
 * <li>Far From Home's {@code MonsterScalingSystem} does
 * {@code setBaseValue(getBaseValue() * mult)} on {@code max_health}. It rewrites the <i>base</i>
 * attribute rather than adding a modifier, and it runs on every {@code Monster} with no boss
 * exclusion. Applied to a mod boss that already has 350-800 base health, even the tier-0
 * multiplier overshoots vanilla's 1024 ceiling on {@code minecraft:generic.max_health}, which
 * is why those mobs read as exactly 1024.</li>
 * <li>MobChampions rolls its rank off flat weights, so a Legendary champion (+270% of base
 * health, +15 armor, knockback immunity, netherite gear) is as likely at spawn as anywhere.</li>
 * </ul>
 *
 * Far From Home's own level scaling is deliberately left alone: it is already tame near spawn
 * (tier 0 is at most a 1.9x multiplier) and it is the intended path to extreme stats far out.
 *
 * All behaviour lives in the mixins; this class holds the shared distance maths and gives the
 * javafml loader an entrypoint to attach to.
 */
@Mod(ChaosGate.MOD_ID)
public class ChaosGate {
   public static final String MOD_ID = "chaosgate";

   public static final Random RANDOM = new Random();

   public ChaosGate(ModContainer container) {
      container.registerConfig(ModConfig.Type.SERVER, ChaosGateConfig.SPEC);
   }

   /**
    * Horizontal distance in blocks from the shared world spawn, matching how Far From Home's
    * own {@code DistanceManager} measures it: {@code ServerLevel#getSharedSpawnPos} on the
    * entity's current level, x/z only.
    *
    * Because that is the raw block distance in whatever dimension the entity is in, the Nether's
    * eight-to-one compression applies here exactly as it already does to Far From Home's
    * scaling. A gate set to 50000 opens at nether x/z 50000, not at the overworld coordinate
    * that maps to it. That is deliberate: the gate and the scaling it is gating stay in step.
    *
    * Returns {@link Integer#MAX_VALUE} off-server, which reads as "fully open" so a client-side
    * call can never suppress anything.
    */
   public static int blocksFromSpawn(Entity entity) {
      Level level = entity.level();
      if (!(level instanceof ServerLevel server)) {
         return Integer.MAX_VALUE;
      }

      BlockPos spawn = server.getSharedSpawnPos();
      BlockPos at = entity.blockPosition();
      double dx = (double) at.getX() - spawn.getX();
      double dz = (double) at.getZ() - spawn.getZ();
      return (int) Math.sqrt(dx * dx + dz * dz);
   }

   /**
    * How far open the gate is at {@code blocks}: 0 at or inside {@code gate}, 1 at or beyond
    * {@code gate + ramp}, linear between. The ramp exists so the effect fades in over a band
    * instead of switching on at a hard line the player can feel.
    */
   public static double openness(int blocks, int gate, int ramp) {
      if (blocks <= gate) {
         return 0.0D;
      }
      if (ramp <= 0 || blocks >= gate + ramp) {
         return 1.0D;
      }
      return (double) (blocks - gate) / (double) ramp;
   }

   /** True when a roll gated at {@code gate} should be suppressed for an entity at {@code blocks}. */
   public static boolean suppressed(int blocks, int gate, int ramp) {
      double open = openness(blocks, gate, ramp);
      if (open >= 1.0D) {
         return false;
      }
      return open <= 0.0D || RANDOM.nextDouble() >= open;
   }

   /**
    * The highest champion rank allowed at {@code blocks} from spawn. Ranks are capped rather
    * than suppressed so that champions stay a feature near spawn - they just cannot be the
    * knockback-immune netherite ones until you have travelled for them.
    */
   public static MobChampion.Rank capRank(int blocks, MobChampion.Rank rolled) {
      MobChampion.Rank allowed = MobChampion.Rank.UNCOMMON;
      if (blocks >= ChaosGateConfig.rareRankGate()) {
         allowed = MobChampion.Rank.RARE;
      }
      if (blocks >= ChaosGateConfig.epicRankGate()) {
         allowed = MobChampion.Rank.EPIC;
      }
      if (blocks >= ChaosGateConfig.legendaryRankGate()) {
         allowed = MobChampion.Rank.LEGENDARY;
      }
      return rolled.ordinal() <= allowed.ordinal() ? rolled : allowed;
   }
}
