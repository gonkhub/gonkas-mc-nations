package com.gonk.atlas.geo;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

// Where the continents are and how each one is cut into regions. A pure function of
// (atlas seed, plateSpacing, landChance, x, z): the server uses it to shape terrain, pick
// climates and place ores, and the client uses the very same code to know which region is under
// the mouse on the map. Nothing is stored per world.
//
// TWO LAYOUTS (#6). Atlas 1.0-1.2 put one continent per square grid cell, all about the same
// size, which read as a grid. From 1.3.0 the world uses a varied layout, EXCEPT the starter
// continent: plate (0, 0) and the ocean ring around it come from LegacyLayout, unchanged, so a
// world made before 1.3.0 keeps the continent its players live on block for block.
//
//   keep = 1     inside the starter continent's zone: the sample IS the 1.2 sample, so terrain,
//                climate, regions, names and rolls there are exactly what they were.
//   0 < keep < 1 a ring of open ocean around it, where PlateContinents blends the old ocean
//                floor into the new one. Both layouts are ocean here (guaranteed below), so the
//                blend never makes or removes land.
//   keep = 0     the varied layout.
//
// THE VARIED LAYOUT. The world is cut into cells `cell` blocks across (0.4 of plateSpacing, so
// plateSpacing still sets the world's scale). Each cell may propose one continent, centred
// anywhere in the cell, with a size drawn from a wide skewed range (many small, a few large).
// Proposals are then thinned: one is dropped if a bigger proposal near it would come within a
// minimum gap of it, or if it would come near the starter continent's zone. What survives is
// random in position, size and spacing, so there is no grid to see, and gaps run from narrow
// straits to wide ocean.
//
// A continent is an ellipse with a wobbly radius (three low harmonics) and up to three lobes
// (smaller ellipses off its side, smooth-unioned onto it), seen through a three-octave domain
// warp. Distances are NORMALISED as before: d = 1 is the coast, d = 0.5 halfway in. Because the
// thinning keeps every pair of continents apart by their full reach, continents never touch and
// the old forced-ocean band between neighbours is not needed: `edge` is reported as NO_BAND.
//
// REGIONS. Each continent has 2 to 6 region seeds by size (the old layout: 3 or 4), a point
// belongs to the nearest seed (Voronoi in the continent's own frame, warped so borders wander).
// A region is the unit that gets one climate, one name, and one roll of ores and mobs.
//
// Plates keep their (i, j) address: the starter continent is (0, 0), every other continent is
// addressed by the cell it was proposed in. plate(i, j) and cellOf() still enumerate them.
public final class AtlasGeometry {
    public static final int MAX_REGIONS = 6;

    // Five temperature and five humidity bands: the ones vanilla's OverworldBiomeBuilder
    // splits climate into. A region pins its climate inside one band of each, so it keeps
    // one biome family across its whole area and varies only with terrain (coast, peaks,
    // rivers), which is what makes a region read as "one biome".
    public static final double[] TEMPERATURE_CENTRE = {-0.725, -0.3, 0.025, 0.375, 0.775};
    public static final double[] TEMPERATURE_HALF = {0.275, 0.15, 0.175, 0.175, 0.225};
    public static final double[] HUMIDITY_CENTRE = {-0.675, -0.225, 0.0, 0.2, 0.65};
    public static final double[] HUMIDITY_HALF = {0.325, 0.125, 0.1, 0.1, 0.35};
    // Frozen and scorching are each the rarest; temperate the most common.
    static final double[] TEMPERATURE_WEIGHT = {1.0, 2.0, 3.0, 2.0, 1.5};

    // `edge` for samples of the varied layout, which has no forced-ocean band.
    public static final double NO_BAND = 9.99;

    // The starter continent's zone, in its own (1.2) normalised distance d and edge: keep is 1
    // for d <= KEEP_D and edge >= KEEP_EDGE, falling to 0 by FADE_D / FADE_EDGE. Land in the
    // 1.2 shape needs d < 1.02 and edge > 0.21 (see ContinentShape.legacy), so every bit of the
    // starter continent's land is at keep = 1.
    static final double KEEP_D = 1.15;
    static final double FADE_D = 1.4;
    static final double KEEP_EDGE = 0.2;
    static final double FADE_EDGE = 0.04;

    // Varied-layout normalised distance past which the sea floor is plain open ocean (plate
    // null). ContinentShape fades the floor into open ocean before it.
    public static final double INFLUENCE = 1.75;

    // Varied layout knobs. The cell and the sizes are fractions of plateSpacing (the 1.2
    // continents had a = 0.27 to 0.38 of it).
    private static final double CELL = 0.4;
    private static final double PROPOSE_CHANCE = 0.9;
    private static final double SIZE_MIN = 0.08;
    private static final double SIZE_RANGE = 0.44;
    private static final double SIZE_SKEW = 1.6;
    // A continent's land lies within LAND_REACH of its unit outline (the smooth union can pull
    // the coast out a little past the plain minimum). A tile lists every continent within
    // TILE_REACH, which covers INFLUENCE with the same allowance.
    private static final double LAND_REACH = 1.17;
    private static final double TILE_REACH = 2.0;
    // Minimum gap, as a fraction of plateSpacing, between two continents' land reaches.
    private static final double GAP = 0.02;
    // The most the varied layout's warp moves a point (900 + 260 + 70, noise within [-1, 1]).
    private static final double WARP_REACH = 1230;
    private static final double SMOOTH_K = 8.0;
    private static final int TILE_SHIFT = 10;

    public final long seed;
    public final int spacing;
    public final double landChance;
    public final int cell;

    private final LegacyLayout legacy;
    private final Plate origin;
    // Radius around (0, 0) outside which the starter continent's zone cannot reach.
    private final double zoneRadius;
    // How many cells either side a proposal's thinning and a tile's plate list must look.
    private final int thinReach;
    private final int tileReach;

    private final Noise warpX1;
    private final Noise warpZ1;
    private final Noise warpX2;
    private final Noise warpZ2;
    private final Noise warpX3;
    private final Noise warpZ3;
    private final Noise regionWarpU;
    private final Noise regionWarpV;
    private final Noise seaWarpX;
    private final Noise seaWarpZ;
    // Sea floor shape (#59): the deeps' undulation and the trench lines.
    private final Noise depthNoise;
    private final Noise trenchNoise;
    private final ConcurrentHashMap<Long, Body> proposals = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Plate> plates = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Body[]> tiles = new ConcurrentHashMap<>();
    private final SeaBodies bodies;
    private final Rivers rivers = new Rivers(this);

    // Which sea layout this world uses (#95): 1 is the even cells of #58, 2 the irregular seas with
    // island chains. A world keeps the one its seas were generated under.
    public final int seaLayout;

    public AtlasGeometry(long seed, int spacing, double landChance) {
        this(seed, spacing, landChance, 1);
    }

    public AtlasGeometry(long seed, int spacing, double landChance, int seaLayout) {
        this.seaLayout = seaLayout;
        this.seed = seed;
        this.spacing = spacing;
        this.landChance = landChance;
        this.cell = Math.max(1000, (int) Math.round(spacing * CELL));
        this.legacy = new LegacyLayout(seed, spacing, landChance);
        this.origin = legacy.plate(0, 0);
        this.zoneRadius = FADE_D * origin.a() + LegacyLayout.WARP_REACH;
        final double maxReach = maxUnitReach(spacing);
        this.thinReach = (int) Math.ceil((2 * LAND_REACH * maxReach + GAP * spacing) / cell) + 1;
        this.tileReach = (int) Math.ceil((TILE_REACH * maxReach + (1 << TILE_SHIFT)) / cell) + 1;
        this.warpX1 = new Noise(Hash.of(seed, 201));
        this.warpZ1 = new Noise(Hash.of(seed, 202));
        this.warpX2 = new Noise(Hash.of(seed, 203));
        this.warpZ2 = new Noise(Hash.of(seed, 204));
        this.warpX3 = new Noise(Hash.of(seed, 207));
        this.warpZ3 = new Noise(Hash.of(seed, 208));
        this.regionWarpU = new Noise(Hash.of(seed, 205));
        this.regionWarpV = new Noise(Hash.of(seed, 206));
        this.seaWarpX = new Noise(Hash.of(seed, 209));
        this.seaWarpZ = new Noise(Hash.of(seed, 210));
        this.depthNoise = new Noise(Hash.of(seed, 211));
        this.trenchNoise = new Noise(Hash.of(seed, 212));
        this.bodies = new SeaBodies(this);
    }

    public double depthNoise(double x, double z) {
        return depthNoise.sample(x, z);
    }

    public double trenchNoise(double x, double z) {
        return trenchNoise.sample(x, z);
    }

    // ---- plates -----------------------------------------------------------------------

    public record Plate(int i, int j, boolean exists, double cx, double cz, double a, double b,
            double cos, double sin, int regionCount, double[] seedU, double[] seedV,
            int[] temperature, int[] humidity) {

        // World position of a point given in this plate's normalised frame.
        public double worldX(double u, double v) {
            return cx + u * a * cos - v * b * sin;
        }

        public double worldZ(double u, double v) {
            return cz + u * a * sin + v * b * cos;
        }

        public double regionX(int r) {
            return worldX(seedU[r], seedV[r]);
        }

        public double regionZ(int r) {
            return worldZ(seedU[r], seedV[r]);
        }
    }

    // A varied-layout continent: its plate plus the shape the plate record has no room for.
    // `reach` bounds the unit outline (d = 1) from the centre, in blocks.
    private record Body(Plate plate, boolean proposed, double priority, double reach, double[] harmonic,
            Lobe[] lobes) {
    }

    // A lobe: an ellipse off the side of the main one, in world coordinates.
    private record Lobe(double cx, double cz, double a, double b, double cos, double sin) {
    }

    // The continent addressed by cell (i, j). (0, 0) is always the starter continent.
    public Plate plate(int i, int j) {
        if (i == 0 && j == 0) {
            return origin;
        }
        if (i >= ISLE / 2) {
            return islandPlate(i - ISLE, j - ISLE);
        }
        final long key = key(i, j);
        Plate p = plates.get(key);
        if (p == null) {
            final Body body = proposal(i, j);
            p = kept(body) ? body.plate : notHere(body.plate);
            plates.putIfAbsent(key, p);
            p = plates.get(key);
        }
        return p;
    }

    // The cell a world position falls in, for enumerating the continents near a point (the map
    // does this for its labels: a continent's centre is always inside its own cell).
    public int cellOf(double coord) {
        return (int) Math.floorDiv((long) Math.floor(coord + cell / 2.0), cell);
    }

    private static long key(int i, int j) {
        return ((long) i << 32) | (j & 0xFFFFFFFFL);
    }

    private static Plate notHere(Plate p) {
        return new Plate(p.i, p.j, false, p.cx, p.cz, p.a, p.b, p.cos, p.sin, p.regionCount, p.seedU, p.seedV,
                p.temperature, p.humidity);
    }

    // The largest unit-outline reach any proposal can have, for sizing the search windows: the
    // main ellipse with full wobble (1.3), or the farthest lobe (offset 1.0, size 0.6 x 1.3).
    private static double maxUnitReach(int spacing) {
        return spacing * (SIZE_MIN + SIZE_RANGE) * Math.max(1.3, 1.0 + 0.6 * 1.3);
    }

    private Body proposal(int i, int j) {
        final long key = key(i, j);
        Body b = proposals.get(key);
        if (b == null) {
            b = makeProposal(i, j);
            proposals.putIfAbsent(key, b);
            b = proposals.get(key);
        }
        return b;
    }

    private Body makeProposal(int i, int j) {
        final Hash.Seq rng = new Hash.Seq(Hash.of(seed, 11, i, j));
        final boolean proposed = rng.nextDouble() < PROPOSE_CHANCE;
        final double cx = (i + rng.nextDouble() - 0.5) * cell;
        final double cz = (j + rng.nextDouble() - 0.5) * cell;
        final double t = rng.nextDouble();
        final double a = spacing * (SIZE_MIN + SIZE_RANGE * Math.pow(t, SIZE_SKEW));
        final double b = a * (0.55 + 0.45 * rng.nextDouble());
        final double rot = rng.nextDouble() * Math.PI;
        final double cos = Math.cos(rot);
        final double sin = Math.sin(rot);
        // Wobble: amplitude and phase for harmonics 2, 3 and 5, at most 0.29 together.
        final double[] harmonic = {
                0.06 + 0.08 * rng.nextDouble(), rng.nextDouble() * Math.PI * 2,
                0.03 + 0.06 * rng.nextDouble(), rng.nextDouble() * Math.PI * 2,
                0.02 + 0.04 * rng.nextDouble(), rng.nextDouble() * Math.PI * 2};
        // Lobes: bigger continents grow more of them.
        final int lobeCount = Math.min(3, (int) Math.floor(rng.nextDouble() * (1.5 + 2.5 * t)));
        final Lobe[] lobes = new Lobe[lobeCount];
        double reach = a * 1.3;
        for (int k = 0; k < lobeCount; k++) {
            final double ang = rng.nextDouble() * Math.PI * 2;
            final double off = 0.6 + 0.4 * rng.nextDouble();
            final double size = 0.3 + 0.3 * rng.nextDouble();
            final double u = Math.cos(ang) * off;
            final double v = Math.sin(ang) * off;
            final double lx = cx + u * a * cos - v * b * sin;
            final double lz = cz + u * a * sin + v * b * cos;
            final double la = a * size;
            final double lb = la * (0.5 + 0.5 * rng.nextDouble());
            final double lrot = rng.nextDouble() * Math.PI;
            lobes[k] = new Lobe(lx, lz, la, lb, Math.cos(lrot), Math.sin(lrot));
            reach = Math.max(reach, Math.hypot(lx - cx, lz - cz) + la * 1.3);
        }
        // Regions by size: 2 on an islet, up to 6 on the largest continents. Five or more put
        // one seed in the middle so the interior is not one long pie slice.
        final int count = t < 0.15 ? 2 : t < 0.45 ? 3 : t < 0.7 ? 4 : t < 0.9 ? 5 : 6;
        final double[] su = new double[count];
        final double[] sv = new double[count];
        final int[] temp = new int[count];
        final int[] hum = new int[count];
        final double base = rng.nextDouble() * Math.PI * 2;
        final int ring = count >= 5 ? count - 1 : count;
        for (int r = 0; r < count; r++) {
            if (r == ring) {
                su[r] = (rng.nextDouble() - 0.5) * 0.2;
                sv[r] = (rng.nextDouble() - 0.5) * 0.2;
            } else {
                final double ang = base + r * (Math.PI * 2 / ring) + (rng.nextDouble() - 0.5) * 0.6;
                final double rad = (ring == count ? 0.42 : 0.6) + 0.16 * rng.nextDouble();
                su[r] = Math.cos(ang) * rad;
                sv[r] = Math.sin(ang) * rad;
            }
            temp[r] = weighted(rng.nextDouble(), TEMPERATURE_WEIGHT);
            hum[r] = rng.nextInt(5);
        }
        final Plate plate = new Plate(i, j, true, cx, cz, a, b, cos, sin, count, su, sv, temp, hum);
        // Ties between equal sizes broken by a hash, so priority is a strict order.
        final double priority = reach + Hash.unit(Hash.of(seed, 12, i, j)) * 1e-3;
        return new Body(plate, proposed, priority, reach, harmonic, lobes);
    }

    // A proposal survives if it keeps clear of the starter continent's zone and of every
    // bigger proposal near it that itself survives: biggest first, the rest fit around them.
    // The recursion only ever climbs to strictly higher priority, so it ends, and the answer
    // is the same whichever plate is asked about first.
    private boolean kept(Body p) {
        if (!p.proposed) {
            return false;
        }
        final double fromOrigin = Math.hypot(p.plate.cx, p.plate.cz);
        if (fromOrigin < zoneRadius + WARP_REACH + LAND_REACH * p.reach + GAP * spacing) {
            return false;
        }
        final int i = p.plate.i;
        final int j = p.plate.j;
        for (int di = -thinReach; di <= thinReach; di++) {
            for (int dj = -thinReach; dj <= thinReach; dj++) {
                if ((di == 0 && dj == 0) || (i + di == 0 && j + dj == 0)) {
                    continue;
                }
                final Body q = proposal(i + di, j + dj);
                if (!q.proposed || q.priority < p.priority) {
                    continue;
                }
                final double gap = Math.hypot(p.plate.cx - q.plate.cx, p.plate.cz - q.plate.cz)
                        - LAND_REACH * (p.reach + q.reach);
                if (gap >= GAP * spacing || !plate(i + di, j + dj).exists()) {
                    continue;
                }
                return false;
            }
        }
        return true;
    }

    static int weighted(double roll, double[] weights) {
        double total = 0;
        for (double w : weights) {
            total += w;
        }
        double t = roll * total;
        for (int k = 0; k < weights.length; k++) {
            t -= weights[k];
            if (t < 0) {
                return k;
            }
        }
        return weights.length - 1;
    }

    // ---- sampling ---------------------------------------------------------------------

    // What lies at a world position. `plate` is null in open ocean. `d` is the normalised
    // distance into the nearest continent (lower is further inland), `edge` how far the point
    // is from the forced-ocean band (starter continent only; NO_BAND elsewhere), `region` the
    // region of `plate` the point falls in. `keep` is how much of the 1.2 layout applies here
    // (see the top of the file); when it is strictly between 0 and 1, `fresh` is the varied
    // layout's sample at the same point, for PlateContinents to blend towards.
    public record Sample(Plate plate, double d, double edge, int region, double keep, Sample fresh) {
        public Sample(Plate plate, double d, double edge, int region) {
            this(plate, d, edge, region, 0, null);
        }

        public boolean land() {
            return plate != null && d < 1.0 && edge > 0.22;
        }
    }

    private static final Sample OPEN_OCEAN = new Sample(null, Double.MAX_VALUE, Double.MAX_VALUE, -1);

    public Sample sample(double x, double z) {
        if (x * x + z * z < zoneRadius * zoneRadius) {
            final Sample old = legacy.sample(x, z);
            final double keep = keep(old);
            if (keep >= 1) {
                return new Sample(old.plate(), old.d(), old.edge(), old.region(), 1, null);
            }
            if (keep > 0) {
                return new Sample(old.plate(), old.d(), old.edge(), old.region(), keep, varied(x, z));
            }
        }
        return seaLayout >= 2 ? islandOr(varied(x, z), x, z) : varied(x, z);
    }

    // 0 anywhere inside the starter continent's zone (which holds home waters and its fading
    // ring), easing to 1 over `ramp` blocks past it. The keep ring is not a border between sea
    // cells, so a sea's own edge ramp does not cover it: without this a deepened sea touching home
    // waters would meet them in a wall (#59).
    public double homeFade(double x, double z, double ramp) {
        return smooth((Math.sqrt(x * x + z * z) - zoneRadius) / ramp);
    }

    // The 1.2 layout's own sample, for checking that the starter continent is unchanged.
    public Sample legacySample(double x, double z) {
        return legacy.sample(x, z);
    }

    // How much of the 1.2 layout applies at a 1.2 sample: 1 on the starter continent and its
    // near water, fading out through the ocean around it, 0 on any other 1.2 continent.
    private double keep(Sample old) {
        if (old.plate() != origin) {
            return 0;
        }
        return smooth((FADE_D - old.d()) / (FADE_D - KEEP_D))
                * smooth((old.edge() - FADE_EDGE) / (KEEP_EDGE - FADE_EDGE));
    }

    private static double smooth(double t) {
        if (t <= 0) {
            return 0;
        }
        if (t >= 1) {
            return 1;
        }
        return t * t * (3 - 2 * t);
    }

    private Sample varied(double x, double z) {
        // Three octaves of warp: a broad one that bends whole outlines, one for capes and bays,
        // and a fine one that roughens the coast.
        final double wx = x + 900 * warpX1.sample(x / 3200.0, z / 3200.0)
                + 260 * warpX2.sample(x / 900.0, z / 900.0)
                + 70 * warpX3.sample(x / 260.0, z / 260.0);
        final double wz = z + 900 * warpZ1.sample(x / 3200.0, z / 3200.0)
                + 260 * warpZ2.sample(x / 900.0, z / 900.0)
                + 70 * warpZ3.sample(x / 260.0, z / 260.0);
        Body best = null;
        double d1 = Double.MAX_VALUE;
        for (Body body : tile((int) Math.floor(wx) >> TILE_SHIFT, (int) Math.floor(wz) >> TILE_SHIFT)) {
            final double d = distance(body, wx, wz);
            if (d < d1) {
                d1 = d;
                best = body;
            }
        }
        if (best == null || d1 >= INFLUENCE) {
            return OPEN_OCEAN;
        }
        final Plate p = best.plate;
        final double dx = wx - p.cx;
        final double dz = wz - p.cz;
        final double u = (dx * p.cos + dz * p.sin) / p.a;
        final double v = (-dx * p.sin + dz * p.cos) / p.b;
        return new Sample(p, d1, NO_BAND, regionOf(p, u, v));
    }

    // A varied-layout continent's own normalised distance at a world position, whichever continent
    // is nearest there: what its rivers are traced through (#100).
    public double dOf(Plate plate, double x, double z) {
        final double wx = x + 900 * warpX1.sample(x / 3200.0, z / 3200.0)
                + 260 * warpX2.sample(x / 900.0, z / 900.0)
                + 70 * warpX3.sample(x / 260.0, z / 260.0);
        final double wz = z + 900 * warpZ1.sample(x / 3200.0, z / 3200.0)
                + 260 * warpZ2.sample(x / 900.0, z / 900.0)
                + 70 * warpZ3.sample(x / 260.0, z / 260.0);
        return distance(proposal(plate.i(), plate.j()), wx, wz);
    }

    public Rivers rivers() {
        return rivers;
    }

    // Normalised distance to a body: the smooth minimum over its main ellipse and its lobes,
    // each measured against a radius that wobbles with the angle.
    private static double distance(Body body, double wx, double wz) {
        final Plate p = body.plate;
        double sum = Math.exp(-SMOOTH_K * ellipse(wx - p.cx, wz - p.cz, p.a, p.b, p.cos, p.sin, body.harmonic, 0));
        for (int k = 0; k < body.lobes.length; k++) {
            final Lobe l = body.lobes[k];
            sum += Math.exp(-SMOOTH_K * ellipse(wx - l.cx, wz - l.cz, l.a, l.b, l.cos, l.sin, body.harmonic, k + 1));
        }
        return -Math.log(sum) / SMOOTH_K;
    }

    private static double ellipse(double dx, double dz, double a, double b, double cos, double sin, double[] h,
            int shift) {
        final double u = (dx * cos + dz * sin) / a;
        final double v = (-dx * sin + dz * cos) / b;
        final double r = Math.sqrt(u * u + v * v);
        if (r < 1e-9) {
            return 0;
        }
        final double th = Math.atan2(v, u) + shift * 1.7;
        final double wobble = 1 + h[0] * Math.cos(2 * th + h[1]) + h[2] * Math.cos(3 * th + h[3])
                + h[4] * Math.cos(5 * th + h[5]);
        return r / wobble;
    }

    // The surviving continents whose influence can reach a 1024-block tile (of warped space).
    private Body[] tile(int ti, int tj) {
        final long key = key(ti, tj);
        Body[] list = tiles.get(key);
        if (list == null) {
            list = buildTile(ti, tj);
            tiles.putIfAbsent(key, list);
        }
        return list;
    }

    private Body[] buildTile(int ti, int tj) {
        final double size = 1 << TILE_SHIFT;
        final double x0 = ti * size;
        final double z0 = tj * size;
        final int ci = cellOf(x0 + size / 2);
        final int cj = cellOf(z0 + size / 2);
        final List<Body> out = new ArrayList<>();
        for (int di = -tileReach; di <= tileReach; di++) {
            for (int dj = -tileReach; dj <= tileReach; dj++) {
                final int i = ci + di;
                final int j = cj + dj;
                if ((i == 0 && j == 0) || !plate(i, j).exists()) {
                    continue;
                }
                final Body b = proposal(i, j);
                // Distance from the continent's centre to the tile rectangle.
                final double nx = Math.max(x0, Math.min(b.plate.cx, x0 + size));
                final double nz = Math.max(z0, Math.min(b.plate.cz, z0 + size));
                if (Math.hypot(b.plate.cx - nx, b.plate.cz - nz) < TILE_REACH * b.reach) {
                    out.add(b);
                }
            }
        }
        return out.toArray(new Body[0]);
    }

    // ---- seas (#58) -------------------------------------------------------------------
    //
    // Water past a continent's coastal shelf (d >= SEA_D, or open ocean with no plate at all)
    // belongs to a SEA. Seas are a warped Voronoi over a jittered grid SEA_CELL of plateSpacing
    // across, independent of the continents, so one sea can wash several coasts and an ocean
    // crossing passes through two or three of them. A sea is addressed by its grid cell (i, j).
    //
    // HOME WATERS. Every point of the starter continent's zone (keep > 0) and all of sea cell
    // (0, 0) form one sea, the starter continent's home waters: named like any other, never rolled.
    // Between the beach (d 1.05) and the sea is the shelf, which belongs to no region and no sea.
    // The shelf is at most about SHELF_BLOCKS wide on every continent (#63): d is measured in units of
    // the continent's size, so a fixed SEA_D made it ~200 blocks on an islet and ~1,500 on the
    // biggest continents, and players sailed a long way through no sea at all. Never past SEA_D,
    // so a sea only ever grows toward the coast, never loses water it had.

    public static final double SEA_D = 1.2;
    static final double SHELF_BLOCKS = 200;
    static final double SHELF_MIN_D = 1.05;
    private static final double SEA_CELL = 0.6;

    // Where the sea begins off this continent, in its normalised distance.
    public static double seaD(Plate plate) {
        return Math.max(SHELF_MIN_D, Math.min(SEA_D, 1 + SHELF_BLOCKS / Math.max(1, plate.a())));
    }

    public record Sea(int i, int j) {
        public boolean home() {
            return i == 0 && j == 0;
        }
    }

    public int seaCell() {
        return Math.max(2000, (int) Math.round(spacing * SEA_CELL));
    }

    public static boolean atSea(Sample s) {
        return s.plate() == null || s.d() >= seaD(s.plate()) || s.edge() < 0.1;
    }

    // The sea at a position, or null on land and the shelf. `s` is sample(x, z).
    public Sea sea(double x, double z, Sample s) {
        final SeaAt at = seaAt(x, z, s);
        return at == null ? null : at.sea();
    }

    // A sea and how far inside it a point lies: `edge` is the distance in blocks (in the warped
    // layout) to the nearest border with another sea. Home waters report an infinite edge.
    public record SeaAt(Sea sea, double edge) {
    }

    public SeaAt seaAt(double x, double z, Sample s) {
        if (!atSea(s)) {
            return null;
        }
        if (s.keep() > 0) {
            return new SeaAt(HOME, Double.POSITIVE_INFINITY);
        }
        if (seaLayout >= 2) {
            return irregularAt(x, z);
        }
        final int c = seaCell();
        final double wx = x + 0.22 * c * seaWarpX.sample(x / (c * 0.45), z / (c * 0.45));
        final double wz = z + 0.22 * c * seaWarpZ.sample(x / (c * 0.45), z / (c * 0.45));
        final int ci = (int) Math.floor(wx / c);
        final int cj = (int) Math.floor(wz / c);
        int bi = ci;
        int bj = cj;
        double best = Double.MAX_VALUE;
        double bx = 0;
        double bz = 0;
        for (int di = -1; di <= 1; di++) {
            for (int dj = -1; dj <= 1; dj++) {
                final double sx = seaX(ci + di, cj + dj);
                final double sz = seaZ(ci + di, cj + dj);
                final double dd = (wx - sx) * (wx - sx) + (wz - sz) * (wz - sz);
                if (dd < best) {
                    best = dd;
                    bi = ci + di;
                    bj = cj + dj;
                    bx = sx;
                    bz = sz;
                }
            }
        }
        // Distance to the bisector with each other site; the smallest is the distance to the border.
        double edge = Double.POSITIVE_INFINITY;
        for (int di = -2; di <= 2; di++) {
            for (int dj = -2; dj <= 2; dj++) {
                if (ci + di == bi && cj + dj == bj) {
                    continue;
                }
                final double sx = seaX(ci + di, cj + dj);
                final double sz = seaZ(ci + di, cj + dj);
                final double dd = (wx - sx) * (wx - sx) + (wz - sz) * (wz - sz);
                final double span = Math.sqrt((sx - bx) * (sx - bx) + (sz - bz) * (sz - bz));
                if (span > 0) {
                    edge = Math.min(edge, (dd - best) / (2 * span));
                }
            }
        }
        final Sea sea = bi == 0 && bj == 0 ? HOME : new Sea(bi, bj);
        return new SeaAt(sea, sea.home() ? Double.POSITIVE_INFINITY : edge);
    }

    public Sea sea(double x, double z) {
        return sea(x, z, sample(x, z));
    }

    // The sea cell whose territory holds a point, on land and shelf as well as at sea (#70): the
    // cell seaAt would give it if it were open water. Cell (0, 0) comes back as itself (home()).
    public Sea seaCellAt(double x, double z) {
        if (seaLayout >= 2) {
            return irregularAt(x, z).sea();
        }
        final int c = seaCell();
        final double wx = x + 0.22 * c * seaWarpX.sample(x / (c * 0.45), z / (c * 0.45));
        final double wz = z + 0.22 * c * seaWarpZ.sample(x / (c * 0.45), z / (c * 0.45));
        final int ci = (int) Math.floor(wx / c);
        final int cj = (int) Math.floor(wz / c);
        int bi = ci;
        int bj = cj;
        double best = Double.MAX_VALUE;
        for (int di = -1; di <= 1; di++) {
            for (int dj = -1; dj <= 1; dj++) {
                final double sx = seaX(ci + di, cj + dj);
                final double sz = seaZ(ci + di, cj + dj);
                final double dd = (wx - sx) * (wx - sx) + (wz - sz) * (wz - sz);
                if (dd < best) {
                    best = dd;
                    bi = ci + di;
                    bj = cj + dj;
                }
            }
        }
        return new Sea(bi, bj);
    }

    // How the sea cells join into named bodies of water (#70).
    public SeaBodies bodies() {
        return bodies;
    }

    private static final Sea HOME = new Sea(0, 0);

    // A point of open water that belongs to the sea: where its name sits on the map, and where its
    // climate and enemy levels are read. The seed point when that is open water of this sea, else
    // the first such point on rings around it; the seed point if none (a sea almost all land).
    public double[] seaAnchor(int i, int j) {
        return anchors.computeIfAbsent(key(i, j), k -> findAnchor(i, j));
    }

    private double[] findAnchor(int i, int j) {
        final double x0 = seaX(i, j);
        final double z0 = seaZ(i, j);
        if (ownSea(x0, z0, i, j)) {
            return new double[] {x0, z0};
        }
        final int c = seaCell();
        for (double r = 0.08; r <= (seaLayout >= 2 ? 2.0 : 0.5); r += 0.06) {
            for (int a = 0; a < 12; a++) {
                final double ang = a * Math.PI / 6 + r * 7;
                final double x = x0 + Math.cos(ang) * r * c;
                final double z = z0 + Math.sin(ang) * r * c;
                if (ownSea(x, z, i, j)) {
                    return new double[] {x, z};
                }
            }
        }
        return new double[] {x0, z0};
    }

    // Open water (not the shelf) of sea (i, j), a little way out from any coast.
    private boolean ownSea(double x, double z, int i, int j) {
        final Sample s = sample(x, z);
        final Sea sea = sea(x, z, s);
        return sea != null && sea.i() == i && sea.j() == j && (s.plate() == null || s.d() > 1.35);
    }

    private final ConcurrentHashMap<Long, double[]> anchors = new ConcurrentHashMap<>();

    // A sea's seed point: the Voronoi site its cell is cut around.
    public double seaX(int i, int j) {
        if (seaLayout >= 2 && !(i == 0 && j == 0)) {
            return (i + 0.04 + 0.92 * Hash.unit(Hash.of(seed, 21, i, j))) * seaCell();
        }
        return (i + 0.15 + 0.7 * Hash.unit(Hash.of(seed, 21, i, j))) * seaCell();
    }

    public double seaZ(int i, int j) {
        if (seaLayout >= 2 && !(i == 0 && j == 0)) {
            return (j + 0.04 + 0.92 * Hash.unit(Hash.of(seed, 22, i, j))) * seaCell();
        }
        return (j + 0.15 + 0.7 * Hash.unit(Hash.of(seed, 22, i, j))) * seaCell();
    }

    // ---- irregular seas (#95, sea layout 2) -----------------------------------------------
    //
    // The even cells read as a grid on the map: every sea the same size, borders about the same
    // distance apart. Layout 2 keeps the grid of seed points (so a sea is still addressed by its
    // cell and everything keyed by cell goes on working) and changes how the water is shared out:
    //
    //   size      each seed has a weight - small 0.6, medium 1, large 1.5 - and distance to it is
    //             divided by the weight, so a large sea pushes its borders out over its neighbours
    //             and a small one is a cove between them
    //   shape     each seed has an axis and a stretch up to 1.8: distance counts for less along the
    //             axis, which makes long seas and channels
    //   gaps      one seed in five is absent, and its water goes to whoever is nearest
    //   borders   a second, finer warp on top of the first, so no border runs straight
    //
    // Home waters (cell 0, 0) are always present, medium and round. An absent cell has no water:
    // nothing ever returns it.

    private record Site(double x, double z, double w, double cos, double sin, double stretch, boolean present) {
    }

    private final ConcurrentHashMap<Long, Site> sites = new ConcurrentHashMap<>();
    private static final int SITE_REACH = 3;

    private Site site(int i, int j) {
        final long k = key(i, j);
        final Site cached = sites.get(k);
        if (cached != null) {
            return cached;
        }
        final Site made;
        if (i == 0 && j == 0) {
            made = new Site(seaX(i, j), seaZ(i, j), 1, 1, 0, 1, true);
        } else {
            final Hash.Seq rng = new Hash.Seq(Hash.of(seed, 26, i, j));
            final boolean present = rng.nextDouble() >= 0.2;
            final double size = rng.nextDouble();
            final double w = size < 0.28 ? 0.6 : size < 0.74 ? 1.0 : 1.5;
            final double angle = rng.nextDouble() * Math.PI;
            final double stretch = 1 + 0.8 * rng.nextDouble() * rng.nextDouble();
            made = new Site(seaX(i, j), seaZ(i, j), w, Math.cos(angle), Math.sin(angle), stretch, present);
        }
        sites.put(k, made);
        return made;
    }

    // Whether cell (i, j) is a sea at all in this layout (always, in layout 1).
    public boolean seaPresent(int i, int j) {
        return seaLayout < 2 || site(i, j).present();
    }

    private static double measure(Site s, double wx, double wz) {
        final double dx = wx - s.x();
        final double dz = wz - s.z();
        final double along = dx * s.cos() + dz * s.sin();
        final double across = dz * s.cos() - dx * s.sin();
        return Math.sqrt(along * along / s.stretch() + across * across * s.stretch()) / s.w();
    }

    private SeaAt irregularAt(double x, double z) {
        final int c = seaCell();
        double wx = x + 0.22 * c * seaWarpX.sample(x / (c * 0.45), z / (c * 0.45));
        double wz = z + 0.22 * c * seaWarpZ.sample(x / (c * 0.45), z / (c * 0.45));
        wx += 0.035 * c * seaWarpZ.sample(x / (c * 0.16) + 31.7, z / (c * 0.16) - 12.3);
        wz += 0.035 * c * seaWarpX.sample(x / (c * 0.16) - 5.9, z / (c * 0.16) + 44.1);
        final int ci = (int) Math.floor(wx / c);
        final int cj = (int) Math.floor(wz / c);
        Site bestSite = null;
        int bi = ci;
        int bj = cj;
        double best = Double.MAX_VALUE;
        for (int di = -SITE_REACH; di <= SITE_REACH; di++) {
            for (int dj = -SITE_REACH; dj <= SITE_REACH; dj++) {
                final Site s = site(ci + di, cj + dj);
                if (!s.present()) {
                    continue;
                }
                final double m = measure(s, wx, wz);
                if (m < best) {
                    best = m;
                    bestSite = s;
                    bi = ci + di;
                    bj = cj + dj;
                }
            }
        }
        if (bestSite == null) {
            return new SeaAt(new Sea(ci, cj), 0);
        }
        // How far inside: along the line to another seed the two measures meet where they are
        // equal, and each grows by 1 / weight per block, so the gap closes at the sum of those.
        double edge = Double.POSITIVE_INFINITY;
        for (int di = -SITE_REACH; di <= SITE_REACH; di++) {
            for (int dj = -SITE_REACH; dj <= SITE_REACH; dj++) {
                if (ci + di == bi && cj + dj == bj) {
                    continue;
                }
                final Site s = site(ci + di, cj + dj);
                if (!s.present()) {
                    continue;
                }
                edge = Math.min(edge, (measure(s, wx, wz) - best) / (1 / bestSite.w() + 1 / s.w()));
            }
        }
        final Sea sea = bi == 0 && bj == 0 ? HOME : new Sea(bi, bj);
        return new SeaAt(sea, sea.home() ? Double.POSITIVE_INFINITY : edge);
    }

    // ---- island chains (#95, sea layout 2) ------------------------------------------------
    //
    // Two seas in five have a chain of islands: four to nine of them strung along a gentle arc
    // that starts near the sea's seed point, each 110 to 490 blocks in radius (most toward the
    // small end, the odd one large), several hundred blocks apart. An island is only kept where its centre is open water far from any continent
    // and outside the starter continent's zone. They are terrain, not regions: an island belongs
    // to the sea it stands in, and PlateContinents raises the land for it.
    //
    // ISLANDS AS REGIONS (#97). That last sentence held for one draft. A chain is now a land of its
    // own in everything but size: a Plate, addressed (sea i + ISLE, sea j + ISLE) so it can never
    // meet a continent's cell, whose regions are its islands, one each. sample() names that plate
    // and the island's index wherever a point lies within INFLUENCE radii of an island, with d the
    // distance in island radii, so the continent arithmetic shapes it (land to about d 0.95, the
    // shelf, then the sea easing down from 1.35) and every system keyed by plate and region - rolls,
    // stone, ores, plants, trees, mobs, climate, names, finders, the map card - treats an island as
    // a region with no code of its own.

    public record Island(double x, double z, double r) {
    }

    private static final Island[] NO_ISLANDS = new Island[0];
    private final ConcurrentHashMap<Long, Island[]> islands = new ConcurrentHashMap<>();
    // Past this many radii from an island's centre there is no trace of it in the sea floor.
    static final double ISLAND_SHELF = 1.6;

    public static final int ISLE = 1 << 20;
    // Off an island the sea floor starts down at ISLAND_SLOPE_FROM radii (the same d as off a continent) and is at full depth
    // ISLAND_APRON blocks farther out, whatever the island's size.
    public static final double ISLAND_SLOPE_FROM = 1.35;
    public static final double ISLAND_APRON = 420;

    // The radius in blocks of the island a sample names. `s.plate()` must be an island chain.
    public double islandRadius(Sample s) {
        final Island[] isles = islands(s.plate().i() - ISLE, s.plate().j() - ISLE);
        return s.region() >= 0 && s.region() < isles.length ? isles[s.region()].r() : 100;
    }

    public static boolean isIslands(Plate plate) {
        return plate != null && plate.i() >= ISLE / 2;
    }

    private final ConcurrentHashMap<Long, Plate> islandPlates = new ConcurrentHashMap<>();

    // The island chain of sea cell (si, sj) as a plate; `exists` is false when the sea has none.
    public Plate islandPlate(int si, int sj) {
        final long k = key(si, sj);
        final Plate cached = islandPlates.get(k);
        if (cached != null) {
            return cached;
        }
        final Island[] isles = islands(si, sj);
        final int n = isles.length;
        double cx = 0;
        double cz = 0;
        for (Island isle : isles) {
            cx += isle.x() / Math.max(1, n);
            cz += isle.z() / Math.max(1, n);
        }
        double a = 1;
        for (Island isle : isles) {
            a = Math.max(a, Math.hypot(isle.x() - cx, isle.z() - cz) + isle.r());
        }
        final double[] su = new double[n];
        final double[] sv = new double[n];
        final int[] temp = new int[n];
        final int[] hum = new int[n];
        final Hash.Seq rng = new Hash.Seq(Hash.of(seed, 28, si, sj));
        // One climate for the chain, and the odd island a step off it.
        final int chainTemp = weighted(rng.nextDouble(), TEMPERATURE_WEIGHT);
        final int chainHum = rng.nextInt(5);
        for (int r = 0; r < n; r++) {
            su[r] = (isles[r].x() - cx) / a;
            sv[r] = (isles[r].z() - cz) / a;
            final boolean off = rng.nextDouble() < 0.25;
            temp[r] = off ? Math.max(0, Math.min(4, chainTemp + (rng.nextDouble() < 0.5 ? -1 : 1))) : chainTemp;
            hum[r] = off ? rng.nextInt(5) : chainHum;
        }
        final Plate made = new Plate(si + ISLE, sj + ISLE, n > 0, cx, cz, a, a, 1, 0, n, su, sv, temp, hum);
        islandPlates.putIfAbsent(k, made);
        return islandPlates.get(k);
    }

    // The island a point belongs to, if it is within INFLUENCE radii of one; else `v` as it came.
    private Sample islandOr(Sample v, double x, double z) {
        final int c = seaCell();
        final int ci = (int) Math.floor(x / c);
        final int cj = (int) Math.floor(z / c);
        double best = Double.MAX_VALUE;
        int bi = 0;
        int bj = 0;
        int index = -1;
        for (int di = -1; di <= 1; di++) {
            for (int dj = -1; dj <= 1; dj++) {
                final Island[] isles = islands(ci + di, cj + dj);
                for (int n = 0; n < isles.length; n++) {
                    final Island isle = isles[n];
                    final double dx = x - isle.x();
                    final double dz = z - isle.z();
                    // An island's sample reaches past the coast by ISLAND_APRON blocks at least, so
                    // the sea floor has room to ease down from a small island (SeaDepth).
                    final double limit = Math.max(INFLUENCE, ISLAND_SLOPE_FROM + (ISLAND_APRON + 40) / isle.r());
                    final double far = isle.r() * limit * 1.4;
                    if (Math.abs(dx) > far || Math.abs(dz) > far) {
                        continue;
                    }
                    // A ragged coast: the radius wobbles with two fine noises.
                    final double rag = 1 + 0.2 * seaWarpX.sample(x / 70.0 + 9.1, z / 70.0 - 3.7)
                            + 0.09 * seaWarpZ.sample(x / 23.0, z / 23.0);
                    final double d = Math.sqrt(dx * dx + dz * dz) / (isle.r() * rag);
                    if (d < limit && d < best) {
                        best = d;
                        bi = ci + di;
                        bj = cj + dj;
                        index = n;
                    }
                }
            }
        }
        return index < 0 ? v : new Sample(islandPlate(bi, bj), best, NO_BAND, index);
    }

    public Island[] islands(int i, int j) {
        if (seaLayout < 2 || (i == 0 && j == 0)) {
            return NO_ISLANDS;
        }
        final long k = key(i, j);
        final Island[] cached = islands.get(k);
        if (cached != null) {
            return cached;
        }
        final Island[] made = makeIslands(i, j);
        islands.put(k, made);
        return made;
    }

    private Island[] makeIslands(int i, int j) {
        final Hash.Seq rng = new Hash.Seq(Hash.of(seed, 27, i, j));
        if (!site(i, j).present() || rng.nextDouble() >= 0.4) {
            return NO_ISLANDS;
        }
        final int c = seaCell();
        final int count = 4 + rng.nextInt(6);
        double x = seaX(i, j) + (rng.nextDouble() - 0.5) * 0.3 * c;
        double z = seaZ(i, j) + (rng.nextDouble() - 0.5) * 0.3 * c;
        double heading = rng.nextDouble() * Math.PI * 2;
        final double bend = (rng.nextDouble() - 0.5) * 0.9;
        final java.util.List<Island> out = new java.util.ArrayList<>();
        for (int n = 0; n < count; n++) {
            final double r = 110 + 380 * rng.nextDouble() * rng.nextDouble();
            final double reach = Math.hypot(x - seaX(i, j), z - seaZ(i, j));
            if (reach < 0.85 * c && islandFits(x, z, r)) {
                out.add(new Island(x, z, r));
            }
            final double step = r * 2.3 + 250 + 550 * rng.nextDouble();
            heading += bend + (rng.nextDouble() - 0.5) * 0.5;
            x += Math.cos(heading) * step;
            z += Math.sin(heading) * step;
        }
        return out.toArray(NO_ISLANDS);
    }

    private boolean islandFits(double x, double z, double r) {
        final double out = Math.sqrt(x * x + z * z);
        if (out < zoneRadius + 1500) {
            return false;
        }
        for (int a = 0; a < 4; a++) {
            // varied(), not sample(): sample() asks for islands, and would come back here.
            final Sample s = varied(x + Math.cos(a * Math.PI / 2) * r * 2.5, z + Math.sin(a * Math.PI / 2) * r * 2.5);
            if (s.plate() != null && s.d() < 1.75) {
                return false;
            }
        }
        return true;
    }

    private int regionOf(Plate p, double u, double v) {
        final double ru = u + 0.16 * regionWarpU.sample(u * 2.2 + p.i * 7.1, v * 2.2 + p.j * 3.3);
        final double rv = v + 0.16 * regionWarpV.sample(u * 2.2 + p.i * 7.1, v * 2.2 + p.j * 3.3);
        int best = 0;
        double bestD = Double.MAX_VALUE;
        for (int r = 0; r < p.regionCount; r++) {
            final double du = ru - p.seedU[r];
            final double dv = rv - p.seedV[r];
            final double dd = du * du + dv * dv;
            if (dd < bestD) {
                bestD = dd;
                best = r;
            }
        }
        return best;
    }
}
