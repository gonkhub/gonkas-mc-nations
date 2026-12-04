package com.gonk.atlas.mixin;

import java.util.List;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces;

// The rooms a monument keeps inside itself, so MonumentDepth can move them with it (#65).
@Mixin(OceanMonumentPieces.MonumentBuilding.class)
public interface MonumentBuildingAccessor {
    @Accessor("childPieces")
    List<StructurePiece> atlas$rooms();
}
