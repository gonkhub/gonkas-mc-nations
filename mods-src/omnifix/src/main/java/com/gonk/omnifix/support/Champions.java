package com.gonk.omnifix.support;

import java.util.ArrayList;
import java.util.List;

import com.gonk.omnifix.OmniFixConfig;
import com.leclowndu93150.thaumaturge.api.entity.trait.MobTraits;

import mobchampions.attachments.MobChampionDataAttachment;
import mobchampions.network.MobChampion;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;

/**
 * Champions near spawn (gonkhub/gonkas-mc-nations#45). Used by the four Thaumaturge / Mob Champions
 * mixins; the config is the {@code [champions]} section of omnifix-common.toml.
 *
 * <h2>What happened</h2>
 *
 * A player met a zombie of about 300 hp at a colony roughly 500 blocks from spawn, where the Far
 * From Home bands give level 1-3 (22-26 hp). Two other mods make "champion" monsters and neither
 * one looks at distance:
 *
 * <ul>
 *   <li><b>Thaumaturge</b> rolls about 3% of zombies on Hard (its {@code champion_whitelist} data
 *   map weight 0, +2 for Hard, "win" on {@code nextInt(100) <= weight}). A champion trait adds
 *   {@code +100 MAX_HEALTH ADD_VALUE} and {@code +2.0 ATTACK_DAMAGE ADD_MULTIPLIED_TOTAL} (x3) in
 *   {@code AbstractChampionTrait.modifiers}, and the "warrior" type adds another x3 on top. It also
 *   calls {@code setPersistenceRequired}, so the monster never despawns.</li>
 *   <li><b>Mob Champions</b> gives its rank as an {@code ADD_MULTIPLIED_BASE} health modifier. In
 *   vanilla's attribute arithmetic ADD_MULTIPLIED_BASE multiplies the base PLUS every ADD_VALUE, so
 *   on a Thaumaturge champion it multiplies the +100 too: a level-2 zombie is 124 hp as a
 *   Thaumaturge champion, 236 as a rare one as well, 347 as an epic one.</li>
 * </ul>
 *
 * <h2>The fix</h2>
 *
 * Thaumaturge's two numbers come from distance curves instead of constants, and a monster is only
 * ever one kind of champion. Mob Champions' own ranks are left alone: on their own they top out
 * at x3.7 for a legendary, which issue #43 already made rare.
 *
 * Thaumaturge re-applies trait modifiers every time a monster joins a level
 * ({@code MobTraitEngine.refresh}, removing and re-adding any whose amount differs), so the amount
 * must not move: a champion walking toward spawn would otherwise lose health on every reload. The
 * first amount computed is stored in the monster's persistent data and reused. That same refresh is
 * why champions saved before this patch are brought down too, the next time they load.
 */
public final class Champions {
   static final String THAUM_HEALTH_TAG = "omnifix:thaum_champion_health";
   static final String THAUM_DAMAGE_TAG = "omnifix:thaum_champion_damage";
   /** Thaumaturge's own constant damage bonus, the yardstick for scaling the "warrior" extra. */
   private static final double THAUM_DEFAULT_DAMAGE = 2.0;

   private record Curve(List<?> source, List<double[]> points) {
   }

   private static volatile Curve healthCurve;
   private static volatile Curve damageCurve;

   private Champions() {
   }

   /** Thaumaturge's max health bonus for this monster, or {@code original} when not scaling. */
   public static double thaumHealth(LivingEntity mob, double original) {
      if (!OmniFixConfig.THAUM_SCALING_ENABLED.get() || !(mob.level() instanceof ServerLevel level)) {
         return original;
      }
      return remembered(mob, THAUM_HEALTH_TAG, () -> at(health(), blocks(level, mob)));
   }

   /** Thaumaturge's attack damage bonus (ADD_MULTIPLIED_TOTAL) for this monster. */
   public static double thaumDamage(LivingEntity mob, double original) {
      if (!OmniFixConfig.THAUM_SCALING_ENABLED.get() || !(mob.level() instanceof ServerLevel level)) {
         return original;
      }
      return remembered(mob, THAUM_DAMAGE_TAG, () -> at(damage(), blocks(level, mob)));
   }

   /** The "warrior" type's extra damage, scaled in the same proportion as the main bonus. */
   public static double thaumExtraDamage(LivingEntity mob, double original) {
      if (!OmniFixConfig.THAUM_SCALING_ENABLED.get() || !(mob.level() instanceof ServerLevel)) {
         return original;
      }
      return original * thaumDamage(mob, THAUM_DEFAULT_DAMAGE) / THAUM_DEFAULT_DAMAGE;
   }

   /** True when Mob Champions has already given this monster a rank above common. */
   public static boolean isMobChampion(LivingEntity mob) {
      final MobChampion.Rank rank = MobChampionDataAttachment.getData(mob).map(MobChampion::getRank).orElse(null);
      return rank != null && rank != MobChampion.Rank.COMMON;
   }

   public static boolean isThaumChampion(LivingEntity mob) {
      return MobTraits.isChampion(mob);
   }

   public static boolean noDoubleChampions() {
      return OmniFixConfig.NO_DOUBLE_CHAMPIONS.get();
   }

   /** True when no champion may exist at this monster's position (the starter continent). */
   public static boolean lockedOut(LivingEntity mob) {
      return OmniFixConfig.STARTER_NO_CHAMPIONS.get() && StarterContinent.contains(mob);
   }

   /**
    * True when this new monster loses its champion roll because its nearest player is idle
    * (gonkhub/gonkas-mc-nations#50; see {@link IdlePlayers}). Rolled once per call, so each mod's
    * one roll for the monster is kept with chance idleChampionMultiplier.
    *
    * The nearest player is the one asked, not any player in range: a farm sits around one AFK
    * player, and a second player walking past it should not turn the farm back on, nor should an
    * idle player 100 blocks away take champions from someone fighting.
    */
   public static boolean idleSuppressed(LivingEntity mob) {
      final int minutes = OmniFixConfig.IDLE_MINUTES.get();
      final double m = OmniFixConfig.IDLE_CHAMPION_MULTIPLIER.get();
      if (minutes <= 0 || m >= 1 || !(mob.level() instanceof ServerLevel level)) {
         return false;
      }
      final Player nearest = level.getNearestPlayer(mob, OmniFixConfig.IDLE_RANGE.get());
      if (!(nearest instanceof ServerPlayer player) || IdlePlayers.idleTicks(player) < minutes * 1200) {
         return false;
      }
      return mob.getRandom().nextDouble() >= m;
   }

   /** True when Mob Champions has not drawn a rank for this monster yet. */
   public static boolean mobChampionsUnrolled(LivingEntity mob) {
      return MobChampionDataAttachment.getData(mob).map(d -> d.getEntityId() == -1).orElse(false);
   }
   /**
    * Takes the champion status off a monster that is on the starter continent, from either mod.
    * Returns true when it removed anything. Called for every monster that joins a level, after
    * Thaumaturge's own join handler has refreshed its traits.
    *
    * Thaumaturge: {@code MobTraits.remove} drops the trait and refreshes the modifiers itself, so
    * the +health and xdamage go with it. Mob Champions has no remove; its rank is a data attachment
    * and its bonuses are permanent attribute modifiers in its own namespace, so the rank goes back
    * to COMMON and every {@code mobchampions:*} modifier is removed. The weapon and armor a champion
    * was given, and its potion effects, stay: they are items and effects any monster can have.
    */
   public static boolean strip(LivingEntity mob) {
      boolean changed = false;
      final var thaum = MobTraits.champion(mob);
      if (thaum.isPresent()) {
         MobTraits.remove(mob, thaum.get());
         mob.getPersistentData().remove(THAUM_HEALTH_TAG);
         mob.getPersistentData().remove(THAUM_DAMAGE_TAG);
         changed = true;
      }
      if (isMobChampion(mob)) {
         MobChampionDataAttachment.getData(mob).ifPresent(d -> d.setRank(MobChampion.Rank.COMMON));
         // The six attributes MobChampionBuilder.build touches.
         for (var attr : List.of(Attributes.MAX_HEALTH, Attributes.ARMOR, Attributes.MOVEMENT_SPEED,
               Attributes.ATTACK_DAMAGE, Attributes.KNOCKBACK_RESISTANCE, Attributes.SAFE_FALL_DISTANCE)) {
            final AttributeInstance inst = mob.getAttribute(attr);
            if (inst != null) {
               stripMobChampions(inst);
            }
         }
         changed = true;
      }
      if (changed) {
         // Mob Champions' health multiplier and Thaumaturge's +health both raised max health.
         mob.setHealth(Math.min(mob.getHealth(), mob.getMaxHealth()));
      }
      return changed;
   }

   private static void stripMobChampions(AttributeInstance inst) {
      final List<ResourceLocation> ids = new ArrayList<>();
      for (AttributeModifier m : inst.getModifiers()) {
         if ("mobchampions".equals(m.id().getNamespace())) {
            ids.add(m.id());
         }
      }
      ids.forEach(inst::removeModifier);
   }

   private static double remembered(LivingEntity mob, String key, java.util.function.DoubleSupplier compute) {
      final CompoundTag data = mob.getPersistentData();
      if (data.contains(key)) {
         return data.getDouble(key);
      }
      final double v = compute.getAsDouble();
      data.putDouble(key, v);
      return v;
   }

   static double blocks(ServerLevel level, LivingEntity mob) {
      final BlockPos spawn = level.getSharedSpawnPos();
      final double dx = spawn.getX() - mob.getX();
      final double dz = spawn.getZ() - mob.getZ();
      return Math.sqrt(dx * dx + dz * dz);
   }

   /** Straight line between anchors, flat before the first and past the last. */
   static double at(List<double[]> curve, double blocks) {
      if (curve.isEmpty()) {
         return 0;
      }
      if (blocks <= curve.get(0)[0]) {
         return curve.get(0)[1];
      }
      for (int i = 1; i < curve.size(); i++) {
         final double[] b = curve.get(i);
         if (blocks <= b[0]) {
            final double[] a = curve.get(i - 1);
            return a[1] + (b[1] - a[1]) * (blocks - a[0]) / (b[0] - a[0]);
         }
      }
      return curve.get(curve.size() - 1)[1];
   }

   private static List<double[]> health() {
      Curve c = healthCurve;
      final List<?> src = OmniFixConfig.THAUM_HEALTH_CURVE.get();
      if (c == null || c.source() != src) {
         c = new Curve(src, parse(src));
         healthCurve = c;
      }
      return c.points();
   }

   private static List<double[]> damage() {
      Curve c = damageCurve;
      final List<?> src = OmniFixConfig.THAUM_DAMAGE_CURVE.get();
      if (c == null || c.source() != src) {
         c = new Curve(src, parse(src));
         damageCurve = c;
      }
      return c.points();
   }

   private static List<double[]> parse(List<?> src) {
      final List<double[]> out = new ArrayList<>();
      for (Object o : src) {
         final String[] p = String.valueOf(o).split("=");
         try {
            out.add(new double[] {Double.parseDouble(p[0].trim()), Double.parseDouble(p[1].trim())});
         } catch (RuntimeException e) {
            // A malformed entry is skipped rather than breaking every champion in the world.
         }
      }
      out.sort((x, y) -> Double.compare(x[0], y[0]));
      return out;
   }
}
