package com.thee.the_e.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.simibubi.create.content.contraptions.behaviour.MovementContext;
import com.simibubi.create.content.kinetics.base.BlockBreakingMovementBehaviour;
import com.thee.the_e.settlement.Claims;

import net.minecraft.core.BlockPos;

// A MOVING DRILL OR SAW BREAKS A CLAIM'S BLOCKS ONLY IF IT WAS BUILT THERE
// (thee 1.72.0, gonkhub/gonkas-mc-nations#110).
//
// Drills, saws, ploughs and rollers on a piston, a bearing, a cart, a train or a gantry break
// whatever they pass through with no player behind them (BlockHelper.destroyBlock with a null
// player posts no event). A machine is judged by where it was ASSEMBLED - the contraption's
// anchor, which never moves - so a claim's own tunnel bore or tree farm works on its own ground
// and a stranger's train cannot drill through it. Same rule as Claims.crosses everywhere else.
//
// visitNewPosition is where breaking starts and destroyBlock where it ends (6.0.10 bytecode);
// both are hooked, the second so that nothing already under way finishes. The roller and the
// harvester have methods of their own: RollerClaimMixin, HarvesterClaimMixin.
@Mixin(value = BlockBreakingMovementBehaviour.class, remap = false)
public abstract class BreakerClaimMixin {

    @Inject(method = "visitNewPosition", at = @At("HEAD"), cancellable = true)
    private void thee$noStartInClaims(MovementContext context, BlockPos pos, CallbackInfo ci) {
        if (thee$crosses(context, pos)) {
            ci.cancel();
        }
    }

    @Inject(method = "destroyBlock", at = @At("HEAD"), cancellable = true)
    private void thee$noBreakInClaims(MovementContext context, BlockPos pos, CallbackInfo ci) {
        if (thee$crosses(context, pos)) {
            ci.cancel();
        }
    }

    private static boolean thee$crosses(MovementContext context, BlockPos pos) {
        return context != null && context.world != null && context.contraption != null
                && Claims.crosses(context.world, context.contraption.anchor, pos);
    }
}
