package com.thee.the_e.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.thee.the_e.settlement.Claims;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.state.BlockState;

// A DISPENSER OUTSIDE A CLAIM DOES NOTHING FACING INTO IT (thee 1.72.0, gonkhub/gonkas-mc-nations#110).
//
// A dispenser empties buckets, lights fires, places TNT and shears sheep in the block in front of
// it, with no player and no event for a claim to refuse. Parked against a border it did all of that
// inside the claim. Now one standing outside the claim it faces into does not fire at all; one
// inside the claim works as before, and so does every dispenser on open ground. A dropper is its
// own method and only moves items, so it is left alone. See settlement/ClaimBorders.
@Mixin(DispenserBlock.class)
public abstract class DispenserClaimMixin {

    @Inject(method = "dispenseFrom", at = @At("HEAD"), cancellable = true)
    private void thee$notIntoClaims(ServerLevel level, BlockState state, BlockPos pos, CallbackInfo ci) {
        if (state.hasProperty(DispenserBlock.FACING)
                && Claims.crosses(level, pos, pos.relative(state.getValue(DispenserBlock.FACING)))) {
            ci.cancel();
        }
    }
}
