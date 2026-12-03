package com.gonk.atlas.compat;

import java.util.Optional;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.gonk.atlas.effects.HullTiers;
import com.maxenonyme.createsubmarine.submarine.config.HullStrengthConfig;

import net.minecraft.world.level.block.state.BlockState;

// Hull crush depth by material family (#59): Deep Seas asks this first for every hull block, on
// both sides. Blocks in no family fall through to Deep Seas' own per-block config.
@Mixin(value = HullStrengthConfig.class, remap = false)
public abstract class HullStrengthMixin {
    @Inject(method = "getFor", at = @At("HEAD"), cancellable = true)
    private static void atlas$materialFamily(BlockState state,
            CallbackInfoReturnable<Optional<HullStrengthConfig.HullProperty>> cir) {
        final HullTiers.Tier tier = HullTiers.of(state);
        if (tier != null) {
            cir.setReturnValue(Optional.of(new HullStrengthConfig.HullProperty(tier.depth, tier.chance)));
        }
    }
}
