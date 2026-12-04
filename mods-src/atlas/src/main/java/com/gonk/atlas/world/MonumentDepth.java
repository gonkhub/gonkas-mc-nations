package com.gonk.atlas.world;

import java.util.List;

import com.gonk.atlas.mixin.MonumentBuildingAccessor;

import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces;

// Ocean monuments on the deep sea floor (#65). Vanilla builds every monument with its base at
// Y 39, which sat just above today's flat floor; in a sea the depth cut lowered (SeaFloor) it was
// left floating. A new monument is moved down so its base sits LIFT blocks over the highest floor
// under it, and its pillars reach down to the rest as they always did.
//
// Vanilla also rebuilds a monument's rooms each time it is loaded, at Y 39 again; the saved base
// says how far this one was moved, so the rebuilt one is moved the same. A monument that started
// before this keeps Y 39, so nothing already half built changes height.
//
// Structures in the atlas:sinks_to_sea_floor tag (jigsaw structures such as the Dungeons and
// Taverns monument that replaces vanilla's) are moved the same way when their start is made. A
// jigsaw start saves where its pieces are, so nothing has to be redone on load.
public final class MonumentDepth {
    public static final net.minecraft.tags.TagKey<net.minecraft.world.level.levelgen.structure.Structure> SINKS =
            net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.STRUCTURE,
                    net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(com.gonk.atlas.Atlas.MODID,
                            "sinks_to_sea_floor"));
    public static final int BASE = 39;
    static final int LIFT = 2;
    // The floor is sampled at least this often across a footprint.
    static final int SPACING = 16;

    private MonumentDepth() {
    }

    // How far down to move a vanilla monument with this footprint.
    public static int shift(BoundingBox box) {
        return shift(box, box.minY());
    }

    // How far down to move a structure whose base is at Y `base`: 0 unless all of its footprint
    // is cut deep, below the base.
    public static int shift(BoundingBox box, int base) {
        final int nx = Math.max(5, box.getXSpan() / SPACING + 1);
        final int nz = Math.max(5, box.getZSpan() / SPACING + 1);
        double high = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < nx; i++) {
            for (int j = 0; j < nz; j++) {
                final double x = box.minX() + (box.maxX() - box.minX()) * i / (nx - 1.0);
                final double z = box.minZ() + (box.maxZ() - box.minZ()) * j / (nz - 1.0);
                high = Math.max(high, SeaFloor.at(x, z));
            }
        }
        if (high >= base - LIFT) {
            return 0;
        }
        return (int) Math.ceil(high) + LIFT - base;
    }

    // A tagged structure's new start: its pieces move down together, base on the first piece.
    public static void sink(net.minecraft.world.level.levelgen.structure.StructureStart start) {
        final List<StructurePiece> pieces = start.getPieces();
        if (pieces.isEmpty()) {
            return;
        }
        final BoundingBox box = BoundingBox.encapsulatingBoxes(
                pieces.stream().map(StructurePiece::getBoundingBox)::iterator).orElse(null);
        if (box == null) {
            return;
        }
        final int dy = shift(box, pieces.get(0).getBoundingBox().minY());
        if (dy == 0) {
            return;
        }
        for (StructurePiece piece : pieces) {
            piece.move(0, dy, 0);
        }
        com.gonk.atlas.Atlas.LOGGER.debug("[atlas] structure at {} sunk {} blocks to the sea floor", start.getChunkPos(), -dy);
    }

    // Moves the monument and the rooms it keeps inside itself, which StructurePiece.move leaves.
    public static void move(StructurePiece piece, int dy) {
        if (dy == 0) {
            return;
        }
        piece.move(0, dy, 0);
        if (piece instanceof OceanMonumentPieces.MonumentBuilding building) {
            final List<StructurePiece> rooms = ((MonumentBuildingAccessor) building).atlas$rooms();
            for (StructurePiece room : rooms) {
                room.getBoundingBox().move(0, dy, 0);
            }
        }
    }
}
