package com.gonk.atlas.mixin;

import java.util.function.Predicate;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.gonk.atlas.world.MonumentDepth;

import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

// Structures tagged atlas:sinks_to_sea_floor sit on the deep sea floor (#65). See MonumentDepth.
@Mixin(Structure.class)
public abstract class StructureSinkMixin {
    @Inject(method = "generate", at = @At("RETURN"))
    private void atlas$sink(RegistryAccess access, ChunkGenerator generator, BiomeSource biomes, RandomState random,
            StructureTemplateManager templates, long seed, ChunkPos pos, int references, LevelHeightAccessor height,
            Predicate<Holder<Biome>> validBiome, CallbackInfoReturnable<StructureStart> cir) {
        final StructureStart start = cir.getReturnValue();
        if (!start.isValid()) {
            return;
        }
        final var registry = access.registryOrThrow(Registries.STRUCTURE);
        final var key = registry.getResourceKey((Structure) (Object) this);
        if (key.isPresent() && registry.getHolderOrThrow(key.get()).is(MonumentDepth.SINKS)) {
            MonumentDepth.sink(start);
        }
    }
}
