package com.gonk.atlas.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.gonk.atlas.world.TerraBlenderLayout;

import net.minecraft.world.level.biome.Climate;

// One TerraBlender layout per region. See TerraBlenderLayout.
//
// getUniqueness(III)I is not a vanilla method: TerraBlender's MixinParameterList adds it to
// Climate.ParameterList. This mixin runs at a higher priority, so it is applied after
// TerraBlender's and finds the method merged in. Without TerraBlender the method does not exist
// and require = 0 lets the injection quietly not apply.
@Mixin(value = Climate.ParameterList.class, priority = 1500)
public abstract class ClimateParameterListMixin {
    @Inject(method = "getUniqueness(III)I", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void atlas$lockLayout(int x, int y, int z, CallbackInfoReturnable<Integer> cir) {
        final int table = TerraBlenderLayout.pick(this, x, z);
        if (table >= 0) {
            cir.setReturnValue(table);
        }
    }
}
