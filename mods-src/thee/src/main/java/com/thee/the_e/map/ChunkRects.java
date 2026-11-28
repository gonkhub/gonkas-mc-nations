package com.thee.the_e.map;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import net.minecraft.world.level.ChunkPos;

// Turns a set of claimed chunks into a small number of rectangles covering exactly them.
//
// WHY THIS EXISTS INSTEAD OF AN OUTLINE TRACER. MAP.md's plan was one `ShapeMarker` per
// contiguous piece of an empire, with `getHoles()` punched for foreign enclaves. That needs
// connected-component labelling AND rectilinear boundary tracing AND hole detection and
// association — three fiddly geometry passes, each with its own degenerate cases (a one-chunk
// isthmus, a hole touching the outer boundary at a corner, a ring one chunk wide).
//
// A filled region on a square grid does not need any of that. Cover it with abutting
// rectangles, fill each, and draw no outline: adjacent rectangles share an edge exactly, so
// the union reads as one filled shape. Everything the tracer was for falls out for free —
//
//   scattered empires     separate rectangles, no component pass needed
//   enclaves and holes     simply not covered, so what is underneath shows through
//   concave shapes         covered by several rectangles like any other
//
// The cost is giving up a crisp border line around each empire, which is a real loss and is
// stated rather than hidden. It is the right trade for a first version: `mapcolonies` already
// draws per-colony borders in-game, so the thing missing everywhere is the EMPIRE FILL, and
// this gets it correct rather than getting it outlined and wrong.
//
// THE ALGORITHM is maximal horizontal runs merged downward:
//
//   1. take the topmost-leftmost chunk not yet covered
//   2. extend right while chunks are in the set and uncovered  -> a run
//   3. extend that whole run downward while every chunk of the row below matches
//   4. emit the rectangle, mark it covered, repeat
//
// Greedy, so not provably minimal, but for the shapes this actually meets — colony claims are
// grown from a square around a town hall — it collapses a 20x20 claim to a single rectangle,
// which is the case that matters. A pathological checkerboard would emit one rectangle per
// chunk, which is correct, just not pretty; territory is never a checkerboard.
public final class ChunkRects {

    // A rectangle of chunks, inclusive on both ends. Chunk coordinates, not blocks — the
    // caller multiplies by 16, because only it knows whether BlueMap wants the far edge
    // inclusive or exclusive.
    public record Rect(int minChunkX, int minChunkZ, int maxChunkX, int maxChunkZ) {
        public int chunkCount() {
            return (maxChunkX - minChunkX + 1) * (maxChunkZ - minChunkZ + 1);
        }
    }

    private ChunkRects() {
    }

    public static List<Rect> cover(Set<ChunkPos> chunks) {
        if (chunks.isEmpty()) {
            return List.of();
        }
        // Sorted so the sweep is deterministic: the same claim must produce the same
        // rectangles every pass, or the map would churn its markers for no reason and every
        // BlueMap update would rewrite the whole set.
        final List<ChunkPos> order = new ArrayList<>(chunks);
        order.sort((a, b) -> a.z != b.z ? Integer.compare(a.z, b.z) : Integer.compare(a.x, b.x));

        final Set<ChunkPos> remaining = new HashSet<>(chunks);
        final List<Rect> rects = new ArrayList<>();

        for (ChunkPos start : order) {
            if (!remaining.contains(start)) {
                continue;
            }
            // 2. widen
            int maxX = start.x;
            while (remaining.contains(new ChunkPos(maxX + 1, start.z))) {
                maxX++;
            }
            // 3. deepen, but only while the WHOLE run matches — a partial row would make the
            // rectangle cover ground nobody claimed.
            int maxZ = start.z;
            while (rowMatches(remaining, start.x, maxX, maxZ + 1)) {
                maxZ++;
            }
            for (int z = start.z; z <= maxZ; z++) {
                for (int x = start.x; x <= maxX; x++) {
                    remaining.remove(new ChunkPos(x, z));
                }
            }
            rects.add(new Rect(start.x, start.z, maxX, maxZ));
        }
        return rects;
    }

    private static boolean rowMatches(Set<ChunkPos> remaining, int fromX, int toX, int z) {
        for (int x = fromX; x <= toX; x++) {
            if (!remaining.contains(new ChunkPos(x, z))) {
                return false;
            }
        }
        return true;
    }
}
