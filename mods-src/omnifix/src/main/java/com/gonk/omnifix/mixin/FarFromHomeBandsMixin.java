package com.gonk.omnifix.mixin;

import com.bleepz.farfromhome.MonsterScalingSystem;
import com.gonk.omnifix.support.FarFromHomeBands;

import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Replaces Far From Home's monster scaling with distance bands tuned to the Nations world's
 * continents (issue #17). The reasoning, the band defaults and the three upstream bugs this also
 * fixes are on {@link FarFromHomeBands}.
 *
 * The whole event handler is swapped rather than its helpers ({@code DistanceManager.getMonsterLevel},
 * {@code getGearChance}, {@code MonsterScalingSystem.getArmorForTier}) because the bugs live in the
 * handler itself: it never checks whether the monster was loaded from disk, and its applyGear
 * overwrites the main hand unconditionally. Patching the helpers would have kept both. The
 * replacement still reads Far From Home's own config for the per-level health and damage
 * multipliers and the level name tag, so those settings keep working as documented there.
 *
 * Far From Home's other users of its tier ({@code DistanceManager.getTier}): loot bags, ore
 * scaling and its random boss encounters are left on its own linear tiers on purpose. This
 * change is about monster difficulty only.
 *
 * With {@code [farfromhome] enabled = false} in omnifix-common.toml the original handler runs
 * untouched.
 */
@Mixin(value = MonsterScalingSystem.class, remap = false)
public abstract class FarFromHomeBandsMixin {
   @Inject(method = "onEntityJoinLevel", at = @At("HEAD"), cancellable = true, require = 1)
   private static void omnifix$bands(EntityJoinLevelEvent event, CallbackInfo ci) {
      if (FarFromHomeBands.enabled()) {
         FarFromHomeBands.onJoin(event);
         ci.cancel();
      }
   }
}
