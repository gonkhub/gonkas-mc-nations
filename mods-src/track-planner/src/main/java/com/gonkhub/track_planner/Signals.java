package com.gonkhub.track_planner;

import com.gonkhub.track_planner.Moves.Move;
import com.gonkhub.track_planner.Planner.Anchor;
import com.gonkhub.track_planner.Planner.Plan;
import com.simibubi.create.AllBlocks;
import com.simibubi.create.AllDataComponents;
import com.simibubi.create.content.trains.track.ITrackBlock;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Automatic signals along a planned line, about every SPACING blocks of track. Each one is a stack beside the
 * track, OFFSET blocks to one side: a Create train signal at track height, aimed at the track; GIRDERS metal
 * girders on top of it; and a Steam 'n' Rails semaphore on top of those, showing that signal's state.
 *
 * The semaphore finds its signal by looking straight down through up to 16 blocks of semaphore pole (metal
 * girders, encased girders or fences) and stops at the first block that isn't one; any count from 0 to 15
 * works. Three puts the arm four blocks above the rails, above a three-block-tall carriage, in the driver's view.
 *
 * A single line's signals stand on its right and govern trains running start to goal. Double track is
 * right-hand running, one way per line: the right-hand line (seen from start to goal) carries trains from start
 * to goal, the other one trains coming back. Each line's signals stand on its far side, the driver's right on
 * both, level with each other, neck and neck, outside the pair.
 *
 * The signal is placed through Create's own signal item, exactly as a player does it (select the track point
 * and direction, then place the block), so Create links it into the track graph itself. Without Steam 'n' Rails
 * a stack is just the signal.
 */
public final class Signals {
    public static final double SPACING = 80;
    public static final int OFFSET = 3;
    public static final int GIRDERS = 3;
    /** Don't put a signal within this many blocks of either end of a line. */
    static final double END_GAP = 24;

    /**
     * One planned signal. track: the straight track block it is aimed at; base: where the signal block goes
     * (girders and semaphore above it); travel: the heading (Moves.DIR) of the trains it governs; side: which
     * side of those trains it stands on (1 right, -1 left); piece: the blueprint piece whose track it needs.
     */
    public record Spot(BlockPos track, BlockPos base, int travel, int side, int piece) {
        public int height() { return GIRDERS + 2; }

        public int[] save() {
            return new int[]{track.getX(), track.getY(), track.getZ(), base.getX(), base.getY(), base.getZ(), travel, side, piece};
        }

        public static Spot load(int[] v) {
            return new Spot(new BlockPos(v[0], v[1], v[2]), new BlockPos(v[3], v[4], v[5]), v[6], v[7], v[8]);
        }
    }

    /** A straight track block of a line: where it is, how far along the line, its heading (start to goal), its piece. */
    record Candidate(BlockPos pos, double along, int dir, int piece, boolean anchor) {}

    // ---- planning ----

    /** Signals for a line on its own: on its right, for trains running start to goal. */
    public static List<Spot> single(Plan line) {
        return place(line, 1, false, List.of(line));
    }

    /**
     * Signals for double track, right-hand running: each line is one way, and trains keep to the right, so the
     * line on the right (looking from start to goal) carries trains running start to goal and the other line the
     * trains coming back. The twin was planned on first's side twinSide (1 right, -1 left). Each line's signals
     * stand on its far side, which is then the driver's right on both lines, level with each other.
     * Returns {first's, twin's}.
     */
    public static List<List<Spot>> pair(Plan first, Plan twin, int twinSide) {
        boolean firstReturns = twinSide > 0;   // the twin is the right-hand line
        List<Spot> a = place(first, -twinSide, firstReturns, List.of(first, twin));
        return List.of(a, follow(a, first, twin, twinSide, !firstReturns));
    }

    /**
     * The twin's signals, each level with one of first's (a), on the twin's far side; reverse: the twin carries
     * trains running goal to start.
     */
    public static List<Spot> follow(List<Spot> a, Plan first, Plan twin, int twinSide, boolean reverse) {
        List<Plan> both = List.of(first, twin);
        List<Candidate> tc = candidates(twin);
        List<Spot> b = new ArrayList<>();
        for (Spot s : a) {
            // the twin's straight block nearest to this signal's track block, on the same level stretch
            Candidate best = null;
            double bd = 8;
            for (Candidate c : tc) {
                double d = Math.hypot(c.pos().getX() - s.track().getX(), c.pos().getZ() - s.track().getZ());
                if (d < bd && (c.dir() & 3) == (s.travel() & 3)) { bd = d; best = c; }   // same axis
            }
            if (best == null) continue;
            // the twin is first's twinSide neighbour; its far side is twinSide too, in first's terms
            Spot t = spot(best, twinSide, reverse);
            if (clear(t.base(), both)) b.add(t);
        }
        return b;
    }

    /**
     * Signals every SPACING blocks along a line. side: 1 right, -1 left, of the line's start-to-goal direction;
     * reverse: trains run goal to start. lines: track the stacks must keep clear of.
     */
    static List<Spot> place(Plan line, int side, boolean reverse, List<Plan> lines) {
        List<Candidate> cs = candidates(line);
        return choose(cs, cs.isEmpty() ? 0 : cs.get(cs.size() - 1).along(), side, reverse, base -> clear(base, lines), List.of(), List.of());
    }

    /**
     * Picks a candidate track block about every SPACING blocks along a line of total length, keeping END_GAP from
     * the ends; straight track mid-run beats a block flagged as an anchor (a curve may start there). clear says
     * whether a stack may stand at a base. align: places along the line (same measure) where signals already stand
     * beside it, on a neighbouring track; a target near one moves onto it, so the two stand level. already: places
     * where this track already has a signal; no new one goes within half a spacing of those.
     */
    static List<Spot> choose(List<Candidate> cs, double total, int side, boolean reverse, java.util.function.Predicate<BlockPos> clear,
                             List<Double> align, List<Double> already) {
        List<Spot> out = new ArrayList<>();
        if (cs.isEmpty()) return out;
        targets:
        for (double target = SPACING; target <= total - END_GAP; target += SPACING) {
            for (double a : already) if (Math.abs(a - target) <= SPACING * 0.5) { target = a; continue targets; }
            for (double a : align) if (Math.abs(a - target) <= SPACING * 0.4) { target = a; break; }
            Spot best = null;
            double bestScore = Double.MAX_VALUE;
            for (Candidate c : cs) {
                double off = Math.abs(c.along() - target);
                if (off > SPACING / 4) continue;
                double score = off + (c.anchor() ? 6 : 0);
                if (score >= bestScore) continue;
                Spot s = spot(c, side, reverse);
                if (!clear.test(s.base())) continue;
                bestScore = score;
                best = s;
            }
            if (best != null) out.add(best);
        }
        return out;
    }

    /** Whether a line's signal governs trains running goal to start (against the line's own heading there). */
    public static boolean reversed(Plan line, Spot s) {
        for (Candidate c : candidates(line)) if (c.pos().equals(s.track())) return c.dir() != s.travel();
        return false;
    }

    static Spot spot(Candidate c, int side, boolean reverse) {
        // side is relative to the line's start-to-goal heading; turn it into the side of the trains' travel
        int travel = reverse ? (c.dir() + 4) & 7 : c.dir();
        int travelSide = reverse ? -side : side;
        return new Spot(c.pos(), beside(c.pos(), c.dir(), side), travel, travelSide, c.piece());
    }

    /** OFFSET blocks to one side of a track block on heading dir (1 right, -1 left): 3 along an axis, 2 diagonal steps (2.8). */
    static BlockPos beside(BlockPos p, int dir, int side) {
        int[] u = Moves.DIR[Math.floorMod(dir + 2 * side, 8)];
        int k = dir % 2 == 0 ? OFFSET : (int) Math.round(OFFSET / Math.sqrt(2));
        return p.offset(u[0] * k, 0, u[1] * k);
    }

    /** Every level-straight track block of a line, with how far along the line it is. */
    static List<Candidate> candidates(Plan line) {
        List<Candidate> out = new ArrayList<>();
        double along = 0;
        for (int i = 0; i < line.moves().size(); i++) {
            Move m = line.moves().get(i);
            Anchor a = line.anchors().get(i), b = line.anchors().get(i + 1);
            if (Blueprint.isLevelStraight(m, a, b)) {
                int[] u = Moves.DIR[m.dir()];
                int k = Math.max(Math.abs(m.dx()), Math.abs(m.dz()));
                double step = m.length() / k;
                for (int j = 0; j <= k; j++)
                    out.add(new Candidate(new BlockPos(a.x() + u[0] * j, a.y(), a.z() + u[1] * j), along + step * j, m.dir(), i, j == 0 || j == k));
            }
            along += m.length();
        }
        return out;
    }

    /** The stack's column keeps at least two blocks from every rail of these lines. */
    static boolean clear(BlockPos base, List<Plan> lines) {
        for (Plan p : lines)
            for (int i = 0; i < p.moves().size(); i++) {
                Anchor a = p.anchors().get(i);
                if (Math.hypot(a.x() - base.getX(), a.z() - base.getZ()) < 2.0) return false;
                for (int[] s : p.moves().get(i).samples())
                    if (Math.hypot(a.x() + s[0] - base.getX(), a.z() + s[1] - base.getZ()) < 2.0) return false;
            }
        return true;
    }

    // ---- building ----

    public static Block semaphoreBlock() {
        Block b = BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath("railways", "semaphore"));
        return b == Blocks.AIR ? null : b;
    }

    /** The column a stack fills, bottom (the signal) to top (the semaphore); just the signal without Steam 'n' Rails. */
    public static List<BlockPos> column(Spot s) {
        List<BlockPos> out = new ArrayList<>();
        int h = semaphoreBlock() == null ? 1 : s.height();
        for (int y = 0; y < h; y++) out.add(s.base().above(y));
        return out;
    }

    /** What one stack costs: the signal, the girders, the semaphore. */
    public static List<ItemStack> cost() {
        List<ItemStack> out = new ArrayList<>();
        out.add(new ItemStack(AllBlocks.TRACK_SIGNAL.asItem()));
        Block sem = semaphoreBlock();
        if (sem != null) {
            out.add(new ItemStack(AllBlocks.METAL_GIRDER.asItem(), GIRDERS));
            out.add(new ItemStack(sem.asItem()));
        }
        return out;
    }

    /**
     * Places one stack, its column already clear. actor is who places the signal (a FakePlayer is fine; nothing is
     * taken from it). Null when placed, else why not (and nothing was placed).
     */
    public static String build(ServerLevel level, Spot s, ServerPlayer actor) {
        BlockState ts = level.getBlockState(s.track());
        if (!(ts.getBlock() instanceof ITrackBlock track)) return "no track at " + s.track().toShortString() + " yet";
        for (BlockPos p : column(s))
            if (!level.getBlockState(p).canBeReplaced()) return "something is in the way at " + p.toShortString();

        // Create's own signal item, as a player uses it: pick the track point facing the way trains run, then place
        int[] u = Moves.DIR[s.travel()];
        Vec3 look = new Vec3(u[0], 0, u[1]).normalize();
        boolean front = track.getNearestTrackAxis(level, s.track(), ts, look).getSecond() == Direction.AxisDirection.POSITIVE;
        ItemStack stack = new ItemStack(AllBlocks.TRACK_SIGNAL.asItem());
        stack.set(AllDataComponents.TRACK_TARGETING_ITEM_SELECTED_POS, s.track());
        stack.set(AllDataComponents.TRACK_TARGETING_ITEM_SELECTED_DIRECTION, front);
        ItemStack held = actor.getItemInHand(InteractionHand.MAIN_HAND);
        float yRot = actor.getYRot(), xRot = actor.getXRot();
        try {
            actor.setItemInHand(InteractionHand.MAIN_HAND, stack);
            actor.setYRot((float) Math.toDegrees(Math.atan2(-u[0], u[1])));
            actor.setXRot(0);
            stack.useOn(new UseOnContext(level, actor, InteractionHand.MAIN_HAND, stack,
                    new BlockHitResult(Vec3.atCenterOf(s.base()), Direction.UP, s.base(), false)));
        } finally {
            actor.setItemInHand(InteractionHand.MAIN_HAND, held);
            actor.setYRot(yRot);
            actor.setXRot(xRot);
        }
        if (!level.getBlockState(s.base()).is(AllBlocks.TRACK_SIGNAL.get())) return "Create refused the signal at " + s.base().toShortString();

        Block sem = semaphoreBlock();
        if (sem == null) return null;
        for (int y = 1; y <= GIRDERS; y++) level.setBlock(s.base().above(y), AllBlocks.METAL_GIRDER.getDefaultState(), Block.UPDATE_ALL);
        level.setBlock(s.base().above(GIRDERS + 1), semaphoreState(sem, s), Block.UPDATE_ALL);
        return null;
    }

    /**
     * Op build: every signal of a blueprint whose track is down, its column cleared like the track's cuttings
     * (blocks with contents left alone). Marks each one up. Returns why each one that isn't up failed.
     */
    public static List<String> buildAll(ServerLevel level, Blueprint b) {
        List<String> failed = new ArrayList<>();
        ServerPlayer actor = net.neoforged.neoforge.common.util.FakePlayerFactory.getMinecraft(level);
        Blueprints all = Blueprints.get(level.getServer());
        for (int i = 0; i < b.signals().size(); i++) {
            if (b.signalsBuilt().get(i)) continue;
            Spot s = b.signals().get(i);
            Builder.Result r = new Builder.Result();
            for (BlockPos p : column(s)) Builder.clear(level, r, p);
            String why = build(level, s, actor);
            if (why == null) all.markSignal(b, i);
            else failed.add(why);
        }
        return failed;
    }

    /**
     * The semaphore as a player would set it standing on the track a little before the signal, looking at the post.
     * Its FACING is the way its arm reaches (Steam 'n' Rails' arm model sticks out of the block on that side), so it
     * faces from the post toward the track: the arm reaches over the rails. On diagonal track, of the two compass
     * directions toward the track, the one turned toward the oncoming trains. FLIPPED (which side of the post the
     * arm hangs on) is what Steam 'n' Rails picks for that player's view, so the arm's face is toward the trains.
     */
    static BlockState semaphoreState(Block sem, Spot s) {
        int[] u = Moves.DIR[s.travel()];
        Vec3 travel = new Vec3(u[0], 0, u[1]).normalize();
        Vec3 toTrack = Vec3.atCenterOf(s.track()).subtract(Vec3.atCenterOf(s.base())).multiply(1, 0, 1);
        Direction facing;
        if (Math.abs(toTrack.x) > 0.5 && Math.abs(toTrack.z) > 0.5) {
            Direction ex = toTrack.x > 0 ? Direction.EAST : Direction.WEST, ez = toTrack.z > 0 ? Direction.SOUTH : Direction.NORTH;
            double dx = -(ex.getStepX() * travel.x), dz = -(ez.getStepZ() * travel.z);   // how much each faces the oncoming trains
            facing = dx >= dz ? ex : ez;
        } else facing = Direction.getNearest(toTrack.x, 0, toTrack.z);
        // the player: on the track, a few blocks before the signal; looking at the post
        Vec3 player = Vec3.atCenterOf(s.track()).subtract(travel.scale(4));
        Vec3 look = Vec3.atCenterOf(s.base()).subtract(player).multiply(1, 0, 1).normalize();
        boolean flipped = look.cross(new Vec3(facing.step())).y < 0;
        BlockState st = sem.defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, facing);
        for (var prop : st.getProperties())
            if (prop instanceof BooleanProperty bp) {
                if (bp.getName().equals("flipped")) st = st.setValue(bp, flipped);
                if (bp.getName().equals("upside_down")) st = st.setValue(bp, false);
            }
        return st;
    }

    private Signals() {}
}
