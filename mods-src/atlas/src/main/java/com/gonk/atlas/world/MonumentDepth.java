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
public final class MonumentDepth {
    public static final int BASE = 39;
    static final int LIFT = 2;
    static final int SAMPLES = 5;

    private MonumentDepth() {
    }

    // How far down to move a monument with this footprint: 0 unless all of it is cut deep.
    public static int shift(BoundingBox box) {
        double high = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < SAMPLES; i++) {
            for (int j = 0; j < SAMPLES; j++) {
                final double x = box.minX() + (box.maxX() - box.minX()) * i / (SAMPLES - 1.0);
                final double z = box.minZ() + (box.maxZ() - box.minZ()) * j / (SAMPLES - 1.0);
                high = Math.max(high, SeaFloor.at(x, z));
            }
        }
        if (high >= BASE - LIFT) {
            return 0;
        }
        return (int) Math.ceil(high) + LIFT - box.minY();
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
