package com.thee.the_e.festival;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.settlement.SettlementData;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

// What Festivals remembers (thee 1.73.0, gonkhub/gonkas-mc-nations#133): the Town Hall level last
// seen for each colony, and the fairs being held. A new file of its own, so no older save has to
// change shape; a world without it has seen no levels and holds no fairs.
public final class FestivalData extends SavedData {
    public static final String ID = "thee_festivals";

    // A fair being held: `ends` is the game time it is over.
    public record Fair(String name, int level, long ends) {
    }

    private final Map<UUID, Integer> levels = new HashMap<>();
    private final Map<UUID, Fair> fairs = new LinkedHashMap<>();

    public FestivalData() {
    }

    public static FestivalData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(FestivalData::new, FestivalData::load, null), ID);
    }

    // The Town Hall level last seen for this colony, or null before the first look.
    @Nullable
    public Integer level(UUID settlement) {
        return levels.get(settlement);
    }

    public void setLevel(UUID settlement, int level) {
        final Integer was = levels.put(settlement, level);
        if (was == null || was != level) {
            setDirty();
        }
    }

    @Nullable
    public Fair fair(UUID settlement) {
        return fairs.get(settlement);
    }

    public Map<UUID, Fair> fairs() {
        return fairs;
    }

    public void start(UUID settlement, String name, int level, long ends) {
        fairs.put(settlement, new Fair(name, level, ends));
        setDirty();
    }

    // Fairs over by `now`, and colonies that have gone, are dropped. True when anything was.
    public boolean prune(SettlementData data, long now) {
        final boolean fairsGone = fairs.entrySet().removeIf(e -> e.getValue().ends() <= now
                || data.byId(e.getKey()) == null);
        final boolean levelsGone = levels.keySet().removeIf(id -> data.byId(id) == null);
        if (fairsGone || levelsGone) {
            setDirty();
        }
        return fairsGone;
    }

    public void forget(UUID settlement) {
        if (levels.remove(settlement) != null | fairs.remove(settlement) != null) {
            setDirty();
        }
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        final CompoundTag seen = new CompoundTag();
        levels.forEach((id, level) -> seen.putInt(id.toString(), level));
        tag.put("levels", seen);
        final CompoundTag held = new CompoundTag();
        fairs.forEach((id, fair) -> {
            final CompoundTag entry = new CompoundTag();
            entry.putString("name", fair.name());
            entry.putInt("level", fair.level());
            entry.putLong("ends", fair.ends());
            held.put(id.toString(), entry);
        });
        tag.put("fairs", held);
        return tag;
    }

    public static FestivalData load(CompoundTag tag, HolderLookup.Provider registries) {
        final FestivalData data = new FestivalData();
        final CompoundTag seen = tag.getCompound("levels");
        for (String key : seen.getAllKeys()) {
            final UUID id = uuid(key);
            if (id != null) {
                data.levels.put(id, seen.getInt(key));
            }
        }
        final CompoundTag held = tag.getCompound("fairs");
        for (String key : held.getAllKeys()) {
            final UUID id = uuid(key);
            if (id != null) {
                final CompoundTag entry = held.getCompound(key);
                data.fairs.put(id, new Fair(entry.getString("name"), entry.getInt("level"), entry.getLong("ends")));
            }
        }
        return data;
    }

    @Nullable
    private static UUID uuid(String key) {
        try {
            return UUID.fromString(key);
        } catch (IllegalArgumentException bad) {
            return null;
        }
    }
}
