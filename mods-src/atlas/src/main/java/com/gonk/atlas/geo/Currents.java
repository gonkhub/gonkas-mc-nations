package com.gonk.atlas.geo;

import java.util.concurrent.ConcurrentHashMap;

// OCEAN CURRENTS (#101): where the sea flows, and how fast.
//
// The whole thing hangs on one number per place, the STREAM: a slow noise (highs and lows several
// thousand blocks across) multiplied by how open the water is there - 0 on land, the shelf, an
// island or ice and for some 500 blocks off any of them, rising to 1 by about 1,500 blocks out
// (server/CurrentField has the detail). Water flows along the lines where the stream holds one value, never across them, and a
// current is the band either side of two chosen values (+LEVEL and -LEVEL). Everything the design
// wants follows from that with no special cases:
//
//   - A line of equal value never ends, so a current never stops dead: each one is a loop, or
//     runs on out of sight.
//   - The stream is 0 on every obstacle and the currents sit at +-LEVEL, so no current ever
//     touches land, an island or ice: where the open water narrows the lines bend round with it.
//   - Off a coast the stream climbs from 0 through LEVEL as the water opens, so a current runs
//     along the coast some 700 blocks out, for as long as the noise there is strong enough;
//     where it weakens the current leaves the coast and crosses the ocean round the noise's high
//     or low instead. Round a high it turns one way, round a low the other, as real gyres do.
//
// The stream is worked out by the server alone (ice needs the world) on a lattice of CELL blocks,
// in tiles the client asks for; this class is the part both sides share: holding tiles, reading
// the stream smoothly between lattice points, and turning it into a flow.
public final class Currents {
    // Blocks between lattice points, and lattice cells along a tile's side.
    public static final int CELL = 128;
    public static final int TILE = 32;
    // A tile carries one lattice point more on its low side and two on its high side, so the
    // smooth reading (which looks one point back and two ahead) never needs a neighbouring tile.
    public static final int SIDE = TILE + 3;
    // The stream value a current follows.
    public static final double LEVEL = 0.3;
    // Half the width of a current, in blocks.
    public static final double HALF = 150;
    // No current is farther from LEVEL in the stream than this: a quick way out for most places.
    private static final double REACH = 0.5;
    // Where the stream changes more slowly than this (per block) it is too nearly flat to say
    // where its lines run, and a current fades out.
    private static final double FIRM = 0.00006;

    // values[a * SIDE + b] is the stream at lattice point (tx * TILE - 1 + a, tz * TILE - 1 + b).
    public record Tile(int tx, int tz, float[] values) {
    }

    public interface Want {
        void tile(int tx, int tz);
    }

    private final ConcurrentHashMap<Long, Tile> tiles = new ConcurrentHashMap<>();
    private final Want want;

    public Currents(Want want) {
        this.want = want;
    }

    public static long key(int tx, int tz) {
        return ((long) tx << 32) | (tz & 0xFFFFFFFFL);
    }

    public void put(Tile t) {
        tiles.put(key(t.tx(), t.tz()), t);
    }

    public Tile have(int tx, int tz) {
        return tiles.get(key(tx, tz));
    }

    public int size() {
        return tiles.size();
    }

    public void clear() {
        tiles.clear();
    }

    // The tile holding a block position, or null after asking for it.
    private Tile tileAt(double x, double z, boolean ask) {
        final int tx = Math.floorDiv((int) Math.floor(x / CELL), TILE);
        final int tz = Math.floorDiv((int) Math.floor(z / CELL), TILE);
        final Tile t = tiles.get(key(tx, tz));
        if (t == null && ask && want != null) {
            want.tile(tx, tz);
        }
        return t;
    }

    private static double cubic(double p0, double p1, double p2, double p3, double t) {
        return p1 + 0.5 * t * (p2 - p0 + t * (2 * p0 - 5 * p1 + 4 * p2 - p3 + t * (3 * (p1 - p2) + p3 - p0)));
    }

    // The stream at a position, read smoothly (Catmull-Rom) from the tile's lattice.
    private static double stream(Tile t, double x, double z) {
        final double lx = x / CELL - (t.tx() * TILE - 1);
        final double lz = z / CELL - (t.tz() * TILE - 1);
        final int a = Math.max(1, Math.min(SIDE - 3, (int) Math.floor(lx)));
        final int b = Math.max(1, Math.min(SIDE - 3, (int) Math.floor(lz)));
        final double fx = lx - a;
        final double fz = lz - b;
        final float[] v = t.values();
        final double[] rows = new double[4];
        for (int q = 0; q < 4; q++) {
            final int at = (a - 1 + q) * SIDE + b - 1;
            rows[q] = cubic(v[at], v[at + 1], v[at + 2], v[at + 3], fz);
        }
        return cubic(rows[0], rows[1], rows[2], rows[3], fx);
    }

    // The stream at a position near one already read: from the same tile when the position is
    // inside it, else from the tile it is in (NaN when that one is not known). Reading past a
    // tile's own edge from its own values would be a guess, and showed as a seam in the currents.
    private double read(Tile t, double x, double z, boolean ask) {
        final int tx = Math.floorDiv((int) Math.floor(x / CELL), TILE);
        final int tz = Math.floorDiv((int) Math.floor(z / CELL), TILE);
        final Tile in = tx == t.tx() && tz == t.tz() ? t : tileAt(x, z, ask);
        return in == null ? Double.NaN : stream(in, x, z);
    }

    // THE FLOW at a position: {x, z} of its direction scaled by its strength, 0 (still water) to 1
    // (the middle of a current). Null while the tile is not known yet; `ask` asks for it.
    public double[] at(double x, double z, boolean ask) {
        final Tile t = tileAt(x, z, ask);
        if (t == null) {
            return null;
        }
        final double here = stream(t, x, z);
        if (Math.abs(Math.abs(here) - LEVEL) > REACH) {
            return STILL;
        }
        final double e = 12;
        final double gx = (read(t, x + e, z, ask) - read(t, x - e, z, ask)) / (2 * e);
        final double gz = (read(t, x, z + e, ask) - read(t, x, z - e, ask)) / (2 * e);
        final double steep = Math.hypot(gx, gz);
        if (Double.isNaN(steep)) {
            return null;
        }
        if (steep < 1e-9) {
            return STILL;
        }
        // How far this is from the line the current follows, in blocks: the stream's distance
        // from LEVEL over how fast the stream changes here. Every current is the same width that way.
        final double off = (Math.abs(here) - LEVEL) / steep / HALF;
        if (off <= -1 || off >= 1) {
            return STILL;
        }
        final double across = (1 - off * off) * (1 - off * off);
        // ROOM. All of the above takes the stream to climb evenly across the current. Where a
        // tongue of it narrower than a current pokes over LEVEL, it climbs and falls again within
        // a current's width, and the two sides of the tongue would be two currents running
        // opposite ways shoulder to shoulder. So the climb is checked a little way up and down the
        // slope: where either falls well short of an even climb, the current fades out, and a
        // tongue too thin to carry one carries none.
        final double reach = HALF * 0.8;
        final double up = read(t, x + gx / steep * reach, z + gz / steep * reach, ask) - here;
        final double down = here - read(t, x - gx / steep * reach, z - gz / steep * reach, ask);
        if (Double.isNaN(up) || Double.isNaN(down)) {
            return null;
        }
        final double even = Math.min(up, down) / (steep * reach);
        final double room = Math.max(0, Math.min(1, even / 0.8));
        final double firm = Math.min(1, steep / FIRM);
        final double strength = across * firm * firm * room * room * (3 - 2 * room);
        // Along the line of equal value: the stream's slope turned a quarter turn.
        return new double[] {-gz / steep * strength, gx / steep * strength};
    }

    private static final double[] STILL = {0, 0};
}
