package com.gonk.atlas.roll;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.geo.AtlasGeometry;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

// THE FREEZE (#39). A continent that has any generated chunk keeps the rules it was generated
// under, forever: its presets, ore, mob, plant and tree rolls, and - for continents from before
// atlas 1.6.0 - the absence of every mechanic added since. Only continents nobody has generated
// yet draw from the current rules.
//
// The world keeps a list of rule versions (RuleSet) and which continent belongs to which, in
// <world>/data/atlas_rules.dat. It changes only at server start, and only when the rules did:
//
//   first start with this atlas, world already has chunks
//            an upgrade from 1.5.0 or earlier: the LEGACY rules (1.5.0's presets file and the
//            config as it stands) become version 0, every continent with a chunk on disk is
//            pinned to it, and the current rules become version 1
//   first start, world empty
//            a new world: the current rules are version 0, nothing is pinned
//   later start, rules unchanged
//            nothing happens
//   later start, rules changed
//            every continent with a chunk on disk that is not pinned yet is pinned to the
//            previous version, and the new rules are appended
//
// So a continent first generated under version 3 is pinned to 3 the next time the rules move on,
// before anything could generate under the new ones. A continent nobody has reached is never
// pinned and always follows the current rules.
//
// "Has a chunk" is read from the overworld's region files: any chunk present in a region file
// header, at any generation stage, whose centre is within 1.2 continent radii (the land and its
// coastal shelf). Open sea between continents pins nothing.
public final class RuleBook {
    private static final String FILE = "atlas_rules.dat";
    private static final double NEAR = 1.2;

    private final List<RuleSet> sets;
    private final Map<Long, Integer> plates;

    private RuleBook(List<RuleSet> sets, Map<Long, Integer> plates) {
        this.sets = sets;
        this.plates = plates;
    }

    public static long key(int i, int j) {
        return ((long) i << 32) | (j & 0xFFFFFFFFL);
    }

    public List<RuleSet> sets() {
        return sets;
    }

    public int current() {
        return sets.size() - 1;
    }

    // The rules version a continent draws from.
    public int indexOf(AtlasGeometry.Plate plate) {
        return plates.getOrDefault(key(plate.i(), plate.j()), current());
    }

    public boolean frozen(AtlasGeometry.Plate plate) {
        return indexOf(plate) != current();
    }

    public int pinned() {
        return plates.size();
    }

    // A book with only the current rules: for a server with no world folder to read (never in
    // practice) and for tools.
    public static RuleBook only(RuleSet current) {
        return new RuleBook(List.of(current), Map.of());
    }

    public static RuleBook open(MinecraftServer server, AtlasGeometry geometry, RuleSet current,
            Supplier<RuleSet> legacy) {
        final Path root = server.getWorldPath(LevelResource.ROOT);
        final Path file = root.resolve("data").resolve(FILE);
        final List<RuleSet> sets = new ArrayList<>();
        final Map<Long, Integer> plates = new HashMap<>();
        if (Files.exists(file)) {
            try {
                final CompoundTag tag = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
                for (Tag t : tag.getList("sets", Tag.TAG_STRING)) {
                    sets.add(RuleSet.fromJson(t.getAsString()));
                }
                final long[] keys = tag.getLongArray("plates");
                final int[] idx = tag.getIntArray("index");
                for (int k = 0; k < Math.min(keys.length, idx.length); k++) {
                    plates.put(keys[k], idx[k]);
                }
            } catch (Exception e) {
                // Never carry on with a book that failed to read: a lost book would put every
                // pinned continent on the current rules. Refusing to start is the safe failure.
                throw new IllegalStateException("[atlas] " + file + " could not be read - refusing to start, "
                        + "because without it every frozen continent would take the current rules", e);
            }
        }
        final Path regions = root.resolve("region");
        boolean changed = false;
        if (sets.isEmpty()) {
            final Set<Long> onDisk = scan(regions, geometry);
            if (!onDisk.isEmpty() || hasRegionFiles(regions)) {
                sets.add(legacy.get());
                onDisk.forEach(k -> plates.put(k, 0));
                Atlas.LOGGER.info("[atlas] rules book started on an existing world: {} continents with chunks "
                        + "are frozen on the 1.5.0 rules", onDisk.size());
            }
            sets.add(current);
            changed = true;
        } else if (!sets.get(sets.size() - 1).sameAs(current)) {
            final int previous = sets.size() - 1;
            int added = 0;
            for (long k : scan(regions, geometry)) {
                if (plates.putIfAbsent(k, previous) == null) {
                    added++;
                }
            }
            sets.add(current);
            changed = true;
            Atlas.LOGGER.info("[atlas] the region rules changed: {} more continents frozen on rules version {}, "
                    + "new continents use version {}", added, previous, sets.size() - 1);
        }
        if (changed) {
            save(file, sets, plates);
        }
        Atlas.LOGGER.info("[atlas] rules book: {} versions, {} continents frozen on older rules, current version {}",
                sets.size(), plates.size(), sets.size() - 1);
        return new RuleBook(List.copyOf(sets), Map.copyOf(plates));
    }

    private static void save(Path file, List<RuleSet> sets, Map<Long, Integer> plates) {
        final CompoundTag tag = new CompoundTag();
        final ListTag list = new ListTag();
        sets.forEach(s -> list.add(StringTag.valueOf(s.toJson())));
        tag.put("sets", list);
        final long[] keys = new long[plates.size()];
        final int[] idx = new int[plates.size()];
        int k = 0;
        for (Map.Entry<Long, Integer> e : plates.entrySet()) {
            keys[k] = e.getKey();
            idx[k++] = e.getValue();
        }
        tag.putLongArray("plates", keys);
        tag.putIntArray("index", idx);
        try {
            Files.createDirectories(file.getParent());
            final Path tmp = file.resolveSibling(FILE + ".tmp");
            NbtIo.writeCompressed(tag, tmp);
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new IllegalStateException("[atlas] could not write " + file + " - refusing to start, "
                    + "because the freeze would not survive a restart", e);
        }
    }

    private static boolean hasRegionFiles(Path regions) {
        if (!Files.isDirectory(regions)) {
            return false;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(regions, "r.*.*.mca")) {
            for (Path p : files) {
                if (Files.size(p) > 0) {
                    return true;
                }
            }
        } catch (IOException e) {
            return true;
        }
        return false;
    }

    // Every continent with a chunk on disk within NEAR of it. Reads only region file headers.
    static Set<Long> scan(Path regions, AtlasGeometry geometry) {
        final Set<Long> out = new HashSet<>();
        final int chunks = forEachChunk(regions, (cx, cz) -> {
            final AtlasGeometry.Sample s = geometry.sample(cx * 16 + 8, cz * 16 + 8);
            if (s.plate() != null && s.d() <= NEAR) {
                out.add(key(s.plate().i(), s.plate().j()));
            }
        });
        Atlas.LOGGER.info("[atlas] {} generated chunks on disk touch {} continents", chunks, out.size());
        return out;
    }

    interface ChunkVisitor {
        void visit(int chunkX, int chunkZ);
    }

    // Calls `v` for every chunk present in an overworld region file header, at any generation
    // stage, and returns how many there were. Reads only the headers.
    static int forEachChunk(Path regions, ChunkVisitor v) {
        if (!Files.isDirectory(regions)) {
            return 0;
        }
        int chunks = 0;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(regions, "r.*.*.mca")) {
            for (Path p : files) {
                final String[] parts = p.getFileName().toString().split("\\.");
                final int rx;
                final int rz;
                try {
                    rx = Integer.parseInt(parts[1]);
                    rz = Integer.parseInt(parts[2]);
                } catch (RuntimeException e) {
                    continue;
                }
                final byte[] header = new byte[4096];
                try (InputStream in = Files.newInputStream(p)) {
                    if (in.readNBytes(header, 0, 4096) < 4096) {
                        continue;
                    }
                }
                for (int k = 0; k < 1024; k++) {
                    final int loc = ((header[k * 4] & 0xFF) << 24) | ((header[k * 4 + 1] & 0xFF) << 16)
                            | ((header[k * 4 + 2] & 0xFF) << 8) | (header[k * 4 + 3] & 0xFF);
                    if (loc == 0) {
                        continue;
                    }
                    chunks++;
                    v.visit(rx * 32 + (k & 31), rz * 32 + (k >> 5));
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("[atlas] could not read the region files in " + regions
                    + " - refusing to start rather than leave a visited place unfrozen", e);
        }
        return chunks;
    }
}
