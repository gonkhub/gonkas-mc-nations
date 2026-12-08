package com.gonk.atlas.server;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.AtlasConfig;
import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.geo.Currents;
import com.gonk.atlas.geo.Hash;
import com.gonk.atlas.geo.Noise;
import com.gonk.atlas.world.WorldgenState;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.DensityFunction;

// The server's half of ocean currents (#101): works out the stream (see Currents) tile by tile, on
// a thread of its own, the first time anything asks about a place. A tile is 4,096 blocks square
// and takes a few milliseconds; nothing is kept on disk, and nothing in the world is touched.
//
// OBSTACLES. A lattice point is closed to currents when it is land or coastal shelf (islands
// included), or cold enough for ice: the overworld's temperature there under ICE, where frozen
// ocean starts. That is the temperature after SeaIce has bent it, so it is the ice the world
// really has; a sea SeaIce keeps open sits a hair above ICE and must not count.
//
// Land and shelf close a lattice point if they show at any of four looks across its cell. Ice
// must fill a fair part of the cell (FIELD of sixteen looks) before it does: the world has
// threads of frozen water a dozen blocks wide along some sea borders, far too thin to find
// reliably or to stop a ship, and a current bent round the few a lattice happened to catch ran in
// straight lines and corners. A current may cross such a thread; it keeps off any real ice field.
//
// HOW OPEN the water is at a point, 0 to 1, is two things multiplied, each the share of closed
// lattice points round about, weighted toward the middle:
//   - A near one, over NEAR cells: 0 while that share is over SPECK, which a single closed point
//     two cells off is enough for, rising to 1 as it falls to nothing four cells out. This is the
//     promise that no current comes within a couple of hundred blocks of an obstacle, however
//     small.
//   - A far one, over MARGIN cells: 0 while that share is over CROWDED, which off a straight
//     coast or the edge of an ice field is out to about 500 blocks, rising gently to 1 by 1,500.
//     This is what shapes the currents: one follows a coast 700 blocks or so out, in the middle
//     of that rise, clear of the near edge, whose own rise is too short and sharp to carry a
//     current well (they came out thin and wriggling there).
// Both are averages, so neither has a crease or a step in it. The first version measured the
// distance to the nearest closed point instead, which folds sharply half-way between two obstacles
// and steps from lattice point to lattice point: currents ran in straight lines and corners.
public final class CurrentField {
    private static final double ICE = -0.45;
    private static final int FIELD = 6;
    private static final int NEAR = 4;
    private static final double SPECK = 0.03;
    private static final int MARGIN = 12;
    private static final double CROWDED = 0.19;

    private static volatile MinecraftServer server;
    private static volatile Currents currents;
    private static final Set<Long> working = ConcurrentHashMap.newKeySet();
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        final Thread t = new Thread(r, "atlas currents");
        t.setDaemon(true);
        return t;
    });

    private CurrentField() {
    }

    public static void start(MinecraftServer s) {
        server = s;
        working.clear();
        currents = s == null ? null : new Currents(CurrentField::want);
    }

    public static boolean enabled() {
        return AtlasConfig.CURRENTS.get();
    }

    // Blocks a second in the middle of a current.
    public static double speed() {
        return AtlasConfig.CURRENT_SPEED.get();
    }

    // The flow at a position in blocks a second, {x, z}; null where it is not worked out yet
    // (which asks for it) or currents are off.
    public static double[] at(double x, double z) {
        final Currents c = currents;
        if (c == null || !enabled()) {
            return null;
        }
        final double[] f = c.at(x, z, true);
        return f == null ? null : new double[] {f[0] * speed(), f[1] * speed()};
    }

    // The tile if it has been worked out, else null after starting on it.
    public static Currents.Tile tile(int tx, int tz) {
        final Currents c = currents;
        if (c == null || !enabled()) {
            return null;
        }
        final Currents.Tile t = c.have(tx, tz);
        if (t == null) {
            want(tx, tz);
        }
        return t;
    }

    // The flow at a position, worked out on the spot if need be: for commands and tests only.
    public static double[] now(double x, double z) {
        final MinecraftServer s = server;
        final Currents c = currents;
        final AtlasGeometry g = WorldgenState.geometry();
        if (s == null || c == null || g == null) {
            return null;
        }
        final int tx = Math.floorDiv((int) Math.floor(x / Currents.CELL), Currents.TILE);
        final int tz = Math.floorDiv((int) Math.floor(z / Currents.CELL), Currents.TILE);
        // The tile and any neighbour a reading near its edge reaches into.
        for (int da = -1; da <= 1; da++) {
            for (int db = -1; db <= 1; db++) {
                final int nx = Math.floorDiv((int) Math.floor((x + da * 200) / Currents.CELL), Currents.TILE);
                final int nz = Math.floorDiv((int) Math.floor((z + db * 200) / Currents.CELL), Currents.TILE);
                if (c.have(nx, nz) == null) {
                    c.put(work(s, g, nx, nz));
                }
            }
        }
        final double[] f = c.at(x, z, false);
        return f == null ? null : new double[] {f[0] * speed(), f[1] * speed()};
    }

    private static void want(int tx, int tz) {
        final MinecraftServer s = server;
        final Currents c = currents;
        final AtlasGeometry g = WorldgenState.geometry();
        if (s == null || c == null || g == null || !working.add(Currents.key(tx, tz))) {
            return;
        }
        WORKER.execute(() -> {
            try {
                if (server == s) {
                    c.put(work(s, g, tx, tz));
                }
            } catch (RuntimeException e) {
                Atlas.LOGGER.error("[atlas] could not work out the currents of tile {},{}", tx, tz, e);
            }
        });
    }

    // Whether currents keep off this place.
    public static boolean closed(MinecraftServer s, AtlasGeometry g, double x, double z) {
        return !AtlasGeometry.atSea(g.sample(x, z)) || temperature(s, x, z) < ICE;
    }

    // Closed, and not just a thread of ice: closed 48 blocks to every side as well. For tests.
    public static boolean solid(MinecraftServer s, AtlasGeometry g, double x, double z) {
        return closed(s, g, x, z) && closed(s, g, x + 48, z) && closed(s, g, x - 48, z) && closed(s, g, x, z + 48)
                && closed(s, g, x, z - 48);
    }

    // For commands: what closes the water round a place. The nearest closed lattice cell within
    // reach (in cells), how many are closed, and the temperature here.
    public static String probe(double x, double z) {
        final MinecraftServer s = server;
        final AtlasGeometry g = WorldgenState.geometry();
        if (s == null || g == null) {
            return "";
        }
        final int a = (int) Math.round(x / Currents.CELL);
        final int b = (int) Math.round(z / Currents.CELL);
        double near = 99;
        int count = 0;
        String which = "";
        for (int da = -MARGIN; da <= MARGIN; da++) {
            for (int db = -MARGIN; db <= MARGIN; db++) {
                final double cx = (a + da) * (double) Currents.CELL;
                final double cz = (b + db) * (double) Currents.CELL;
                if (shut(s, g, cx - Currents.CELL / 2.0, cz - Currents.CELL / 2.0)) {
                    count++;
                    if (Math.hypot(da, db) < near) {
                        near = Math.hypot(da, db);
                        which = (int) cx + " " + (int) cz + (AtlasGeometry.atSea(g.sample(cx, cz)) ? " (ice)" : " (land)");
                    }
                }
            }
        }
        return String.format("closed cells within reach: %d, nearest %.1f cells away at %s; temperature here %.3f",
                count, near, which, temperature(s, x, z));
    }

    private static double temperature(MinecraftServer s, double x, double z) {
        final ServerLevel level = s.overworld();
        if (level == null) {
            return -1;
        }
        final DensityFunction temperature = level.getChunkSource().randomState().router().temperature();
        return com.gonk.atlas.world.RiverWater.aside(() -> temperature.compute(
                new DensityFunction.SinglePointContext((int) Math.floor(x), level.getSeaLevel(), (int) Math.floor(z))));
    }

    // Whether the lattice cell whose low corner is (x, z) closes its lattice point.
    private static boolean shut(MinecraftServer s, AtlasGeometry g, double x, double z) {
        final double half = Currents.CELL / 2.0;
        if (!AtlasGeometry.atSea(g.sample(x, z)) || !AtlasGeometry.atSea(g.sample(x + half, z))
                || !AtlasGeometry.atSea(g.sample(x, z + half)) || !AtlasGeometry.atSea(g.sample(x + half, z + half))) {
            return true;
        }
        // Nowhere near cold enough: no need to look closer.
        if (temperature(s, x + half, z + half) > ICE + 0.2) {
            return false;
        }
        int icy = 0;
        for (int a = 0; a < 4; a++) {
            for (int b = 0; b < 4; b++) {
                icy += temperature(s, x + (a + 0.5) * Currents.CELL / 4, z + (b + 0.5) * Currents.CELL / 4) < ICE ? 1 : 0;
            }
        }
        return icy >= FIELD;
    }

    private static Currents.Tile work(MinecraftServer s, AtlasGeometry g, int tx, int tz) {
        final Noise wide = new Noise(Hash.of(g.seed, 231));
        final Noise fine = new Noise(Hash.of(g.seed, 232));
        final int n = Currents.SIDE + 2 * MARGIN;
        final int a0 = tx * Currents.TILE - 1 - MARGIN;
        final int b0 = tz * Currents.TILE - 1 - MARGIN;
        final boolean[] shut = new boolean[n * n];
        boolean any = false;
        for (int a = 0; a < n; a++) {
            for (int b = 0; b < n; b++) {
                // The cell centred on the lattice point.
                final double x = (a0 + a) * (double) Currents.CELL;
                final double z = (b0 + b) * (double) Currents.CELL;
                shut[a * n + b] = shut(s, g, x - Currents.CELL / 2.0, z - Currents.CELL / 2.0);
                any |= shut[a * n + b];
            }
        }
        final float[] values = new float[Currents.SIDE * Currents.SIDE];
        for (int a = 0; a < Currents.SIDE; a++) {
            for (int b = 0; b < Currents.SIDE; b++) {
                double open = 1;
                if (any) {
                    double all = 0;
                    double closed = 0;
                    double allNear = 0;
                    double closedNear = 0;
                    for (int da = -MARGIN; da <= MARGIN; da++) {
                        for (int db = -MARGIN; db <= MARGIN; db++) {
                            final double r2 = (da * da + db * db) / (double) (MARGIN * MARGIN);
                            if (r2 >= 1) {
                                continue;
                            }
                            final boolean is = shut[(a + MARGIN + da) * n + b + MARGIN + db];
                            final double weight = (1 - r2) * (1 - r2);
                            all += weight;
                            closed += is ? weight : 0;
                            final double n2 = (da * da + db * db) / (double) (NEAR * NEAR);
                            if (n2 < 1) {
                                allNear += (1 - n2) * (1 - n2);
                                closedNear += is ? (1 - n2) * (1 - n2) : 0;
                            }
                        }
                    }
                    final double hard = Math.max(0, Math.min(1, 1 - closedNear / allNear / SPECK));
                    final double soft = Math.max(0, Math.min(1, 1 - closed / all / CROWDED));
                    open = hard * hard * (3 - 2 * hard) * soft * soft * (3 - 2 * soft);
                }
                final double x = (a0 + MARGIN + a) * (double) Currents.CELL;
                final double z = (b0 + MARGIN + b) * (double) Currents.CELL;
                final double noise = 1.6 * (0.8 * wide.sample(x / 20000, z / 20000) + 0.2 * fine.sample(x / 7000, z / 7000));
                values[a * Currents.SIDE + b] = (float) (open * noise);
            }
        }
        return new Currents.Tile(tx, tz, values);
    }
}
