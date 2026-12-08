package com.gonk.atlas.geo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

// GREAT RIVERS (#100). Every varied-layout continent has a river network of its own, worked out
// once from the atlas seed. Pure geometry, as the rest of this package: the world layer (SeaFloor,
// RiverWater) turns it into terrain and water and decides which continents get it.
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
//   waterfalls     see LEVELS
//
// A channel is a chain of short straight segments. It is found by walking outward through the
// continent's own distance field (d: 0 at the heart, 1 at the coast), always gaining ground toward
// the coast while two sine waves swing the heading from side to side, so it meanders but can
// never loop back or fail to reach the sea. It ends well past the coast, in water that is ocean
// whatever the terrain noise says.
//
// LEVELS (waterfalls). Water never slopes. A channel is a run of REACHES, each dead level along its
// whole length, and where one reach ends the next begins lower: a waterfall, as tall as the
// difference - one block or a hundred. The lowest reach of every river is at sea level.
//
// A reach's level comes from the land the river runs through, read through `Heights` (the natural
// ground, before any river is cut). Going downstream a river's water may never rise, and a reach
// may never stand higher than the lowest ground along it; so the level at a point is the lowest
// ground anywhere UPSTREAM of it. A river that rises in highlands and comes down through
// foothills is therefore high in the highlands and falls where the land falls: a great fall at a
// mountain front, a string of small ones down a gentle slope. A river whose course dips through
// low ground on the way stays low from there up, and passes the higher ground after it in a
// gorge, as every river did before waterfalls. Reaches are a few hundred blocks long.
//
// SOURCES. A river would rather rise on high ground. Each trunk and tributary has several places it
// could start; most take the highest of them, some the next highest, and the rest whichever came
// up first, so lowland rivers still happen. Where a river rises is part of its layout, so the
// layout needs the land too (a few dozen readings, against the thousands the levels take).
//
// THE LIP of a fall comes three ways. "heavy": the whole depth of the river goes over. "sheet": a
// rock sill under the lip leaves a couple of blocks of water to spill. "broken": teeth of rock
// stand out of the water along the lip and the river pours through the gaps between them.
//
// KEPT. Levels and sources come from the land, and the land comes from terrain mods that change
// between versions. So the first time a continent's network is worked out it is handed to the
// `Store` (the world layer keeps it in the world's data), and from then on it is read back, never
// worked out again: a river stays where the chunks already generated around it say it is.
//
// Where channels meet they need not agree: the higher pours into the lower. A tributary can
// arrive above the river it joins and fall into it; a delta's fork leaves level with its parent
// and may step down on its own way to the sea.
//
// THE CUT. At a point, the ground is cut down to a target height. Across the channel the bed is a
// shallow bowl `depth` under the water; at the bank it rises to the waterline at one in two, then
// at 45 degrees. So through low country the river has gentle banks, and through high country it
// sits in a gorge whose rim is as far from the water as the land is high. Past REACH blocks from
// the bank nothing is cut. Inside a channel only that channel's own shape applies, so a lower
// channel next to a higher one bites a clean step out of it instead of a slope: the fall's face.
//
// THE VALLEY SIDE is not a ramp. Seen in the game, a plain 45 degree cut through high ground is a
// ruler-straight plane of bare stone, like a quarry. So the side climbs in terraces six blocks
// high (a broad tread, then a short steep riser, as the land around here does on its own), its
// overall steepness drifts along the river, and the whole thing wanders in and out by a few blocks.
//
// THE PLUNGE POOL. A channel's bed shelves up to the waterline at its edge, and the foot of a fall
// is the edge of the lower reach: left alone the water there is ankle deep. So under every fall
// there is a pool, a rock bowl deeper than the river (the taller the fall, the deeper), whose
// walls go straight down. The fall's face is the pool's wall.
//
// THE BANK. Water above sea level has to be held in. Beside every raised reach the ground is made
// at least two blocks higher than the water for a few blocks, then lets go at 45 degrees. Where the
// land is already higher (nearly everywhere, by the rule above) this changes nothing; it is what
// closes the gap at the lip of a fall and wherever a held level stands over a dip.
public final class Rivers {
    public static final double OFF = 4096;
    public static final double SEA = 63;
    static final double TRUNK_DEPTH = 8;
    static final double FORK_DEPTH = 7;
    static final double BRANCH_DEPTH = 6;
    static final double LAKE_DEPTH = 10;
    static final double SEA_DEPTH = 16;
    // How far past the bank the valley side can reach.
    static final double REACH = 170;
    private static final double STEP = 24;
    private static final int GRID = 7;

    // The natural height of the ground at a column: the Y of the first free block above it.
    public interface Heights {
        double at(double x, double z);
    }

    // `pool`: a plunge pool (a point, h0 its radius): no shore, the wall is at the radius.
    public record Seg(double x0, double z0, double x1, double z1, double h0, double h1, double depth, double level,
            boolean pool) {
        public Seg(double x0, double z0, double x1, double z1, double h0, double h1, double depth, double level) {
            this(x0, z0, x1, z1, h0, h1, depth, level, false);
        }
    }

    // One feature of the network, for maps and commands. `kind` is "river", "tributary" or
    // "inland sea"; a river's (ex, ez) is its main mouth and `mouths` how many it reaches the sea by.
    // (mx, mz) is a point on it part-way down, above any delta: where a map writes its name.
    public record River(String kind, double sx, double sz, double ex, double ez, double length, int mouths,
            String notes, double mx, double mz) {
    }

    // A waterfall, for maps and commands: where it is and the two levels it joins.
    public record Fall(double x, double z, int from, int to, String lip) {
    }

    // The lip of a fall: within LIP blocks upstream of the lower reach's edge (`r` from the fall),
    // the bed of the reach at `level` is reshaped. (dx, dz) is the way the water goes.
    private record Lip(double x, double z, double dx, double dz, double r, double level, int kind, long key) {
    }

    private static final double LIP = 8;
    private static final String[] LIPS = {"heavy", "sheet", "broken"};

    private static long mix(double x, double z, long k) {
        long h = Double.doubleToLongBits(x) * 0x9E3779B97F4A7C15L ^ Double.doubleToLongBits(z) * 0xC2B2AE3D27D4EB4FL
                ^ k * 0x165667B19E3779F9L;
        h ^= h >>> 29;
        h *= 0xBF58476D1CE4E5B9L;
        h ^= h >>> 32;
        return h;
    }

    // What the network does to a column.
    //   target   the ground is cut down to this height (OFF: no cut)
    //   bank     the ground is raised to at least this height (-OFF: no bank)
    //   bankLevel  the water level of the reach that bank holds in
    //   water    the column is inside a channel: `level` is its water level (water fills up to the
    //            block below it), `dist` the distance from the channel's centre line, `half` the
    //            channel's half-width there
    public record At(double target, double bank, double bankLevel, double dist, double half, double level,
            boolean water) {
        public boolean channel() {
            return water && dist <= half + 3;
        }

        public boolean raised() {
            return water && level > SEA + 0.5;
        }
    }

    // The width of the shore: where the bed climbs from the edge of the channel to the waterline.
    static double shore(double depth) {
        return 2 * (depth - 3);
    }

    // `slope` and `wobble` are the valley side's steepness and wander at this column (see side()).
    static double profile(double dist, double half, double depth, double level, boolean pool, double slope,
            double wobble) {
        final double bed = level - depth;
        if (dist <= half) {
            final double q = dist / half;
            return bed + 3 * q * q;
        }
        final double t = dist - half;
        final double shore = pool ? 0 : shore(depth);
        if (t <= shore) {
            return bed + 3 + t * 0.5;
        }
        final double h = Math.max(0, (t - shore) * slope + wobble);
        final double k = Math.floor(h / TERRACE);
        final double part = h / TERRACE - k;
        // The tread climbs one block over most of the step; the riser takes the rest at once.
        return level + k * TERRACE + (part < 0.7 ? part / 0.7 : 1 + (part - 0.7) / 0.3 * (TERRACE - 1));
    }

    private static final double TERRACE = 6;

    // Smooth noise in -1..1 from a hash of the lattice, so a network read back from the world's
    // data shapes its valley sides exactly as it did when it was made.
    private static double noise(double x, double z, long salt) {
        final double fx = Math.floor(x);
        final double fz = Math.floor(z);
        final double tx = x - fx;
        final double tz = z - fz;
        final double sx = tx * tx * (3 - 2 * tx);
        final double sz = tz * tz * (3 - 2 * tz);
        final double a = corner(fx, fz, salt);
        final double b = corner(fx + 1, fz, salt);
        final double c = corner(fx, fz + 1, salt);
        final double d = corner(fx + 1, fz + 1, salt);
        return (a + (b - a) * sx) + ((c + (d - c) * sx) - (a + (b - a) * sx)) * sz;
    }

    private static double corner(double x, double z, long salt) {
        return (mix(x, z, salt) >>> 11) * (2.0 / (1L << 53)) - 1;
    }

    // Where networks are kept between runs. `load` gives null for a continent not kept yet.
    public interface Store {
        Network load(AtlasGeometry.Plate plate);

        // `millis`: how long working it out took.
        void save(AtlasGeometry.Plate plate, Network network, long millis);
    }

    public static final class Network {
        private final Seg[] segs;
        private final Map<Long, int[]> grid;
        private final List<River> rivers;
        private final List<Fall> falls;
        private final Lip[] lips;
        private final Map<Long, int[]> lipGrid = new HashMap<>();

        Network(List<Seg> segs, List<River> rivers, List<Fall> falls, List<Lip> lips) {
            this.lips = lips.toArray(new Lip[0]);
            final Map<Long, List<Integer>> lipCells = new HashMap<>();
            for (int k = 0; k < this.lips.length; k++) {
                final Lip l = this.lips[k];
                final double r = l.r + LIP;
                for (int cx = (int) Math.floor(l.x - r) >> GRID; cx <= (int) Math.floor(l.x + r) >> GRID; cx++) {
                    for (int cz = (int) Math.floor(l.z - r) >> GRID; cz <= (int) Math.floor(l.z + r) >> GRID; cz++) {
                        lipCells.computeIfAbsent(key(cx, cz), q -> new ArrayList<>()).add(k);
                    }
                }
            }
            lipCells.forEach((k, v) -> lipGrid.put(k, v.stream().mapToInt(Integer::intValue).toArray()));
            this.segs = segs.toArray(new Seg[0]);
            this.rivers = List.copyOf(rivers);
            this.falls = List.copyOf(falls);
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

        // The same channels with every reach at sea level and no falls: the layout.
        Network flat() {
            final List<Seg> level = new ArrayList<>(segs.length);
            for (Seg s : segs) {
                if (!s.pool) {
                    level.add(new Seg(s.x0, s.z0, s.x1, s.z1, s.h0, s.h1, s.depth, SEA));
                }
            }
            return new Network(level, rivers, List.of(), List.of());
        }

        public void write(java.io.DataOutput out) throws java.io.IOException {
            out.writeInt(segs.length);
            for (Seg s : segs) {
                for (double v : new double[] {s.x0, s.z0, s.x1, s.z1, s.h0, s.h1, s.depth, s.level}) {
                    out.writeDouble(v);
                }
                out.writeBoolean(s.pool);
            }
            out.writeInt(rivers.size());
            for (River r : rivers) {
                out.writeUTF(r.kind);
                for (double v : new double[] {r.sx, r.sz, r.ex, r.ez, r.length}) {
                    out.writeDouble(v);
                }
                out.writeInt(r.mouths);
                out.writeUTF(r.notes);
                out.writeDouble(r.mx);
                out.writeDouble(r.mz);
            }
            out.writeInt(falls.size());
            for (Fall f : falls) {
                out.writeDouble(f.x);
                out.writeDouble(f.z);
                out.writeInt(f.from);
                out.writeInt(f.to);
                out.writeUTF(f.lip);
            }
            out.writeInt(lips.length);
            for (Lip l : lips) {
                for (double v : new double[] {l.x, l.z, l.dx, l.dz, l.r, l.level}) {
                    out.writeDouble(v);
                }
                out.writeInt(l.kind);
                out.writeLong(l.key);
            }
        }

        public static Network read(java.io.DataInput in) throws java.io.IOException {
            final List<Seg> segs = new ArrayList<>();
            for (int n = count(in); n > 0; n--) {
                segs.add(new Seg(in.readDouble(), in.readDouble(), in.readDouble(), in.readDouble(), in.readDouble(),
                        in.readDouble(), in.readDouble(), in.readDouble(), in.readBoolean()));
            }
            final List<River> rivers = new ArrayList<>();
            for (int n = count(in); n > 0; n--) {
                rivers.add(new River(in.readUTF(), in.readDouble(), in.readDouble(), in.readDouble(), in.readDouble(),
                        in.readDouble(), in.readInt(), in.readUTF(), in.readDouble(), in.readDouble()));
            }
            final List<Fall> falls = new ArrayList<>();
            for (int n = count(in); n > 0; n--) {
                falls.add(new Fall(in.readDouble(), in.readDouble(), in.readInt(), in.readInt(), in.readUTF()));
            }
            final List<Lip> lips = new ArrayList<>();
            for (int n = count(in); n > 0; n--) {
                lips.add(new Lip(in.readDouble(), in.readDouble(), in.readDouble(), in.readDouble(), in.readDouble(),
                        in.readDouble(), in.readInt(), in.readLong()));
            }
            return new Network(segs, rivers, falls, lips);
        }

        private static int count(java.io.DataInput in) throws java.io.IOException {
            final int n = in.readInt();
            if (n < 0 || n > 1_000_000) {
                throw new java.io.IOException("river network count out of range: " + n);
            }
            return n;
        }

        // Whether two networks do the same thing everywhere (for checking what was kept).
        public boolean same(Network o) {
            return java.util.Arrays.equals(segs, o.segs) && rivers.equals(o.rivers) && falls.equals(o.falls)
                    && java.util.Arrays.equals(lips, o.lips);
        }

        public List<Fall> falls() {
            return falls;
        }

        // What the network does to this column, or null where it does nothing.
        public At at(double x, double z) {
            final int[] near = grid.get(key((int) Math.floor(x) >> GRID, (int) Math.floor(z) >> GRID));
            if (near == null) {
                return null;
            }
            boolean in = false;
            double inTarget = 0;
            double inDist = 0;
            double inHalf = 0;
            double inLevel = 0;
            double cut = OFF;
            double cutDist = 0;
            double cutHalf = 0;
            double bank = -OFF;
            double bankLevel = 0;
            final double slope = 1.1 + 0.3 * noise(x / 140, z / 140, 7);
            final double wobble = 5 * noise(x / 23, z / 23, 8);
            for (int k : near) {
                final Seg s = segs[k];
                final double dx = s.x1 - s.x0;
                final double dz = s.z1 - s.z0;
                final double len2 = dx * dx + dz * dz;
                double t = len2 < 1e-9 ? 0 : ((x - s.x0) * dx + (z - s.z0) * dz) / len2;
                t = t < 0 ? 0 : t > 1 ? 1 : t;
                final double dist = Math.hypot(x - (s.x0 + dx * t), z - (s.z0 + dz * t));
                // A plunge pool's wall wanders in and out by a few blocks, so it is not a drawn circle.
                final double half = s.pool ? s.h0 + 4 * noise(x / 9, z / 9, 9) : s.h0 + (s.h1 - s.h0) * t;
                if (dist > half + REACH) {
                    continue;
                }
                final double target = profile(dist, half, s.depth, s.level, s.pool, slope, wobble);
                final double shore = s.pool ? 0 : shore(s.depth);
                if (dist < half + shore) {
                    // Inside a channel: the lowest water wins, and among equals the deepest bed.
                    if (!in || s.level < inLevel - 0.5 || (s.level < inLevel + 0.5 && target < inTarget)) {
                        in = true;
                        inTarget = target;
                        inDist = dist;
                        inHalf = half;
                        inLevel = s.level;
                    }
                    continue;
                }
                if (target < cut) {
                    cut = target;
                    cutDist = dist;
                    cutHalf = half;
                }
                if (s.level > SEA + 0.5) {
                    // Two over the water for eight blocks (terrain is smoothed over four, and the rim
                    // must survive that), then down at 45 degrees.
                    final double top = s.level + 2 - Math.max(0, dist - half - shore - 8);
                    if (top > bank) {
                        bank = top;
                        bankLevel = s.level;
                    }
                }
            }
            if (in) {
                final int[] nearLips = lipGrid.get(key((int) Math.floor(x) >> GRID, (int) Math.floor(z) >> GRID));
                if (nearLips != null) {
                    for (int k : nearLips) {
                        final Lip l = lips[k];
                        if (Math.abs(inLevel - l.level) > 0.5 || Math.hypot(x - l.x, z - l.z) > l.r + LIP) {
                            continue;
                        }
                        if (l.kind == 1) {
                            inTarget = Math.max(inTarget, l.level - 2);
                        } else {
                            // Teeth seven blocks across (terrain is smoothed over four, anything
                            // finer would blur away), never one in the middle.
                            final long cell = (long) Math.floor(((z - l.z) * l.dx - (x - l.x) * l.dz) / 7 + 0.5);
                            long t = l.key + cell * 0x9E3779B97F4A7C15L;
                            t ^= t >>> 31;
                            t *= 0xBF58476D1CE4E5B9L;
                            t ^= t >>> 29;
                            if (cell != 0 && (t & 1) == 1) {
                                inTarget = Math.max(inTarget, l.level + 3);
                            }
                        }
                    }
                }
                return new At(inTarget, -OFF, 0, inDist, inHalf, inLevel, true);
            }
            if (cut >= OFF && bank <= -OFF) {
                return null;
            }
            return new At(cut, bank, bankLevel, cutDist, cutHalf, 0, false);
        }
    }

    private static long key(int a, int b) {
        return ((long) a << 32) | (b & 0xFFFFFFFFL);
    }

    private final AtlasGeometry g;
    private final ConcurrentHashMap<Long, Network> networks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, Network> flat = new ConcurrentHashMap<>();
    private static final Network EMPTY = new Network(List.of(), List.of(), List.of(), List.of());

    Rivers(AtlasGeometry g) {
        this.g = g;
    }

    // The continent's rivers. Empty for the starter continent, island chains and specks of land.
    // The reaches take their levels from the land.
    public Network network(AtlasGeometry.Plate plate, Heights heights) {
        if (plate == null || !plate.exists() || (plate.i() == 0 && plate.j() == 0) || AtlasGeometry.isIslands(plate)) {
            return EMPTY;
        }
        return networks.computeIfAbsent(key(plate.i(), plate.j()), k -> {
            final Store kept = store;
            Network network = kept == null ? null : kept.load(plate);
            if (network == null) {
                final long began = System.nanoTime();
                network = build(plate, heights, true);
                if (kept != null) {
                    kept.save(plate, network, (System.nanoTime() - began) / 1_000_000);
                }
            }
            return network;
        });
    }

    // For commands: whether this continent's network is kept, and whether working it out again
    // from the land as it is now would give the same one (it will not after a terrain change,
    // which is what keeping it is for).
    public String kept(AtlasGeometry.Plate plate, Heights heights) {
        final Store s = store;
        final Network was = s == null ? null : s.load(plate);
        if (was == null) {
            return "not kept";
        }
        return was.same(build(plate, heights, true)) ? "kept, same as a fresh working-out"
                : "kept, DIFFERS from a fresh working-out";
    }

    // The continent's network if it has already been worked out (this run, or kept from an earlier
    // one), else null: never works one out. For callers that must not wait.
    public Network ready(AtlasGeometry.Plate plate) {
        if (plate == null || !plate.exists() || (plate.i() == 0 && plate.j() == 0) || AtlasGeometry.isIslands(plate)) {
            return EMPTY;
        }
        final long k = key(plate.i(), plate.j());
        final Network built = networks.get(k);
        if (built != null) {
            return built;
        }
        final Store kept = store;
        if (kept == null || unkept.contains(k)) {
            return null;
        }
        final Network was = kept.load(plate);
        if (was == null) {
            unkept.add(k);
            return null;
        }
        return networks.computeIfAbsent(k, q -> was);
    }

    // Continents the store has been asked about and had nothing for, so it is asked once.
    private final java.util.Set<Long> unkept = ConcurrentHashMap.newKeySet();

    private volatile Store store;

    public void store(Store s) {
        store = s;
    }

    // The same rivers in the same places with every reach at sea level: the layout alone, which
    // reads the land only for where rivers rise.
    public Network layout(AtlasGeometry.Plate plate, Heights heights) {
        if (plate == null || !plate.exists() || (plate.i() == 0 && plate.j() == 0) || AtlasGeometry.isIslands(plate)) {
            return EMPTY;
        }
        return flat.computeIfAbsent(key(plate.i(), plate.j()), k -> {
            // From the kept network where there is one: its channels are the ones in the world.
            Network full = networks.get(k);
            final Store kept = store;
            if (full == null && kept != null) {
                full = kept.load(plate);
            }
            return full != null ? full.flat() : build(plate, heights, false);
        });
    }

    // Which of several starting places: the highest more often than not. `h` is the ground at each
    // (negative infinity for one that cannot be used), `choice` a roll.
    private static int pick(double[] h, double choice) {
        int first = 0;
        for (int k = 1; k < h.length; k++) {
            if (h[k] > h[first]) {
                first = k;
            }
        }
        int second = -1;
        for (int k = 0; k < h.length; k++) {
            if (k != first && h[k] > Double.NEGATIVE_INFINITY && (second < 0 || h[k] > h[second])) {
                second = k;
            }
        }
        return choice < 0.55 ? first : choice < 0.85 && second >= 0 ? second : 0;
    }

    private static final int SOURCES = 6;

    private record Pt(double x, double z, double d) {
    }

    private record Plan(double sx, double sz, List<Pt> path, Hash.Seq sub, boolean lake, double lakeR) {
    }

    private record Pool(double x, double z, double r, double depth, double level) {
    }

    // A channel before it is laid: its points, the half-width at each, and the water level of each
    // segment (level[s] is the stretch from point s to point s + 1).
    private static final class Channel {
        final List<Pt> pts;
        final double[] half;
        final double depth;
        double[] level;
        // The channel this one leaves (a fork) and where.
        final Channel parent;
        final int parentIndex;

        Channel(List<Pt> pts, double[] half, double depth, Channel parent, int parentIndex) {
            this.pts = pts;
            this.half = half;
            this.depth = depth;
            this.parent = parent;
            this.parentIndex = parentIndex;
        }

        int segs() {
            return pts.size() - 1;
        }

        double levelAt(int index) {
            return level[Math.max(0, Math.min(level.length - 1, index))];
        }
    }

    private Network build(AtlasGeometry.Plate p, Heights land, boolean levelled) {
        final Heights heights = levelled ? land : null;
        final List<Lip> lips = new ArrayList<>();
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
        final List<Fall> falls = new ArrayList<>();
        if (count == 0) {
            return new Network(segs, rivers, falls, lips);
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
        final List<double[]> lobes = new ArrayList<>();
        if (hasSea) {
            final Hash.Seq sr = new Hash.Seq(seaSeed);
            lobes.add(new double[] {seaX, seaZ, seaR, SEA_DEPTH});
            final int n = 3 + sr.nextInt(4);
            for (int k = 0; k < n; k++) {
                final double la = sr.nextDouble() * Math.PI * 2;
                final double ld = seaR * (0.6 + 0.5 * sr.nextDouble());
                final double lr = seaR * (0.45 + 0.4 * sr.nextDouble());
                lobes.add(new double[] {seaX + Math.cos(la) * ld, seaZ + Math.sin(la) * ld, lr, SEA_DEPTH - 2});
            }
            count = Math.max(count, 2) + (sr.nextDouble() < 0.4 ? 1 : 0);
        }

        // PASS 1: every trunk's course, so the inland sea can take the level they all share.
        final List<Plan> plans = new ArrayList<>();
        final double base = rng.nextDouble() * Math.PI * 2;
        for (int k = 0; k < count; k++) {
            final double[][] starts = new double[SOURCES][];
            for (int q = 0; q < SOURCES; q++) {
                starts[q] = new double[] {base + k * (Math.PI * 2 / count) + (rng.nextDouble() - 0.5) * 0.9,
                        0.1 + 0.26 * rng.nextDouble()};
            }
            final double choice = rng.nextDouble();
            int chosen = 0;
            if (!hasSea && land != null) {
                final double[] h = new double[SOURCES];
                for (int q = 0; q < SOURCES; q++) {
                    final double qx = p.worldX(Math.cos(starts[q][0]) * starts[q][1], Math.sin(starts[q][0]) * starts[q][1]);
                    final double qz = p.worldZ(Math.cos(starts[q][0]) * starts[q][1], Math.sin(starts[q][0]) * starts[q][1]);
                    h[q] = g.dOf(p, qx, qz) > 0.6 ? Double.NEGATIVE_INFINITY : land.at(qx, qz);
                }
                chosen = pick(h, choice);
            }
            final double ang = starts[chosen][0];
            final double r0 = starts[chosen][1];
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
            if (path != null && path.size() >= 30) {
                plans.add(new Plan(sx, sz, path, sub, lake, lakeR));
            }
        }
        // The inland sea stands as high as the lowest ground on its shore and at its outlets allows.
        double seaLevel = SEA;
        if (hasSea && heights != null) {
            seaLevel = OFF;
            for (double[] lobe : lobes) {
                seaLevel = Math.min(seaLevel, heights.at(lobe[0], lobe[1]) - 2);
            }
            for (Plan plan : plans) {
                seaLevel = Math.min(seaLevel, heights.at(plan.sx, plan.sz) - 2);
            }
            seaLevel = Math.max(SEA, Math.floor(seaLevel));
        }
        if (hasSea) {
            for (double[] lobe : lobes) {
                segs.add(new Seg(lobe[0], lobe[1], lobe[0], lobe[1], lobe[2], lobe[2], lobe[3], seaLevel));
            }
            rivers.add(new River("inland sea", seaX, seaZ, seaX, seaZ, seaR * 2, 0,
                    plans.size() + " rivers flow out, level " + (int) seaLevel, seaX, seaZ));
        }

        // PASS 2: each river in full.
        for (Plan plan : plans) {
            final Hash.Seq sub = plan.sub;
            final List<Pt> path = plan.path;
            // How the river meets the sea: one mouth, a delta, or a great delta.
            final double style = sub.nextDouble();
            final int forks = size < 1700 ? (style < 0.5 ? 0 : 1) : style < 0.15 ? 0 : style < 0.7 ? 2 : 3;
            final List<Channel> channels = new ArrayList<>();
            final int[] head = {path.size() - 1};
            final Channel trunk = channel(p, path, girth * 14, girth * 34, forks, 0, 0, sub, channels, null, 0, head);
            final List<String> notes = new ArrayList<>();
            final List<Pool> pools = new ArrayList<>();

            // Levels: the trunk first, then each fork from the level it leaves its parent at.
            final Hash.Seq lr = new Hash.Seq(sub.next());
            final int hold = hasSea ? (int) (seaR * 0.6 / STEP) + 4 : plan.lake ? (int) (plan.lakeR / STEP) + 3 : 0;
            for (Channel c : channels) {
                if (c.parent == null) {
                    c.level = levels(c, heights, hasSea ? seaLevel : OFF, SEA, hold, lr);
                } else {
                    c.level = levels(c, heights, c.parent.levelAt(c.parentIndex), SEA, 8, lr);
                }
            }
            if (plan.lake) {
                pools.add(new Pool(plan.sx, plan.sz, plan.lakeR, LAKE_DEPTH, trunk.level[0]));
                notes.add("source lake");
            }
            if (channels.size() > 1) {
                notes.add("delta");
            }

            // A braid: a side channel that swings out and comes back, above the delta. It leaves
            // level with the trunk and steps down half-way to whatever the trunk has come to.
            if (head[0] > 60 && sub.nextDouble() < 0.5) {
                final int len = Math.min(head[0] - 25, 30 + sub.nextInt(40));
                final int i0 = 8 + sub.nextInt(Math.max(1, head[0] - len - 12));
                final double out = (70 + 90 * sub.nextDouble()) * (sub.nextDouble() < 0.5 ? -1 : 1);
                final double top = trunk.levelAt(i0 - 1);
                final double bottom = trunk.levelAt(i0 + len);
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
                        segs.add(new Seg(px, pz, x, z, girth * 9, girth * 9, FORK_DEPTH, s <= len / 2 ? top : bottom));
                        if (s == len / 2 + 1 && top > bottom + 0.5) {
                            falls.add(new Fall(px, pz, (int) top, (int) bottom, LIPS[0]));
                        }
                    }
                    px = x;
                    pz = z;
                }
                notes.add("braided");
            }
            // A river lake: the channel swells into a pool, on a stretch that is all one level.
            if (head[0] > 40 && sub.nextDouble() < 0.35) {
                final int at = (int) (head[0] * (0.3 + 0.5 * sub.nextDouble()));
                final double r = (50 + 70 * sub.nextDouble()) * girth;
                final int span = (int) (r / STEP) + 2;
                if (trunk.levelAt(at - span) == trunk.levelAt(at + span)) {
                    pools.add(new Pool(path.get(at).x, path.get(at).z, r, LAKE_DEPTH, trunk.levelAt(at)));
                    notes.add("river lake");
                }
            }

            // Tributaries join above the delta, at the trunk's level there or above it.
            final int tributaries = size < 1700 ? sub.nextInt(2) : sub.nextInt(3);
            for (int t = 0; t < tributaries; t++) {
                final int join = (int) (head[0] * (0.25 + 0.6 * sub.nextDouble()));
                final double[][] froms = new double[4][];
                for (int q = 0; q < 4; q++) {
                    froms[q] = offset(path, join, 500 + 600 * sub.nextDouble(), 300 + 500 * sub.nextDouble(),
                            sub.nextDouble() < 0.5 ? -1 : 1);
                }
                final double choice = sub.nextDouble();
                double[] from = froms[0];
                if (land != null) {
                    final double[] h = new double[4];
                    for (int q = 0; q < 4; q++) {
                        h[q] = g.dOf(p, froms[q][0], froms[q][1]) > 0.85 ? Double.NEGATIVE_INFINITY
                                : land.at(froms[q][0], froms[q][1]);
                    }
                    from = froms[pick(h, choice)];
                }
                final Hash.Seq wob = new Hash.Seq(sub.next());
                final boolean twig = sub.nextDouble() < 0.35;
                if (join < 6 || g.dOf(p, from[0], from[1]) > 0.85) {
                    continue;
                }
                final Pt at = path.get(join);
                final Channel branch = branch(from[0], from[1], at.x, at.z, girth * 8, girth * 13, wob);
                if (branch.segs() < 12) {
                    continue;
                }
                branch.level = levels(branch, heights, OFF, trunk.levelAt(join), 0, wob);
                lay(branch, segs, falls, lips);
                final double arrives = branch.level[branch.level.length - 1];
                if (arrives > trunk.levelAt(join) + 0.5) {
                    falls.add(new Fall(at.x, at.z, (int) arrives, (int) trunk.levelAt(join), LIPS[0]));
                }
                final Pt half = branch.pts.get(branch.segs() / 2);
                rivers.add(new River("tributary", from[0], from[1], at.x, at.z, branch.segs() * STEP, 0,
                        "rises at level " + (int) branch.level[0], half.x, half.z));
                if (twig && branch.segs() > 24) {
                    final int m = branch.segs() / 2;
                    final Pt mid = branch.pts.get(m);
                    final Pt prev = branch.pts.get(m - 6);
                    final double l = Math.max(1e-6, Math.hypot(mid.x - prev.x, mid.z - prev.z));
                    final double side = wob.nextDouble() < 0.5 ? -1 : 1;
                    final double tx = mid.x - (mid.x - prev.x) / l * 350 - (mid.z - prev.z) / l * side * 450;
                    final double tz = mid.z - (mid.z - prev.z) / l * 350 + (mid.x - prev.x) / l * side * 450;
                    if (g.dOf(p, tx, tz) < 0.85) {
                        final Channel small = branch(tx, tz, mid.x, mid.z, girth * 6, girth * 8, wob);
                        if (small.segs() >= 10) {
                            small.level = levels(small, heights, OFF, branch.levelAt(m), 0, wob);
                            lay(small, segs, falls, lips);
                        }
                    }
                }
            }

            int drops = 0;
            for (Channel c : channels) {
                final int before = falls.size();
                lay(c, segs, falls, lips);
                drops += falls.size() - before;
            }
            for (Pool pool : pools) {
                segs.add(new Seg(pool.x, pool.z, pool.x, pool.z, pool.r, pool.r, pool.depth, pool.level));
            }
            if (trunk.level[0] > SEA + 0.5) {
                notes.add("rises at level " + (int) trunk.level[0] + ", " + drops + " falls");
            }
            final Pt end = path.get(path.size() - 1);
            final Pt named = path.get((int) (head[0] * 0.55));
            rivers.add(new River("river", plan.sx, plan.sz, end.x, end.z, (path.size() - 1) * STEP, channels.size(),
                    String.join(", ", notes), named.x, named.z));
        }
        return new Network(segs, rivers, falls, lips);
    }

    // THE LEVELS of a channel's segments, source to mouth. `cap` is the highest the channel may
    // begin (the inland sea or the parent it leaves; OFF for none) and `floor` the lowest it may
    // end (the river it joins; SEA otherwise). The first `hold` segments keep the starting level
    // whatever the ground does, so a channel is clear of the lake or parent it leaves before it
    // steps down. With no heights everything is at the floor.
    private double[] levels(Channel c, Heights heights, double cap, double floor, int hold, Hash.Seq rng) {
        final int n = c.segs();
        final double[] out = new double[n];
        if (heights == null) {
            java.util.Arrays.fill(out, floor);
            return out;
        }
        // The lowest natural ground at each point, across the channel and both banks; then, going
        // downstream, the lowest seen so far. Read at every other point: the ground between two
        // readings 48 blocks apart can dip a little under both, which the bank makes good.
        //
        // GULLIES. Taken raw, one narrow gully or pond on the way would drag the river down to its
        // floor for good. So a dip shorter than about 300 blocks is bridged first, up to 12 blocks
        // deep: the reading there is lifted to the lower of the ground either side of it, and the
        // bank dams the gully where the river crosses.
        final int m = n / 2 + 1;
        final double[] read = new double[m];
        final double[] xs = new double[m * 3];
        final double[] zs = new double[m * 3];
        for (int k = 0; k < m; k++) {
            final int s = Math.min(n, k * 2);
            final Pt pt = c.pts.get(s);
            final Pt a = c.pts.get(Math.max(0, s - 1));
            final Pt b = c.pts.get(Math.min(n, s + 1));
            final double l = Math.max(1e-6, Math.hypot(b.x - a.x, b.z - a.z));
            final double w = c.half[s] + shore(c.depth) + 4;
            final double nx = -(b.z - a.z) / l * w;
            final double nz = (b.x - a.x) / l * w;
            xs[k * 3] = pt.x;
            zs[k * 3] = pt.z;
            xs[k * 3 + 1] = pt.x + nx;
            zs[k * 3 + 1] = pt.z + nz;
            xs[k * 3 + 2] = pt.x - nx;
            zs[k * 3 + 2] = pt.z - nz;
        }
        final double[] hs = readings(heights, xs, zs);
        for (int k = 0; k < m; k++) {
            read[k] = Math.min(hs[k * 3], Math.min(hs[k * 3 + 1], hs[k * 3 + 2]));
        }
        final double[] wide = new double[m];
        for (int k = 0; k < m; k++) {
            double hi = read[k];
            for (int q = Math.max(0, k - 3); q <= Math.min(m - 1, k + 3); q++) {
                hi = Math.max(hi, read[q]);
            }
            wide[k] = hi;
        }
        for (int k = 0; k < m; k++) {
            double lo = wide[k];
            for (int q = Math.max(0, k - 3); q <= Math.min(m - 1, k + 3); q++) {
                lo = Math.min(lo, wide[q]);
            }
            read[k] = Math.min(lo, read[k] + 12);
        }
        final double[] ground = new double[n + 1];
        double low = cap;
        for (int s = 0; s <= n; s++) {
            final Pt pt = c.pts.get(s);
            if (s % 2 == 0) {
                low = Math.min(low, read[s / 2] - 2);
            }
            // The last of every river is the sea's.
            if (pt.d > 0.97) {
                low = Math.min(low, SEA);
            }
            ground[s] = Math.max(floor, Math.floor(low));
        }
        // Reaches: 240 to 670 blocks, each as low as the ground at its downstream end, which is the
        // lowest in it.
        final double start = cap < OFF ? Math.max(floor, cap) : ground[Math.min(n, Math.max(hold, 1))];
        int i = 0;
        for (; i < Math.min(hold, n); i++) {
            out[i] = start;
        }
        double last = hold > 0 ? start : OFF;
        while (i < n) {
            final int j = Math.min(n, i + 10 + rng.nextInt(19));
            final double level = Math.min(last, ground[j]);
            for (int k = i; k < j; k++) {
                out[k] = level;
            }
            last = level;
            i = j;
        }
        return out;
    }

    // The land at many places at once. A continent's rivers take a few thousand readings and each
    // is slow (the terrain's density, a few dozen times over), so one after another they came to
    // eleven seconds and more, with every chunk of that continent waiting on them. The chunk
    // workers cannot share the job: they are the ones waiting. So the readers are threads of
    // their own, and the answers are the same ones in the same order.
    private static final java.util.concurrent.ExecutorService READERS;

    static {
        final int n = Math.max(2, Runtime.getRuntime().availableProcessors() - 1);
        final java.util.concurrent.atomic.AtomicInteger id = new java.util.concurrent.atomic.AtomicInteger();
        final java.util.concurrent.ThreadPoolExecutor pool = new java.util.concurrent.ThreadPoolExecutor(n, n, 30,
                java.util.concurrent.TimeUnit.SECONDS, new java.util.concurrent.LinkedBlockingQueue<>(), r -> {
                    final Thread t = new Thread(r, "atlas-rivers-" + id.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                });
        pool.allowCoreThreadTimeOut(true);
        READERS = pool;
    }

    private static double[] readings(Heights heights, double[] xs, double[] zs) {
        final double[] out = new double[xs.length];
        final int chunk = 8;
        final List<java.util.concurrent.Future<?>> jobs = new ArrayList<>();
        for (int from = 0; from < xs.length; from += chunk) {
            final int a = from;
            final int b = Math.min(xs.length, from + chunk);
            jobs.add(READERS.submit(() -> {
                for (int k = a; k < b; k++) {
                    out[k] = heights.at(xs[k], zs[k]);
                }
            }));
        }
        try {
            for (java.util.concurrent.Future<?> job : jobs) {
                job.get();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("[atlas] interrupted while reading the land for rivers", e);
        } catch (java.util.concurrent.ExecutionException e) {
            if (e.getCause() instanceof RuntimeException r) {
                throw r;
            }
            throw new IllegalStateException(e.getCause());
        }
        return out;
    }

    // Turns a channel into segments, and notes each place its level drops.
    private static void lay(Channel c, List<Seg> segs, List<Fall> falls, List<Lip> lips) {
        for (int s = 0; s < c.segs(); s++) {
            final Pt a = c.pts.get(s);
            final Pt b = c.pts.get(s + 1);
            segs.add(new Seg(a.x, a.z, b.x, b.z, c.half[s], c.half[s + 1], c.depth, c.level[s]));
            if (s > 0 && c.level[s] < c.level[s - 1] - 0.5) {
                final int kind = (int) ((mix(a.x, a.z, 0) >>> 8) % 100);
                final int lip = kind < 40 ? 0 : kind < 70 ? 1 : 2;
                falls.add(new Fall(a.x, a.z, (int) c.level[s - 1], (int) c.level[s], LIPS[lip]));
                // The plunge pool: wide enough to swallow the lower reach's shelving edge, and three
                // to ten blocks deeper than the river by the height of the fall.
                final double drop = c.level[s - 1] - c.level[s];
                final double radius = c.half[s] + shore(c.depth) + 3;
                segs.add(new Seg(a.x, a.z, a.x, a.z, radius, radius,
                        c.depth + Math.max(3, Math.min(10, 2 + drop * 0.4)), c.level[s], true));
                if (lip > 0) {
                    final double l = Math.max(1e-6, Math.hypot(b.x - a.x, b.z - a.z));
                    lips.add(new Lip(a.x, a.z, (b.x - a.x) / l, (b.z - a.z) / l, radius,
                            c.level[s - 1], lip, mix(a.x, a.z, 1)));
                }
            }
        }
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

    // Plans one channel along `path` and forks it up to `forks` times on the way down: at each fork
    // a narrower channel leaves to one side, leans away and walks to the sea on its own (and may
    // fork once more), while this one carries on a little narrower. The channel widens from `h0` to
    // `h1` down to its first fork. Channels are added to `out` parent first. `head` takes the
    // index of the trunk's first fork (the delta head).
    private Channel channel(AtlasGeometry.Plate p, List<Pt> path, double h0, double h1, int forks, int depth,
            double lean, Hash.Seq rng, List<Channel> out, Channel parent, int parentIndex, int[] head) {
        final int n = path.size() - 1;
        final double[] halves = new double[n + 1];
        final Channel self = new Channel(path, halves, depth == 0 ? TRUNK_DEPTH : FORK_DEPTH, parent, parentIndex);
        out.add(self);
        final double[] at = new double[forks];
        // The trunk forks early, well inland, so its channels have room to spread into a fan.
        double next = depth == 0 ? 0.32 + 0.2 * rng.nextDouble() : path.get(0).d + 0.08 + 0.1 * rng.nextDouble();
        for (int k = 0; k < forks; k++) {
            at[k] = next;
            next += 0.09 + 0.1 * rng.nextDouble();
        }
        double side = rng.nextDouble() < 0.5 ? -1 : 1;
        int forked = 0;
        double half = h0;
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
                        channel(p, fork, child, child, depth == 0 ? (sub.nextDouble() < 0.6 ? 1 : 0)
                                + (forks >= 3 && sub.nextDouble() < 0.5 ? 1 : 0) : 0, depth + 1, childLean, sub, out,
                                self, s, head);
                        half *= 0.86;
                        if (forked == 0 && depth == 0) {
                            head[0] = s;
                        }
                    }
                }
                forked++;
                side = -side;
            }
            // Every mouth flares into an estuary as it meets the sea.
            halves[s] = half * (1 + 0.7 * Math.max(0, Math.min(1, (pt.d - 0.98) / 0.12)));
        }
        return self;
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

    // A tributary, from its source to the point on the river it joins, widening from h0 to h1.
    private static Channel branch(double sx, double sz, double ex, double ez, double h0, double h1, Hash.Seq rng) {
        final double l1 = 120 + 80 * rng.nextDouble();
        final double p1 = rng.nextDouble() * Math.PI * 2;
        final List<Pt> path = new ArrayList<>();
        double x = sx;
        double z = sz;
        path.add(new Pt(x, z, 0));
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
            path.add(new Pt(x, z, 0));
        }
        path.add(new Pt(ex, ez, 0));
        final int n = path.size() - 1;
        final double[] halves = new double[n + 1];
        for (int s = 0; s <= n; s++) {
            halves[s] = h0 + (h1 - h0) * s / Math.max(1, n);
        }
        return new Channel(path, halves, BRANCH_DEPTH, null, 0);
    }
}
