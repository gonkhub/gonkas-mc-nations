package com.gonk.omnifix.mixin;

import com.simibubi.create.foundation.blockEntity.behaviour.scrollValue.ScrollValueBehaviour;
import dev.lopyluna.dndesires.content.blocks.kinetics.omni_speed_controller.OmniSpeedControllerBE;
import net.minecraft.core.Direction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The Omni Speed Controller derives its gear ratio by dividing its target speed by its own
 * speed. It uses {@code getSpeed()}, which {@code KineticBlockEntity} forces to zero while the
 * network is overstressed or the tick rate is frozen, so the ratio becomes Infinity.
 *
 * {@code RotationPropagator#getConveyedSpeed} multiplies {@code getTheoreticalSpeed()} (which
 * ignores overstress and stays non-zero) by that ratio, so any propagation pass that happens to
 * land while the network is overstressed conveys an infinite speed. The propagator answers that
 * by calling {@code destroyBlock} on the neighbours, which pops the shafts and cogwheels
 * attached to the controller.
 *
 * Dividing by {@code getTheoreticalSpeed()} instead makes the ratio independent of overstress:
 * conveyed speed becomes {@code theoretical * (target / theoretical) == target}, which is what
 * the controller meant in the first place. Behaviour is identical whenever the network is not
 * overstressed, because the two speeds are equal there.
 */
@Mixin(OmniSpeedControllerBE.class)
public abstract class OmniSpeedControllerBEMixin {
   @Shadow
   public ScrollValueBehaviour targetSpeed;

   @Inject(method = "getRotationSpeedModifier", at = @At("HEAD"), cancellable = true, require = 1)
   private void omnifix$divideByTheoreticalSpeed(Direction face, CallbackInfoReturnable<Float> cir) {
      OmniSpeedControllerBE self = (OmniSpeedControllerBE) (Object) this;
      if (!self.hasSource() || face == self.getSourceFacing()) {
         cir.setReturnValue(1.0F);
         return;
      }

      float speed = self.getTheoreticalSpeed();
      if (speed == 0.0F || !Float.isFinite(speed) || this.targetSpeed == null) {
         cir.setReturnValue(1.0F);
         return;
      }

      float modifier = (float) this.targetSpeed.value / speed;
      cir.setReturnValue(Float.isFinite(modifier) ? modifier : 1.0F);
   }
}
