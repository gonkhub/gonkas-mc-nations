package com.gonk.omnifix.mixin;

import java.util.Set;

import com.bleepz.farfromhome.OreScalingSystem;
import com.gonk.omnifix.OmniFixConfig;
import com.gonk.omnifix.support.FarFromHomeOres;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.neoforged.neoforge.event.level.BlockEvent;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Far From Home's distance ore bonus for every ore, not just vanilla's (gonkhub/gonkas-mc-nations#51).
 *
 * <p>{@code OreScalingSystem.onBlockBreak} only looks at blocks in its hard-coded
 * {@code VALUABLE_ORES} set (the vanilla ores), so Create's zinc and every other mod's ore got the
 * normal drop at any distance. Four changes, each switchable in {@code [farfromhomeOres]}:
 * <ul>
 *   <li>{@code modOres}: a block also counts as an ore if it is in {@code c:ores} or
 *       {@code omnifix:far_from_home_extra_ores}; {@code omnifix:far_from_home_excluded_ores}
 *       takes any block (vanilla included) out.</li>
 *   <li>XP: {@code getBaseXPForOre} is a vanilla-only table that answers 0 for anything else, and
 *       Far From Home cancels the break, so a modded ore lost its XP. For a block outside its table
 *       we use the block's own XP ({@code getExpDrop}) instead; Far From Home then scales it.</li>
 *   <li>{@code noSilkTouchBonus}: with Silk Touch the drop is the ore block itself, and Far From
 *       Home multiplied it. Placing and mining those again multiplied them again, without limit.
 *       A Silk Touch break is now left to vanilla: one block, no bonus.</li>
 *   <li>{@code toolWear}: cancelling the break also skipped what vanilla does after it - tool
 *       durability, the "mined" stat and hunger. We do those when Far From Home took the break.</li>
 * </ul>
 */
@Mixin(value = OreScalingSystem.class, remap = false)
public abstract class FarFromHomeOresMixin {
   @Shadow @Final private static Set<Block> VALUABLE_ORES;

   /** The ore check in {@code onBlockBreak}: Far From Home's list, widened to tagged ores. */
   @WrapOperation(method = "onBlockBreak",
         at = @At(value = "INVOKE", target = "Ljava/util/Set;contains(Ljava/lang/Object;)Z"),
         require = 1)
   private static boolean omnifix$isOre(Set<Block> set, Object block, Operation<Boolean> original) {
      final boolean vanilla = original.call(set, block);
      if (!(block instanceof Block b) || !OmniFixConfig.FFH_MOD_ORES.get()) {
         return vanilla;
      }
      return FarFromHomeOres.isOre(b, vanilla);
   }

   /** Silk Touch: leave the break to vanilla, before Far From Home cancels it. */
   @Inject(method = "applyOreScaling", at = @At("HEAD"), cancellable = true, require = 1)
   private static void omnifix$silkTouch(BlockEvent.BreakEvent event, Block block, BlockPos pos, int distance,
         CallbackInfo ci) {
      if (OmniFixConfig.FFH_NO_SILK_TOUCH_BONUS.get() && FarFromHomeOres.silkTouch(event)) {
         ci.cancel();
      }
   }

   /** XP for blocks outside Far From Home's own table. */
   @WrapOperation(method = "applyOreScaling",
         at = @At(value = "INVOKE",
               target = "Lcom/bleepz/farfromhome/OreScalingSystem;getBaseXPForOre(Lnet/minecraft/world/level/block/Block;)I"),
         require = 1)
   private static int omnifix$baseXp(Block block, Operation<Integer> original,
         @Local(argsOnly = true) BlockEvent.BreakEvent event) {
      final int base = original.call(block);
      if (base > 0 || VALUABLE_ORES.contains(block) || !OmniFixConfig.FFH_MOD_ORES.get()) {
         return base;
      }
      return FarFromHomeOres.ownXp(event);
   }

   /** Tool wear, stat and hunger, when Far From Home cancelled the break to drop its own loot. */
   @Inject(method = "onBlockBreak", at = @At("RETURN"), require = 1)
   private static void omnifix$afterBreak(BlockEvent.BreakEvent event, CallbackInfo ci) {
      if (event.isCanceled() && OmniFixConfig.FFH_TOOL_WEAR.get()) {
         FarFromHomeOres.finishBreak(event);
      }
   }
}
