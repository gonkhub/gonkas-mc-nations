package com.gonk.atlas.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.gonk.atlas.world.PlantRegions;

import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.placement.BiomeFilter;
import net.minecraft.world.level.levelgen.placement.PlacementContext;

// While PlantRegions is supplying a rolled plant to a chunk whose biome does not carry it, the
// plant's own `minecraft:biome` placement filter would refuse it - that refusal is the whole
// reason it is being supplied. Every other check in the placed feature still runs.
@Mixin(BiomeFilter.class)
public abstract class BiomeFilterMixin {
    @Inject(method = "shouldPlace", at = @At("HEAD"), cancellable = true)
    private void atlas$supplyPlant(PlacementContext context, RandomSource random, BlockPos pos,
            CallbackInfoReturnable<Boolean> cir) {
        if (PlantRegions.supplying()) {
            cir.setReturnValue(true);
        }
    }
}
