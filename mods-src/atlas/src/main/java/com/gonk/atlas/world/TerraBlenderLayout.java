package com.gonk.atlas.world;

import java.util.concurrent.ConcurrentHashMap;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.geo.Hash;

// One TerraBlender layout per region (config: world.lockBiomeLayout).
//
// WHAT TERRABLENDER DOES. Biomes O' Plenty, Thaumaturge and vanilla each register a "region" with
// TerraBlender: a complete climate-to-biome table. At every biome lookup TerraBlender asks its
// own `uniqueness` noise which table to use. That noise is a patchwork a few hundred blocks
// across, completely independent of the atlas, so one atlas region - whose climate RegionClimate
// has already pinned to a single band - still flips between the vanilla table and BOP's several
// times. Same climate, different table, different biome: that is most of why a region showed
// three or four unrelated biomes under one name.
//
// WHAT THIS DOES. ClimateParameterListMixin answers TerraBlender's getUniqueness for overworld
// lookups on land: each atlas region picks one table, weighted by the tables' own TerraBlender
// weights (so the pack's vanilla/BOP balance across the world is kept, just in region-sized
// pieces), and uses it everywhere inside the region. At sea and off-continent TerraBlender's own
// answer is kept, the same rule RegionClimate uses.
//
// Biomes still change with terrain - peaks, rivers, beaches, swamps in low wet ground - since
// those come from erosion, ridges and continentalness, which shape the terrain itself and are not
// touched. This removes the table-switching, not the terrain variety.
//
// This class must not reference TerraBlender: it is loaded by WorldgenHooks whether or not
// TerraBlender is installed. TerraBlenderAccess holds everything that does.
public final class TerraBlenderLayout {
    private static volatile AtlasGeometry geometry;
    private static volatile boolean enabled;
    private static final ConcurrentHashMap<Long, Integer> picks = new ConcurrentHashMap<>();

    private record Column(AtlasGeometry geometry, Object list, int qx, int qz, int value) {
    }

    // Biomes are looked up for every quart of height in a column, so the same (x, z) comes back
    // many times in a row: remember the last answers per thread.
    private static final ThreadLocal<Column[]> COLUMNS = ThreadLocal.withInitial(() -> new Column[64]);

    private TerraBlenderLayout() {
    }

    public static void start(AtlasGeometry g, boolean on) {
        picks.clear();
        geometry = g;
        enabled = on && g != null;
    }

    // The table index for a lookup at quart (qx, qz), or -1 for "use TerraBlender's own".
    public static int pick(Object list, int qx, int qz) {
        final AtlasGeometry g = geometry;
        if (!enabled || g == null) {
            return -1;
        }
        final Column[] cols = COLUMNS.get();
        final int slot = (qx & 7) | ((qz & 7) << 3);
        final Column c = cols[slot];
        if (c != null && c.qx == qx && c.qz == qz && c.list == list && c.geometry == g) {
            return c.value;
        }
        final int value = compute(g, list, qx, qz);
        cols[slot] = new Column(g, list, qx, qz, value);
        return value;
    }

    private static int compute(AtlasGeometry g, Object list, int qx, int qz) {
        final TerraBlenderAccess.Tables tables = TerraBlenderAccess.tables(list);
        if (tables == null) {
            return -1;
        }
        final AtlasGeometry.Sample s = g.sample((qx << 2) + 2, (qz << 2) + 2);
        if (s.plate() == null || s.d() > 1.05) {
            return -1;
        }
        final long key = Hash.of(s.plate().i(), s.plate().j(), s.region()) ^ tables.fingerprint();
        return picks.computeIfAbsent(key, k -> {
            final Hash.Seq rng = new Hash.Seq(
                    Hash.of(g.seed, 7, s.plate().i(), s.plate().j()) ^ Hash.mix(s.region() + 79));
            int r = rng.nextInt(tables.total());
            for (int n = 0; n < tables.index().length; n++) {
                r -= tables.weight()[n];
                if (r < 0) {
                    return tables.index()[n];
                }
            }
            return tables.index()[0];
        });
    }

    // For /atlas: which table a region uses, by name, or null when the lock is off (or no
    // overworld biome has been looked up yet - /atlas biomes does that first, so it never is).
    public static String tableName(AtlasGeometry.Plate plate, int region) {
        final AtlasGeometry g = geometry;
        final Object list = TerraBlenderAccess.overworldList();
        if (!enabled || g == null || list == null) {
            return null;
        }
        final int qx = ((int) plate.regionX(region)) >> 2;
        final int qz = ((int) plate.regionZ(region)) >> 2;
        final int i = pick(list, qx, qz);
        return i < 0 ? null : TerraBlenderAccess.name(list, i);
    }
}
