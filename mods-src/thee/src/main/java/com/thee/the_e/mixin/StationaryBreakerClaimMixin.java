package com.thee.the_e.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.simibubi.create.content.kinetics.base.BlockBreakingKineticBlockEntity;
import com.thee.the_e.settlement.Claims;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

// A DRILL OR SAW STANDING OUTSIDE A CLAIM DOES NOT BREAK THE BLOCK IN FRONT OF IT
// (thee 1.72.0, gonkhub/gonkas-mc-nations#110). Set on a border facing in, a powered drill used
// to chew through the claim one block at a time. canBreak is where it asks whether its target can
// be broken at all (6.0.10 bytecode); a target in a claim it does not stand in cannot.
@Mixin(value = BlockBreakingKineticBlockEntity.class, remap = false)
public abstract class StationaryBreakerClaimMixin {

    @Shadow
    protected abstract BlockPos getBreakingPos();

    @Inject(method = "canBreak", at = @At("HEAD"), cancellable = true)
    private void thee$notIntoClaims(BlockState state, float hardness, CallbackInfoReturnable<Boolean> cir) {
        final BlockEntity self = (BlockEntity) (Object) this;
        final BlockPos target = getBreakingPos();
        if (self.getLevel() != null && target != null && Claims.crosses(self.getLevel(), self.getBlockPos(), target)) {
            cir.setReturnValue(false);
        }
    }
}
