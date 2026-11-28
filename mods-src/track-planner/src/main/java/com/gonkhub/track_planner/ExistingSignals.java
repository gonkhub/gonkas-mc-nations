package com.gonkhub.track_planner;

import com.simibubi.create.Create;
import com.simibubi.create.content.trains.graph.EdgePointType;
import com.simibubi.create.content.trains.graph.TrackEdge;
import com.simibubi.create.content.trains.signal.SignalBoundary;
import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.content.trains.graph.TrackNode;
import com.simibubi.create.content.trains.graph.TrackNodeLocation;
import com.simibubi.create.content.trains.track.ITrackBlock;
import com.simibubi.create.content.trains.track.TrackBlock;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.UUID;

/**
 * Signals for track that is already there, built by hand or by anyone: the route between two points is found in
 * Create's own track graph (the track nodes nearest each point), walked from the first to the second, and a
 * signal stack is planned about every SPACING blocks on its level straight stretches, on the right of trains
 * running first to second point (the same stacks as Signals plans with a new line). The result is a blueprint
 * with signals and no track, built like any other. Server thread only (it reads the track graph).
 */
public final class ExistingSignals {
    /** How far a clicked point may be from the track's nearest graph node. */
    static final double SNAP = 48;

    /** already: signals this stretch has for trains running this way, so none were planned there. */
    public record Result(List<Signals.Spot> spots, double length, String failure, int already) {
        Result(List<Signals.Spot> spots, double length, String failure) { this(spots, length, failure, 0); }
    }

    public static Result plan(ServerLevel level, BlockPos from, BlockPos to) {
        TrackGraph graph = null;
        TrackNode a = null, b = null;
        double da = SNAP, db = SNAP;
        // both ends on the same network, each the node nearest its point
        for (TrackGraph g : Create.RAILWAYS.trackNetworks.values()) {
            TrackNode ga = null, gb = null;
            double ga2 = SNAP, gb2 = SNAP;
            for (TrackNodeLocation loc : g.getNodes()) {
                if (loc.getDimension() != level.dimension()) continue;
                Vec3 v = loc.getLocation();
                double d1 = horizontal(v, from), d2 = horizontal(v, to);
                if (d1 < ga2) { ga2 = d1; ga = g.locateNode(loc); }
                if (d2 < gb2) { gb2 = d2; gb = g.locateNode(loc); }
            }
            if (ga != null && gb != null && ga != gb && ga2 + gb2 < da + db) { graph = g; a = ga; b = gb; da = ga2; db = gb2; }
        }
        if (graph == null) return new Result(List.of(), 0, "no Create track within " + (int) SNAP + " blocks of both points, on one network");

        // the shortest way along the track from a to b
        Map<TrackNode, Double> dist = new HashMap<>();
        Map<TrackNode, TrackNode> prev = new HashMap<>();
        Map<TrackNode, TrackEdge> via = new HashMap<>();
        PriorityQueue<Object[]> q = new PriorityQueue<>((x, y) -> Double.compare((Double) x[0], (Double) y[0]));
        dist.put(a, 0.0);
        q.add(new Object[]{0.0, a});
        while (!q.isEmpty()) {
            Object[] e = q.poll();
            TrackNode n = (TrackNode) e[1];
            double d = (Double) e[0];
            if (d > dist.get(n)) continue;
            if (n == b) break;
            for (Map.Entry<TrackNode, TrackEdge> en : graph.getConnectionsFrom(n).entrySet()) {
                double nd = d + en.getValue().getLength();
                if (nd < dist.getOrDefault(en.getKey(), Double.MAX_VALUE)) {
                    dist.put(en.getKey(), nd);
                    prev.put(en.getKey(), n);
                    via.put(en.getKey(), en.getValue());
                    q.add(new Object[]{nd, en.getKey()});
                }
            }
        }
        if (!dist.containsKey(b)) return new Result(List.of(), 0, "the two points aren't connected by track");
        List<TrackNode> path = new ArrayList<>();
        for (TrackNode n = b; n != null; n = prev.get(n)) path.add(n);
        Collections.reverse(path);

        // every level-straight track block along the way, with how far along it is
        List<Signals.Candidate> cs = new ArrayList<>();
        double along = 0;
        for (int i = 0; i + 1 < path.size(); i++) {
            TrackNode n1 = path.get(i), n2 = path.get(i + 1);
            TrackEdge edge = via.get(n2);
            double len = edge.getLength();
            Vec3 p1 = n1.getLocation().getLocation(), p2 = n2.getLocation().getLocation();
            int dir = edge.isTurn() || Math.abs(p1.y - p2.y) > 0.01 ? -1 : heading(p2.subtract(p1));
            if (dir >= 0) {
                int[] u = Moves.DIR[dir];
                double step = Math.hypot(u[0], u[1]);
                for (double t = 0; t <= len + 1e-6; t += step) {
                    Vec3 at = p1.add(p2.subtract(p1).normalize().scale(t));
                    BlockPos pos = BlockPos.containing(at.x, at.y + 0.05, at.z);
                    if (!straightTrack(level.getBlockState(pos), dir)) continue;
                    // near a node, where track may branch or curve: second choice
                    boolean nearNode = t < 4 || len - t < 4;
                    cs.add(new Signals.Candidate(pos, along + t, dir, -1, nearNode));
                }
            }
            along += len;
        }
        List<Double> already = new ArrayList<>();
        List<Double> beside = neighbours(level, cs, already);
        List<Signals.Spot> spots = Signals.choose(cs, along, 1, false, base -> clearOfTrack(level, base), beside, already);
        return new Result(spots, along, null, already.size());
    }

    /**
     * Where signals already stand beside this stretch on a neighbouring track (6 to 16 blocks from it: the other
     * line of a double track, not this line's own), as distances along this stretch: the new signals line up with
     * them. Read from Create's track graphs, which list every signal.
     */
    static List<Double> neighbours(ServerLevel level, List<Signals.Candidate> cs, List<Double> already) {
        List<Double> out = new ArrayList<>();
        if (cs.isEmpty()) return out;
        List<BlockPos> signals = new ArrayList<>();
        for (TrackGraph g : Create.RAILWAYS.trackNetworks.values())
            for (SignalBoundary sb : g.getPoints(EdgePointType.SIGNAL))
                for (Map<BlockPos, Boolean> side : List.of(sb.blockEntities.getFirst(), sb.blockEntities.getSecond()))
                    for (BlockPos p : side.keySet())
                        if (level.isLoaded(p) && level.getBlockState(p).is(com.simibubi.create.AllBlocks.TRACK_SIGNAL.get())) signals.add(p);
        // and signals planned but not up yet
        for (Blueprint b : Blueprints.get(level.getServer()).all())
            for (int i = 0; i < b.signals().size(); i++) if (!b.signalsBuilt().get(i)) signals.add(b.signals().get(i).base());
        for (BlockPos p : signals) {
                        Signals.Candidate near = null;
                        double nd = Double.MAX_VALUE;
                        for (Signals.Candidate c : cs) {
                            double d = Math.hypot(c.pos().getX() - p.getX(), c.pos().getZ() - p.getZ());
                            if (d < nd) { nd = d; near = c; }
                        }
                        if (Math.abs(near.pos().getY() - p.getY()) > 4) continue;
                        if (nd < 6) {
                            // this track's own signal for trains running this way (it stands on their right): don't signal
                            // that spot again; one on the left is for trains coming the other way
                            int[] u = Moves.DIR[near.dir()];
                            double dx = p.getX() - near.pos().getX(), dz = p.getZ() - near.pos().getZ();
                            if (u[0] * dz - u[1] * dx > 0) already.add(near.along());
                        }
                        else if (nd <= 16) out.add(near.along());
                    }
        Collections.sort(out);
        Collections.sort(already);
        return out;
    }

    /** A blueprint of just these signals, owned by owner. */
    public static Blueprint blueprint(int id, String owner, UUID ownerId, BlockPos from, BlockPos to, Result r) {
        return new Blueprint(id, owner, ownerId, from, to, List.of(), List.of(), r.length(), 0, new BitSet(), new ArrayList<>(r.spots()), new BitSet());
    }

    static double horizontal(Vec3 v, BlockPos p) {
        return Math.hypot(v.x - (p.getX() + 0.5), v.z - (p.getZ() + 0.5)) + Math.abs(v.y - p.getY()) * 0.5;
    }

    /** The Moves.DIR heading of a horizontal direction, -1 if it is none of the eight. */
    static int heading(Vec3 d) {
        double l = Math.hypot(d.x, d.z);
        if (l < 1e-6) return -1;
        int sx = (int) Math.round(d.x / l * 1.0001), sz = (int) Math.round(d.z / l * 1.0001);
        // diagonals come out as about 0.707 each: round them to 1
        if (Math.abs(Math.abs(d.x) - Math.abs(d.z)) < 0.01 * l) { sx = (int) Math.signum(d.x); sz = (int) Math.signum(d.z); }
        for (int i = 0; i < 8; i++) if (Moves.DIR[i][0] == sx && Moves.DIR[i][1] == sz) return i;
        return -1;
    }

    /** A straight track block whose axis runs along heading dir. */
    static boolean straightTrack(BlockState st, int dir) {
        return st.getBlock() instanceof TrackBlock && (LineEnd.axis(st) & (1 << dir)) != 0;
    }

    /** No track within a block of the stack's column (another line, a siding, a curve passing close). */
    static boolean clearOfTrack(ServerLevel level, BlockPos base) {
        for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++) for (int dy = -1; dy <= Signals.GIRDERS + 1; dy++)
            if (level.getBlockState(base.offset(dx, dy, dz)).getBlock() instanceof ITrackBlock) return false;
        return true;
    }

    private ExistingSignals() {}
}
