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
public final class DepthBook {
    private static final String FILE = "atlas_depth.dat";

    private final Set<Long> explored;

    private DepthBook(Set<Long> explored) {
        this.explored = explored;
    }

    public static DepthBook none() {
        return new DepthBook(Set.of());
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
            try {
                final CompoundTag tag = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
                final Set<Long> set = new HashSet<>();
                for (long k : tag.getLongArray("explored")) {
                    set.add(k);
                }
                Atlas.LOGGER.info("[atlas] depth book: {} seas keep their old floor", set.size());
                return new DepthBook(Set.copyOf(set));
            } catch (Exception e) {
                throw new IllegalStateException("[atlas] " + file + " could not be read - refusing to start, "
                        + "because without it explored seas would be cut deep next to their old chunks", e);
            }
        }
        final Set<Long> set = new HashSet<>();
        final int chunks = RuleBook.forEachChunk(root.resolve("region"), (cx, cz) -> {
            final AtlasGeometry.Sea sea = geometry.sea(cx * 16 + 8, cz * 16 + 8);
            if (sea != null) {
                set.add(SeaBook.key(sea.i(), sea.j()));
            }
        });
        final CompoundTag tag = new CompoundTag();
        tag.putLongArray("explored", set.stream().mapToLong(Long::longValue).toArray());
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
        Atlas.LOGGER.info("[atlas] sea depth arrives: {} chunks scanned, {} explored seas keep their old floor",
                chunks, set.size());
        return new DepthBook(Set.copyOf(set));
    }
}
