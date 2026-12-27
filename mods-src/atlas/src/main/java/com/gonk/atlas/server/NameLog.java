package com.gonk.atlas.server;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.gonk.atlas.world.AtlasNames;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

// Who named what, and when (1.40.0, gonkhub/gonkas-mc-nations#146), and the players an operator has
// stopped naming places. Read and used through NameCommand and Renames.revert.
//
// data/atlas_name_log.dat, begun with 1.40.0: names given before it are not in it. Server thread
// only.
public final class NameLog extends SavedData {
    private static final String FILE = "atlas_name_log";
    private static final int KEEP = 5_000;

    // What was named. The keys are AtlasNames' own.
    public static final String CONTINENT = "continent";
    public static final String REGION = "region";
    public static final String RIVER = "river";
    public static final String SEA = "sea";
    public static final String SEA_REGION = "sea region";

    // `id` is null for an operator's command. `at` is real time, epoch milliseconds.
    public record Entry(long at, UUID id, String name, String kind, String key, String from, String to, int x,
            int z) {
    }

    private final List<Entry> entries = new ArrayList<>();
    private final Map<UUID, String> barred = new HashMap<>();

    private static final SavedData.Factory<NameLog> FACTORY =
            new SavedData.Factory<>(NameLog::new, (tag, registries) -> read(tag), null);

    public NameLog() {
    }

    public static NameLog get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, FILE);
    }

    void add(Renames.By by, String kind, String key, String from, String to, double x, double z) {
        add(new Entry(System.currentTimeMillis(), by.id(), by.name(), kind, key, from, to, (int) x, (int) z));
    }

    public void add(Entry entry) {
        entries.add(entry);
        if (entries.size() > KEEP) {
            entries.subList(0, entries.size() - KEEP).clear();
        }
        setDirty();
    }

    // Oldest first.
    public List<Entry> entries() {
        return Collections.unmodifiableList(entries);
    }

    // Did `player` give the place the name it has now? The last rename on record says; with none,
    // its finder did.
    public boolean gave(UUID player, String kind, String key, AtlasNames.Finder finder) {
        for (int n = entries.size() - 1; n >= 0; n--) {
            final Entry e = entries.get(n);
            if (e.kind().equals(kind) && e.key().equals(key)) {
                return player.equals(e.id());
            }
        }
        return finder != null && finder.id().equals(player);
    }

    public boolean barred(UUID player) {
        return barred.containsKey(player);
    }

    public Map<UUID, String> barred() {
        return Collections.unmodifiableMap(barred);
    }

    // False when it was so already.
    public boolean bar(UUID player, String name, boolean on) {
        final boolean changed = on ? barred.put(player, name) == null : barred.remove(player) != null;
        if (changed) {
            setDirty();
        }
        return changed;
    }

    // For the selftest: everything after the first `count` entries, undone.
    public void forgetSince(int count) {
        entries.subList(Math.min(count, entries.size()), entries.size()).clear();
        setDirty();
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        final ListTag list = new ListTag();
        for (Entry e : entries) {
            final CompoundTag t = new CompoundTag();
            t.putLong("at", e.at());
            if (e.id() != null) {
                t.putUUID("id", e.id());
            }
            t.putString("name", e.name());
            t.putString("kind", e.kind());
            t.putString("key", e.key());
            t.putString("from", e.from());
            t.putString("to", e.to());
            t.putInt("x", e.x());
            t.putInt("z", e.z());
            list.add(t);
        }
        tag.put("entries", list);
        final CompoundTag stopped = new CompoundTag();
        barred.forEach((id, name) -> stopped.putString(id.toString(), name));
        tag.put("barred", stopped);
        return tag;
    }

    public static NameLog read(CompoundTag tag) {
        final NameLog log = new NameLog();
        for (Tag each : tag.getList("entries", Tag.TAG_COMPOUND)) {
            final CompoundTag t = (CompoundTag) each;
            log.entries.add(new Entry(t.getLong("at"), t.hasUUID("id") ? t.getUUID("id") : null, t.getString("name"),
                    t.getString("kind"), t.getString("key"), t.getString("from"), t.getString("to"), t.getInt("x"),
                    t.getInt("z")));
        }
        final CompoundTag stopped = tag.getCompound("barred");
        for (String id : stopped.getAllKeys()) {
            try {
                log.barred.put(UUID.fromString(id), stopped.getString(id));
            } catch (IllegalArgumentException odd) {
                // Not a player id; dropped.
            }
        }
        return log;
    }
}
