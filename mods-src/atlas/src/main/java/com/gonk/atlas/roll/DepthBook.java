package com.gonk.atlas.roll;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.geo.AtlasGeometry;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

// Which seas keep today's flat floor (#59). Written ONCE, the first time a world starts with sea
// depth: every sea with a chunk on disk at that moment was explored before depth existed, and keeps
// its floor forever, so no deep cut ever meets old flat chunks of the same sea. Seas reached later
// generate deep from their first chunk, so they need no record. A new world has nothing explored.
// Kept in <world>/data/atlas_depth.dat.
//
// VALLEYS (#64). Trenches were first cut as broad valleys and are now steep ravines. Every sea
// with a chunk on disk inside its trench's band when the ravine arrives keeps the valley, so a
// trench already partly generated never meets a ravine-shaped neighbour. Recorded once, the first
// start that has no "valleys" list, beside the explored seas.
public final class DepthBook {
    private static final String FILE = "atlas_depth.dat";

    private final Set<Long> explored;
    private final Set<Long> valleys;

    private DepthBook(Set<Long> explored, Set<Long> valleys) {
        this.explored = explored;
        this.valleys = valleys;
    }

    public static DepthBook none() {
        return new DepthBook(Set.of(), Set.of());
    }

    // True when the sea's trench is a ravine, false when it keeps the old valley.
    public boolean steep(AtlasGeometry.Sea sea) {
        return !valleys.contains(SeaBook.key(sea.i(), sea.j()));
    }

    public int valleyCount() {
        return valleys.size();
    }

    // True when the sea may be cut deeper.
    public boolean deepens(AtlasGeometry.Sea sea) {
        return !sea.home() && !explored.contains(SeaBook.key(sea.i(), sea.j()));
    }

    public int exploredCount() {
        return explored.size();
    }

    public static DepthBook open(MinecraftServer server, AtlasGeometry geometry) {
        final Path root = server.getWorldPath(LevelResource.ROOT);
        final Path file = root.resolve("data").resolve(FILE);
        if (Files.exists(file)) {
            final CompoundTag tag;
            try {
                tag = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
            } catch (Exception e) {
                throw new IllegalStateException("[atlas] " + file + " could not be read - refusing to start, "
                        + "because without it explored seas would be cut deep next to their old chunks", e);
            }
            final Set<Long> set = new HashSet<>();
            for (long k : tag.getLongArray("explored")) {
                set.add(k);
            }
            if (tag.contains("valleys")) {
                final Set<Long> valleys = new HashSet<>();
                for (long k : tag.getLongArray("valleys")) {
                    valleys.add(k);
                }
                Atlas.LOGGER.info("[atlas] depth book: {} seas keep their old floor, {} keep valley trenches",
                        set.size(), valleys.size());
                return new DepthBook(Set.copyOf(set), Set.copyOf(valleys));
            }
            final Set<Long> valleys = valleysOnDisk(root, geometry);
            valleys.removeAll(set);
            tag.putLongArray("valleys", valleys.stream().mapToLong(Long::longValue).toArray());
            write(file, tag);
            Atlas.LOGGER.info("[atlas] ravine trenches arrive: {} seas with chunks keep valley trenches",
                    valleys.size());
            return new DepthBook(Set.copyOf(set), Set.copyOf(valleys));
        }
        final int[] chunks = new int[1];
        final Set<Long> set = seasOnDisk(root, geometry, chunks);
        final CompoundTag tag = new CompoundTag();
        tag.putLongArray("explored", set.stream().mapToLong(Long::longValue).toArray());
        // Every sea with chunks is explored, so none of them is cut at all: no valleys to keep.
        tag.putLongArray("valleys", new long[0]);
        write(file, tag);
        Atlas.LOGGER.info("[atlas] sea depth arrives: {} chunks scanned, {} explored seas keep their old floor",
                chunks[0], set.size());
        return new DepthBook(Set.copyOf(set), Set.of());
    }

    // Every sea with a chunk on disk.
    private static Set<Long> seasOnDisk(Path root, AtlasGeometry geometry, int[] chunks) {
        final Set<Long> set = new HashSet<>();
        chunks[0] = RuleBook.forEachChunk(root.resolve("region"), (cx, cz) -> {
            final AtlasGeometry.Sea sea = geometry.sea(cx * 16 + 8, cz * 16 + 8);
            if (sea != null) {
                set.add(SeaBook.key(sea.i(), sea.j()));
            }
        });
        return set;
    }

    // Every trench sea with a chunk on disk inside its trench's band: a chunk the old valley cut.
    private static Set<Long> valleysOnDisk(Path root, AtlasGeometry geometry) {
        final Set<Long> set = new HashSet<>();
        RuleBook.forEachChunk(root.resolve("region"), (cx, cz) -> {
            for (int k = 0; k < 5; k++) {
                final double x = cx * 16 + (k == 0 ? 8 : k % 2 == 1 ? 0 : 15);
                final double z = cz * 16 + (k == 0 ? 8 : k < 3 ? 0 : 15);
                if (com.gonk.atlas.geo.SeaDepth.inValley(geometry, x, z)) {
                    final AtlasGeometry.Sea sea = geometry.sea(x, z);
                    if (sea != null) {
                        set.add(SeaBook.key(sea.i(), sea.j()));
                    }
                    return;
                }
            }
        });
        return set;
    }

    private static void write(Path file, CompoundTag tag) {
        try {
            Files.createDirectories(file.getParent());
            final Path tmp = file.resolveSibling(FILE + ".tmp");
            NbtIo.writeCompressed(tag, tmp);
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new IllegalStateException("[atlas] could not write " + file + " - refusing to start, "
                    + "because the explored seas would be forgotten on the next restart", e);
        }
    }
}
