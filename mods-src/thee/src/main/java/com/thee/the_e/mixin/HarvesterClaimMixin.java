package com.thee.the_e.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.simibubi.create.content.contraptions.actors.harvester.HarvesterMovementBehaviour;
import com.simibubi.create.content.contraptions.behaviour.MovementContext;
import com.thee.the_e.settlement.Claims;

import net.minecraft.core.BlockPos;

// THE HARVESTER, under BreakerClaimMixin's rule (thee 1.72.0, gonkhub/gonkas-mc-nations#110): a
// harvester on a contraption reaps a claim's crops only if the contraption was assembled there.
@Mixin(value = HarvesterMovementBehaviour.class, remap = false)
public abstract class HarvesterClaimMixin {

    @Inject(method = "visitNewPosition", at = @At("HEAD"), cancellable = true)
    private void thee$notInClaims(MovementContext context, BlockPos pos, CallbackInfo ci) {
        if (context != null && context.world != null && context.contraption != null
                && Claims.crosses(context.world, context.contraption.anchor, pos)) {
            ci.cancel();
        }
    }
}
