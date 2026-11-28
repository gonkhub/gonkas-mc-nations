package com.gonk.chaosgate.mixin;

import com.bleepz.farfromhome.MonsterScalingSystem;
import com.gonk.chaosgate.ChaosGate;
import com.gonk.chaosgate.ChaosGateConfig;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Monster;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The 1024 fix.
 *
 * {@code MonsterScalingSystem#applyLevelScaling} reads {@code max_health}'s base value,
 * multiplies it by {@code 1 + level * healthScalingPerLevel} and writes it straight back with
 * {@code setBaseValue}. Because it rewrites the base rather than adding a modifier, and because
 * it runs on every {@code Monster} with no exclusion for hand-tuned mobs, a mod boss sitting at
 * 350-800 base health gets multiplied along with the zombies. Vanilla declares
 * {@code minecraft:generic.max_health} as {@code RangedAttribute(20.0, 1.0, 1024.0)}, so
 * anything that overshoots is silently clamped and reads as exactly 1024 - at any distance from
 * spawn, tier 0 included.
 *
 * Cancelling at HEAD for those mobs skips {@code applyLevelScaling}, {@code applyGear} and
 * {@code applyVisualIndicator} together, which is what we want: a boss should keep its designed
 * health and should not pick up Far From Home's tier gear or a "[Lv N]" nametag either. Past the
 * gate distance it scales like everything else, clamp included, because that is the intended
 * far-out behaviour.
 */
@Mixin(MonsterScalingSystem.class)
public class MonsterScalingSystemMixin {
   @Inject(method = "onEntityJoinLevel", at = @At("HEAD"), cancellable = true, require = 1)
   private static void chaosgate$leaveTunedMobsAlone(EntityJoinLevelEvent event, CallbackInfo ci) {
      if (event.getLevel().isClientSide() || !ChaosGateConfig.protectTunedMobs()) {
         return;
      }

      if (!(event.getEntity() instanceof Monster monster)) {
         return;
      }

      AttributeInstance health = monster.getAttribute(Attributes.MAX_HEALTH);
      if (health == null || health.getBaseValue() <= ChaosGateConfig.tunedBaseHealth()) {
         return;
      }

      if (ChaosGate.blocksFromSpawn(monster) < ChaosGateConfig.tunedMobGate()) {
         ci.cancel();
      }
   }
}
