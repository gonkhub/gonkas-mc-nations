package com.gonk.atlas.roll;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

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

// The sea freeze (#58): RuleBook's rule, for seas. A sea with any generated chunk keeps the sea
// presets it was rolled under, forever; only seas nobody has reached follow the current file.
// Kept apart from the continents' book in <world>/data/atlas_seas.dat, so adding seas never moved a
// continent onto new rules.
//
//   first start with seas       the current presets are version 0 and nothing is pinned: no sea
//                               had a roll before, so there is nothing to keep
//   later start, unchanged      nothing happens
//   later start, changed        every sea with a chunk on disk that is not pinned yet is pinned to
//                               the previous version, and the new presets are appended
public final class SeaBook {
    private static final String FILE = "atlas_seas.dat";

    private final List<String> texts;
    private final Map<Long, Integer> seas;

    private SeaBook(List<String> texts, Map<Long, Integer> seas) {
        this.texts = texts;
        this.seas = seas;
    }

    public static long key(int i, int j) {
        return RuleBook.key(i, j);
    }

    public List<String> texts() {
        return texts;
    }

    public int current() {
        return texts.size() - 1;
    }

    public int indexOf(int i, int j) {
        return seas.getOrDefault(key(i, j), current());
    }

    public boolean frozen(int i, int j) {
        return indexOf(i, j) != current();
    }

    public static SeaBook only(String current) {
        return new SeaBook(List.of(current), Map.of());
    }

    public static SeaBook open(MinecraftServer server, AtlasGeometry geometry, String current) {
        final Path root = server.getWorldPath(LevelResource.ROOT);
        final Path file = root.resolve("data").resolve(FILE);
        final List<String> texts = new ArrayList<>();
        final Map<Long, Integer> seas = new HashMap<>();
        if (Files.exists(file)) {
            try {
                final CompoundTag tag = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap());
                for (Tag t : tag.getList("sets", Tag.TAG_STRING)) {
                    texts.add(t.getAsString());
                }
                final long[] keys = tag.getLongArray("seas");
                final int[] idx = tag.getIntArray("index");
                for (int k = 0; k < Math.min(keys.length, idx.length); k++) {
                    seas.put(keys[k], idx[k]);
                }
            } catch (Exception e) {
                throw new IllegalStateException("[atlas] " + file + " could not be read - refusing to start, "
                        + "because without it every frozen sea would take the current rules", e);
            }
        }
        boolean changed = false;
        if (texts.isEmpty()) {
            texts.add(current);
            changed = true;
        } else if (!texts.get(texts.size() - 1).equals(current)) {
            final int previous = texts.size() - 1;
            int added = 0;
            for (long k : scan(root.resolve("region"), geometry)) {
                if (seas.putIfAbsent(k, previous) == null) {
                    added++;
                }
            }
            texts.add(current);
            changed = true;
            Atlas.LOGGER.info("[atlas] the sea presets changed: {} more seas frozen on version {}, "
                    + "new seas use version {}", added, previous, texts.size() - 1);
        }
        if (changed) {
            save(file, texts, seas);
        }
        Atlas.LOGGER.info("[atlas] sea book: {} versions, {} seas frozen on older presets", texts.size(), seas.size());
        return new SeaBook(List.copyOf(texts), Map.copyOf(seas));
    }

    private static Set<Long> scan(Path regions, AtlasGeometry geometry) {
        final Set<Long> out = new HashSet<>();
        RuleBook.forEachChunk(regions, (cx, cz) -> {
            final AtlasGeometry.Sea sea = geometry.sea(cx * 16 + 8, cz * 16 + 8);
            if (sea != null) {
                out.add(key(sea.i(), sea.j()));
            }
        });
        return out;
    }

    private static void save(Path file, List<String> texts, Map<Long, Integer> seas) {
        final CompoundTag tag = new CompoundTag();
        final ListTag list = new ListTag();
        texts.forEach(s -> list.add(StringTag.valueOf(s)));
        tag.put("sets", list);
        final long[] keys = new long[seas.size()];
        final int[] idx = new int[seas.size()];
        int k = 0;
        for (Map.Entry<Long, Integer> e : seas.entrySet()) {
            keys[k] = e.getKey();
            idx[k++] = e.getValue();
        }
        tag.putLongArray("seas", keys);
        tag.putIntArray("index", idx);
        try {
            Files.createDirectories(file.getParent());
            final Path tmp = file.resolveSibling(FILE + ".tmp");
            NbtIo.writeCompressed(tag, tmp);
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            throw new IllegalStateException("[atlas] could not write " + file + " - refusing to start, "
                    + "because the sea freeze would not survive a restart", e);
        }
    }
}
