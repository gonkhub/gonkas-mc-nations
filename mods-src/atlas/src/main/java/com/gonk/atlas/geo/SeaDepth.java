package com.gonk.atlas.geo;

import java.util.function.Predicate;

// How deep a sea's floor is cut (#59). Pure arithmetic over the atlas layout, like ContinentShape,
// so the selftest and commands can run it without generating anything. SeaFloor is the density
// function that calls it; SeaCut applies it.
//
// Today's ocean floor is flat at about Y 32 everywhere. A sea nobody had reached when depth
// arrived (DepthBook) is cut deeper, the farther it is from land:
//
//   d < 1.35 (shelf and near coast)   untouched
//   1.35 .. 1.75, and open ocean      the deeps, easing down to about Y -4 (+-10): 60-85 of water
//   a trench sea, far out             a winding canyon down to about Y -44: 105-110 of water
//                                     (since #64 a ravine with steep walls; trenches already
//                                     generated keep their broad valley, DepthBook.steep)
//
// The cut also eases in over EDGE_RAMP blocks inside the sea's own border, so a deep sea meets an
// explored, flat one (or another deep one) along a ridge, never a wall. Home waters never deepen,
// nor does anything inside the starter continent's zone, and the cut eases in past it the same way.
//
// The result is a floor TARGET: terrain above it is removed, nothing is ever added. NONE means
// leave the column alone.
public final class SeaDepth {
    public static final double NONE = Double.POSITIVE_INFINITY;

    // The vanilla aquifer turns underground fluid to lava below Y -54; keep a few blocks of rock
    // over it so a cave under the trench floor rarely opens onto lava.
    public static final double LOWEST = -46;
    static final double DEEPS = -4;
    static final double DEEPS_VARY = 10;
    static final double TRENCH = -44;
    static final double NEAR_D = 1.35;
    static final double FAR_D = 1.75;
    static final double EDGE_RAMP = 900;
    // Where the cut starts from: high enough that a weight near 0 removes nothing.
    static final double CEILING = 120;
    // The ravine's wall begins at this ridge value and reaches the floor RAVINE_WALL later (#64).
    static final double RAVINE_FROM = 0.962;
    static final double RAVINE_WALL = 0.01;
    // The share of deep seas that also have a trench.
    public static final double TRENCH_CHANCE = 0.35;
    // Outside the trench seas (#94) a trench runs only where the patch noise is above PATCH_FROM,
    // at full depth PATCH_EDGE higher: a few stretches per sea, none in most of its water.
    static final double PATCH_FROM = 0.12;
    static final double PATCH_EDGE = 0.2;

    private SeaDepth() {
    }

    // The deeps' weight at a point in a sea: 0 near land or near the sea's border, 1 far from both.
    public static double weight(AtlasGeometry.Sample s, double edge) {
        final double far = s.plate() == null ? 1 : smooth((s.d() - NEAR_D) / (FAR_D - NEAR_D));
        return far * smooth(edge / EDGE_RAMP);
    }

    // Floor target Y at (x, z), or NONE. `deepens` says whether a sea is cut at all (not home, not
    // explored before depth); trenches come from the sea's own hash.
    public static double floor(AtlasGeometry g, double x, double z, Predicate<AtlasGeometry.Sea> deepens) {
        return floor(g, x, z, deepens, sea -> true);
    }

    // `steep` says whether a sea's trench is the ravine (#64) or the old broad valley, which a sea
    // whose trench was already generated keeps (DepthBook.steep).
    public static double floor(AtlasGeometry g, double x, double z, Predicate<AtlasGeometry.Sea> deepens,
            Predicate<AtlasGeometry.Sea> steep) {
        return floor(g, x, z, deepens, steep, sea -> false);
    }

    // `anywhere` says whether a sea follows the rule that any deep sea can have trenches (#94): a
    // trench sea has them throughout as before, and every other deep sea has them in patches, where
    // a slow noise runs high. A sea with chunks from before that rule keeps the old one, trench
    // seas only (DepthBook.trenchAnywhere).
    public static double floor(AtlasGeometry g, double x, double z, Predicate<AtlasGeometry.Sea> deepens,
            Predicate<AtlasGeometry.Sea> steep, Predicate<AtlasGeometry.Sea> anywhere) {
        final AtlasGeometry.Sample s = g.sample(x, z);
        final AtlasGeometry.SeaAt at = g.seaAt(x, z, s);
        if (at == null || at.sea().home() || !deepens.test(at.sea())) {
            return NONE;
        }
        // Off an island (#97) the floor eases down over a fixed run of blocks, not a share of its
        // radius: 40% of a small island's radius is a cliff.
        final double own = AtlasGeometry.isIslands(s.plate())
                ? smooth((s.d() - AtlasGeometry.ISLAND_SLOPE_FROM) * g.islandRadius(s) / AtlasGeometry.ISLAND_APRON)
                        * smooth(at.edge() / EDGE_RAMP)
                : weight(s, at.edge());
        final double w = own * g.homeFade(x, z, EDGE_RAMP);
        if (w <= 0) {
            return NONE;
        }
        final double base = DEEPS + DEEPS_VARY * g.depthNoise(x / 700, z / 700);
        final double inv = 1 - w;
        double y = base + (CEILING - base) * inv * inv;
        final double share = hasTrench(g, at.sea()) ? 1
                : anywhere.test(at.sea()) ? smooth((g.depthNoise(x / 2600 + 97, z / 2600 - 53) - PATCH_FROM) / PATCH_EDGE)
                : 0;
        if (share > 0) {
            // A ridge line where the trench noise crosses zero. The ravine: a floor a few dozen
            // blocks across between walls that drop the last 40 blocks over about 15. The old
            // valley eased down over about 180 blocks.
            final double r = 1 - Math.abs(g.trenchNoise(x / 1800, z / 1800));
            final double t = (steep.test(at.sea()) ? smooth((r - RAVINE_FROM) / RAVINE_WALL)
                    : smooth((r - 0.93) / 0.07)) * w * w * share;
            if (t > 0) {
                final double bottom = TRENCH + 3 * g.depthNoise(x / 90 + 41, z / 90 - 17);
                y = y + (bottom - y) * t;
            }
        }
        return Math.max(LOWEST, y);
    }

    // Inside the old valley trench's band (#64): where a broad-valley trench cut the floor at all.
    public static boolean inValley(AtlasGeometry g, double x, double z) {
        final AtlasGeometry.Sample s = g.sample(x, z);
        final AtlasGeometry.SeaAt at = g.seaAt(x, z, s);
        if (at == null || at.sea().home() || !hasTrench(g, at.sea())) {
            return false;
        }
        return 1 - Math.abs(g.trenchNoise(x / 1800, z / 1800)) > 0.93;
    }

    public static boolean hasTrench(AtlasGeometry g, AtlasGeometry.Sea sea) {
        return Hash.unit(Hash.of(g.seed, 25, sea.i(), sea.j())) < TRENCH_CHANCE;
    }

    static double smooth(double t) {
        if (t <= 0) {
            return 0;
        }
        if (t >= 1) {
            return 1;
        }
        return t * t * (3 - 2 * t);
    }
}
