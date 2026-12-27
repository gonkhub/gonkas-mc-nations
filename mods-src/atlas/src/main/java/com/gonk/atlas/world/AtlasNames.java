package com.gonk.atlas.world;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

// Everything Atlas remembers about a world beyond what the seed generates (#18), kept in the
// overworld's data/atlas_names.dat so it belongs to the world, not the config:
//
//   names       a continent or region's name where someone changed it. A name nobody changed is
//               still generated from the seed, so only overrides are stored.
//   finders     the first player to set foot on each continent and region - who may rename it.
//               Recorded from 1.4.0 on; land explored before that goes to the next player in.
//   portals     overworld Nether portals seen being lit or used, for the continent card. There is
//               no way to list a world's portals without reading every region file, so this is a
//               record kept as they happen, starting with 1.4.0.
//
// Nothing about the terrain or the rolls depends on any of it, so none of it touches generated
// chunks. Server thread only.
public final class AtlasNames extends SavedData {
    private static final String FILE = "atlas_names";

    public record Finder(UUID id, String name) {
    }

    // "i,j" -> continent; "i,j,r" -> region.
    private final Map<String, String> continents = new HashMap<>();
    private final Map<String, String> regions = new HashMap<>();
    private final Map<String, String> rivers = new HashMap<>();
    private final Map<String, Finder> continentFinders = new HashMap<>();
    private final Map<String, Finder> regionFinders = new HashMap<>();
    // Seas (#58), keyed "i,j" by sea cell: renames and the first player to sail into each.
    private final Map<String, String> seas = new HashMap<>();
    private final Map<String, Finder> seaFinders = new HashMap<>();
    // Sea regions (#87), keyed "i,j" by sea cell. `seas` above holds the name and finder of an
    // ocean on its root cell, and of a sea that is a body on its own.
    private final Map<String, String> seaRegions = new HashMap<>();
    private final Map<String, Finder> seaRegionFinders = new HashMap<>();
    // BlockPos.asLong of a portal block in each overworld portal.
    private final Set<Long> portals = new HashSet<>();

    private static final SavedData.Factory<AtlasNames> FACTORY =
            new SavedData.Factory<>(AtlasNames::new, AtlasNames::load, null);

    public static AtlasNames get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, FILE);
    }

    private static AtlasNames load(CompoundTag tag, HolderLookup.Provider registries) {
        final AtlasNames n = new AtlasNames();
        readNames(tag.getCompound("continents"), n.continents);
        readNames(tag.getCompound("regions"), n.regions);
        readNames(tag.getCompound("rivers"), n.rivers);
        readFinders(tag.getCompound("continentFinders"), n.continentFinders);
        readFinders(tag.getCompound("regionFinders"), n.regionFinders);
        readNames(tag.getCompound("seas"), n.seas);
        readFinders(tag.getCompound("seaFinders"), n.seaFinders);
        readNames(tag.getCompound("seaRegions"), n.seaRegions);
        readFinders(tag.getCompound("seaRegionFinders"), n.seaRegionFinders);
        for (long p : tag.getLongArray("portals")) {
            n.portals.add(p);
        }
        return n;
    }

    private static void readNames(CompoundTag tag, Map<String, String> into) {
        for (String k : tag.getAllKeys()) {
            into.put(k, tag.getString(k));
        }
    }

    private static void readFinders(CompoundTag tag, Map<String, Finder> into) {
        for (String k : tag.getAllKeys()) {
            final CompoundTag f = tag.getCompound(k);
            if (f.hasUUID("id")) {
                into.put(k, new Finder(f.getUUID("id"), f.getString("name")));
            }
        }
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        final CompoundTag c = new CompoundTag();
        continents.forEach(c::putString);
        tag.put("continents", c);
        final CompoundTag r = new CompoundTag();
        regions.forEach(r::putString);
        tag.put("regions", r);
        final CompoundTag rv = new CompoundTag();
        rivers.forEach(rv::putString);
        tag.put("rivers", rv);
        tag.put("continentFinders", writeFinders(continentFinders));
        tag.put("regionFinders", writeFinders(regionFinders));
        final CompoundTag sn = new CompoundTag();
        seas.forEach(sn::putString);
        tag.put("seas", sn);
        tag.put("seaFinders", writeFinders(seaFinders));
        final CompoundTag sr = new CompoundTag();
        seaRegions.forEach(sr::putString);
        tag.put("seaRegions", sr);
        tag.put("seaRegionFinders", writeFinders(seaRegionFinders));
        tag.put("portals", new LongArrayTag(portals.stream().mapToLong(Long::longValue).toArray()));
        return tag;
    }

    private static CompoundTag writeFinders(Map<String, Finder> from) {
        final CompoundTag t = new CompoundTag();
        from.forEach((k, f) -> {
            final CompoundTag e = new CompoundTag();
            e.putUUID("id", f.id());
            e.putString("name", f.name());
            t.put(k, e);
        });
        return t;
    }

    public static String continentKey(int i, int j) {
        return i + "," + j;
    }

    public static String regionKey(int i, int j, int region) {
        return i + "," + j + "," + region;
    }

    // ---- names ---------------------------------------------------------------------------

    public String continent(int i, int j) {
        return continents.get(continentKey(i, j));
    }

    public String region(int i, int j, int region) {
        return regions.get(regionKey(i, j, region));
    }

    // null clears the override, so the generated name shows again.
    public void setContinent(int i, int j, String name) {
        put(continents, continentKey(i, j), name);
    }

    public void setRegion(int i, int j, int region, String name) {
        put(regions, regionKey(i, j, region), name);
    }

    private void put(Map<String, String> map, String key, String name) {
        if (name == null) {
            map.remove(key);
        } else {
            map.put(key, name);
        }
        setDirty();
    }

    // A river's given name (1.38.0, #100), keyed like a region: continent i, j and the river's
    // place in its continent's list. null while it has only its generated name.
    public String river(int i, int j, int index) {
        return rivers.get(regionKey(i, j, index));
    }

    public void setRiver(int i, int j, int index, String name) {
        put(rivers, regionKey(i, j, index), name);
    }

    public Map<String, String> rivers() {
        return Collections.unmodifiableMap(rivers);
    }

    public Map<String, String> continents() {
        return Collections.unmodifiableMap(continents);
    }

    public Map<String, String> regions() {
        return Collections.unmodifiableMap(regions);
    }

    // ---- finders -------------------------------------------------------------------------

    // Every finder, by the same keys the names use: for the web map (#120), which labels exactly
    // the places somebody has found.
    public Map<String, Finder> continentFinders() {
        return Collections.unmodifiableMap(continentFinders);
    }

    public Map<String, Finder> regionFinders() {
        return Collections.unmodifiableMap(regionFinders);
    }

    public Map<String, Finder> seaFinders() {
        return Collections.unmodifiableMap(seaFinders);
    }

    public Map<String, Finder> seaRegionFinders() {
        return Collections.unmodifiableMap(seaRegionFinders);
    }

    public Finder continentFinder(int i, int j) {
        return continentFinders.get(continentKey(i, j));
    }

    public Finder regionFinder(int i, int j, int region) {
        return regionFinders.get(regionKey(i, j, region));
    }

    // True if this made the player the finder; false if someone already was.
    public boolean findContinent(int i, int j, Finder f) {
        return find(continentFinders, continentKey(i, j), f);
    }

    public boolean findRegion(int i, int j, int region, Finder f) {
        return find(regionFinders, regionKey(i, j, region), f);
    }

    private boolean find(Map<String, Finder> map, String key, Finder f) {
        if (map.putIfAbsent(key, f) != null) {
            return false;
        }
        setDirty();
        return true;
    }

    // Whether a player is the finder of any region, continent, or sea region or ocean (#106).
    public boolean hasFoundRegion(UUID who) {
        return anyBy(regionFinders, who);
    }

    public boolean hasFoundContinent(UUID who) {
        return anyBy(continentFinders, who);
    }

    public boolean hasFoundSea(UUID who) {
        return anyBy(seaFinders, who) || anyBy(seaRegionFinders, who);
    }

    private static boolean anyBy(Map<String, Finder> map, UUID who) {
        for (Finder f : map.values()) {
            if (f.id().equals(who)) {
                return true;
            }
        }
        return false;
    }

    // How many of a continent's regions have been set foot in.
    public int regionsFound(int i, int j, int regionCount) {
        int n = 0;
        for (int r = 0; r < regionCount; r++) {
            if (regionFinders.containsKey(regionKey(i, j, r))) {
                n++;
            }
        }
        return n;
    }

    // ---- seas (#58) -----------------------------------------------------------------------

    public String sea(int i, int j) {
        return seas.get(continentKey(i, j));
    }

    public void setSea(int i, int j, String name) {
        put(seas, continentKey(i, j), name);
    }

    public String seaRegion(int i, int j) {
        return seaRegions.get(continentKey(i, j));
    }

    public void setSeaRegion(int i, int j, String name) {
        put(seaRegions, continentKey(i, j), name);
    }

    public Map<String, String> seaRegions() {
        return Collections.unmodifiableMap(seaRegions);
    }

    public Finder seaRegionFinder(int i, int j) {
        return seaRegionFinders.get(continentKey(i, j));
    }

    public boolean findSeaRegion(int i, int j, Finder f) {
        return find(seaRegionFinders, continentKey(i, j), f);
    }

    public void forgetSeaRegionFinder(int i, int j, java.util.UUID who) {
        final Finder f = seaRegionFinders.get(continentKey(i, j));
        if (f != null && f.id().equals(who)) {
            seaRegionFinders.remove(continentKey(i, j));
            setDirty();
        }
    }

    public Map<String, String> seas() {
        return Collections.unmodifiableMap(seas);
    }

    public Finder seaFinder(int i, int j) {
        return seaFinders.get(continentKey(i, j));
    }

    public boolean findSea(int i, int j, Finder f) {
        return find(seaFinders, continentKey(i, j), f);
    }

    // The selftest's own discovery, undone.
    public void forgetSeaFinder(int i, int j, java.util.UUID who) {
        final Finder f = seaFinders.get(continentKey(i, j));
        if (f != null && f.id().equals(who)) {
            seaFinders.remove(continentKey(i, j));
            setDirty();
        }
    }

    // ---- portals -------------------------------------------------------------------------

    public void addPortal(long pos) {
        if (portals.add(pos)) {
            setDirty();
        }
    }

    public void removePortal(long pos) {
        if (portals.remove(pos)) {
            setDirty();
        }
    }

    public Set<Long> portals() {
        return Collections.unmodifiableSet(portals);
    }
}
