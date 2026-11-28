package com.gonk.atlas.world;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.roll.RegionRolls;

// The running server's atlas. Set at ServerAboutToStart (before any level or RandomState exists)
// and cleared when the server stops, so a singleplayer world never sees the previous world's
// continents. Read from worldgen worker threads, hence volatile.
public final class WorldgenState {
    private static volatile AtlasGeometry geometry;
    private static volatile RegionRolls rolls;

    private WorldgenState() {
    }

    public static AtlasGeometry geometry() {
        return geometry;
    }

    public static RegionRolls rolls() {
        return rolls;
    }

    static void set(AtlasGeometry g, RegionRolls r) {
        geometry = g;
        rolls = r;
    }

    static void clear() {
        geometry = null;
        rolls = null;
    }
}
