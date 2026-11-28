package com.gonk.omnifix.mixin;

import com.gonk.omnifix.support.WindmillAltitude;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.simibubi.create.content.contraptions.bearing.MechanicalBearingBlockEntity;
import com.simibubi.create.content.contraptions.bearing.WindmillBearingBlockEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Create windmills turn faster the higher up their bearing is placed. A gameplay tweak, not a
 * fix: asked for directly ("let create windmills get bonus rpm the higher up they are placed").
 *
 * <p>{@code WindmillBearingBlockEntity.getGeneratedSpeed()} in Create 6.0.10 has three returns:
 *
 * <pre>{@code
 * if (!running) return 0;
 * if (movedContraption == null) return lastGeneratedSpeed;
 * int sails = contraption.getSailBlocks() / windmillSailsPerRPM;
 * return Mth.clamp(sails, 1, 16) * getAngleSpeedDirection();
 * }</pre>
 *
 * <p>Only the last one is computed from sails, so only it is scaled. The middle one must be left
 * alone: {@code lastGeneratedSpeed} is a cache of an earlier return of this same method (written
 * back by {@code updateGeneratedRotation}, and saved to NBT), so it already carries the bonus, and
 * scaling it again would compound the multiplier every time the bearing reloaded before its
 * contraption entity was back. The zero return needs nothing either way. The guard below checks
 * the same two fields Create checked, so "we are on the last return" is known exactly rather than
 * guessed from the value.
 *
 * <p>Why the return value and not the {@code Mth.clamp} call: the clamp yields an {@code int},
 * and the bonus is fractional. Rounding happens here instead, to whole RPM, because Create's
 * goggle and stressometer readouts show RPM as integers and a 23.4 RPM windmill would read as a
 * bug. The result is capped at Create's own {@code maxRotationSpeed} so a large configured
 * multiplier cannot make a source that the network then refuses as too fast.
 *
 * <p>Height is the bearing's own Y. It never changes while the bearing exists (a bearing that is
 * itself moved on a contraption is a new block entity when it lands), and {@code getGeneratedSpeed}
 * is re-asked whenever the windmill assembles or its sails change, so the bonus is always current
 * without anything ticking.
 *
 * <p>Extends {@link MechanicalBearingBlockEntity} only so the mixin can read the inherited
 * {@code running} and {@code movedContraption} fields as its own; nothing else uses the parent.
 */
@Mixin(WindmillBearingBlockEntity.class)
public abstract class WindmillAltitudeBonusMixin extends MechanicalBearingBlockEntity {

   private WindmillAltitudeBonusMixin(BlockEntityType<?> type, BlockPos pos, BlockState state) {
      super(type, pos, state);
   }

   @ModifyReturnValue(method = "getGeneratedSpeed", at = @At("RETURN"))
   private float omnifix$altitudeBonus(float speed) {
      if (!this.running || this.movedContraption == null || speed == 0.0F) {
         return speed;
      }
      return WindmillAltitude.scale(speed, this.getBlockPos().getY());
   }
}
