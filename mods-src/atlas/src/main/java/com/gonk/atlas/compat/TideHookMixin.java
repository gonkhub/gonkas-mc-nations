package com.gonk.atlas.compat;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.gonk.atlas.spawn.RegionSpawning;
import com.li64.tide.registries.entities.misc.fishing.TideFishingHook;

import net.minecraft.core.BlockPos;

// Fishing grounds (#40) for Tide's hook: the wait for a bite counts down twice as fast.
@Mixin(value = TideFishingHook.class, remap = false)
public abstract class TideHookMixin {
    @Shadow
    private int timeUntilLured;

    @Unique
    private boolean atlas$grounds;

    @Inject(method = "catchingFish", at = @At("HEAD"))
    private void atlas$fishingGrounds(BlockPos pos, CallbackInfo ci) {
        final TideFishingHook self = (TideFishingHook) (Object) this;
        if (self.tickCount % 20 == 1) {
            atlas$grounds = RegionSpawning.at(self.level(), pos.getX(), pos.getZ()).hasBoon("fishing_grounds");
        }
        if (atlas$grounds && timeUntilLured > 1) {
            timeUntilLured--;
        }
    }
}
