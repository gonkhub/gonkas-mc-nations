package com.gonk.atlas.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.gonk.atlas.world.PresetStructures;

import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.StructureSet;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;

// A region preset's structure rules: a structure the preset blocks never starts in the region.
// See PresetStructures.
@Mixin(ChunkGenerator.class)
public abstract class StructureGateMixin {
    @Inject(method = "tryGenerateStructure", at = @At("HEAD"), cancellable = true)
    private void atlas$presetStructures(StructureSet.StructureSelectionEntry entry, StructureManager structures,
            RegistryAccess access, RandomState random, StructureTemplateManager templates, long seed,
            ChunkAccess chunk, ChunkPos pos, SectionPos section, CallbackInfoReturnable<Boolean> cir) {
        if (PresetStructures.blocked((ChunkGenerator) (Object) this, entry.structure(), pos)) {
            cir.setReturnValue(false);
        }
    }
}
