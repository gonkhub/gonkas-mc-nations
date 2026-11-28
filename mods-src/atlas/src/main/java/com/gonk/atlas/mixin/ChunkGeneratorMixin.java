package com.gonk.atlas.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.gonk.atlas.world.PlantRegions;
import com.gonk.atlas.world.PresetFeatures;
import com.gonk.atlas.world.RegionStone;

import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;

// A preset's late stone (see RegionStone), then region plants the chunk's biome would not have
// placed. After all of vanilla's decoration, so a supplied plant finds the ground, trees and other
// plants already there, as a native one does.
@Mixin(ChunkGenerator.class)
public abstract class ChunkGeneratorMixin {
    @Inject(method = "applyBiomeDecoration", at = @At("TAIL"))
    private void atlas$supplyPlants(WorldGenLevel level, ChunkAccess chunk, StructureManager structures,
            CallbackInfo ci) {
        final ChunkGenerator self = (ChunkGenerator) (Object) this;
        if (self instanceof NoiseBasedChunkGenerator noise) {
            RegionStone.applyLate(level, chunk, noise.generatorSettings().value().defaultBlock());
        }
        PlantRegions.supply(level, chunk, self);
        PresetFeatures.place(level, chunk, self);
    }
}
