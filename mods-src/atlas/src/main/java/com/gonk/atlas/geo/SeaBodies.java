package com.gonk.atlas.geo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// Bodies of water shaped by the land around them (#70). The sea cells (AtlasGeometry, #58) are all
// one size, so a wide stretch of open water came out as half a dozen seas. The cells stay as they
// are - the sea floor, trenches, sea types, weather and the books are all keyed by cell - and are
// joined into bodies that carry one name:
//
//   OPEN    no land or shelf in the cell (a speck of islet aside). Open cells join their open
//           neighbours into an ocean.
//   COAST   one continent's coast or shelf in the cell. Coast cells join neighbours on the same
//           continent, so a sea follows a coastline.
//   STRAIT  two or more continents and plenty of land: water squeezed between them. Never joins.
//   HOME    cell (0, 0), the starter continent's home waters. Never joins, never changes.
//
// Joining is a climb: each cell steps to the joinable neighbour (eight around it) that scores
// highest, until none scores higher; where it stops is the body's root, whose seed-derived name the
// body takes. Scores only rise, so the climb ends at a local peak, within a few cells. An open cell's score is how far it lies from any non-open cell (up to REACH), so
// open water drains toward the middle of its ocean, plus slow noise that splits a vast ocean into a
// few. A coast cell's score is noise alone, which cuts a long coast into a few seas. Every step is
// local, so the client and server agree; members are looked for within REACH_BODY of the root.
public final class SeaBodies {
    public enum Kind {
        HOME, OPEN, COAST, STRAIT
    }

    // Samples per axis over a cell's territory when it is classified.
    static final int GRID = 13;
    // Below this share of land and shelf a cell counts as open water.
    static final double OPEN_DRY = 0.06;
    // A cell touching two continents is a strait from this share of land and shelf.
    static final double STRAIT_DRY = 0.3;
    static final int REACH = 2;
    // A climb never takes more steps than this (a guard; noise peaks are far closer).
    static final int STEPS = 64;
    static final int REACH_BODY = 10;

    private final AtlasGeometry g;
    private final Noise openNoise;
    private final Noise coastNoise;
    private final Map<Long, long[]> cells = new ConcurrentHashMap<>();
    private final Map<Long, Long> roots = new ConcurrentHashMap<>();
    private final Map<Long, List<AtlasGeometry.Sea>> members = new ConcurrentHashMap<>();
    private final java.util.Set<Long> working = ConcurrentHashMap.newKeySet();
    // Finds bodies off the render thread for the map (rootSoon): a cold lookup classifies a few
    // dozen cells, too slow to do while drawing a frame.
    private static final java.util.concurrent.ExecutorService WORKER = java.util.concurrent.Executors
            .newSingleThreadExecutor(r -> {
                final Thread t = new Thread(r, "atlas sea bodies");
                t.setDaemon(true);
                return t;
            });

    SeaBodies(AtlasGeometry g) {
        this.g = g;
        this.openNoise = new Noise(Hash.of(g.seed, 213));
        this.coastNoise = new Noise(Hash.of(g.seed, 214));
    }

    private static long key(int i, int j) {
        return ((long) i << 32) | (j & 0xFFFFFFFFL);
    }

    private static AtlasGeometry.Sea of(long k) {
        return new AtlasGeometry.Sea((int) (k >> 32), (int) k);
    }

    public Kind kind(AtlasGeometry.Sea sea) {
        return Kind.values()[(int) cell(sea.i(), sea.j())[0]];
    }

    // {kind ordinal, continent key (COAST only)}.
    private long[] cell(int i, int j) {
        final long k = key(i, j);
        final long[] cached = cells.get(k);
        if (cached != null) {
            return cached;
        }
        final long[] out = classify(i, j);
        cells.put(k, out);
        return out;
    }

    private long[] classify(int i, int j) {
        if (i == 0 && j == 0) {
            return new long[] {Kind.HOME.ordinal(), 0};
        }
        final int c = g.seaCell();
        // An absent cell of the irregular layout (#95) has no water and joins nothing.
        if (!g.seaPresent(i, j)) {
            return new long[] {Kind.STRAIT.ordinal(), 0};
        }
        // Irregular seas reach well past their own grid square.
        final double from = g.seaLayout >= 2 ? -2.2 : -0.4;
        final double span = g.seaLayout >= 2 ? 5.4 : 1.8;
        final Map<Long, Integer> plates = new HashMap<>();
        int n = 0;
        int dry = 0;
        for (int a = 0; a < GRID; a++) {
            for (int b = 0; b < GRID; b++) {
                final double x = (i + from + span * a / (GRID - 1)) * c;
                final double z = (j + from + span * b / (GRID - 1)) * c;
                final AtlasGeometry.Sea at = g.seaCellAt(x, z);
                if (at.i() != i || at.j() != j) {
                    continue;
                }
                n++;
                final AtlasGeometry.Sample s = g.sample(x, z);
                // The starter continent's zone counts as its coast, home waters included.
                if (s.keep() > 0) {
                    dry++;
                    plates.merge(key(0, 0), 1, Integer::sum);
                } else if (!AtlasGeometry.atSea(s)) {
                    dry++;
                    plates.merge(key(s.plate().i(), s.plate().j()), 1, Integer::sum);
                }
            }
        }
        if (n == 0 || dry < OPEN_DRY * n) {
            return new long[] {Kind.OPEN.ordinal(), 0};
        }
        if (plates.size() >= 2 && dry >= STRAIT_DRY * n) {
            return new long[] {Kind.STRAIT.ordinal(), 0};
        }
        final long main = plates.entrySet().stream().max(Map.Entry.comparingByValue()).get().getKey();
        return new long[] {Kind.COAST.ordinal(), main};
    }

    private boolean joins(long[] a, long[] b) {
        return a[0] == b[0] && (a[0] == Kind.OPEN.ordinal() || (a[0] == Kind.COAST.ordinal() && a[1] == b[1]));
    }

    private double score(int i, int j, long[] cell) {
        final double tie = 0.001 * Hash.unit(Hash.of(g.seed, 215, i, j));
        if (cell[0] == Kind.COAST.ordinal()) {
            return coastNoise.sample(i / 4.0 + 0.37, j / 4.0 + 0.61) + tie;
        }
        return depth(i, j) + 0.9 * openNoise.sample(i / 5.0 + 0.37, j / 5.0 + 0.61) + tie;
    }

    // How many cells out the nearest non-open cell is, REACH + 1 if none is that close.
    private int depth(int i, int j) {
        for (int r = 1; r <= REACH; r++) {
            for (int di = -r; di <= r; di++) {
                for (int dj = -r; dj <= r; dj++) {
                    if (Math.max(Math.abs(di), Math.abs(dj)) == r
                            && cell(i + di, j + dj)[0] != Kind.OPEN.ordinal()) {
                        return r;
                    }
                }
            }
        }
        return REACH + 1;
    }

    // The cell whose name the body this cell belongs to carries.
    public AtlasGeometry.Sea root(AtlasGeometry.Sea sea) {
        final long k = key(sea.i(), sea.j());
        final Long cached = roots.get(k);
        if (cached != null) {
            return of(cached);
        }
        final long[] own = cell(sea.i(), sea.j());
        int ci = sea.i();
        int cj = sea.j();
        if (own[0] == Kind.OPEN.ordinal() || own[0] == Kind.COAST.ordinal()) {
            double here = score(ci, cj, own);
            for (int step = 0; step < STEPS; step++) {
                int bi = ci;
                int bj = cj;
                double best = here;
                for (int di = -1; di <= 1; di++) {
                    for (int dj = -1; dj <= 1; dj++) {
                        if (di == 0 && dj == 0) {
                            continue;
                        }
                        final long[] other = cell(ci + di, cj + dj);
                        if (!joins(own, other)) {
                            continue;
                        }
                        final double sc = score(ci + di, cj + dj, other);
                        if (sc > best) {
                            best = sc;
                            bi = ci + di;
                            bj = cj + dj;
                        }
                    }
                }
                if (bi == ci && bj == cj) {
                    break;
                }
                ci = bi;
                cj = bj;
                here = best;
            }
        }
        roots.put(k, key(ci, cj));
        return new AtlasGeometry.Sea(ci, cj);
    }

    // The root and body size when both are known, else null while the worker finds them. For the
    // map, which draws the label once it is there.
    public record Known(AtlasGeometry.Sea root, int size) {
    }

    public Known soon(AtlasGeometry.Sea sea) {
        final long k = key(sea.i(), sea.j());
        final Long r = roots.get(k);
        final List<AtlasGeometry.Sea> body = r == null ? null : members.get(r);
        if (body != null) {
            return new Known(of(r), body.size());
        }
        if (working.add(k)) {
            WORKER.execute(() -> {
                try {
                    members(root(sea));
                } finally {
                    working.remove(k);
                }
            });
        }
        return null;
    }

    public boolean isRoot(AtlasGeometry.Sea sea) {
        final AtlasGeometry.Sea r = root(sea);
        return r.i() == sea.i() && r.j() == sea.j();
    }

    // Every cell of the body rooted at `root` (root first), looked for within REACH_BODY of it.
    public List<AtlasGeometry.Sea> members(AtlasGeometry.Sea root) {
        final long k = key(root.i(), root.j());
        final List<AtlasGeometry.Sea> cached = members.get(k);
        if (cached != null) {
            return cached;
        }
        final List<AtlasGeometry.Sea> out = new ArrayList<>();
        out.add(root);
        for (int di = -REACH_BODY; di <= REACH_BODY; di++) {
            for (int dj = -REACH_BODY; dj <= REACH_BODY; dj++) {
                if (di == 0 && dj == 0) {
                    continue;
                }
                final AtlasGeometry.Sea c = new AtlasGeometry.Sea(root.i() + di, root.j() + dj);
                if (root(c).equals(root)) {
                    out.add(c);
                }
            }
        }
        final List<AtlasGeometry.Sea> list = List.copyOf(out);
        members.put(k, list);
        return list;
    }
}
