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
//
// ICE AND SEABEDS (#70). Seas freeze less than vanilla froze them (SeaIce) and each sea has its own
// floor (SeaBed). Every sea cell with a chunk on disk when that arrives keeps vanilla's ice and
// floor, so no ice sheet or seabed ends at the edge of an old chunk. Recorded once, the first start
// that has no "ice" list; a new world has none to keep.
public final class DepthBook {
    private static final String FILE = "atlas_depth.dat";

    private final Set<Long> explored;
    private final Set<Long> valleys;
    private final Set<Long> settledCells;
    // Cells that gained chunks between the first cut in sea ice (#70) and the second (#92): they
    // keep the first cut's ice, so no ice sheet ends at the edge of one of their chunks.
    private final Set<Long> firstCutCells;
    // Cells with chunks when trenches opened to every deep sea (#94): they keep trench seas only.
    private final Set<Long> trenchSeasOnly;

    private DepthBook(Set<Long> explored, Set<Long> valleys, Set<Long> settledCells, Set<Long> firstCutCells,
            Set<Long> trenchSeasOnly) {
        this.trenchSeasOnly = trenchSeasOnly;
        this.explored = explored;
        this.valleys = valleys;
        this.settledCells = settledCells;
        this.firstCutCells = firstCutCells;
    }

    public static DepthBook none() {
        return new DepthBook(Set.of(), Set.of(), Set.of(), Set.of(), Set.of());
    }

    // True when this sea follows the rule that any deep sea can have trenches (#94): it had no
    // chunks when that arrived.
    public boolean trenchAnywhere(com.gonk.atlas.geo.AtlasGeometry.Sea sea) {
        return !trenchSeasOnly.contains(SeaBook.key(sea.i(), sea.j()));
    }

    // True when this sea cell had chunks when the second cut in sea ice arrived (#92) but not when
    // the first did: its water keeps the first cut's ice.
    public boolean firstCut(int i, int j) {
        return firstCutCells.contains(SeaBook.key(i, j));
    }

    // True when this sea cell had chunks when #70 arrived: its water keeps vanilla's ice (SeaIce) and
    // its floor keeps the surface rules' blocks (SeaBed).
    public boolean settled(int i, int j) {
        return settledCells.contains(SeaBook.key(i, j));
    }

    public int settledCount() {
        return settledCells.size();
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
        final CompoundTag tag;
        final Set<Long> set = new HashSet<>();
        final Set<Long> valleys = new HashSet<>();
        boolean dirty = false;
        if (Files.exists(file)) {
            try {
                tag = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
            } catch (Exception e) {
                throw new IllegalStateException("[atlas] " + file + " could not be read - refusing to start, "
                        + "because without it explored seas would be cut deep next to their old chunks", e);
            }
            for (long k : tag.getLongArray("explored")) {
                set.add(k);
            }
            if (tag.contains("valleys")) {
                for (long k : tag.getLongArray("valleys")) {
                    valleys.add(k);
                }
            } else {
                valleys.addAll(valleysOnDisk(root, geometry));
                valleys.removeAll(set);
                tag.putLongArray("valleys", valleys.stream().mapToLong(Long::longValue).toArray());
                dirty = true;
                Atlas.LOGGER.info("[atlas] ravine trenches arrive: {} seas with chunks keep valley trenches",
                        valleys.size());
            }
        } else {
            tag = new CompoundTag();
            final int[] chunks = new int[1];
            set.addAll(seasOnDisk(root, geometry, chunks));
            tag.putLongArray("explored", set.stream().mapToLong(Long::longValue).toArray());
            // Every sea with chunks is explored, so none of them is cut at all: no valleys to keep.
            tag.putLongArray("valleys", new long[0]);
            dirty = true;
            Atlas.LOGGER.info("[atlas] sea depth arrives: {} chunks scanned, {} explored seas keep their old floor",
                    chunks[0], set.size());
        }
        final Set<Long> ice = new HashSet<>();
        if (tag.contains("ice")) {
            for (long k : tag.getLongArray("ice")) {
                ice.add(k);
            }
        } else {
            ice.addAll(cellsOnDisk(root, geometry));
            tag.putLongArray("ice", ice.stream().mapToLong(Long::longValue).toArray());
            dirty = true;
            Atlas.LOGGER.info("[atlas] sea ice and seabeds arrive: {} sea cells with chunks keep their old ice and floor", ice.size());
        }
        final Set<Long> ice2 = new HashSet<>();
        if (tag.contains("ice2")) {
            for (long k : tag.getLongArray("ice2")) {
                ice2.add(k);
            }
        } else {
            ice2.addAll(cellsOnDisk(root, geometry));
            ice2.removeAll(ice);
            tag.putLongArray("ice2", ice2.stream().mapToLong(Long::longValue).toArray());
            dirty = true;
            Atlas.LOGGER.info("[atlas] less sea ice arrives: {} more sea cells with chunks keep the ice they have", ice2.size());
        }
        final Set<Long> trench2 = new HashSet<>();
        if (tag.contains("trench2")) {
            for (long k : tag.getLongArray("trench2")) {
                trench2.add(k);
            }
        } else {
            trench2.addAll(cellsOnDisk(root, geometry));
            tag.putLongArray("trench2", trench2.stream().mapToLong(Long::longValue).toArray());
            dirty = true;
            Atlas.LOGGER.info("[atlas] trenches in any deep sea arrive: {} sea cells with chunks keep the floor they have", trench2.size());
        }
        if (dirty) {
            write(file, tag);
        }
        Atlas.LOGGER.info("[atlas] depth book: {} seas keep their old floor, {} keep valley trenches, {} cells keep old ice and floor",
                set.size(), valleys.size(), ice.size());
        return new DepthBook(Set.copyOf(set), Set.copyOf(valleys), Set.copyOf(ice), Set.copyOf(ice2), Set.copyOf(trench2));
    }

    // Every sea cell holding part of a chunk on disk, land and shelf included (its centre and corners).
    private static Set<Long> cellsOnDisk(Path root, AtlasGeometry geometry) {
        final Set<Long> set = new HashSet<>();
        RuleBook.forEachChunk(root.resolve("region"), (cx, cz) -> {
            for (int k = 0; k < 5; k++) {
                final double x = cx * 16 + (k == 0 ? 8 : k % 2 == 1 ? 0 : 15);
                final double z = cz * 16 + (k == 0 ? 8 : k < 3 ? 0 : 15);
                final AtlasGeometry.Sea cell = geometry.seaCellAt(x, z);
                set.add(SeaBook.key(cell.i(), cell.j()));
            }
        });
        return set;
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
