package com.gonk.atlas.compat;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.gonk.atlas.spawn.RegionSpawning;
import com.simibubi.create.content.kinetics.waterwheel.WaterWheelBlockEntity;

// Swift rivers (#40): Create water wheels (large ones too) in the region turn half again as fast.
@Mixin(value = WaterWheelBlockEntity.class, remap = false)
public abstract class WaterWheelBoonMixin {
    @Inject(method = "getGeneratedSpeed", at = @At("RETURN"), cancellable = true)
    private void atlas$swiftRivers(CallbackInfoReturnable<Float> cir) {
        final net.minecraft.world.level.block.entity.BlockEntity self = (net.minecraft.world.level.block.entity.BlockEntity) (Object) this;
        if (self.getLevel() != null && RegionSpawning.at(self.getLevel(), self.getBlockPos().getX(),
                self.getBlockPos().getZ()).hasBoon("swift_rivers")) {
            cir.setReturnValue(cir.getReturnValue() * 1.5f);
        }
    }
}
