package com.gonk.atlas.geo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// GREAT RIVERS (#100). Every varied-layout continent has a river network of its own, worked out
// once from the atlas seed. Pure geometry, as the rest of this package: the world layer (SeaFloor)
// turns it into a cut in the terrain and decides which continents get it.
//
// WHAT A CONTINENT CAN HAVE.
//   trunk rivers   one to three, each rising inland and winding to the sea
//   an inland sea  on larger continents, sometimes: a broad lobed basin near the heart, with every
//                  trunk river flowing out of it to a different coast
//   source lakes   where there is no inland sea, most trunks rise in a lake
//   deltas         most trunks split on the way down: a channel forks, each fork leans away and
//                  finds its own way to the coast, and may fork again, so one river reaches the
//                  sea through anything from two to a dozen mouths
//   braids         a side channel that leaves the trunk and rejoins it, leaving a long river island
//   river lakes    a wide pool part-way down
//   tributaries    joining above the delta, sometimes with a tributary of their own
//   estuaries      every mouth flares as it meets the sea
//
// A channel is a chain of short straight segments. It is found by walking outward through the
// continent's own distance field (d: 0 at the heart, 1 at the coast), always gaining ground toward
// the coast while two sine waves swing the heading from side to side, so it meanders but can
// never loop back or fail to reach the sea. It ends well past the coast, in water that is ocean
// whatever the terrain noise says.
//
// THE CUT. At a point, the ground is cut down to a target height. Across the channel the bed is a
// shallow bowl a few blocks under its bed height; at the bank it rises to the waterline over ten
// blocks, then at 45 degrees. So through low country the river has gentle banks, and through high
// country it sits in a gorge whose rim is as far from the water as the land is high. Past REACH
// blocks from the bank nothing is cut. All the water is at sea level, which is what makes every
// river, lake and inland sea reachable by ship from the ocean.
public final class Rivers {
    public static final double OFF = 4096;
    // Sea level is 63: a trunk river is 8 deep in mid-channel, a tributary 6.
    static final double TRUNK_BED = 55;
    static final double BRANCH_BED = 57;
    static final double LAKE_BED = 53;
    static final double SEA_BED = 47;
    // How far past the bank the valley side can reach.
    static final double REACH = 170;
    private static final double STEP = 24;
    private static final int GRID = 7;

    public record Seg(double x0, double z0, double x1, double z1, double h0, double h1, double bed) {
    }

    // One feature of the network, for maps and commands. `kind` is "river", "tributary" or
    // "inland sea"; a river's (ex, ez) is its main mouth and `mouths` how many it reaches the sea by.
    public record River(String kind, double sx, double sz, double ex, double ez, double length, int mouths,
            String notes) {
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

    private record Pt(double x, double z, double d) {
    }

    private Network build(AtlasGeometry.Plate p) {
        final Hash.Seq rng = new Hash.Seq(Hash.of(g.seed, 41, p.i(), p.j()));
        final double size = Math.min(p.a(), p.b());
        // By size (the smaller half-axis, in blocks): none on an islet, one on a small continent,
        // up to three on the largest. A small continent's rivers are narrower too.
        final double roll = rng.nextDouble();
        int count = size < 900 ? 0 : size < 1700 ? 1 : size < 3200 ? 1 + (roll < 0.5 ? 1 : 0)
                : 2 + (roll < 0.5 ? 1 : 0);
        final double girth = size < 1700 ? 0.6 : size < 3200 ? 0.8 : 1;
        final List<Seg> segs = new ArrayList<>();
        final List<River> rivers = new ArrayList<>();
        if (count == 0) {
            return new Network(segs, rivers);
        }

        // An inland sea: a cluster of overlapping basins near the heart of the continent.
        final boolean sea = size >= 2000 && rng.nextDouble() < 0.4;
        final double seaAng = rng.nextDouble() * Math.PI * 2;
        final double seaOff = 0.12 * rng.nextDouble();
        final double seaX = p.worldX(Math.cos(seaAng) * seaOff, Math.sin(seaAng) * seaOff);
        final double seaZ = p.worldZ(Math.cos(seaAng) * seaOff, Math.sin(seaAng) * seaOff);
        final double seaR = (240 + 200 * rng.nextDouble()) * (size >= 3200 ? 1.25 : 1);
        final long seaSeed = rng.next();
        final boolean hasSea = sea && g.dOf(p, seaX, seaZ) < 0.4;
        if (hasSea) {
            final Hash.Seq sr = new Hash.Seq(seaSeed);
            segs.add(new Seg(seaX, seaZ, seaX, seaZ, seaR, seaR, SEA_BED));
            final int lobes = 3 + sr.nextInt(4);
            for (int k = 0; k < lobes; k++) {
                final double la = sr.nextDouble() * Math.PI * 2;
                final double ld = seaR * (0.6 + 0.5 * sr.nextDouble());
                final double lr = seaR * (0.45 + 0.4 * sr.nextDouble());
                final double lx = seaX + Math.cos(la) * ld;
                final double lz = seaZ + Math.sin(la) * ld;
                segs.add(new Seg(lx, lz, lx, lz, lr, lr, SEA_BED + 2));
            }
            count = Math.max(count, 2) + (sr.nextDouble() < 0.4 ? 1 : 0);
            rivers.add(new River("inland sea", seaX, seaZ, seaX, seaZ, seaR * 2, 0, count + " rivers flow out"));
        }

        final double base = rng.nextDouble() * Math.PI * 2;
        for (int k = 0; k < count; k++) {
            final double ang = base + k * (Math.PI * 2 / count) + (rng.nextDouble() - 0.5) * 0.9;
            final double r0 = 0.1 + 0.22 * rng.nextDouble();
            final boolean lake = !hasSea && rng.nextDouble() < 0.65;
            final double lakeR = 60 + 90 * rng.nextDouble();
            final Hash.Seq sub = new Hash.Seq(rng.next());
            // Heading out along `ang`, in the continent's own frame.
            final double hx = Math.cos(ang) * p.cos() - Math.sin(ang) * p.sin();
            final double hz = Math.cos(ang) * p.sin() + Math.sin(ang) * p.cos();
            final double sx = hasSea ? seaX + hx * seaR * 0.7 : p.worldX(Math.cos(ang) * r0, Math.sin(ang) * r0);
            final double sz = hasSea ? seaZ + hz * seaR * 0.7 : p.worldZ(Math.cos(ang) * r0, Math.sin(ang) * r0);
            if (g.dOf(p, sx, sz) > 0.6) {
                continue;
            }
            final List<Pt> path = walk(p, sx, sz, hx, hz, 0, sub);
            if (path == null || path.size() < 30) {
                continue;
            }
            // How the river meets the sea: one mouth, a delta, or a great delta.
            final double style = sub.nextDouble();
            final int forks = size < 1700 ? (style < 0.5 ? 0 : 1) : style < 0.15 ? 0 : style < 0.7 ? 2 : 3;
            final int[] mouths = {1};
            final List<String> notes = new ArrayList<>();
            final int head = channel(p, path, girth * 14, girth * 34, forks, 0, 0, sub, segs, mouths);
            if (lake) {
                segs.add(new Seg(sx, sz, sx, sz, lakeR, lakeR, LAKE_BED));
                notes.add("source lake");
            }
            if (mouths[0] > 1) {
                notes.add("delta");
            }
            // A braid: a side channel that swings out and comes back, above the delta.
            if (head > 60 && sub.nextDouble() < 0.5) {
                final int len = Math.min(head - 25, 30 + sub.nextInt(40));
                final int i0 = 8 + sub.nextInt(Math.max(1, head - len - 12));
                final double out = (70 + 90 * sub.nextDouble()) * (sub.nextDouble() < 0.5 ? -1 : 1);
                double px = 0;
                double pz = 0;
                for (int s = 0; s <= len; s++) {
                    final Pt a = path.get(Math.max(0, i0 + s - 2));
                    final Pt b = path.get(Math.min(path.size() - 1, i0 + s + 2));
                    final double l = Math.max(1e-6, Math.hypot(b.x - a.x, b.z - a.z));
                    final double w = out * Math.pow(Math.sin(Math.PI * s / len), 0.8);
                    final double x = path.get(i0 + s).x - (b.z - a.z) / l * w;
                    final double z = path.get(i0 + s).z + (b.x - a.x) / l * w;
                    if (s > 0) {
                        segs.add(new Seg(px, pz, x, z, girth * 9, girth * 9, TRUNK_BED + 1));
                    }
                    px = x;
                    pz = z;
                }
                notes.add("braided");
            }
            // A river lake: the channel swells into a pool.
            if (head > 40 && sub.nextDouble() < 0.35) {
                final Pt at = path.get((int) (head * (0.3 + 0.5 * sub.nextDouble())));
                final double r = (50 + 70 * sub.nextDouble()) * girth;
                segs.add(new Seg(at.x, at.z, at.x, at.z, r, r, LAKE_BED));
                notes.add("river lake");
            }
            final Pt end = path.get(path.size() - 1);
            rivers.add(new River("river", sx, sz, end.x, end.z, (path.size() - 1) * STEP, mouths[0],
                    String.join(", ", notes)));

            // Tributaries join above the delta.
            final int tributaries = size < 1700 ? sub.nextInt(2) : sub.nextInt(3);
            for (int t = 0; t < tributaries; t++) {
                final int join = (int) (head * (0.25 + 0.6 * sub.nextDouble()));
                final double[] from = offset(path, join, 500 + 600 * sub.nextDouble(), 300 + 500 * sub.nextDouble(),
                        sub.nextDouble() < 0.5 ? -1 : 1);
                final Hash.Seq wob = new Hash.Seq(sub.next());
                final boolean twig = sub.nextDouble() < 0.35;
                if (join < 6 || g.dOf(p, from[0], from[1]) > 0.85) {
                    continue;
                }
                final Pt at = path.get(join);
                final List<double[]> branch = branch(from[0], from[1], at.x, at.z, wob);
                if (branch.size() < 12) {
                    continue;
                }
                lay(branch, girth * 8, girth * 13, segs);
                rivers.add(new River("tributary", from[0], from[1], at.x, at.z, (branch.size() - 1) * STEP, 0, ""));
                if (twig && branch.size() > 24) {
                    final double[] mid = branch.get(branch.size() / 2);
                    final double[] prev = branch.get(branch.size() / 2 - 6);
                    final double l = Math.max(1e-6, Math.hypot(mid[0] - prev[0], mid[1] - prev[1]));
                    final double side = wob.nextDouble() < 0.5 ? -1 : 1;
                    final double tx = mid[0] - (mid[0] - prev[0]) / l * 350 - (mid[1] - prev[1]) / l * side * 450;
                    final double tz = mid[1] - (mid[1] - prev[1]) / l * 350 + (mid[0] - prev[0]) / l * side * 450;
                    if (g.dOf(p, tx, tz) < 0.85) {
                        final List<double[]> small = branch(tx, tz, mid[0], mid[1], wob);
                        if (small.size() >= 10) {
                            lay(small, girth * 6, girth * 8, segs);
                        }
                    }
                }
            }
        }
        return new Network(segs, rivers);
    }

    // A point `out` blocks to one side of the path at `index` and `back` blocks upstream of it.
    private static double[] offset(List<Pt> path, int index, double out, double back, double side) {
        final Pt at = path.get(index);
        final Pt before = path.get(Math.max(0, index - 8));
        double fx = at.x - before.x;
        double fz = at.z - before.z;
        final double fl = Math.max(1e-6, Math.hypot(fx, fz));
        fx /= fl;
        fz /= fl;
        return new double[] {at.x - fx * back - fz * side * out, at.z - fz * back + fx * side * out};
    }

    private static void lay(List<double[]> path, double h0, double h1, List<Seg> segs) {
        final int m = path.size() - 1;
        for (int s = 0; s < m; s++) {
            final double[] a = path.get(s);
            final double[] b = path.get(s + 1);
            segs.add(new Seg(a[0], a[1], b[0], b[1], h0 + (h1 - h0) * s / m, h0 + (h1 - h0) * (s + 1) / m,
                    BRANCH_BED));
        }
    }

    // Lays one channel along `path` and forks it up to `forks` times on the way down: at each fork a
    // narrower channel leaves to one side, leans away and walks to the sea on its own (and may fork
    // once more), while this one carries on a little narrower. The channel widens from `h0` to `h1`
    // down to its first fork. Returns the index of that first fork (the delta head), or the path's
    // length if it never forks.
    private int channel(AtlasGeometry.Plate p, List<Pt> path, double h0, double h1, int forks, int depth,
            double lean, Hash.Seq rng, List<Seg> segs, int[] mouths) {
        final int n = path.size() - 1;
        final double[] at = new double[forks];
        // The trunk forks early, well inland, so its channels have room to spread into a fan.
        double next = depth == 0 ? 0.32 + 0.2 * rng.nextDouble() : path.get(0).d + 0.08 + 0.1 * rng.nextDouble();
        for (int k = 0; k < forks; k++) {
            at[k] = next;
            next += 0.09 + 0.1 * rng.nextDouble();
        }
        double side = rng.nextDouble() < 0.5 ? -1 : 1;
        int forked = 0;
        int head = n;
        double half = h0;
        final double[] halves = new double[n + 1];
        for (int s = 0; s <= n; s++) {
            final Pt pt = path.get(s);
            if (forked == 0) {
                // Until the first fork the channel only ever grows.
                half = Math.max(half, h0 + (h1 - h0) * Math.min(1.0, pt.d / 0.75));
            }
            if (forked < forks && pt.d >= at[forked] && pt.d < 0.96 && s > 4 && s < n - 4) {
                final double child = half * 0.72;
                if (child >= 6) {
                    final Pt before = path.get(s - 3);
                    final double l = Math.max(1e-6, Math.hypot(pt.x - before.x, pt.z - before.z));
                    // THE FAN. The trunk's forks leave to alternate sides, the first leaning hardest and
                    // each later one less, so a later fork stays inside an earlier one on its side.
                    // A fork's own fork leans half as far, between its parent and the trunk. No two
                    // channels are sent the same way, so they spread instead of tangling.
                    final double childLean = depth == 0 ? side * Math.max(0.45, 1.05 - 0.25 * forked
                            + 0.15 * (rng.nextDouble() - 0.5)) : lean * 0.5;
                    final double turn = childLean - lean;
                    final double fx = (pt.x - before.x) / l;
                    final double fz = (pt.z - before.z) / l;
                    final double hx = fx * Math.cos(turn) - fz * Math.sin(turn);
                    final double hz = fx * Math.sin(turn) + fz * Math.cos(turn);
                    final Hash.Seq sub = new Hash.Seq(rng.next());
                    final List<Pt> fork = walk(p, pt.x, pt.z, hx, hz, childLean, sub);
                    if (fork != null && fork.size() > 8) {
                        mouths[0]++;
                        channel(p, fork, child, child, depth == 0 ? (sub.nextDouble() < 0.6 ? 1 : 0)
                                + (forks >= 3 && sub.nextDouble() < 0.5 ? 1 : 0) : 0, depth + 1, childLean, sub, segs,
                                mouths);
                        half *= 0.86;
                        if (forked == 0) {
                            head = s;
                        }
                    }
                }
                forked++;
                side = -side;
            }
            // Every mouth flares into an estuary as it meets the sea.
            halves[s] = half * (1 + 0.7 * Math.max(0, Math.min(1, (pt.d - 0.98) / 0.12)));
        }
        for (int s = 0; s < n; s++) {
            final Pt a = path.get(s);
            final Pt b = path.get(s + 1);
            segs.add(new Seg(a.x, a.z, b.x, b.z, halves[s], halves[s + 1], depth == 0 ? TRUNK_BED : TRUNK_BED + 1));
        }
        return head;
    }

    // From a point to the sea: uphill in d, swung from side to side. `lean` (radians) pulls the
    // heading to one side, hardest at the start: it is what carries a delta's forks apart. Null if
    // the walk never finds the sea.
    private List<Pt> walk(AtlasGeometry.Plate p, double sx, double sz, double hx0, double hz0, double lean,
            Hash.Seq rng) {
        final double l1 = 210 + 120 * rng.nextDouble();
        final double l2 = 70 + 50 * rng.nextDouble();
        final double p1 = rng.nextDouble() * Math.PI * 2;
        final double p2 = rng.nextDouble() * Math.PI * 2;
        final List<Pt> path = new ArrayList<>();
        double x = sx;
        double z = sz;
        double hx = hx0;
        double hz = hz0;
        double reached = -1;
        int since = 0;
        int straight = 0;
        for (int step = 0; ; step++) {
            final double d = g.dOf(p, x, z);
            path.add(new Pt(x, z, d));
            if (d > 1.13) {
                break;
            }
            if (step >= 1500) {
                return null;
            }
            // Where the warp folds the distance field the climb can circle a false summit. A river
            // that has gained nothing for a while heads straight away from the continent's centre
            // until it does.
            if (d > reached) {
                since = d > reached + 0.0005 ? 0 : since + 1;
                reached = d;
            } else {
                since++;
            }
            if (since > 40) {
                straight = 12;
                since = 0;
            }
            if (straight > 0) {
                straight--;
                final double rx = x - p.cx();
                final double rz = z - p.cz();
                final double rl = Math.max(1e-6, Math.hypot(rx, rz));
                hx = rx / rl;
                hz = rz / rl;
                x += hx * STEP;
                z += hz * STEP;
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
            // A delta's channels swing less than a lone river, and keep most of their lean all the way.
            final double swing = (0.95 * Math.sin(s / l1 + p1) + 0.5 * Math.sin(s / l2 + p2))
                    * (d > 0.95 ? 0.4 : 1) * (lean != 0 ? 0.6 : 1) + lean * Math.max(0.65, 1 - s / 3000);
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
