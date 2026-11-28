package com.gonk.omnifix.support;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import com.bleepz.farfromhome.Config;
import com.gonk.omnifix.OmniFixConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.DefaultAttributes;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.AbstractSkeleton;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.entity.monster.piglin.AbstractPiglin;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;

/**
 * Far From Home's monster scaling, redone as distance bands. Called in place of
 * {@code MonsterScalingSystem.onEntityJoinLevel} by
 * {@link com.gonk.omnifix.mixin.FarFromHomeBandsMixin}; see there for why the whole handler is
 * replaced rather than its pieces.
 *
 * <h2>What Far From Home does on its own</h2>
 *
 * Every {@code Monster} that joins a level gets a level of
 * {@code 1 + 2*tier .. 3 + 2*tier}, where {@code tier = chunks from spawn / chunksPerTier}
 * (100 chunks = 1,600 blocks in this pack). Health is multiplied by {@code 1 + 0.1*level} and
 * attack damage by {@code 1 + 0.08*level}. That is a straight line, about 1.25 levels per
 * thousand blocks, forever: level 26 at 20k, level 64 at 50k.
 *
 * Gear is worse: the material is a hard-coded step on the tier INDEX. Leather below tier 3,
 * chain or gold from tier 3, iron from tier 6 (9,600 blocks) and full diamond from tier 11
 * (17,600 blocks), with nothing in between. The Nations world's first ring of neighbouring
 * continents starts 13-19k out, so the first continent anyone sailed to was wall-to-wall diamond
 * zombies, while the players arriving there are in iron at best.
 *
 * <h2>The bands</h2>
 *
 * Both the level curve and the gear table come from {@link OmniFixConfig}: anchor points for the
 * level, and per-band gear chance plus material weights. The defaults keep the starter continent
 * where Far From Home had it (the level curve is fitted through its tier midpoints and rounded
 * down, so the coast tops out at level 7 as before), hold the first ring of continents to iron,
 * keep diamond rare until 40-60k, and only climb steeply past 90k, five or six continents out.
 *
 * <h2>Three Far From Home bugs fixed on the way</h2>
 *
 * <ol>
 *   <li><b>Scaling compounds on every chunk load.</b> NeoForge fires EntityJoinLevelEvent for an
 *   entity loaded from disk too, and Far From Home multiplies the attribute's BASE value, which is
 *   saved with the entity. A persistent monster (a Cataclysm boss in its arena, anything
 *   name-tagged) came back stronger every time its chunk reloaded, and re-rolled its gear and
 *   name each time. We tag a monster once it has been scaled and never touch it again; a tag is
 *   in the NeoForge persistent data, so it also survives a dimension change (which copies the
 *   entity and fires the event again).</li>
 *   <li><b>Skeletons lost their bows.</b> Far From Home put a sword in the main hand of any
 *   geared monster, so geared skeletons, strays and bogged turned into melee mobs and piglins
 *   lost their crossbows. We only arm an empty hand.</li>
 *   <li><b>Invisible armor.</b> Creepers, spiders, endermen and every modded monster could roll
 *   full plate that their model never draws but that still soaks damage. Armor now only goes on
 *   the monsters vanilla itself dresses: zombies, skeletons, piglins and their variants.</li>
 * </ol>
 *
 * Bosses ({@code c:bosses}: all eight Cataclysm bosses, the Wither) are capped at
 * {@link OmniFixConfig#FFH_BOSS_MAX_LEVEL} and never geared. Max health is a vanilla attribute
 * capped at 1024, so past roughly level 100 a zombie's health stops growing and only its damage
 * does; that cap is what keeps the far-out levels "absurd" rather than unkillable.
 */
public final class FarFromHomeBands {
   /** Set on a monster once it has been scaled, so it is never scaled twice. */
   public static final String SCALED_TAG = "omnifix:ffh_scaled";
   /** Written by atlas on monsters spawned in a region with a danger bonus (levels to add). */
   public static final String ATLAS_DANGER_TAG = "atlas:danger";
   /**
    * Set on a monster scaled under the 1.12.0 rules (benchmark level, #45), along with its level.
    * A scaled monster without it was scaled by an older omnifix or by Far From Home itself, and is
    * rebased once by {@link #rebase}.
    */
   static final String RULES_TAG = "omnifix:ffh_rules";
   static final int RULES_VERSION = 2;
   static final String LEVEL_TAG = "omnifix:ffh_level";
   private static final Logger LOG = LoggerFactory.getLogger("omnifix");

   private static final TagKey<EntityType<?>> BOSSES =
         TagKey.create(Registries.ENTITY_TYPE, ResourceLocation.fromNamespaceAndPath("c", "bosses"));
   private static final Random RANDOM = new Random();

   private static final Item[][] ARMOR = {
         {Items.LEATHER_HELMET, Items.LEATHER_CHESTPLATE, Items.LEATHER_LEGGINGS, Items.LEATHER_BOOTS},
         {Items.CHAINMAIL_HELMET, Items.CHAINMAIL_CHESTPLATE, Items.CHAINMAIL_LEGGINGS, Items.CHAINMAIL_BOOTS},
         {Items.GOLDEN_HELMET, Items.GOLDEN_CHESTPLATE, Items.GOLDEN_LEGGINGS, Items.GOLDEN_BOOTS},
         {Items.IRON_HELMET, Items.IRON_CHESTPLATE, Items.IRON_LEGGINGS, Items.IRON_BOOTS},
         {Items.DIAMOND_HELMET, Items.DIAMOND_CHESTPLATE, Items.DIAMOND_LEGGINGS, Items.DIAMOND_BOOTS},
         {Items.NETHERITE_HELMET, Items.NETHERITE_CHESTPLATE, Items.NETHERITE_LEGGINGS, Items.NETHERITE_BOOTS},
   };
   // Leather-tier monsters get a stone sword, as Far From Home gave them; chain gets stone too,
   // so a chain-armored zombie is not secretly carrying iron.
   private static final Item[] WEAPON = {
         Items.STONE_SWORD, Items.STONE_SWORD, Items.GOLDEN_SWORD, Items.IRON_SWORD, Items.DIAMOND_SWORD,
         Items.NETHERITE_SWORD,
   };
   // Same per-slot odds Far From Home used, so a geared monster still wears a partial set.
   private static final EquipmentSlot[] SLOTS = {
         EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};
   private static final double[] SLOT_CHANCE = {0.7, 0.6, 0.6, 0.5};
   private static final double WEAPON_CHANCE = 0.5;

   private record Anchor(double blocks, double level) {
   }

   private record GearBand(double blocks, double chance, int[] weights, int total) {
   }

   private record Tables(List<?> curveSource, List<?> gearSource, List<Anchor> curve, List<GearBand> gear) {
   }

   private static volatile Tables tables;

   private FarFromHomeBands() {
   }

   public static boolean enabled() {
      return OmniFixConfig.FFH_BANDS_ENABLED.get();
   }

   /** Replacement for {@code MonsterScalingSystem.onEntityJoinLevel}. */
   public static void onJoin(EntityJoinLevelEvent event) {
      if (event.getLevel().isClientSide() || !Config.ENABLE_MONSTER_SCALING.get()) {
         return;
      }
      if (!(event.getEntity() instanceof Monster monster) || !(event.getLevel() instanceof ServerLevel level)) {
         return;
      }
      final CompoundTag data = monster.getPersistentData();
      if (data.getBoolean(SCALED_TAG)) {
         return;
      }
      // Saved before this patch existed: Far From Home already scaled it, at least once. Its
      // visual indicator is the only trace it leaves, so trust that, mark it, and leave it be.
      // Entities placed during world generation also arrive with loadedFromDisk() set, which is
      // why that flag alone cannot be the test: a freshly generated Cataclysm arena boss has no
      // "[Lv" name yet and is scaled here as normal.
      if (event.loadedFromDisk() && monster.hasCustomName()
            && monster.getCustomName().getString().contains("[Lv ")) {
         data.putBoolean(SCALED_TAG, true);
         return;
      }

      final BlockPos spawn = level.getSharedSpawnPos();
      final double dx = spawn.getX() - monster.getBlockX();
      final double dz = spawn.getZ() - monster.getBlockZ();
      final double blocks = Math.sqrt(dx * dx + dz * dz);
      final Tables t = tables();
      final boolean boss = monster.getType().is(BOSSES);

      int mobLevel = (int) Math.floor(levelAt(t.curve(), blocks))
            + RANDOM.nextInt(OmniFixConfig.FFH_LEVEL_SPREAD.get() + 1);
      // Atlas region danger (gonkhub/gonkas-mc-nations#41): a region can add levels on top of the
      // band. Atlas writes the bonus into the monster's data before this handler runs.
      mobLevel += data.getInt(ATLAS_DANGER_TAG);
      if (boss && OmniFixConfig.FFH_BOSS_MAX_LEVEL.get() == 0) {
         data.putBoolean(SCALED_TAG, true);
         data.putInt(RULES_TAG, RULES_VERSION);
         return;
      }
      mobLevel = clampLevel(mobLevel, boss);

      applyLevel(monster, mobLevel, (int) (blocks / 16.0));
      if (!boss) {
         applyGear(monster, t.gear(), blocks);
      }
      if (Config.SHOW_VISUAL_INDICATORS.get()) {
         nameWithLevel(monster, mobLevel);
      }
      data.putBoolean(SCALED_TAG, true);
      data.putInt(RULES_TAG, RULES_VERSION);
      data.putInt(LEVEL_TAG, mobLevel);
   }

   /** Bosses stay between benchmarkLevel and bossMaxLevel; nothing goes below 0. */
   private static int clampLevel(int mobLevel, boolean boss) {
      if (boss) {
         final int max = OmniFixConfig.FFH_BOSS_MAX_LEVEL.get();
         mobLevel = Math.min(Math.max(mobLevel, OmniFixConfig.FFH_BENCHMARK_LEVEL.get()), max);
      }
      return Math.max(0, mobLevel);
   }

   static void nameWithLevel(Monster monster, int mobLevel) {
      monster.setCustomName(Component.literal(monster.getType().getDescription().getString() + " §e[Lv " + mobLevel + "]"));
      monster.setCustomNameVisible(true);
   }

   /**
    * Health or damage multiplier for a level: exactly 1.0 (stock Minecraft) at benchmarkLevel, plus
    * or minus Far From Home's per-level step for each level away from it, never below
    * minMultiplier. Far From Home's own formula was {@code 1 + level * step}, i.e. counted from
    * level 0, so every monster in the world was above stock and a level-17 one on the first ring of
    * continents hit x2.36 damage (gonkhub/gonkas-mc-nations#45).
    */
   static double multiplier(int mobLevel, double perLevel) {
      final double m = 1.0 + (mobLevel - OmniFixConfig.FFH_BENCHMARK_LEVEL.get()) * perLevel;
      return Math.max(OmniFixConfig.FFH_MIN_MULTIPLIER.get(), m);
   }

   /**
    * Re-scales, once, a monster that was scaled under older rules (1.12.0, #45). Runs for every
    * monster that joins a level, at the lowest priority, so after the band handler above.
    *
    * <p>Who needs it: monsters that do not despawn - outpost pillagers, Thaumaturge champions,
    * anything name-tagged or carrying a picked-up item. Under Far From Home's own handler (before
    * 1.7.0) they were multiplied again on every chunk load; one pillager near spawn had 5x its stock
    * health and 3.75x its damage. 1.7.0 stopped that but, with no record of the true value, left
    * them as they were. Every monster scaled before 1.12.0 also used the old count-from-zero
    * formula. Rather than guess at each one's history, its base health, damage, knockback
    * resistance and speed are set from the type's STOCK values ({@code DefaultAttributes}) and
    * scaled by the current curve at its current position, exactly as a new monster there would be.
    * Its atlas danger bonus, if any, carries over. Gear is left as it is. Its share of health is
    * kept, so a wounded monster stays wounded.
    */
   public static void rebase(EntityJoinLevelEvent event) {
      if (event.getLevel().isClientSide() || !enabled() || !OmniFixConfig.FFH_REBASE_EXISTING.get()
            || !Config.ENABLE_MONSTER_SCALING.get()) {
         return;
      }
      if (!(event.getEntity() instanceof Monster monster) || !(event.getLevel() instanceof ServerLevel level)) {
         return;
      }
      final CompoundTag data = monster.getPersistentData();
      if (!data.getBoolean(SCALED_TAG) || data.getInt(RULES_TAG) >= RULES_VERSION) {
         return;
      }
      data.putInt(RULES_TAG, RULES_VERSION);
      final boolean boss = monster.getType().is(BOSSES);
      if (boss && OmniFixConfig.FFH_BOSS_MAX_LEVEL.get() == 0) {
         return;
      }
      @SuppressWarnings({"unchecked", "rawtypes"})
      final AttributeSupplier stock = DefaultAttributes.getSupplier((EntityType) monster.getType());
      if (stock == null) {
         return;
      }
      final BlockPos spawn = level.getSharedSpawnPos();
      final double dx = spawn.getX() - monster.getBlockX();
      final double dz = spawn.getZ() - monster.getBlockZ();
      final double blocks = Math.sqrt(dx * dx + dz * dz);
      final int mobLevel = clampLevel((int) Math.floor(levelAt(tables().curve(), blocks))
            + RANDOM.nextInt(OmniFixConfig.FFH_LEVEL_SPREAD.get() + 1) + data.getInt(ATLAS_DANGER_TAG), boss);

      final float share = monster.getMaxHealth() > 0 ? monster.getHealth() / monster.getMaxHealth() : 1F;
      final double oldHealth = base(monster, Attributes.MAX_HEALTH);
      final double oldDamage = base(monster, Attributes.ATTACK_DAMAGE);
      toStock(monster, stock, Attributes.MAX_HEALTH);
      toStock(monster, stock, Attributes.ATTACK_DAMAGE);
      toStock(monster, stock, Attributes.KNOCKBACK_RESISTANCE);
      toStock(monster, stock, Attributes.MOVEMENT_SPEED);
      applyLevel(monster, mobLevel, (int) (blocks / 16.0));
      monster.setHealth(Math.max(1F, monster.getMaxHealth() * Math.min(1F, share)));
      data.putInt(LEVEL_TAG, mobLevel);
      final Component name = monster.getCustomName();
      if (Config.SHOW_VISUAL_INDICATORS.get() && (name == null || name.getString().contains("[Lv "))) {
         nameWithLevel(monster, mobLevel);
      }
      LOG.info("rebased {} at {} {} {} to level {}: base health {} -> {}, base damage {} -> {}",
            EntityType.getKey(monster.getType()), monster.getBlockX(), monster.getBlockY(), monster.getBlockZ(),
            mobLevel, round(oldHealth), round(base(monster, Attributes.MAX_HEALTH)), round(oldDamage),
            round(base(monster, Attributes.ATTACK_DAMAGE)));
   }

   private static double base(Monster monster, Holder<Attribute> attribute) {
      final AttributeInstance inst = monster.getAttribute(attribute);
      return inst == null ? 0 : inst.getBaseValue();
   }

   private static void toStock(Monster monster, AttributeSupplier stock, Holder<Attribute> attribute) {
      final AttributeInstance inst = monster.getAttribute(attribute);
      if (inst != null && stock.hasAttribute(attribute)) {
         inst.setBaseValue(stock.getBaseValue(attribute));
      }
   }

   private static String round(double v) {
      return String.format(java.util.Locale.ROOT, "%.1f", v);
   }

   /** Same attribute changes as Far From Home's applyLevelScaling, against its own config. */
   private static void applyLevel(Monster monster, int mobLevel, int chunks) {
      final double health = multiplier(mobLevel, Config.HEALTH_SCALING_PER_LEVEL.get());
      final double damage = multiplier(mobLevel, Config.DAMAGE_SCALING_PER_LEVEL.get());
      final AttributeInstance hp = monster.getAttribute(Attributes.MAX_HEALTH);
      if (hp != null) {
         hp.setBaseValue(hp.getBaseValue() * health);
         monster.setHealth(monster.getMaxHealth());
      }
      final AttributeInstance atk = monster.getAttribute(Attributes.ATTACK_DAMAGE);
      if (atk != null) {
         atk.setBaseValue(atk.getBaseValue() * damage);
      }
      // Far From Home added knockback resistance from level 6 up, counted from 0. Counted from the
      // benchmark instead, so a benchmark-level monster is pushed around exactly like a stock one.
      final int aboveBenchmark = mobLevel - OmniFixConfig.FFH_BENCHMARK_LEVEL.get();
      if (aboveBenchmark > 0) {
         final AttributeInstance kb = monster.getAttribute(Attributes.KNOCKBACK_RESISTANCE);
         if (kb != null) {
            kb.setBaseValue(kb.getBaseValue() + Math.min(0.5, aboveBenchmark * 0.02));
         }
      }
      if (chunks > 500) {
         final AttributeInstance speed = monster.getAttribute(Attributes.MOVEMENT_SPEED);
         if (speed != null) {
            speed.setBaseValue(speed.getBaseValue() + Math.min(0.1, chunks * 1.0E-5));
         }
      }
   }

   private static void applyGear(Monster monster, List<GearBand> gear, double blocks) {
      if (gear.isEmpty()) {
         return;
      }
      int i = 0;
      while (i + 1 < gear.size() && gear.get(i + 1).blocks() <= blocks) {
         i++;
      }
      final GearBand band = gear.get(i);
      double chance = band.chance();
      if (i + 1 < gear.size()) {
         final GearBand next = gear.get(i + 1);
         final double f = (blocks - band.blocks()) / (next.blocks() - band.blocks());
         chance += (next.chance() - band.chance()) * Math.max(0, Math.min(1, f));
      }
      if (band.total() <= 0 || RANDOM.nextDouble() >= chance) {
         return;
      }
      if (wearsArmor(monster)) {
         for (int s = 0; s < SLOTS.length; s++) {
            if (RANDOM.nextDouble() < SLOT_CHANCE[s]) {
               monster.setItemSlot(SLOTS[s], new ItemStack(ARMOR[roll(band)][s]));
               monster.setDropChance(SLOTS[s], 0.1F);
            }
         }
      }
      if (monster.getMainHandItem().isEmpty() && RANDOM.nextDouble() < WEAPON_CHANCE) {
         monster.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(WEAPON[roll(band)]));
         monster.setDropChance(EquipmentSlot.MAINHAND, 0.15F);
      }
   }

   private static boolean wearsArmor(Monster monster) {
      return monster instanceof Zombie || monster instanceof AbstractSkeleton || monster instanceof AbstractPiglin;
   }

   private static int roll(GearBand band) {
      int r = RANDOM.nextInt(band.total());
      for (int m = 0; m < band.weights().length; m++) {
         r -= band.weights()[m];
         if (r < 0) {
            return m;
         }
      }
      return 0;
   }

   static double levelAt(List<Anchor> curve, double blocks) {
      if (curve.isEmpty()) {
         return 1;
      }
      if (blocks <= curve.get(0).blocks() || curve.size() == 1) {
         return curve.get(0).level();
      }
      for (int i = 1; i < curve.size(); i++) {
         final Anchor b = curve.get(i);
         if (blocks <= b.blocks() || i == curve.size() - 1) {
            final Anchor a = curve.get(i - 1);
            // Past the last anchor this same line simply keeps going.
            return a.level() + (b.level() - a.level()) * (blocks - a.blocks()) / (b.blocks() - a.blocks());
         }
      }
      return curve.get(curve.size() - 1).level();
   }

   /** Parsed config, re-parsed only when the config's list objects change (a reload). */
   private static Tables tables() {
      final List<? extends String> curveSrc = OmniFixConfig.FFH_LEVEL_CURVE.get();
      final List<? extends String> gearSrc = OmniFixConfig.FFH_GEAR_BANDS.get();
      Tables t = tables;
      if (t != null && t.curveSource() == curveSrc && t.gearSource() == gearSrc) {
         return t;
      }
      final List<Anchor> curve = new ArrayList<>();
      for (String s : curveSrc) {
         final String[] p = s.split("=");
         try {
            curve.add(new Anchor(Double.parseDouble(p[0].trim()), Double.parseDouble(p[1].trim())));
         } catch (RuntimeException e) {
            // Skip a malformed entry rather than stop every monster in the world from spawning.
         }
      }
      curve.sort((x, y) -> Double.compare(x.blocks(), y.blocks()));
      final List<GearBand> gear = new ArrayList<>();
      for (String s : gearSrc) {
         final String[] p = s.split(",");
         try {
            final int[] w = new int[6];
            int total = 0;
            for (int m = 0; m < 6; m++) {
               w[m] = Math.max(0, Integer.parseInt(p[m + 2].trim()));
               total += w[m];
            }
            gear.add(new GearBand(Double.parseDouble(p[0].trim()), Double.parseDouble(p[1].trim()), w, total));
         } catch (RuntimeException e) {
            // As above.
         }
      }
      gear.sort((x, y) -> Double.compare(x.blocks(), y.blocks()));
      t = new Tables(curveSrc, gearSrc, curve, gear);
      tables = t;
      return t;
   }
}
