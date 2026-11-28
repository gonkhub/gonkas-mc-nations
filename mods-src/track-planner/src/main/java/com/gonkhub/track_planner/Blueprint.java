package com.gonkhub.track_planner;

import com.gonkhub.track_planner.Moves.Move;
import com.gonkhub.track_planner.Planner.Anchor;
import com.gonkhub.track_planner.Planner.Plan;
import com.simibubi.create.content.trains.track.BezierConnection;
import com.simibubi.create.content.trains.track.TrackMaterial;
import net.createmod.catnip.data.Couple;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.UUID;
import java.util.List;

/**
 * A planned line that has not been (fully) built: the plan itself, who planned it, which of its pieces
 * (one per move) are already built, and what a client needs to draw the rest as ghost track. Pieces are
 * what Create would lay: a level straight as a run of track blocks, every curve or slope as the Bezier
 * curve Create's own placement makes between the same two track blocks.
 *
 * @param ownerId who planned it (null when planned from the console); only they or an op may build or remove it
 * @param built   which moves are built; mutable, changed only on the server thread through Blueprints
 * @param signals the signals planned along it (see Signals); mutable list, set when the line is saved
 * @param signalsBuilt which of them are up
 */
public record Blueprint(int id, String owner, UUID ownerId, BlockPos start, BlockPos goal, List<Anchor> anchors, List<Move> moves,
                        double length, int trackItems, BitSet built, List<Signals.Spot> signals, BitSet signalsBuilt) {

    public boolean isBuilt(int move) { return built.get(move); }

    /** A signal can go up once the track it stands by is down (always, for signals along existing track). */
    public boolean trackReadyFor(Signals.Spot s) { return s.piece() < 0 || built.get(s.piece()); }

    public boolean tracksDone() { return built.cardinality() >= moves.size(); }

    /** Every piece and every signal is up. */
    public boolean complete() { return tracksDone() && signalsBuilt.cardinality() >= signals.size(); }

    /** The owner, or anyone allowed to run op commands. */
    public boolean mayManage(net.minecraft.server.level.ServerPlayer p) {
        return p.hasPermissions(2) || ownerId != null && ownerId.equals(p.getUUID());
    }

    public Plan plan() {
        return new Plan(anchors, moves, goal, 0, new Planner.Stats());
    }

    public static Blueprint of(int id, String owner, UUID ownerId, Plan plan, BlockPos start) {
        double length = plan.moves().stream().mapToDouble(Move::length).sum();
        int items = 0;
        for (CompoundTag piece : pieces(plan.anchors(), plan.moves())) {
            if (piece.getString("type").equals("curve"))
                items += new BezierConnection(piece.getCompound("curve"), BlockPos.ZERO).getTrackItemCost() + 1;
            else {
                int[] a = piece.getIntArray("from"), b = piece.getIntArray("to");
                items += Math.max(Math.abs(b[0] - a[0]), Math.abs(b[2] - a[2]));
            }
        }
        return new Blueprint(id, owner, ownerId, start, plan.goal(), plan.anchors(), plan.moves(), length, items, new BitSet(),
                new ArrayList<>(), new BitSet());   // signals only when asked for (see PlanJobs)
    }

    /** One piece per move: a level straight as a run of track blocks, anything else as the curve Create would lay. */
    public static List<CompoundTag> pieces(List<Anchor> anchors, List<Move> moves) {
        List<CompoundTag> out = new ArrayList<>();
        for (int i = 0; i < moves.size(); i++) {
            Anchor a = anchors.get(i), b = anchors.get(i + 1);
            CompoundTag piece = new CompoundTag();
            if (isLevelStraight(moves.get(i), a, b)) {
                piece.putString("type", "straight");
                piece.putIntArray("from", new int[]{a.x(), a.y(), a.z()});
                piece.putIntArray("to", new int[]{b.x(), b.y(), b.z()});
            } else {
                piece.putString("type", "curve");
                piece.put("curve", curve(a, b).write(BlockPos.ZERO));
            }
            out.add(piece);
        }
        return out;
    }

    static boolean isLevelStraight(Move m, Anchor a, Anchor b) { return m.kind() == Moves.Kind.STRAIGHT && a.y() == b.y(); }

    /** The curve TrackPlacement.tryConnect makes between two flat track blocks, before any slope tilting. */
    static BezierConnection curve(Anchor a, Anchor b) {
        int[] da = Moves.DIR[a.dir()], db = Moves.DIR[b.dir()];
        Vec3 axisA = new Vec3(da[0], 0, da[1]), axisB = new Vec3(-db[0], 0, -db[1]);  // both point into the curve
        Vec3 endA = Vec3.atBottomCenterOf(a.pos()).add(axisA.scale(.5)), endB = Vec3.atBottomCenterOf(b.pos()).add(axisB.scale(.5));
        Vec3 up = new Vec3(0, 1, 0);
        return new BezierConnection(Couple.create(a.pos(), b.pos()), Couple.create(endA, endB),
                Couple.create(axisA.normalize(), axisB.normalize()), Couple.create(up, up), true, false, TrackMaterial.ANDESITE);
    }

    // ---- storage ----

    public CompoundTag save() {
        CompoundTag t = new CompoundTag();
        t.putInt("id", id);
        t.putString("owner", owner);
        if (ownerId != null) t.putUUID("ownerId", ownerId);
        t.putLongArray("built", built.toLongArray());
        t.putIntArray("start", new int[]{start.getX(), start.getY(), start.getZ()});
        t.putIntArray("goal", new int[]{goal.getX(), goal.getY(), goal.getZ()});
        ListTag an = new ListTag();
        for (Anchor a : anchors) an.add(new IntArrayTag(new int[]{a.x(), a.y(), a.z(), a.dir()}));
        t.put("anchors", an);
        ListTag mv = new ListTag();
        // a move from the standard set by its index; a straight of any other length (joining track, double track) by its length
        for (Move m : moves) {
            int idx = Moves.MOVES.get(m.dir()).indexOf(m);
            mv.add(new IntArrayTag(idx >= 0 ? new int[]{m.dir(), idx} : new int[]{m.dir(), -1, Math.max(Math.abs(m.dx()), Math.abs(m.dz()))}));
        }
        t.put("moves", mv);
        t.putDouble("length", length);
        t.putInt("trackItems", trackItems);
        ListTag sg = new ListTag();
        for (Signals.Spot s : signals) sg.add(new IntArrayTag(s.save()));
        t.put("signals", sg);
        t.putLongArray("signalsBuilt", signalsBuilt.toLongArray());
        return t;
    }

    public static Blueprint load(CompoundTag t) {
        List<Anchor> anchors = new ArrayList<>();
        for (Tag e : t.getList("anchors", Tag.TAG_INT_ARRAY)) {
            int[] v = ((IntArrayTag) e).getAsIntArray();
            anchors.add(new Anchor(v[0], v[1], v[2], v[3]));
        }
        List<Move> moves = new ArrayList<>();
        for (Tag e : t.getList("moves", Tag.TAG_INT_ARRAY)) {
            int[] v = ((IntArrayTag) e).getAsIntArray();
            moves.add(v[1] >= 0 ? Moves.MOVES.get(v[0]).get(v[1]) : Moves.straight(v[0], v[2]));
        }
        int[] s = t.getIntArray("start"), g = t.getIntArray("goal");
        List<Signals.Spot> signals = new ArrayList<>();
        for (Tag e : t.getList("signals", Tag.TAG_INT_ARRAY)) signals.add(Signals.Spot.load(((IntArrayTag) e).getAsIntArray()));
        return new Blueprint(t.getInt("id"), t.getString("owner"), t.hasUUID("ownerId") ? t.getUUID("ownerId") : null,
                new BlockPos(s[0], s[1], s[2]), new BlockPos(g[0], g[1], g[2]),
                anchors, moves, t.getDouble("length"), t.getInt("trackItems"), BitSet.valueOf(t.getLongArray("built")),
                signals, BitSet.valueOf(t.getLongArray("signalsBuilt")));
    }

    /** What a client gets: enough to draw and label it, not the plan. */
    public CompoundTag forClient() {
        CompoundTag t = new CompoundTag();
        t.putInt("id", id);
        t.putString("owner", owner);
        t.putDouble("length", length);
        t.putInt("trackItems", trackItems);
        ListTag ps = new ListTag();
        List<CompoundTag> pieces = pieces(anchors, moves);
        for (int i = 0; i < pieces.size(); i++) pieces.get(i).putBoolean("built", built.get(i));
        ps.addAll(pieces);
        t.put("pieces", ps);
        // signals still to put up: where the stack stands and how tall it is
        ListTag sg = new ListTag();
        for (int i = 0; i < signals.size(); i++) {
            if (signalsBuilt.get(i)) continue;
            Signals.Spot s = signals.get(i);
            sg.add(new IntArrayTag(new int[]{s.base().getX(), s.base().getY(), s.base().getZ(), Signals.semaphoreBlock() == null ? 1 : s.height(), s.travel()}));
        }
        t.put("signals", sg);
        return t;
    }
}
