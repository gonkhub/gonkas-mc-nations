package com.thee.the_e.freight;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

// THE LONG SURVEY (#79): is there a boat-navigable path between two colonies' docks that are an
// ocean apart? WaterSurvey answers the same question column by column, which is right for a
// river and hopeless for 13,000 blocks of sea: a detour round a continent is millions of columns.
//
// SEARCHED BY CHUNK. Each chunk's navigable columns (WaterChunks, WaterSurvey's own rule) are
// split into POOLS of columns that touch edge to edge. A pool is one node. Two pools in
// neighbouring chunks are joined when a column of one sits beside a column of the other across
// the shared edge. That is exactly column connectivity, so a one-block canal still links and a
// one-block sandbar still cuts, but open sea is one node per chunk instead of 256.
//
// Between four chunks of open water the search may also step diagonally, so a route across open
// ocean runs straight and its length is close to the real distance.
//
// Like WaterSurvey it never finishes in one call: step() spends a node budget and a disk-read
// budget and returns. Unloaded chunks are read from their saved NBT, never loaded, and a chunk
// never generated is land, so a route appears once somebody has sailed it.
final class SeaSurvey implements RouteSurvey {
    // Pools expanded before giving up. Open sea is one pool a chunk, so this is a search over
    // a few hundred thousand chunks: far more than any explored ocean.
    static final int NODE_LIMIT = 400_000;
    // Room round the docks' bounding box the search may use, at least; half the crossing if more.
    private static final int MIN_MARGIN = 1024;
    // Keep every Nth pool of the found path for the record (and for drawing the boat).
    private static final int WAYPOINT_EVERY = 2;
    private static final int OFFSET = 1 << 25;

    private static final int[][] SIDES = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
    private static final int[][] CORNERS = {{1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
    private static final int DIAGONAL = 226;

    // A chunk's pools: `id` per column (0 = not navigable, else 1..count), and for each pool the
    // member column nearest its middle, which stands for it in distances and on the map.
    private static final class Pools {
        final byte[] id;
        final int count;
        final byte[] midX;
        final byte[] midZ;

        Pools(byte[] id, int count, byte[] midX, byte[] midZ) {
            this.id = id;
            this.count = count;
            this.midX = midX;
            this.midZ = midZ;
        }

        int at(int lx, int lz) {
            return id[(lz << 4) | lx] & 0xFF;
        }
    }

    private static final Pools LAND = new Pools(new byte[256], 0, new byte[1], new byte[1]);
    private static final Pools OPEN;

    static {
        byte[] all = new byte[256];
        Arrays.fill(all, (byte) 1);
        OPEN = new Pools(all, 1, new byte[] {0, 8}, new byte[] {0, 8});
    }

    private final ServerLevel level;
    private final List<BlockPos> docksA;
    private final List<BlockPos> docksB;
    private final int entryRange;
    private final int minCx;
    private final int maxCx;
    private final int minCz;
    private final int maxCz;

    private final Long2ObjectOpenHashMap<Pools> pools = new Long2ObjectOpenHashMap<>();

    private boolean started;
    private final LongOpenHashSet goals = new LongOpenHashSet();
    private final Long2IntOpenHashMap cost = new Long2IntOpenHashMap();
    private final Long2LongOpenHashMap cameFrom = new Long2LongOpenHashMap();
    private final LongOpenHashSet closed = new LongOpenHashSet();
    private final Heap open = new Heap();
    private int expanded;
    private int chunksRead;

    private WaterSurvey.Result result = WaterSurvey.Result.RUNNING;
    private List<BlockPos> path = List.of();
    private int length;

    SeaSurvey(ServerLevel level, List<BlockPos> docksA, List<BlockPos> docksB, int entryRange) {
        this.level = level;
        this.docksA = List.copyOf(docksA);
        this.docksB = List.copyOf(docksB);
        this.entryRange = entryRange;
        int x0 = Integer.MAX_VALUE;
        int x1 = Integer.MIN_VALUE;
        int z0 = Integer.MAX_VALUE;
        int z1 = Integer.MIN_VALUE;
        for (List<BlockPos> docks : List.of(this.docksA, this.docksB)) {
            for (BlockPos dock : docks) {
                x0 = Math.min(x0, dock.getX());
                x1 = Math.max(x1, dock.getX());
                z0 = Math.min(z0, dock.getZ());
                z1 = Math.max(z1, dock.getZ());
            }
        }
        int margin = Math.max(MIN_MARGIN, Math.max(x1 - x0, z1 - z0) / 2);
        this.minCx = (x0 - margin) >> 4;
        this.maxCx = (x1 + margin) >> 4;
        this.minCz = (z0 - margin) >> 4;
        this.maxCz = (z1 + margin) >> 4;
        cost.defaultReturnValue(Integer.MAX_VALUE);
    }

    WaterSurvey.Result result() {
        return result;
    }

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
        return chunksRead;
    }

    @Override
    public WaterSurvey.Result step(int nodes, int loads) {
        if (result != WaterSurvey.Result.RUNNING) {
            return result;
        }
        WaterChunks.Budget budget = new WaterChunks.Budget(loads);
        try {
            return search(nodes, budget);
        } finally {
            chunksRead += budget.spent;
        }
    }

    private WaterSurvey.Result search(int nodes, WaterChunks.Budget budget) {
        if (!started) {
            LongOpenHashSet starts = new LongOpenHashSet();
            LongOpenHashSet ends = new LongOpenHashSet();
            for (BlockPos dock : docksA) {
                if (!entries(dock, starts, budget)) {
                    return result;
                }
            }
            for (BlockPos dock : docksB) {
                if (!entries(dock, ends, budget)) {
                    return result;
                }
            }
            started = true;
            if (starts.isEmpty() || ends.isEmpty()) {
                result = WaterSurvey.Result.DISCONNECTED;
                return result;
            }
            goals.addAll(ends);
            for (long start : starts) {
                cost.put(start, 0);
                open.push(heuristic(start), start);
            }
        }
        int spent = 0;
        boolean[] linked = new boolean[257];
        while (!open.isEmpty() && spent < nodes) {
            long node = open.peekPos();
            int cx = chunkX(node);
            int cz = chunkZ(node);
            int pool = pool(node);
            Pools here = pools(cx, cz, budget);
            if (here == null) {
                return result;
            }
            // Every neighbour is known BEFORE popping, so running out of read budget pauses
            // cleanly and the node is expanded whole next time.
            Pools[] sides = new Pools[4];
            for (int i = 0; i < 4; i++) {
                sides[i] = neighbour(cx + SIDES[i][0], cz + SIDES[i][1], budget);
                if (sides[i] == null) {
                    return result;
                }
            }
            Pools[] corners = new Pools[4];
            if (here == OPEN) {
                for (int i = 0; i < 4; i++) {
                    corners[i] = neighbour(cx + CORNERS[i][0], cz + CORNERS[i][1], budget);
                    if (corners[i] == null) {
                        return result;
                    }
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
            spent++;
            if (++expanded > NODE_LIMIT) {
                result = WaterSurvey.Result.DISCONNECTED;
                return result;
            }
            int g = cost.get(node);
            int hx = (cx << 4) + here.midX[pool];
            int hz = (cz << 4) + here.midZ[pool];
            for (int i = 0; i < 4; i++) {
                Pools there = sides[i];
                if (there.count == 0) {
                    continue;
                }
                int nx = cx + SIDES[i][0];
                int nz = cz + SIDES[i][1];
                Arrays.fill(linked, 0, there.count + 1, false);
                for (int k = 0; k < 16; k++) {
                    // The column on our edge and the one facing it across the border.
                    int mine;
                    int theirs;
                    if (SIDES[i][0] != 0) {
                        mine = here.at(SIDES[i][0] > 0 ? 15 : 0, k);
                        theirs = there.at(SIDES[i][0] > 0 ? 0 : 15, k);
                    } else {
                        mine = here.at(k, SIDES[i][1] > 0 ? 15 : 0);
                        theirs = there.at(k, SIDES[i][1] > 0 ? 0 : 15);
                    }
                    if (mine == pool && theirs != 0) {
                        linked[theirs] = true;
                    }
                }
                for (int other = 1; other <= there.count; other++) {
                    if (!linked[other]) {
                        continue;
                    }
                    int dx = (nx << 4) + there.midX[other] - hx;
                    int dz = (nz << 4) + there.midZ[other] - hz;
                    relax(node, g + Math.max(1, (int) Math.round(Math.sqrt(dx * dx + dz * dz) * 10.0D)),
                            key(nx, nz, other));
                }
            }
            if (here == OPEN) {
                for (int i = 0; i < 4; i++) {
                    // Diagonal only across four chunks of open water, so no corner is cut.
                    if (corners[i] == OPEN && side(sides, CORNERS[i][0], 0) == OPEN
                            && side(sides, 0, CORNERS[i][1]) == OPEN) {
                        relax(node, g + DIAGONAL, key(cx + CORNERS[i][0], cz + CORNERS[i][1], 1));
                    }
                }
            }
        }
        if (open.isEmpty()) {
            result = WaterSurvey.Result.DISCONNECTED;
        }
        return result;
    }

    private static Pools side(Pools[] sides, int dx, int dz) {
        for (int i = 0; i < 4; i++) {
            if (SIDES[i][0] == dx && SIDES[i][1] == dz) {
                return sides[i];
            }
        }
        return LAND;
    }

    private void relax(long from, int g, long to) {
        if (g < cost.get(to)) {
            cost.put(to, g);
            cameFrom.put(to, from);
            open.push(g + heuristic(to), to);
        }
    }

    // Water entry points for a dock: every pool with a navigable column within entryRange of it.
    // EVERY pool, not only the nearest water as WaterSurvey takes: a fisherman's hut has its own
    // fishing pool and a harbour has basins, and measured on the live world the nearest water to
    // a real dock was a pond that led nowhere. A pool that leads nowhere costs one dead node.
    // False when the read budget ran out.
    private boolean entries(BlockPos dock, LongOpenHashSet out, WaterChunks.Budget budget) {
        for (int dx = -entryRange; dx <= entryRange; dx++) {
            for (int dz = -entryRange; dz <= entryRange; dz++) {
                int x = dock.getX() + dx;
                int z = dock.getZ() + dz;
                Pools at = pools(x >> 4, z >> 4, budget);
                if (at == null) {
                    return false;
                }
                int pool = at.at(x & 15, z & 15);
                if (pool != 0) {
                    out.add(key(x >> 4, z >> 4, pool));
                }
            }
        }
        return true;
    }

    // A neighbouring chunk's pools: land outside the search box, null when the budget is spent.
    private Pools neighbour(int cx, int cz, WaterChunks.Budget budget) {
        if (cx < minCx || cx > maxCx || cz < minCz || cz > maxCz) {
            return LAND;
        }
        return pools(cx, cz, budget);
    }

    private Pools pools(int cx, int cz, WaterChunks.Budget budget) {
        long chunkKey = ChunkPos.asLong(cx, cz);
        Pools known = pools.get(chunkKey);
        if (known != null) {
            return known;
        }
        long[] bits = WaterChunks.bits(level, cx, cz, budget);
        if (bits == null) {
            return null;
        }
        Pools built = bits == WaterChunks.NONE ? LAND : bits == WaterChunks.ALL ? OPEN : split(bits);
        pools.put(chunkKey, built);
        return built;
    }

    // Flood-fills the navigable columns into pools of edge-touching columns.
    static Pools split(long[] bits) {
        byte[] id = new byte[256];
        int[] stack = new int[256];
        int[] members = new int[256];
        byte[] midX = new byte[258];
        byte[] midZ = new byte[258];
        int count = 0;
        for (int start = 0; start < 256; start++) {
            if (id[start] != 0 || (bits[start >> 6] >>> (start & 63) & 1L) == 0L) {
                continue;
            }
            count++;
            int size = 0;
            int top = 0;
            long sumX = 0;
            long sumZ = 0;
            stack[top++] = start;
            id[start] = (byte) count;
            while (top > 0) {
                int cell = stack[--top];
                members[size++] = cell;
                int x = cell & 15;
                int z = cell >> 4;
                sumX += x;
                sumZ += z;
                for (int[] s : SIDES) {
                    int nx = x + s[0];
                    int nz = z + s[1];
                    if (nx < 0 || nx > 15 || nz < 0 || nz > 15) {
                        continue;
                    }
                    int next = (nz << 4) | nx;
                    if (id[next] == 0 && (bits[next >> 6] >>> (next & 63) & 1L) != 0L) {
                        id[next] = (byte) count;
                        stack[top++] = next;
                    }
                }
            }
            double cx = sumX / (double) size;
            double cz = sumZ / (double) size;
            double best = Double.MAX_VALUE;
            for (int i = 0; i < size; i++) {
                double dx = (members[i] & 15) - cx;
                double dz = (members[i] >> 4) - cz;
                if (dx * dx + dz * dz < best) {
                    best = dx * dx + dz * dz;
                    midX[count] = (byte) (members[i] & 15);
                    midZ[count] = (byte) (members[i] >> 4);
                }
            }
        }
        return new Pools(id, count, midX, midZ);
    }

    // For the scenario: how many pools a chunk's columns split into.
    static int poolCount(long[] bits) {
        return split(bits).count;
    }

    private int heuristic(long node) {
        Pools at = pools.get(ChunkPos.asLong(chunkX(node), chunkZ(node)));
        int pool = pool(node);
        int x = (chunkX(node) << 4) + (at == null ? 8 : at.midX[pool]);
        int z = (chunkZ(node) << 4) + (at == null ? 8 : at.midZ[pool]);
        double best = Double.MAX_VALUE;
        for (BlockPos goal : docksB) {
            double dx = goal.getX() - x;
            double dz = goal.getZ() - z;
            best = Math.min(best, Math.sqrt(dx * dx + dz * dz));
        }
        // Less the reach of a dock and a chunk's width, so it never overshoots near the end;
        // weighted 1.2 like WaterSurvey: a little longer than optimal at worst, far fewer nodes.
        int blocks = (int) Math.max(0.0D, best - entryRange - 23);
        return blocks * 12;
    }

    private void finish(long goal) {
        List<Long> nodes = new ArrayList<>();
        long at = goal;
        nodes.add(at);
        while (cameFrom.containsKey(at)) {
            at = cameFrom.get(at);
            nodes.add(at);
        }
        java.util.Collections.reverse(nodes);
        List<BlockPos> kept = new ArrayList<>();
        for (int i = 0; i < nodes.size(); i++) {
            if (i % WAYPOINT_EVERY == 0 || i == nodes.size() - 1) {
                long node = nodes.get(i);
                Pools here = pools.get(ChunkPos.asLong(chunkX(node), chunkZ(node)));
                kept.add(new BlockPos((chunkX(node) << 4) + here.midX[pool(node)], 0,
                        (chunkZ(node) << 4) + here.midZ[pool(node)]));
            }
        }
        path = List.copyOf(kept);
        length = Math.max(1, cost.get(goal) / 10);
        result = WaterSurvey.Result.CONNECTED;
    }

    private static long key(int cx, int cz, int pool) {
        return ((long) (cx + OFFSET) << 36) | ((long) (cz + OFFSET) << 9) | pool;
    }

    private static int chunkX(long key) {
        return (int) (key >>> 36) - OFFSET;
    }

    private static int chunkZ(long key) {
        return (int) ((key >>> 9) & 0x7FFFFFFL) - OFFSET;
    }

    private static int pool(long key) {
        return (int) (key & 0x1FFL);
    }

    // A binary min-heap of (f, node) without boxing.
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
