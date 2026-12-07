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
    // The first cut (#70) froze water below -0.85, about a third of what vanilla froze. Glaciers
    // still stopped too many boat trips, so the second (#92) freezes only below -0.95: the very
    // coldest water. Cells that got chunks under the first cut keep it (DepthBook.firstCut).
    static final double FIRST_FROZEN = -0.85;
    static final double FROZEN = -0.95;
    // The coldest water sits in a lump at the bottom of the noise, so a threshold alone cannot thin
    // it further. Of the sea regions cold enough to freeze, only this share do: the rest are cold
    // open water. A frozen sea is then a whole named sea region a boat can route around.
    static final double ICY_SEAS = 0.3;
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
        if (book.firstCut(cell.i(), cell.j())) {
            return bend(t, FIRST_FROZEN);
        }
        final double bent = bend(t, FROZEN);
        if (bent < VANILLA_FROZEN
                && com.gonk.atlas.geo.Hash.unit(com.gonk.atlas.geo.Hash.of(g.seed, 0x1CE5, cell.i(), cell.j())) >= ICY_SEAS) {
            return VANILLA_FROZEN + 0.01;
        }
        return bent;
    }

    // [-1, FROZEN] -> [-1, VANILLA_FROZEN] and [FROZEN, COLD_TOP] -> [VANILLA_FROZEN, COLD_TOP]:
    // continuous, and the identity from COLD_TOP up.
    public static double bend(double t) {
        return bend(t, FROZEN);
    }

    static double bend(double t, double frozen) {
        if (t < frozen) {
            return -1 + (t + 1) * (VANILLA_FROZEN + 1) / (frozen + 1);
        }
        return VANILLA_FROZEN + (t - frozen) * (COLD_TOP - VANILLA_FROZEN) / (COLD_TOP - frozen);
    }
}
