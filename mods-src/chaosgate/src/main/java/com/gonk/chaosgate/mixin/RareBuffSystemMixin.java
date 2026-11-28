package com.gonk.chaosgate.mixin;

import com.bleepz.farfromhome.RareBuffSystem;
import com.gonk.chaosgate.ChaosGate;
import com.gonk.chaosgate.ChaosGateConfig;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.monster.Monster;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Far From Home rolls {@code rareBuffChance} on every monster spawn regardless of where that
 * spawn is, and a hit grants {@code MobEffects.GLOWING} at duration -1 plus one to three more
 * infinite effects drawn from a pool that includes Strength, Resistance, Regeneration, Health
 * Boost and Absorption. Nothing is sent to chat - the mod only writes a line to the server log -
 * so the player meets a permanently glowing, heavily buffed mob with no warning.
 *
 * Suppressing the handler at HEAD leaves the mob an ordinary mob. It does not interfere with
 * {@code MonsterScalingSystem}, which is a separate subscriber, so normal distance scaling still
 * applies inside the gate.
 */
@Mixin(RareBuffSystem.class)
public class RareBuffSystemMixin {
   @Inject(method = "onEntityJoinLevel", at = @At("HEAD"), cancellable = true, require = 1)
   private static void chaosgate$gateRareBuffs(EntityJoinLevelEvent event, CallbackInfo ci) {
      if (event.getLevel().isClientSide() || !ChaosGateConfig.gateRareBuffs()) {
         return;
      }

      Entity entity = event.getEntity();
      if (!(entity instanceof Monster)) {
         return;
      }

      int blocks = ChaosGate.blocksFromSpawn(entity);
      if (ChaosGate.suppressed(blocks, ChaosGateConfig.rareBuffGate(), ChaosGateConfig.rampWidth())) {
         ci.cancel();
      }
   }
}
