package com.gonk.atlas.world;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.roll.DepthBook;
import com.gonk.atlas.roll.RegionRolls;
import com.gonk.atlas.roll.SeaRolls;

// The running server's atlas. Set at ServerAboutToStart (before any level or RandomState exists)
// and cleared when the server stops, so a singleplayer world never sees the previous world's
// continents. Read from worldgen worker threads, hence volatile.
public final class WorldgenState {
    private static volatile AtlasGeometry geometry;
    private static volatile RegionRolls rolls;
    private static volatile SeaRolls seas;
    private static volatile DepthBook depth;

    private WorldgenState() {
    }

    public static AtlasGeometry geometry() {
        return geometry;
    }

    public static RegionRolls rolls() {
        return rolls;
    }

    public static SeaRolls seas() {
        return seas;
    }

    public static DepthBook depth() {
        return depth;
    }

    static void set(AtlasGeometry g, RegionRolls r, SeaRolls s, DepthBook d) {
        geometry = g;
        rolls = r;
        seas = s;
        depth = d;
    }

    static void clear() {
        geometry = null;
        rolls = null;
        seas = null;
        depth = null;
    }
}
