package com.thee.the_e.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.thee.the_e.settlement.Claims;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FlowingFluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.LavaFluid;

// WATER AND LAVA DO NOT FLOW INTO A CLAIM (thee 1.72.0, gonkhub/gonkas-mc-nations#110).
//
// A source poured one block outside the border used to run in over the claim's fields and set its
// houses alight. FlowingFluid.spreadTo is the one place a fluid moves into the next block, down or
// sideways (LavaFluid overrides it to make stone where lava falls on water, so it is hooked too).
// `direction` is the way the fluid moves, so the block it comes from is one step back. A fluid
// inside a claim flows within it, and out of it, as before. See settlement/ClaimBorders.
@Mixin({FlowingFluid.class, LavaFluid.class})
public abstract class FluidClaimMixin {

    @Inject(method = "spreadTo", at = @At("HEAD"), cancellable = true)
    private void thee$staysOutOfClaims(LevelAccessor level, BlockPos pos, BlockState state, Direction direction,
            FluidState fluid, CallbackInfo ci) {
        if (level instanceof Level real && Claims.crosses(real, pos.relative(direction.getOpposite()), pos)) {
            ci.cancel();
        }
    }
}
