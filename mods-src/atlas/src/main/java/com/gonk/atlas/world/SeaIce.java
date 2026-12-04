package com.gonk.atlas.world;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.roll.DepthBook;

// Less ice at sea (#70). Atlas leaves the overworld's temperature noise alone at sea, and with this
// much ocean vanilla's frozen band (below -0.45) covered far too much of it in sheet ice and
// icebergs. At sea the cold half of the noise is bent so water freezes only below FROZEN: what was
// the coldest part of the frozen band stays frozen ocean, the rest becomes cold ocean, and nothing
// from cold ocean up changes. A sea's temperature band (SeaClimate) reads the same bent noise, so a
// sea's type matches the water it now has.
//
// Unchanged: the starter continent's zone and home waters, and every sea cell the depth book
// records as having chunks when this arrived, so no ice sheet ends at an old chunk.
public final class SeaIce {
    static final double VANILLA_FROZEN = -0.45;
    static final double FROZEN = -0.85;
    static final double COLD_TOP = -0.15;

    private SeaIce() {
    }

    // The temperature to use at a sea point whose vanilla temperature is `t`.
    public static double temperature(AtlasGeometry g, int x, int z, AtlasGeometry.Sample s, double t) {
        if (t >= COLD_TOP || s.keep() > 0) {
            return t;
        }
        final DepthBook book = WorldgenState.depth();
        if (book == null) {
            return t;
        }
        final AtlasGeometry.Sea cell = g.seaCellAt(x, z);
        if (cell.home() || book.settled(cell.i(), cell.j())) {
            return t;
        }
        return bend(t);
    }

    // [-1, FROZEN] -> [-1, VANILLA_FROZEN] and [FROZEN, COLD_TOP] -> [VANILLA_FROZEN, COLD_TOP]:
    // continuous, and the identity from COLD_TOP up.
    public static double bend(double t) {
        if (t < FROZEN) {
            return -1 + (t + 1) * (VANILLA_FROZEN + 1) / (FROZEN + 1);
        }
        return VANILLA_FROZEN + (t - FROZEN) * (COLD_TOP - VANILLA_FROZEN) / (COLD_TOP - FROZEN);
    }
}
