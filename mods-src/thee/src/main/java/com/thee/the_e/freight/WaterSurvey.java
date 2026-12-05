package com.thee.the_e.freight;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;

// One survey: is there a boat-navigable path over water from any dock of colony A to any dock
// of colony B? (#9: "both docks on one continuous body of water".)
//
// WHAT IS WATER. A column (x, z) is NAVIGABLE when, looking down from its top, there is water
// with open air or water above it: the open sea, a river, a lake, a player-dug canal. Up to
// DECK_LIMIT solid blocks at the very top are allowed over that, so a bridge or a pier deck
// does not cut a river in two (a boat passes underneath). Ice does not count as a deck: a
// frozen sea is not sailed. Water under ground (a flooded cave, an aquifer) is not reached,
// because the scan stops at the first solid block below air.
//
// HOW IT SEARCHES. A* over columns, eight neighbours, no corner cutting, slightly weighted
// toward the goal so open sea goes straight. It never runs to completion in one call: step()
// spends a node budget and a chunk-load budget and returns, so a long survey is spread over
// many freight checks and the server tick never stalls on it.
//
// CHUNKS. A loaded chunk is read in place. An unloaded one that has been GENERATED is loaded
// from disk (and released again by the server once nothing holds it). One that was never
// generated is treated as dry land: a survey never generates terrain, so a route across
// unexplored ocean appears once somebody has sailed or flown over it. Every chunk read is
// boiled down to 256 bits at once, so each is read at most once per survey.
final class WaterSurvey implements RouteSurvey {
    enum Result { RUNNING, CONNECTED, DISCONNECTED }

    // Solid blocks allowed over the water: a bridge deck or a pier.
    private static final int DECK_LIMIT = 3;
    // How far down from the top of a column the scan looks for water under a deck.
    private static final int SCAN_DEPTH = 16;
    // Room around the docks' bounding box the search may wander into, for a coast that bends.
    private static final int MARGIN = 256;
    // Expansions before giving up on a route as "not connected". A straight 1,500-block crossing
    // costs ~1,500; a winding river a few tens of thousands; this only bites on a huge maze of
    // lakes, where an answer of "no route" is fair.
    static final int NODE_LIMIT = 600_000;
    // Keep every Nth node of the found path for the record (and for drawing boat caravans).
    private static final int WAYPOINT_EVERY = 8;

    private static final int STRAIGHT = 10;
    private static final int DIAGONAL = 14;
    private static final int[][] STEPS = {
            {1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

    private final ServerLevel level;
    private final List<BlockPos> docksA;
    private final List<BlockPos> docksB;
    private final int entryRange;
    private final int minX;
    private final int maxX;
    private final int minZ;
    private final int maxZ;

    // chunk -> 256 navigable bits (4 longs); a chunk never generated maps to all-zero.
    private final Long2ObjectOpenHashMap<long[]> columns = new Long2ObjectOpenHashMap<>();

    private boolean started;
    private final LongOpenHashSet goals = new LongOpenHashSet();
    private final Long2IntOpenHashMap cost = new Long2IntOpenHashMap();
    private final Long2LongOpenHashMap cameFrom = new Long2LongOpenHashMap();
    private final LongOpenHashSet closed = new LongOpenHashSet();
    private final Heap open = new Heap();
    private int expanded;
    private int chunksLoaded;

    private Result result = Result.RUNNING;
    private List<BlockPos> path = List.of();
    private int length;

    WaterSurvey(ServerLevel level, List<BlockPos> docksA, List<BlockPos> docksB, int entryRange) {
        this.level = level;
        this.docksA = List.copyOf(docksA);
        this.docksB = List.copyOf(docksB);
        this.entryRange = entryRange;
        int x0 = Integer.MAX_VALUE;
        int x1 = Integer.MIN_VALUE;
        int z0 = Integer.MAX_VALUE;
        int z1 = Integer.MIN_VALUE;
        for (BlockPos dock : concat(docksA, docksB)) {
            x0 = Math.min(x0, dock.getX());
            x1 = Math.max(x1, dock.getX());
            z0 = Math.min(z0, dock.getZ());
            z1 = Math.max(z1, dock.getZ());
        }
        this.minX = x0 - MARGIN;
        this.maxX = x1 + MARGIN;
        this.minZ = z0 - MARGIN;
        this.maxZ = z1 + MARGIN;
        cost.defaultReturnValue(Integer.MAX_VALUE);
    }

    Result result() {
        return result;
    }

    // The route from A's side to B's side as waypoints (y = 0; the presence layer finds the
    // water surface itself), and its length in blocks. Empty / 0 unless CONNECTED.
    @Override
    public List<BlockPos> path() {
        return path;
    }

    @Override
    public int length() {
        return length;
    }

    @Override
    public int expanded() {
        return expanded;
    }

    @Override
    public int chunksLoaded() {
        return chunksLoaded;
    }

    // Spend up to `nodes` expansions and `loads` disk loads. Returns the result so far.
    @Override
    public Result step(int nodes, int loads) {
        if (result != Result.RUNNING) {
            return result;
        }
        Budget budget = new Budget(loads);
        if (!started) {
            if (!seed(budget)) {
                return result;
            }
            started = true;
            if (open.isEmpty() || goals.isEmpty()) {
                result = Result.DISCONNECTED;
                return result;
            }
        }
        int spent = 0;
        while (!open.isEmpty() && spent < nodes) {
            long node = open.peekPos();
            int x = BlockPos.getX(node);
            int z = BlockPos.getZ(node);
            // Make sure every neighbour's chunk is known BEFORE popping, so running out of
            // load budget pauses cleanly and the node is expanded whole next time.
            for (int[] s : STEPS) {
                if (inBounds(x + s[0], z + s[1]) && navigable(x + s[0], z + s[1], budget) < 0) {
                    return result;
                }
            }
            open.pop();
            if (!closed.add(node)) {
                continue;
            }
            if (goals.contains(node)) {
                finish(node);
                return result;
            }
            int here = cost.get(node);
            spent++;
            if (++expanded > NODE_LIMIT) {
                result = Result.DISCONNECTED;
                return result;
            }
            for (int[] s : STEPS) {
                int nx = x + s[0];
                int nz = z + s[1];
                if (!inBounds(nx, nz) || navigable(nx, nz, budget) != 1) {
                    continue;
                }
                boolean diagonal = s[0] != 0 && s[1] != 0;
                if (diagonal && (navigable(nx, z, budget) != 1 || navigable(x, nz, budget) != 1)) {
                    continue;
                }
                long next = BlockPos.asLong(nx, 0, nz);
                int g = here + (diagonal ? DIAGONAL : STRAIGHT);
                if (g < cost.get(next)) {
                    cost.put(next, g);
                    cameFrom.put(next, node);
                    open.push(g + heuristic(nx, nz), next);
                }
            }
        }
        if (open.isEmpty()) {
            result = Result.DISCONNECTED;
        }
        return result;
    }

    // Water entry points: for each dock, every navigable column within entryRange of it. Every
    // one, not only the nearest (#79): the nearest water to a real fisherman's hut was its own
    // fishing pool, which led nowhere. Returns false when it ran out of load budget.
    private boolean seed(Budget budget) {
        LongOpenHashSet starts = new LongOpenHashSet();
        for (BlockPos dock : docksA) {
            if (!entries(dock, starts, budget)) {
                return false;
            }
        }
        LongOpenHashSet ends = new LongOpenHashSet();
        for (BlockPos dock : docksB) {
            if (!entries(dock, ends, budget)) {
                return false;
            }
        }
        goals.addAll(ends);
        for (long start : starts) {
            cost.put(start, 0);
            open.push(heuristic(BlockPos.getX(start), BlockPos.getZ(start)), start);
        }
        return true;
    }

    private boolean entries(BlockPos dock, LongOpenHashSet out, Budget budget) {
        for (int dx = -entryRange; dx <= entryRange; dx++) {
            for (int dz = -entryRange; dz <= entryRange; dz++) {
                int n = navigable(dock.getX() + dx, dock.getZ() + dz, budget);
                if (n < 0) {
                    return false;
                }
                if (n == 1) {
                    out.add(BlockPos.asLong(dock.getX() + dx, 0, dock.getZ() + dz));
                }
            }
        }
        return true;
    }

    private boolean inBounds(int x, int z) {
        return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
    }

    private int heuristic(int x, int z) {
        int best = Integer.MAX_VALUE;
        // Toward B's docks rather than every water column beside them: a handful of points
        // instead of dozens, at the price of overestimating by up to entryRange near the end.
        for (BlockPos goal : docksB) {
            int dx = Math.abs(goal.getX() - x);
            int dz = Math.abs(goal.getZ() - z);
            int octile = STRAIGHT * Math.max(dx, dz) + (DIAGONAL - STRAIGHT) * Math.min(dx, dz);
            best = Math.min(best, octile);
        }
        // Weighted 1.2: a little longer than optimal at worst, far fewer nodes over open water.
        best = Math.max(0, best - STRAIGHT * entryRange);
        return best + best / 5;
    }

    private void finish(long goal) {
        List<BlockPos> nodes = new ArrayList<>();
        long at = goal;
        nodes.add(BlockPos.of(at));
        while (cameFrom.containsKey(at)) {
            at = cameFrom.get(at);
            nodes.add(BlockPos.of(at));
        }
        java.util.Collections.reverse(nodes);
        List<BlockPos> kept = new ArrayList<>();
        for (int i = 0; i < nodes.size(); i++) {
            if (i % WAYPOINT_EVERY == 0 || i == nodes.size() - 1) {
                kept.add(nodes.get(i));
            }
        }
        path = List.copyOf(kept);
        length = Math.max(1, cost.get(goal) / STRAIGHT);
        result = Result.CONNECTED;
    }

    // 1 navigable, 0 not, -1 unknown because the load budget is spent.
    private int navigable(int x, int z, Budget budget) {
        long chunkKey = ChunkPos.asLong(x >> 4, z >> 4);
        long[] bits = columns.get(chunkKey);
        if (bits == null) {
            bits = read(x >> 4, z >> 4, budget);
            if (bits == null) {
                return -1;
            }
            columns.put(chunkKey, bits);
        }
        int index = ((z & 15) << 4) | (x & 15);
        return (bits[index >> 6] >>> (index & 63) & 1L) != 0L ? 1 : 0;
    }

    private long[] read(int cx, int cz, Budget budget) {
        ServerChunkCache cache = level.getChunkSource();
        ChunkAccess chunk = cache.getChunkNow(cx, cz);
        if (chunk == null) {
            if (budget.loads <= 0) {
                return null;
            }
            budget.loads--;
            chunksLoaded++;
            if (!generated(cache, cx, cz)) {
                return new long[4];
            }
            chunk = level.getChunk(cx, cz, ChunkStatus.FULL, true);
            if (chunk == null) {
                return new long[4];
            }
        }
        long[] bits = new long[4];
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                if (column(chunk, (cx << 4) + lx, (cz << 4) + lz, pos)) {
                    int index = (lz << 4) | lx;
                    bits[index >> 6] |= 1L << (index & 63);
                }
            }
        }
        return bits;
    }

    // Has this chunk been generated to completion and saved? Read from the region file without
    // loading it, so a survey can never cause terrain to be generated.
    private static boolean generated(ServerChunkCache cache, int cx, int cz) {
        try {
            Optional<CompoundTag> tag = cache.chunkMap.read(new ChunkPos(cx, cz)).join();
            return tag.isPresent() && tag.get().getString("Status").endsWith("full");
        } catch (RuntimeException e) {
            return false;
        }
    }

    // A column's blocks by position, so the same rule reads a loaded chunk and a saved one
    // (WaterChunks.decode).
    interface States {
        BlockState at(int x, int y, int z);
    }

    static boolean column(ChunkAccess chunk, int x, int z, BlockPos.MutableBlockPos pos) {
        return column((bx, by, bz) -> chunk.getBlockState(pos.set(bx, by, bz)), x, z,
                chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, x & 15, z & 15), chunk.getMinBuildHeight());
    }

    // `top` is the y of the column's highest motion-blocking block.
    static boolean column(States states, int x, int z, int top, int minY) {
        int bottom = Math.max(minY, top - SCAN_DEPTH);
        int deck = 0;
        boolean open = false;
        for (int y = top; y >= bottom; y--) {
            BlockState state = states.at(x, y, z);
            if (state.getFluidState().is(FluidTags.WATER)) {
                return true;
            }
            if (state.isAir() || !state.blocksMotion()) {
                open = true;
                continue;
            }
            // Solid. Allowed only as a thin deck at the very top, and never ice.
            if (open || state.is(BlockTags.ICE) || ++deck > DECK_LIMIT) {
                return false;
            }
        }
        return false;
    }

    private static List<BlockPos> concat(List<BlockPos> a, List<BlockPos> b) {
        List<BlockPos> out = new ArrayList<>(a);
        out.addAll(b);
        return out;
    }

    private static final class Budget {
        int loads;

        Budget(int loads) {
            this.loads = loads;
        }
    }

    // A binary min-heap of (f, pos) without boxing.
    private static final class Heap {
        private int[] keys = new int[256];
        private long[] values = new long[256];
        private int size;

        boolean isEmpty() {
            return size == 0;
        }

        long peekPos() {
            return values[0];
        }

        void push(int key, long value) {
            if (size == keys.length) {
                keys = Arrays.copyOf(keys, size * 2);
                values = Arrays.copyOf(values, size * 2);
            }
            int i = size++;
            while (i > 0) {
                int parent = (i - 1) >>> 1;
                if (keys[parent] <= key) {
                    break;
                }
                keys[i] = keys[parent];
                values[i] = values[parent];
                i = parent;
            }
            keys[i] = key;
            values[i] = value;
        }

        void pop() {
            int lastKey = keys[--size];
            long lastValue = values[size];
            int i = 0;
            while (true) {
                int child = 2 * i + 1;
                if (child >= size) {
                    break;
                }
                if (child + 1 < size && keys[child + 1] < keys[child]) {
                    child++;
                }
                if (keys[child] >= lastKey) {
                    break;
                }
                keys[i] = keys[child];
                values[i] = values[child];
                i = child;
            }
            keys[i] = lastKey;
            values[i] = lastValue;
        }
    }
}
