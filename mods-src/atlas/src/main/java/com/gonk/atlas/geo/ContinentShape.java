package com.gonk.atlas.geo;

// The `continents` value Atlas hands the rest of worldgen, from Continents' own value c0 and
// where the point sits in the atlas layout. Pure arithmetic, so the preview tool and the
// starter-continent check can run it without a server. PlateContinents is the density function
// that calls it.
//
// Atlas decides where land may be; Continents adds the character. The value is the plate's own
// profile (rising from the coast to the middle) plus 30% of c0, then held between a floor and a
// ceiling that depend on d (normalised distance from the continent's centre) and, on the
// starter continent only, edge (distance from the 1.2 forced-ocean band):
//
//   d < 0.55          floor -0.08: always land. A continent's heart is never sea.
//   0.55 .. 0.75      the floor falls away: inland seas and deep bays can reach in here.
//   0.9 .. 1.02       the ceiling falls to ocean: the coast must end by the outline.
//   beyond 1.0        deeper ocean the further out, down to -0.8.
//   edge < 0.3        the ceiling is ocean too, whatever d says, so two continents never join.
//
// The vanilla coast sits at about -0.11 to -0.19; below -0.19 is ocean.
public final class ContinentShape {
    // Varied layout: past FADE_FROM the sea floor eases into plain open ocean, reached at
    // AtlasGeometry.INFLUENCE where the sample stops naming a plate.
    private static final double FADE_FROM = 1.45;

    private ContinentShape() {
    }

    public static double of(double c0, AtlasGeometry.Sample s) {
        if (s.plate() == null) {
            return openOcean(c0);
        }
        if (s.keep() >= 1) {
            return legacy(c0, s.d(), s.edge());
        }
        if (s.keep() > 0) {
            final double fresh = s.fresh().plate() == null ? openOcean(c0) : varied(c0, s.fresh().d());
            return s.keep() * legacy(c0, s.d(), s.edge()) + (1 - s.keep()) * fresh;
        }
        return varied(c0, s.d());
    }

    // An island chain's land (#95) over whatever the layout gave: `land` is AtlasGeometry.islandLand,
    // 0 away from islands and 1 on an island's heart. From the open-ocean floor up through the
    // coast (about -0.15) to low inland, with a little of Continents' own value for relief.
    public static double island(double c, double c0, double land) {
        if (land <= 0) {
            return c;
        }
        // The coast (about -0.15) falls where `land` is near 0.45; the heart reaches well inland
        // (0.4), high enough that the terrain there stands clear of the water.
        final double top = -0.62 + 1.02 * land + 0.06 * Math.max(-1, Math.min(1, c0)) * land;
        return Math.max(c, top);
    }

    public static double openOcean(double c0) {
        return Math.min(c0, -0.8);
    }

    // The atlas 1.0-1.2 shape, unchanged: the starter continent is still built from it.
    public static double legacy(double c0, double d, double e) {
        // The plate's own profile: high in the middle, falling through the coast (about -0.15)
        // near d = 0.95. Continents' value rides on top at 30%, so its broad highlands, inland
        // seas and ragged coasts still show - at full strength its ocean-scale noise would drown
        // whole continents (first test world: spawn's continent was deep ocean 1500 blocks out).
        final double profile = 0.45 - 0.65 * d;
        final double v = profile + 0.3 * Math.max(-1.2, Math.min(1.2, c0));
        final double oceanT = clamp01(Math.max((d - 0.9) / 0.12, (0.30 - e) / 0.10));
        final double hi = lerp(oceanT, 1.5, -0.3) - 0.5 * clamp01((d - 1.0) / 0.4);
        final double landT = clamp01((0.75 - d) / 0.2) * clamp01((e - 0.30) / 0.15);
        final double lo = lerp(landT, -1.5, -0.08);
        return Math.min(Math.max(v, lo), hi);
    }

    // The varied layout: the same profile with no forced-ocean band (its continents never come
    // close enough to need one), easing into open ocean at the edge of a continent's reach so
    // the sea floor has no step where one continent's influence ends.
    public static double varied(double c0, double d) {
        final double near = legacy(c0, d, Double.MAX_VALUE);
        final double t = clamp01((d - FADE_FROM) / (AtlasGeometry.INFLUENCE - FADE_FROM));
        return t <= 0 ? near : lerp(t * t * (3 - 2 * t), near, openOcean(c0));
    }

    private static double clamp01(double v) {
        return v < 0 ? 0 : v > 1 ? 1 : v;
    }

    private static double lerp(double t, double a, double b) {
        return a + (b - a) * t;
    }
}
