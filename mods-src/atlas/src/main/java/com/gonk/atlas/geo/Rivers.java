package com.gonk.atlas.geo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// GREAT RIVERS (#100). Every varied-layout continent has a river network of its own, worked out
// once from the atlas seed: one to three trunk rivers, each rising inland (usually in a lake) and
// winding down to the sea, with up to two tributaries joining along the way. Pure geometry, as the
// rest of this package: the world layer (SeaFloor) turns it into a cut in the terrain and decides
// which continents get it.
//
// A river is a chain of short straight segments. It is found by walking outward through the
// continent's own distance field (d: 0 at the heart, 1 at the coast), always gaining ground toward
// the coast while two sine waves swing the heading from side to side, so it meanders but can
// never loop back or fail to reach the sea. It ends well past the coast, in water that is ocean
// whatever the terrain noise says.
//
// THE CUT. target(x, z) is the height the ground is cut down to, or OFF. Across the channel the bed
// is a shallow bowl a few blocks under BED; at the bank it rises to the waterline over ten blocks,
// then at 45 degrees. So through low country the river has gentle banks, and through high country
// it sits in a gorge whose rim is as far from the water as the land is high. Past REACH blocks from
// the bank nothing is cut. Every river's water is at sea level along its whole length, which is
// what makes it navigable from the ocean.
public final class Rivers {
    public static final double OFF = 4096;
    // Sea level is 63: a trunk river is 8 deep in mid-channel, a tributary 6.
    static final double TRUNK_BED = 55;
    static final double BRANCH_BED = 57;
    static final double LAKE_BED = 53;
    // How far past the bank the valley side can reach.
    static final double REACH = 170;
    private static final double STEP = 24;
    private static final int GRID = 7;

    public record Seg(double x0, double z0, double x1, double z1, double h0, double h1, double bed) {
    }

    // One river, for maps and commands: where it rises and ends, and its length in blocks.
    public record River(boolean trunk, double sx, double sz, double ex, double ez, double length, boolean lake) {
    }

    // The cut at a point: the target height, how far the point is from the river's centre line and
    // the half-width of the channel there.
    public record At(double target, double dist, double half) {
        public boolean channel() {
            return dist <= half + 3;
        }
    }

    public static final class Network {
        private final Seg[] segs;
        private final Map<Long, int[]> grid;
        private final List<River> rivers;

        Network(List<Seg> segs, List<River> rivers) {
            this.segs = segs.toArray(new Seg[0]);
            this.rivers = List.copyOf(rivers);
            final Map<Long, List<Integer>> cells = new HashMap<>();
            for (int k = 0; k < this.segs.length; k++) {
                final Seg s = this.segs[k];
                final double r = Math.max(s.h0, s.h1) + REACH;
                final int cx0 = (int) Math.floor(Math.min(s.x0, s.x1) - r) >> GRID;
                final int cx1 = (int) Math.floor(Math.max(s.x0, s.x1) + r) >> GRID;
                final int cz0 = (int) Math.floor(Math.min(s.z0, s.z1) - r) >> GRID;
                final int cz1 = (int) Math.floor(Math.max(s.z0, s.z1) + r) >> GRID;
                for (int cx = cx0; cx <= cx1; cx++) {
                    for (int cz = cz0; cz <= cz1; cz++) {
                        cells.computeIfAbsent(key(cx, cz), q -> new ArrayList<>()).add(k);
                    }
                }
            }
            this.grid = new HashMap<>();
            cells.forEach((k, v) -> grid.put(k, v.stream().mapToInt(Integer::intValue).toArray()));
        }

        public List<River> rivers() {
            return rivers;
        }

        // The lowest cut any of the network's rivers makes here, or null where none reaches.
        public At at(double x, double z) {
            final int[] near = grid.get(key((int) Math.floor(x) >> GRID, (int) Math.floor(z) >> GRID));
            if (near == null) {
                return null;
            }
            At best = null;
            for (int k : near) {
                final Seg s = segs[k];
                final double dx = s.x1 - s.x0;
                final double dz = s.z1 - s.z0;
                final double len2 = dx * dx + dz * dz;
                double t = len2 < 1e-9 ? 0 : ((x - s.x0) * dx + (z - s.z0) * dz) / len2;
                t = t < 0 ? 0 : t > 1 ? 1 : t;
                final double dist = Math.hypot(x - (s.x0 + dx * t), z - (s.z0 + dz * t));
                final double half = s.h0 + (s.h1 - s.h0) * t;
                if (dist > half + REACH) {
                    continue;
                }
                final double target = profile(dist, half, s.bed);
                if (best == null || target < best.target) {
                    best = new At(target, dist, half);
                }
            }
            return best;
        }
    }

    static double profile(double dist, double half, double bed) {
        if (dist <= half) {
            final double q = dist / half;
            return bed + 3 * q * q;
        }
        final double t = dist - half;
        return t <= 10 ? bed + 3 + t * 0.5 : bed + 8 + (t - 10);
    }

    private static long key(int a, int b) {
        return ((long) a << 32) | (b & 0xFFFFFFFFL);
    }

    private final AtlasGeometry g;
    private final ConcurrentHashMap<Long, Network> networks = new ConcurrentHashMap<>();
    private static final Network EMPTY = new Network(List.of(), List.of());

    Rivers(AtlasGeometry g) {
        this.g = g;
    }

    // The continent's rivers. Empty for the starter continent, island chains and specks of land.
    public Network network(AtlasGeometry.Plate plate) {
        if (plate == null || !plate.exists() || (plate.i() == 0 && plate.j() == 0) || AtlasGeometry.isIslands(plate)) {
            return EMPTY;
        }
        return networks.computeIfAbsent(key(plate.i(), plate.j()), k -> build(plate));
    }

    private Network build(AtlasGeometry.Plate p) {
        final Hash.Seq rng = new Hash.Seq(Hash.of(g.seed, 41, p.i(), p.j()));
        final double size = Math.min(p.a(), p.b());
        // By size (the smaller half-axis, in blocks): none on an islet, one on a small continent,
        // up to three on the largest. A small continent's rivers are narrower too.
        final double roll = rng.nextDouble();
        final int count = size < 900 ? 0 : size < 1700 ? 1 : size < 3200 ? 1 + (roll < 0.5 ? 1 : 0)
                : 2 + (roll < 0.5 ? 1 : 0);
        final double girth = size < 1700 ? 0.6 : size < 3200 ? 0.8 : 1;
        final List<Seg> segs = new ArrayList<>();
        final List<River> rivers = new ArrayList<>();
        final double base = rng.nextDouble() * Math.PI * 2;
        for (int k = 0; k < count; k++) {
            final double ang = base + k * (Math.PI * 2 / count) + (rng.nextDouble() - 0.5) * 0.9;
            final double r0 = 0.1 + 0.22 * rng.nextDouble();
            final double sx = p.worldX(Math.cos(ang) * r0, Math.sin(ang) * r0);
            final double sz = p.worldZ(Math.cos(ang) * r0, Math.sin(ang) * r0);
            final boolean lake = rng.nextDouble() < 0.65;
            final double lakeR = 60 + 90 * rng.nextDouble();
            final int tributaries = size < 1700 ? rng.nextInt(2) : rng.nextInt(3);
            final long sub = rng.next();
            if (g.dOf(p, sx, sz) > 0.6) {
                continue;
            }
            final List<double[]> path = trunk(p, sx, sz, ang, new Hash.Seq(sub));
            if (path == null || path.size() < 30) {
                continue;
            }
            final int n = path.size() - 1;
            for (int s = 0; s < n; s++) {
                final double[] a = path.get(s);
                final double[] b = path.get(s + 1);
                segs.add(new Seg(a[0], a[1], b[0], b[1], girth * (14 + 20.0 * s / n), girth * (14 + 20.0 * (s + 1) / n),
                        TRUNK_BED));
            }
            if (lake) {
                segs.add(new Seg(sx, sz, sx, sz, lakeR, lakeR, LAKE_BED));
            }
            rivers.add(new River(true, sx, sz, path.get(n)[0], path.get(n)[1], n * STEP, lake));
            final Hash.Seq trib = new Hash.Seq(sub ^ 0x5DEECE66DL);
            for (int t = 0; t < tributaries; t++) {
                final int join = (int) (n * (0.3 + 0.35 * trib.nextDouble()));
                final double[] at = path.get(join);
                final double[] before = path.get(Math.max(0, join - 8));
                double fx = at[0] - before[0];
                double fz = at[1] - before[1];
                final double fl = Math.max(1e-6, Math.hypot(fx, fz));
                fx /= fl;
                fz /= fl;
                final double side = trib.nextDouble() < 0.5 ? -1 : 1;
                final double out = 500 + 600 * trib.nextDouble();
                final double back = 300 + 500 * trib.nextDouble();
                final double tx = at[0] - fx * back - fz * side * out;
                final double tz = at[1] - fz * back + fx * side * out;
                final Hash.Seq wob = new Hash.Seq(trib.next());
                if (g.dOf(p, tx, tz) > 0.85) {
                    continue;
                }
                final List<double[]> branch = branch(tx, tz, at[0], at[1], wob);
                if (branch.size() < 12) {
                    continue;
                }
                final int m = branch.size() - 1;
                for (int s = 0; s < m; s++) {
                    final double[] a = branch.get(s);
                    final double[] b = branch.get(s + 1);
                    segs.add(new Seg(a[0], a[1], b[0], b[1], 8 + 5.0 * s / m, 8 + 5.0 * (s + 1) / m, BRANCH_BED));
                }
                rivers.add(new River(false, tx, tz, at[0], at[1], m * STEP, false));
            }
        }
        return new Network(segs, rivers);
    }

    // From the source to the sea: uphill in d, swung from side to side.
    private List<double[]> trunk(AtlasGeometry.Plate p, double sx, double sz, double ang, Hash.Seq rng) {
        final double l1 = 210 + 120 * rng.nextDouble();
        final double l2 = 70 + 50 * rng.nextDouble();
        final double p1 = rng.nextDouble() * Math.PI * 2;
        final double p2 = rng.nextDouble() * Math.PI * 2;
        final List<double[]> path = new ArrayList<>();
        double x = sx;
        double z = sz;
        double hx = Math.cos(ang) * p.cos() - Math.sin(ang) * p.sin();
        double hz = Math.cos(ang) * p.sin() + Math.sin(ang) * p.cos();
        path.add(new double[] {x, z});
        double reached = -1;
        int since = 0;
        for (int step = 0; ; step++) {
            final double d = g.dOf(p, x, z);
            if (d > 1.13) {
                break;
            }
            // No river: it never found the sea.
            if (step >= 1500) {
                return null;
            }
            // Where the warp folds the distance field the climb can circle a false summit. A river
            // that has gained nothing for a while heads straight away from the continent's centre
            // until it does.
            if (d > reached + 0.004) {
                reached = d;
                since = 0;
            } else {
                since++;
            }
            if (since > 40) {
                final double rx = x - p.cx();
                final double rz = z - p.cz();
                final double rl = Math.max(1e-6, Math.hypot(rx, rz));
                hx = rx / rl;
                hz = rz / rl;
                x += hx * STEP;
                z += hz * STEP;
                path.add(new double[] {x, z});
                continue;
            }
            double gx = g.dOf(p, x + 48, z) - g.dOf(p, x - 48, z);
            double gz = g.dOf(p, x, z + 48) - g.dOf(p, x, z - 48);
            final double gl = Math.hypot(gx, gz);
            if (gl < 1e-7) {
                gx = hx;
                gz = hz;
            } else {
                gx /= gl;
                gz /= gl;
            }
            final double s = step * STEP;
            // Less swing close to the sea, so the mouth runs out cleanly.
            final double swing = (0.95 * Math.sin(s / l1 + p1) + 0.5 * Math.sin(s / l2 + p2)) * (d > 0.95 ? 0.4 : 1);
            final double cs = Math.cos(swing);
            final double sn = Math.sin(swing);
            final double tx = gx * cs - gz * sn;
            final double tz = gx * sn + gz * cs;
            hx = hx * 0.55 + tx * 0.45;
            hz = hz * 0.55 + tz * 0.45;
            final double hl = Math.max(1e-6, Math.hypot(hx, hz));
            hx /= hl;
            hz /= hl;
            x += hx * STEP;
            z += hz * STEP;
            path.add(new double[] {x, z});
        }
        return path;
    }

    // From a tributary's source to the point on the trunk it joins.
    private static List<double[]> branch(double sx, double sz, double ex, double ez, Hash.Seq rng) {
        final double l1 = 120 + 80 * rng.nextDouble();
        final double p1 = rng.nextDouble() * Math.PI * 2;
        final List<double[]> path = new ArrayList<>();
        double x = sx;
        double z = sz;
        path.add(new double[] {x, z});
        for (int step = 0; step < 400; step++) {
            final double dx = ex - x;
            final double dz = ez - z;
            final double left = Math.hypot(dx, dz);
            if (left < STEP * 1.5) {
                break;
            }
            // The swing dies away as the join comes near, or the branch would circle it.
            final double swing = 0.8 * Math.sin(step * STEP / l1 + p1) * Math.min(1, left / 300);
            final double cs = Math.cos(swing);
            final double sn = Math.sin(swing);
            x += (dx / left * cs - dz / left * sn) * STEP;
            z += (dx / left * sn + dz / left * cs) * STEP;
            path.add(new double[] {x, z});
        }
        path.add(new double[] {ex, ez});
        return path;
    }
}
