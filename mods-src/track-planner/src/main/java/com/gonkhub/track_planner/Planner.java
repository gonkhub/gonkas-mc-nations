package com.gonkhub.track_planner;

import com.gonkhub.track_planner.Moves.Move;
import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Plans a line in three stages, the way a real railway is laid out:
 *  0. corridor: Dijkstra over 16x16 cells on cheap worldgen height estimates, run from the goal, giving a
 *     rough cost-to-goal for every cell and a band a few chunks wide around the best rough route;
 *  1. horizontal route: A* over (x, z, heading) using only Create-legal moves, guided by stage 0;
 *  2. height profile: dynamic programming over each anchor's height, within each move's climb limit,
 *     preferring track on the ground, pricing track that floats above it, cuttings and tunnels.
 */
public final class Planner {

    public static final class Weights {
        public double track = 1.0, turn = 3.0, rough = 1.5, water = 2.0;
        /** per block of track, per block of height it floats above the ground (nothing is built under it) */
        public double lift = 0.6;
        /** per block of track over water, on top of lift above the lowest allowed height */
        public double overWater = 1.0;
        public double cut = 0.5, tunnel = 4.0, climb = 2.0, goalHeight = 2.0;
        /** floating up to this many blocks is fine; past it each extra block costs liftSteep more, and the
         *  route search is rerun with such valleys marked (valley per block of track) to look for a way round */
        public int comfortLift = 5, valleyPasses = 3;
        public double liftSteep = 2.0, valley = 6.0;
        /** A parallel line: per block of track, per block it strays from the spacing; per block of height off the first line. */
        public double follow = 3.0, followHeight = 8.0;
        /** A parallel line's short straights (1-3 steps) only where it must line up: each one costs this much more. */
        public double shortPiece = 6.0;
        /** blocks cleared above the rails for trains; a cutting deeper than this is priced as a tunnel */
        public int clearance = 5;
    }

    public record Anchor(int x, int y, int z, int dir) {
        public BlockPos pos() { return new BlockPos(x, y, z); }
    }

    /** anchors.size() == moves.size() + 1; moves.get(i) runs from anchors.get(i) to anchors.get(i + 1). */
    public record Plan(List<Anchor> anchors, List<Move> moves, BlockPos goal, double cost, Stats stats) {}

    public static final class Stats {
        public long corridorMs, prefetchMs, routeMs, profileMs;
        public int corridorCells, prefetchChunks, nodesExpanded, realColumns, noiseColumns, estimatedColumns, maxPlacement;
        /** route passes run, the pass whose plan was kept, and sampled points floating past comfortLift */
        public int passes, chosenPass, highFloatFirst, highFloat;
        /** Moves the route search turned down: outside the corridor, or impossible (a parallel line too close or off its band). */
        public long offBand, impossible;
        /** A parallel line: how many track blocks along the first line its ends had to move to fit. */
        public int shiftedEnds;
        public String failure;
    }

    static final int CELL = 16, BAND = 4, MARGIN = 160;

    private final ServerLevel level;
    private final Terrain terrain;
    private final Terrain cheap;
    private final Weights w;
    /** per column: extra route cost for valleys the line had to float high over in an earlier pass */
    private final Long2DoubleOpenHashMap valley = new Long2DoubleOpenHashMap();
    /** Planning a parallel line: distance from every column near the first line to it, and its height there. */
    private Long2DoubleOpenHashMap followDist;
    private it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap followY;
    private double spacing;

    public Planner(ServerLevel level, Terrain.Mode mode, Weights weights) {
        this.level = level;
        this.terrain = new Terrain(level, mode);
        this.cheap = mode == Terrain.Mode.ESTIMATE ? terrain : new Terrain(level, Terrain.Mode.ESTIMATE);
        this.w = weights;
    }

    public Terrain terrain() { return terrain; }

    private volatile String stage = "starting";
    /** What the planner is doing now, for progress messages. */
    public String stage() { return stage; }

    /**
     * @param start    the first track block
     * @param startDirs headings the line may leave start on, as a bit mask (bit d = Moves.DIR[d]); -1 for any
     */
    public Plan plan(BlockPos start, int startDirs, BlockPos goal) {
        return plan(new LineEnd(start, startDirs, false, false), LineEnd.free(goal));
    }

    /**
     * A second line alongside a planned one, spacing blocks apart centre to centre, on its right (side 1) or
     * left (-1). It is planned with the same Create-legal moves, kept at the spacing and the first line's
     * heights by cost, and never closer than spacing - 1; so where the first line turns, the inner line takes
     * its own legal curve rather than an impossibly tight copy. It starts and ends exactly beside the first line.
     */
    public Plan planParallel(Plan orig, int side, int spacing) {
        this.spacing = spacing;
        followDist = new Long2DoubleOpenHashMap();
        followY = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
        int r = spacing + 5;
        for (int i = 0; i < orig.moves().size(); i++) {
            Anchor a = orig.anchors().get(i), c = orig.anchors().get(i + 1);
            Move m = orig.moves().get(i);
            int[][] s = m.samples();
            for (int j = -1; j < s.length; j++) {
                double px = a.x() + (j < 0 ? 0 : s[j][0]), pz = a.z() + (j < 0 ? 0 : s[j][1]);
                int py = (int) Math.round(a.y() + (c.y() - a.y()) * (j + 1) / (double) s.length);
                for (int ox = -r; ox <= r; ox++) for (int oz = -r; oz <= r; oz++) {
                    double d = Math.hypot(ox, oz);
                    if (d > r) continue;
                    long k = net.minecraft.world.level.ChunkPos.asLong((int) px + ox, (int) pz + oz);
                    if (!followDist.containsKey(k) || d < followDist.get(k)) { followDist.put(k, d); followY.put(k, py); }
                }
            }
        }
        // start and end exactly beside the first line's ends; where the first line opens or closes with a curve, the
        // inside line can't (it would have to turn tighter than Create allows), so it starts or ends beside the next
        // track block along instead
        int n = orig.anchors().size() - 1;
        Plan best = null;
        for (int[] k : new int[][]{{0, 0}, {1, 0}, {0, 1}, {1, 1}, {2, 0}, {0, 2}, {2, 1}, {1, 2}, {2, 2}, {3, 3}}) {
            if (k[0] + k[1] >= n) continue;
            Anchor s0 = orig.anchors().get(k[0]), g0 = orig.anchors().get(n - k[1]);
            BlockPos start = beside(s0, side, spacing), goal = beside(g0, side, spacing);
            Plan p = plan(new LineEnd(start, 1 << s0.dir(), false, false), new LineEnd(goal, 1 << ((g0.dir() + 4) & 7), false, false));
            if (p.stats().failure == null) {
                p.stats().shiftedEnds = k[0] + k[1];
                return p;
            }
            if (best == null) best = p;
        }
        return best;
    }

    /** For the harness: after planParallel, why each move from the start of a parallel line is ruled out. */
    public String explainStart(BlockPos start, int dir) {
        StringBuilder sb = new StringBuilder();
        for (Move m : Moves.MOVES.get(dir)) {
            int x = start.getX(), z = start.getZ();
            double minD = 99, maxD = 0; int missing = 0;
            for (int[] smp : m.samples()) {
                long k = net.minecraft.world.level.ChunkPos.asLong(x + smp[0], z + smp[1]);
                if (!followDist.containsKey(k)) { missing++; continue; }
                double d = followDist.get(k);
                minD = Math.min(minD, d); maxD = Math.max(maxD, d);
            }
            sb.append(String.format("%n     %s to (%d,%d): distance to the first line %.1f..%.1f, %d samples off the band", m.kind(), m.dx(), m.dz(), minD, maxD, missing));
        }
        return sb.toString();
    }

    /** The point spacing blocks to one side of an anchor, square to its heading. */
    static BlockPos beside(Anchor a, int side, int spacing) {
        int[] p = Moves.DIR[Math.floorMod(a.dir() + 2 * side, 8)];
        int k = a.dir() % 2 == 0 ? spacing : (int) Math.round(spacing / Math.sqrt(2));
        return new BlockPos(a.x() + p[0] * k, a.y(), a.z() + p[1] * k);
    }

    /** A line between two ends; an end on existing track is joined exactly (see LineEnd). */
    public Plan plan(LineEnd from, LineEnd to) {
        BlockPos start = from.pos(), goal = to.pos();
        Stats st = new Stats();
        int sx = start.getX(), sz = start.getZ(), gx = goal.getX(), gz = goal.getZ();

        // ---- stage 0: corridor ----
        stage = "finding a corridor";
        long t0 = System.nanoTime();
        int cx0 = Math.floorDiv(Math.min(sx, gx) - MARGIN, CELL), cz0 = Math.floorDiv(Math.min(sz, gz) - MARGIN, CELL);
        int cw = Math.floorDiv(Math.max(sx, gx) + MARGIN, CELL) - cx0 + 1, ch = Math.floorDiv(Math.max(sz, gz) + MARGIN, CELL) - cz0 + 1;
        st.corridorCells = cw * ch;
        double[] avg = new double[cw * ch], wet = new double[cw * ch];
        for (int i = 0; i < cw; i++) for (int j = 0; j < ch; j++) {
            int x = (cx0 + i) * CELL + 8, z = (cz0 + j) * CELL + 8;
            avg[i * ch + j] = cheap.surface(x, z);
            wet[i * ch + j] = cheap.wet(x, z) ? 1 : 0;
        }
        double[] togo = new double[cw * ch];
        int[] prev = new int[cw * ch];
        Arrays.fill(togo, Double.POSITIVE_INFINITY);
        int gCell = (Math.floorDiv(gx, CELL) - cx0) * ch + Math.floorDiv(gz, CELL) - cz0;
        int sCell = (Math.floorDiv(sx, CELL) - cx0) * ch + Math.floorDiv(sz, CELL) - cz0;
        togo[gCell] = 0;
        PriorityQueue<double[]> q = new PriorityQueue<>((a, b) -> Double.compare(a[0], b[0]));
        q.add(new double[]{0, gCell});
        while (!q.isEmpty()) {
            double[] e = q.poll();
            int c = (int) e[1];
            if (e[0] > togo[c]) continue;
            int ci = c / ch, cj = c % ch;
            for (int[] d : Moves.DIR) {
                int ni = ci + d[0], nj = cj + d[1];
                if (ni < 0 || nj < 0 || ni >= cw || nj >= ch) continue;
                int n = ni * ch + nj;
                double len = CELL * Math.hypot(d[0], d[1]);
                double nd = togo[c] + len * w.track + Math.abs(avg[n] - avg[c]) * w.rough * 1.5 + wet[n] * len * w.water;
                if (nd < togo[n]) { togo[n] = nd; prev[n] = c; q.add(new double[]{nd, n}); }
            }
        }
        boolean[] band = new boolean[cw * ch];
        if (followDist != null) {
            // a parallel line keeps to the first line's surroundings
            for (long k : followDist.keySet()) {
                int ci = Math.floorDiv(net.minecraft.world.level.ChunkPos.getX(k), CELL) - cx0, cj = Math.floorDiv(net.minecraft.world.level.ChunkPos.getZ(k), CELL) - cz0;
                if (ci >= 0 && cj >= 0 && ci < cw && cj < ch) band[ci * ch + cj] = true;
            }
        } else
        for (int c = sCell; ; c = prev[c]) {
            int ci = c / ch, cj = c % ch;
            for (int i = -BAND; i <= BAND; i++) for (int j = -BAND; j <= BAND; j++) {
                int a = ci + i, b = cj + j;
                if (a >= 0 && b >= 0 && a < cw && b < ch) band[a * ch + b] = true;
            }
            if (c == gCell) break;
        }
        st.corridorMs = (System.nanoTime() - t0) / 1_000_000;

        // cells are chunks: bring the corridor's chunks to the NOISE stage for exact terrain heights
        it.unimi.dsi.fastutil.longs.LongArrayList bandChunks = new it.unimi.dsi.fastutil.longs.LongArrayList();
        for (int i = 0; i < cw; i++) for (int j = 0; j < ch; j++)
            if (band[i * ch + j]) bandChunks.add(net.minecraft.world.level.ChunkPos.asLong(cx0 + i, cz0 + j));
        st.prefetchChunks = bandChunks.size();
        stage = "loading terrain";
        st.prefetchMs = terrain.prefetch(bandChunks);
        int maxLen = com.simibubi.create.infrastructure.config.AllConfigs.server().trains.maxTrackPlacementLength.get();
        st.maxPlacement = maxLen;

        // ---- stages 1 and 2, repeated: a line that has to float high over a valley marks that valley
        // expensive and the route is searched again, so it can go round when going round is cheaper ----
        final int fcx0 = cx0, fcz0 = cz0, fch = ch, fcw = cw;
        java.util.function.ToDoubleBiFunction<Integer, Integer> h = (x, z) -> {
            double dx = Math.abs(x - gx), dz = Math.abs(z - gz);
            double octile = (Math.max(dx, dz) + (Math.sqrt(2) - 1) * Math.min(dx, dz)) * w.track;
            int ci = Math.floorDiv(x, CELL) - fcx0, cj = Math.floorDiv(z, CELL) - fcz0;
            double coarse = ci >= 0 && cj >= 0 && ci < fcw && cj < fch ? togo[ci * fch + cj] * 0.9 : 0;
            return Math.max(octile, coarse);
        };
        valley.clear();
        stage = "choosing a route";
        Plan bestPlan = null;
        double bestTotal = Double.POSITIVE_INFINITY;
        for (int pass = 0; pass < (followDist != null ? 1 : w.valleyPasses); pass++) {
            Plan p = attempt(from, to, cx0, cz0, cw, ch, band, h, maxLen, st);
            if (p == null) break;
            st.passes = pass + 1;
            // compare passes on the same terms: the line's own cost plus its height profile, no valley marks
            double total = p.cost();
            for (int i = 0; i < p.moves().size(); i++) total += routeCost(p.anchors().get(i).x(), p.anchors().get(i).z(), p.moves().get(i), false);
            int high = highFloat(p, true);
            if (pass == 0) st.highFloatFirst = high;
            if (total < bestTotal) { bestTotal = total; bestPlan = p; st.highFloat = high; st.chosenPass = pass + 1; }
            if (high == 0) break;
        }
        st.realColumns = terrain.realColumns;
        st.noiseColumns = terrain.noiseColumns;
        st.estimatedColumns = terrain.estimatedColumns + (cheap != terrain ? cheap.estimatedColumns : 0);
        if (bestPlan == null) {
            if (st.failure == null) st.failure = "no route found";
            return new Plan(List.of(), List.of(), goal, Double.POSITIVE_INFINITY, st);
        }
        return bestPlan;
    }

    /** Columns where the line floats more than comfortLift above dry ground; mark = also mark them for the next pass. */
    private int highFloat(Plan p, boolean mark) {
        int count = 0;
        for (int i = 0; i < p.moves().size(); i++) {
            Anchor a = p.anchors().get(i), b = p.anchors().get(i + 1);
            int[][] s = p.moves().get(i).samples();
            for (int j = 0; j < s.length; j++) {
                int x = a.x() + s[j][0], z = a.z() + s[j][1];
                if (terrain.wet(x, z)) continue;
                double ty = a.y() + (b.y() - a.y()) * (j + 1) / (double) s.length;
                if (ty - 1 - terrain.ground(x, z) <= w.comfortLift) continue;
                count++;
                if (mark)
                    for (int ox = -3; ox <= 3; ox++) for (int oz = -3; oz <= 3; oz++)
                        valley.put(net.minecraft.world.level.ChunkPos.asLong(x + ox, z + oz), w.valley);
            }
        }
        return count;
    }

    /** One pass of stage 1 (route, avoiding marked valleys) and stage 2 (heights). Null when nothing fits. */
    private Plan attempt(LineEnd first, LineEnd last, int cx0, int cz0, int cw, int ch, boolean[] band,
                         java.util.function.ToDoubleBiFunction<Integer, Integer> h, int maxLen, Stats st) {
        BlockPos start = first.pos(), goal = last.pos();
        int startDirs = first.dirs();
        int sx = start.getX(), sz = start.getZ(), gx = goal.getX(), gz = goal.getZ();
        // joining existing track at the goal: the line has to end exactly on it, arriving along its axis
        boolean exact = last.dirs() != -1;
        int arrive = last.arrivalDirs();
        double bestFinish = Double.POSITIVE_INFINITY;
        List<Move> finish = null;
        int sinceFinish = 0;
        long t1 = System.nanoTime();
        Long2DoubleOpenHashMap best = new Long2DoubleOpenHashMap();
        best.defaultReturnValue(Double.POSITIVE_INFINITY);
        Long2ObjectOpenHashMap<long[]> came = new Long2ObjectOpenHashMap<>();
        PriorityQueue<double[]> open = new PriorityQueue<>((a, b) -> Double.compare(a[0], b[0]));
        for (int d = 0; d < 8; d++) {
            if ((startDirs & (1 << d)) == 0) continue;
            best.put(key(sx, sz, d, sx, sz), 0);
            open.add(new double[]{h.applyAsDouble(sx, sz), 0, sx, sz, d});
        }
        double[] goalNode = null;
        int expanded = 0;
        while (!open.isEmpty()) {
            double[] e = open.poll();
            int x = (int) e[2], z = (int) e[3], d = (int) e[4];
            long k = key(x, z, d, sx, sz);
            if (e[1] > best.get(k)) continue;
            expanded++;
            boolean atStart = x == sx && z == sz && e[1] == 0;
            boolean mustTurn = atStart && first.turnOnly();
            if (exact) {
                if (e[0] >= bestFinish || (finish != null && ++sinceFinish > 50_000)) break;   // nothing (much) cheaper follows
                if (Math.max(Math.abs(x - gx), Math.abs(z - gz)) <= FINISH_RANGE) {
                    List<Move> f = finish(x, z, d, gx, gz, arrive, mustTurn, last.turnOnly(), maxLen);
                    if (f != null) {
                        double c = e[1];
                        int fx = x, fz = z;
                        for (Move m : f) { c += routeCost(fx, fz, m, true); fx += m.dx(); fz += m.dz(); }
                        if (c < bestFinish) { bestFinish = c; goalNode = e; finish = f; }
                    }
                }
            } else if (Math.abs(x - gx) <= 4 && Math.abs(z - gz) <= 4) { goalNode = e; break; }
            if (expanded > 2_000_000) break;
            List<Move> moves = movesFrom(d);
            for (int mi = 0; mi < moves.size(); mi++) {
                Move m = moves.get(mi);
                if (mustTurn && m.kind() == Moves.Kind.STRAIGHT) continue;   // branching off existing track
                if (m.dx() * m.dx() + m.dz() * m.dz() > (maxLen - 1) * (maxLen - 1)) continue; // Create's placement length limit
                int nx = x + m.dx(), nz = z + m.dz();
                int ci = Math.floorDiv(nx, CELL) - cx0, cj = Math.floorDiv(nz, CELL) - cz0;
                if (ci < 0 || cj < 0 || ci >= cw || cj >= ch || !band[ci * ch + cj]) { st.offBand++; continue; }
                double ng = e[1] + routeCost(x, z, m, true);
                if (ng == Double.POSITIVE_INFINITY) { st.impossible++; continue; }
                long nk = key(nx, nz, m.endDir(), sx, sz);
                if (ng < best.get(nk)) {
                    best.put(nk, ng);
                    came.put(nk, new long[]{k, x, z, d, mi});
                    open.add(new double[]{ng + h.applyAsDouble(nx, nz) * 1.2, ng, nx, nz, m.endDir()});
                }
            }
        }
        st.nodesExpanded += expanded;
        st.routeMs += (System.nanoTime() - t1) / 1_000_000;
        if (goalNode == null) {
            st.failure = "no route found (" + expanded + " nodes; " + st.offBand + " moves outside the corridor, " + st.impossible + " impossible)";
            return null;
        }
        List<int[]> xz = new ArrayList<>();
        List<Move> moves = new ArrayList<>();
        long k = key((int) goalNode[2], (int) goalNode[3], (int) goalNode[4], sx, sz);
        xz.add(new int[]{(int) goalNode[2], (int) goalNode[3], (int) goalNode[4]});
        while (came.containsKey(k)) {
            long[] c = came.get(k);
            xz.add(new int[]{(int) c[1], (int) c[2], (int) c[3]});
            moves.add(movesFrom((int) c[3]).get((int) c[4]));
            k = c[0];
        }
        Collections.reverse(xz);
        Collections.reverse(moves);
        if (finish != null) {
            int[] tail = xz.get(xz.size() - 1);
            int fx = tail[0], fz = tail[1];
            for (Move m : finish) { fx += m.dx(); fz += m.dz(); moves.add(m); xz.add(new int[]{fx, fz, m.endDir()}); }
        }

        // stage 2: height profile
        long t2 = System.nanoTime();
        int n = xz.size();
        int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
        for (int[] a : xz) { int s = terrain.surface(a[0], a[1]); lo = Math.min(lo, s); hi = Math.max(hi, s); }
        lo = Math.max(level.getMinBuildHeight() + 2, Math.min(lo, Math.min(start.getY(), goal.getY())) - 32);
        hi = Math.min(level.getMaxBuildHeight() - 8, Math.max(hi, Math.max(start.getY(), goal.getY())) + 32);
        int H = hi - lo + 1;
        double[][] dp = new double[n][H];
        int[][] from = new int[n][H];
        for (double[] r : dp) Arrays.fill(r, Double.POSITIVE_INFINITY);
        dp[0][start.getY() - lo] = 0;
        for (int i = 0; i < n - 1; i++) {
            Move m = moves.get(i);
            int[] a = xz.get(i);
            for (int y = 0; y < H; y++) {
                if (dp[i][y] == Double.POSITIVE_INFINITY) continue;
                for (int dy = -m.maxDy(); dy <= m.maxDy(); dy++) {
                    int ny = y + dy;
                    if (ny < 0 || ny >= H) continue;
                    if (m.dx() * m.dx() + m.dz() * m.dz() + dy * dy > (maxLen - 1) * (maxLen - 1)) continue;
                    double c = dp[i][y] + profileCost(a[0], a[1], y + lo, dy, m);
                    if (c < dp[i + 1][ny]) { dp[i + 1][ny] = c; from[i + 1][ny] = y; }
                }
            }
        }
        int by = -1;
        double bc = Double.POSITIVE_INFINITY;
        for (int y = 0; y < H; y++) {
            if (exact && y + lo != goal.getY()) continue;   // the existing track's own height
            double c = dp[n - 1][y] + Math.abs(y + lo - goal.getY()) * w.goalHeight;
            if (c < bc) { bc = c; by = y; }
        }
        st.profileMs += (System.nanoTime() - t2) / 1_000_000;
        if (by < 0) {
            st.failure = "no height profile fits this route";
            return null;
        }
        int[] ys = new int[n];
        ys[n - 1] = by;
        for (int i = n - 1; i > 0; i--) ys[i - 1] = from[i][ys[i]];
        List<Anchor> anchors = new ArrayList<>();
        for (int i = 0; i < n; i++) anchors.add(new Anchor(xz.get(i)[0], ys[i] + lo, xz.get(i)[1], xz.get(i)[2]));
        return new Plan(anchors, moves, goal, bc, st);
    }

    /** The moves the route search tries from heading d: the standard set, plus short straights for a parallel line. */
    List<Move> movesFrom(int d) {
        if (followDist == null) return Moves.MOVES.get(d);
        List<Move> all = new ArrayList<>(Moves.MOVES.get(d));
        all.addAll(Moves.SHORT.get(d));
        return all;
    }

    /** How near the goal the search starts trying to finish exactly on it. */
    static final int FINISH_RANGE = 64;

    /**
     * Moves from (x, z) on heading d that end exactly at the goal, arriving on one of the allowed headings:
     * a straight onto it, or a straight, one turn and a straight. Null when none fits. mustTurn: the first
     * move has to be a turn (branching off existing track at the start); turnLast: the last move has to be one.
     */
    static List<Move> finish(int x, int z, int d, int gx, int gz, int arrive, boolean mustTurn, boolean turnLast, int maxLen) {
        List<Move> best = null;
        double bestLen = Double.POSITIVE_INFINITY;
        int[] a = Moves.DIR[d];
        for (int hd = 0; hd < 8; hd++) {
            if ((arrive & (1 << hd)) == 0) continue;
            int[] b = Moves.DIR[hd];
            if (hd == d && !mustTurn && !turnLast) {
                int k = steps(gx - x, gz - z, a);
                if (k > 0) {
                    List<Move> f = new ArrayList<>();
                    straights(f, d, k);
                    double len = f.stream().mapToDouble(Move::length).sum();
                    if (len < bestLen) { bestLen = len; best = f; }
                }
            }
            for (Move m : Moves.MOVES.get(d)) {
                if (m.kind() == Moves.Kind.STRAIGHT || m.endDir() != hd) continue;
                int rx = gx - x - m.dx(), rz = gz - z - m.dz();
                int det = a[0] * b[1] - a[1] * b[0];
                if (det == 0) continue;
                int n1 = rx * b[1] - rz * b[0], n2 = a[0] * rz - a[1] * rx;
                if (n1 % det != 0 || n2 % det != 0) continue;
                int k1 = n1 / det, k2 = n2 / det;
                if (k1 < 0 || k2 < 0 || (mustTurn && k1 > 0) || (turnLast && k2 > 0)) continue;
                List<Move> f = new ArrayList<>();
                straights(f, d, k1);
                f.add(m);
                straights(f, hd, k2);
                double len = f.stream().mapToDouble(Move::length).sum();
                if (len < bestLen) { bestLen = len; best = f; }
            }
        }
        return best;
    }

    /** k when (rx, rz) is exactly k >= 0 steps of u, else -1. */
    static int steps(int rx, int rz, int[] u) {
        int k = u[0] != 0 ? rx / u[0] : rz / u[1];
        return k >= 0 && rx == u[0] * k && rz == u[1] * k ? k : -1;
    }

    /** k steps on heading d as straights of at most 32 steps (Create's placement length limit stays well clear). */
    static void straights(List<Move> out, int d, int k) {
        while (k > 0) {
            int n = k > 32 ? (k > 40 ? 32 : k / 2) : k;
            out.add(Moves.straight(d, n));
            k -= n;
        }
    }

    private static long key(int x, int z, int d, int ox, int oz) {
        return ((long) (x - ox + (1 << 23)) << 27) | ((long) (z - oz + (1 << 23)) << 3) | d;
    }

    /** Stage 1 cost: length, curves, every block of ground the line would climb or drop, water crossed. */
    private double routeCost(int x, int z, Move m, boolean withValleys) {
        double c = m.length() * w.track + (m.kind() != Moves.Kind.STRAIGHT ? w.turn : 0)
                + (m.kind() == Moves.Kind.STRAIGHT && Math.max(Math.abs(m.dx()), Math.abs(m.dz())) < 4 ? w.shortPiece : 0);
        int prev = terrain.surface(x, z);
        double step = m.length() / m.samples().length;
        for (int[] s : m.samples()) {
            int sx = x + s[0], sz = z + s[1];
            int g = terrain.surface(sx, sz);
            c += Math.abs(g - prev) * w.rough;
            if (terrain.wet(sx, sz)) c += step * w.water;
            if (withValleys && !valley.isEmpty()) c += step * valley.get(net.minecraft.world.level.ChunkPos.asLong(sx, sz));
            if (followDist != null) {
                long k = net.minecraft.world.level.ChunkPos.asLong(sx, sz);
                if (!followDist.containsKey(k)) return Double.POSITIVE_INFINITY;
                double d = followDist.get(k);
                if (d < spacing - 1) return Double.POSITIVE_INFINITY;   // onto the first line's gauge
                c += step * Math.abs(d - spacing) * w.follow;
            }
            prev = g;
        }
        return c;
    }

    /** Stage 2 cost of a move from height y0 climbing dy: how far the track floats, how much ground is dug away. */
    double profileCost(int x, int z, int y0, int dy, Move m) {
        double c = Math.abs(dy) * w.climb;
        int n = m.samples().length;
        double step = m.length() / n;
        for (int i = 0; i < n; i++) {
            int sx = x + m.samples()[i][0], sz = z + m.samples()[i][1];
            double ty = y0 + dy * (i + 1) / (double) n;
            int g = terrain.ground(sx, sz);
            // Create's real curve can pass a block to either side of these samples, so a shore counts as water
            int water = Integer.MIN_VALUE;
            for (int ox = -1; ox <= 1; ox++) for (int oz = -1; oz <= 1; oz++) water = Math.max(water, terrain.water(sx + ox, sz + oz));
            // the rails rest on block ty - 1 when the track lies on the ground
            double above = ty - 1 - g;
            if (water != Integer.MIN_VALUE) {
                // over water the track must clear the surface; it then floats, nothing is built under it
                // a sloped piece gets one more block: where two slopes meet Create tilts the joint and the rails dip
                if (ty < water + (dy != 0 ? 2 : 1)) return Double.POSITIVE_INFINITY;
                c += step * (w.overWater + (ty - water - 1) * w.lift);
            } else if (above > 0) {
                c += step * (above * w.lift + Math.max(0, above - w.comfortLift) * w.liftSteep);
            } else if (above < 0) {
                double depth = -above;
                c += step * (depth <= w.clearance ? depth * w.cut : w.tunnel + w.clearance * w.cut);
            }
            if (followY != null) {
                long k = net.minecraft.world.level.ChunkPos.asLong(sx, sz);
                if (followY.containsKey(k)) c += step * Math.abs(ty - followY.get(k)) * w.followHeight;
            }
        }
        return c;
    }
}
