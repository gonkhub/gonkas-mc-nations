package com.gonk.atlas.compat;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.gonk.atlas.spawn.RegionSpawning;
import com.simibubi.create.content.contraptions.bearing.WindmillBearingBlockEntity;

// High winds (#40): Create windmills in the region turn half again as fast. Multiplies whatever the
// speed already is, so it stacks with omnifix's altitude bonus.
@Mixin(value = WindmillBearingBlockEntity.class, remap = false)
public abstract class WindmillBoonMixin {
    @Inject(method = "getGeneratedSpeed", at = @At("RETURN"), cancellable = true)
    private void atlas$highWinds(CallbackInfoReturnable<Float> cir) {
        final net.minecraft.world.level.block.entity.BlockEntity self = (net.minecraft.world.level.block.entity.BlockEntity) (Object) this;
        if (self.getLevel() != null && RegionSpawning.at(self.getLevel(), self.getBlockPos().getX(),
                self.getBlockPos().getZ()).hasBoon("high_winds")) {
            cir.setReturnValue(cir.getReturnValue() * 1.5f);
        }
    }
}
