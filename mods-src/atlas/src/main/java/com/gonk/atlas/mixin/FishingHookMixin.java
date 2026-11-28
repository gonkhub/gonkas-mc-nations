package com.gonk.atlas.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.gonk.atlas.spawn.RegionSpawning;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.projectile.FishingHook;

// Fishing grounds (#40): the wait for a fish counts down twice as fast. (Tide's own hook is the
// same idea, in TideHookMixin.)
@Mixin(FishingHook.class)
public abstract class FishingHookMixin {
    @Shadow
    private int timeUntilLured;

    @Inject(method = "catchingFish", at = @At("HEAD"))
    private void atlas$fishingGrounds(BlockPos pos, CallbackInfo ci) {
        final FishingHook self = (FishingHook) (Object) this;
        // The region is looked up once a second, not every tick.
        if (self.tickCount % 20 == 1) {
            atlas$grounds = RegionSpawning.at(self.level(), pos.getX(), pos.getZ()).hasBoon("fishing_grounds");
        }
        if (atlas$grounds && timeUntilLured > 1) {
            timeUntilLured--;
        }
    }

    @org.spongepowered.asm.mixin.Unique
    private boolean atlas$grounds;
}
