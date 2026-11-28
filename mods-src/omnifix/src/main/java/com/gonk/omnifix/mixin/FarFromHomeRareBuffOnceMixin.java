package com.gonk.omnifix.mixin;

import com.bleepz.farfromhome.RareBuffSystem;

import net.minecraft.nbt.CompoundTag;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Far From Home's "rare monster" buffs roll once per monster, not once per chunk load
 * (gonkhub/gonkas-mc-nations#45).
 *
 * {@code RareBuffSystem.onEntityJoinLevel} rolls {@code rareBuffChance} (3%) for every Monster
 * that joins a level, with no check for one loaded from disk or already buffed - the same bug the
 * band handler fixed for levels in 1.7.0 ({@code FarFromHomeBands}). Its buffs are infinite
 * potion effects, so a monster that never despawns rolled again on every reload and kept
 * collecting them. We mark a monster the first time it reaches the roll and skip it after that.
 * Monsters saved before this patch have no mark and get one last roll, then never again.
 */
@Mixin(value = RareBuffSystem.class, remap = false)
public abstract class FarFromHomeRareBuffOnceMixin {
   private static final String ROLLED_TAG = "omnifix:ffh_rare_rolled";

   @Inject(method = "onEntityJoinLevel", at = @At("HEAD"), cancellable = true, require = 1)
   private static void omnifix$once(EntityJoinLevelEvent event, CallbackInfo ci) {
      if (event.getLevel().isClientSide()) {
         return;
      }
      final CompoundTag data = event.getEntity().getPersistentData();
      if (data.getBoolean(ROLLED_TAG)) {
         ci.cancel();
         return;
      }
      data.putBoolean(ROLLED_TAG, true);
   }
}
