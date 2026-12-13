package com.thee.the_e.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.simibubi.create.content.contraptions.actors.roller.RollerMovementBehaviour;
import com.simibubi.create.content.contraptions.behaviour.MovementContext;
import com.thee.the_e.settlement.Claims;

import net.minecraft.core.BlockPos;

// THE ROLLER, under BreakerClaimMixin's rule (thee 1.72.0, gonkhub/gonkas-mc-nations#110). It
// overrides where breaking starts and ends, and it also paves: triggerPaver lays blocks. All three
// are refused on a claim the contraption was not assembled in.
@Mixin(value = RollerMovementBehaviour.class, remap = false)
public abstract class RollerClaimMixin {

    @Inject(method = {"visitNewPosition", "destroyBlock", "triggerPaver"}, at = @At("HEAD"), cancellable = true)
    private void thee$notInClaims(MovementContext context, BlockPos pos, CallbackInfo ci) {
        if (context != null && context.world != null && context.contraption != null
                && Claims.crosses(context.world, context.contraption.anchor, pos)) {
            ci.cancel();
        }
    }
}
