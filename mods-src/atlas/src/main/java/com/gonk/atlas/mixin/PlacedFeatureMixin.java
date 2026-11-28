package com.gonk.atlas.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.gonk.atlas.world.OreRegions;
import com.gonk.atlas.world.PlantRegions;

import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

// Region ore and wild-plant rolls. See OreRegions and PlantRegions for what the count means. A
// feature is either an ore, a plant, or neither, so the two checks never both apply.
@Mixin(PlacedFeature.class)
public abstract class PlacedFeatureMixin {
    @Inject(method = "placeWithBiomeCheck", at = @At("HEAD"), cancellable = true)
    private void atlas$regionOres(WorldGenLevel level, ChunkGenerator generator, RandomSource random,
            BlockPos origin, CallbackInfoReturnable<Boolean> cir) {
        final PlacedFeature self = (PlacedFeature) (Object) this;
        int times = OreRegions.times(self, level, origin);
        if (times == 1) {
            times = PlantRegions.times(self, level, origin);
        }
        if (times == 1) {
            return;
        }
        if (times <= 0) {
            cir.setReturnValue(false);
            return;
        }
        // The extra runs first; the original call below is the last one.
        OreRegions.placeExtra(self, level, generator, random, origin, times - 1);
    }
}
