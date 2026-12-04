package com.gonk.atlas.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.gonk.atlas.world.RegionStone;
import com.gonk.atlas.world.RegionSurface;
import com.gonk.atlas.world.SeaBed;

import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;

// Region stone, surface and seabeds. See RegionStone for why they run here.
@Mixin(NoiseBasedChunkGenerator.class)
public abstract class NoiseBasedChunkGeneratorMixin {
    @Inject(method = "buildSurface(Lnet/minecraft/server/level/WorldGenRegion;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/chunk/ChunkAccess;)V",
            at = @At("TAIL"))
    private void atlas$regionStone(WorldGenRegion region, StructureManager structures, RandomState random,
            ChunkAccess chunk, CallbackInfo ci) {
        final NoiseBasedChunkGenerator self = (NoiseBasedChunkGenerator) (Object) this;
        RegionStone.apply(region, chunk, self.generatorSettings().value().defaultBlock());
        RegionSurface.apply(region, chunk);
        SeaBed.apply(region, chunk);
    }
}
