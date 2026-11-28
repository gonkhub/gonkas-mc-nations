package com.gonk.atlas.geo;

import java.util.concurrent.ConcurrentHashMap;

// The atlas 1.0-1.2 continent layout, kept VERBATIM so the starter continent (plate 0,0) comes
// out exactly as it did on worlds made before 1.3.0 (#6). Do not edit the arithmetic here: a
// changed constant, a reordered draw or a different noise seed moves the starter continent's
// coastline under the live world. AtlasGeometry asks this class only about the starter
// continent and the ocean ring around it; everywhere else it uses its own varied layout.
//
// The old layout: a square grid of plates `spacing` apart, each either open ocean or one
// continent (a warped ellipse around a slightly jittered centre), with a band of forced ocean
// where two plates are about equally close. `edge` in a Sample is the distance from that band.
final class LegacyLayout {
    private final long seed;
    private final int spacing;
    private final double landChance;

    private final Noise warpX1;
    private final Noise warpZ1;
    private final Noise warpX2;
    private final Noise warpZ2;
    private final Noise regionWarpU;
    private final Noise regionWarpV;
    private final ConcurrentHashMap<Long, AtlasGeometry.Plate> plates = new ConcurrentHashMap<>();

    LegacyLayout(long seed, int spacing, double landChance) {
        this.seed = seed;
        this.spacing = spacing;
        this.landChance = landChance;
        this.warpX1 = new Noise(Hash.of(seed, 101));
        this.warpZ1 = new Noise(Hash.of(seed, 102));
        this.warpX2 = new Noise(Hash.of(seed, 103));
        this.warpZ2 = new Noise(Hash.of(seed, 104));
        this.regionWarpU = new Noise(Hash.of(seed, 105));
        this.regionWarpV = new Noise(Hash.of(seed, 106));
    }

    // The most the warp below can move a point: 900 + 260 blocks, noise being within [-1, 1].
    static final double WARP_REACH = 1160;

    AtlasGeometry.Plate plate(int i, int j) {
        final long key = ((long) i << 32) | (j & 0xFFFFFFFFL);
        AtlasGeometry.Plate p = plates.get(key);
        if (p == null) {
            p = makePlate(i, j);
            plates.putIfAbsent(key, p);
            p = plates.get(key);
        }
        return p;
    }

    private AtlasGeometry.Plate makePlate(int i, int j) {
        final Hash.Seq rng = new Hash.Seq(Hash.of(seed, 1, i, j));
        final boolean origin = i == 0 && j == 0;
        final boolean exists = origin || rng.nextDouble() < landChance;
        // The origin plate is centred on (0, 0) so the world spawn is always on a continent.
        final double jx = origin ? 0 : (rng.nextDouble() - 0.5) * 0.3;
        final double jz = origin ? 0 : (rng.nextDouble() - 0.5) * 0.3;
        final double cx = (i + jx) * spacing;
        final double cz = (j + jz) * spacing;
        final double a = spacing * (0.27 + 0.11 * rng.nextDouble());
        final double b = a * (0.7 + 0.3 * rng.nextDouble());
        final double rot = rng.nextDouble() * Math.PI;
        final int count = rng.nextDouble() < 0.5 ? 3 : 4;
        final double[] su = new double[count];
        final double[] sv = new double[count];
        final int[] temp = new int[count];
        final int[] hum = new int[count];
        final double base = rng.nextDouble() * Math.PI * 2;
        for (int r = 0; r < count; r++) {
            final double ang = base + r * (Math.PI * 2 / count) + (rng.nextDouble() - 0.5) * 0.6;
            final double rad = 0.42 + 0.16 * rng.nextDouble();
            su[r] = Math.cos(ang) * rad;
            sv[r] = Math.sin(ang) * rad;
            temp[r] = AtlasGeometry.weighted(rng.nextDouble(), AtlasGeometry.TEMPERATURE_WEIGHT);
            hum[r] = rng.nextInt(5);
        }
        return new AtlasGeometry.Plate(i, j, exists, cx, cz, a, b, Math.cos(rot), Math.sin(rot), count, su, sv,
                temp, hum);
    }

    AtlasGeometry.Sample sample(double x, double z) {
        final double wx = x + 900 * warpX1.sample(x / 3200.0, z / 3200.0)
                + 260 * warpX2.sample(x / 900.0, z / 900.0);
        final double wz = z + 900 * warpZ1.sample(x / 3200.0, z / 3200.0)
                + 260 * warpZ2.sample(x / 900.0, z / 900.0);
        final int ci = cellOf(wx);
        final int cj = cellOf(wz);
        AtlasGeometry.Plate best = null;
        double d1 = Double.MAX_VALUE;
        double d2 = Double.MAX_VALUE;
        double bu = 0;
        double bv = 0;
        for (int di = -1; di <= 1; di++) {
            for (int dj = -1; dj <= 1; dj++) {
                final AtlasGeometry.Plate p = plate(ci + di, cj + dj);
                if (!p.exists()) {
                    continue;
                }
                final double dx = wx - p.cx();
                final double dz = wz - p.cz();
                final double u = (dx * p.cos() + dz * p.sin()) / p.a();
                final double v = (-dx * p.sin() + dz * p.cos()) / p.b();
                final double d = Math.sqrt(u * u + v * v);
                if (d < d1) {
                    d2 = d1;
                    d1 = d;
                    best = p;
                    bu = u;
                    bv = v;
                } else if (d < d2) {
                    d2 = d;
                }
            }
        }
        if (best == null) {
            return new AtlasGeometry.Sample(null, Double.MAX_VALUE, Double.MAX_VALUE, -1);
        }
        return new AtlasGeometry.Sample(best, d1, d2 - d1, regionOf(best, bu, bv));
    }

    private int regionOf(AtlasGeometry.Plate p, double u, double v) {
        final double ru = u + 0.16 * regionWarpU.sample(u * 2.2 + p.i() * 7.1, v * 2.2 + p.j() * 3.3);
        final double rv = v + 0.16 * regionWarpV.sample(u * 2.2 + p.i() * 7.1, v * 2.2 + p.j() * 3.3);
        int best = 0;
        double bestD = Double.MAX_VALUE;
        for (int r = 0; r < p.regionCount(); r++) {
            final double du = ru - p.seedU()[r];
            final double dv = rv - p.seedV()[r];
            final double dd = du * du + dv * dv;
            if (dd < bestD) {
                bestD = dd;
                best = r;
            }
        }
        return best;
    }

    private int cellOf(double coord) {
        return (int) Math.floorDiv((long) Math.floor(coord + spacing / 2.0), spacing);
    }
}
