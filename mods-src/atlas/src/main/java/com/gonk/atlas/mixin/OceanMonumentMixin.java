package com.gonk.atlas.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.gonk.atlas.world.MonumentDepth;

import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.PiecesContainer;
import net.minecraft.world.level.levelgen.structure.structures.OceanMonumentStructure;

// Ocean monuments sit on the deep sea floor (#65). See MonumentDepth.
@Mixin(OceanMonumentStructure.class)
public abstract class OceanMonumentMixin {
    @Inject(method = "createTopPiece", at = @At("RETURN"))
    private static void atlas$sink(ChunkPos pos, WorldgenRandom random, CallbackInfoReturnable<StructurePiece> cir) {
        final StructurePiece piece = cir.getReturnValue();
        MonumentDepth.move(piece, MonumentDepth.shift(piece.getBoundingBox()));
    }

    // The saved base says how far this monument was moved; the rebuilt rooms follow it.
    @Inject(method = "regeneratePiecesAfterLoad", at = @At("RETURN"))
    private static void atlas$keepDepth(ChunkPos pos, long seed, PiecesContainer saved,
            CallbackInfoReturnable<PiecesContainer> cir) {
        final PiecesContainer rebuilt = cir.getReturnValue();
        if (saved.isEmpty() || rebuilt.isEmpty()) {
            return;
        }
        MonumentDepth.move(rebuilt.pieces().get(0), saved.pieces().get(0).getBoundingBox().minY() - MonumentDepth.BASE);
    }
}
