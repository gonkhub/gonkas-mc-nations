package com.thee.the_e.freight;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.neoforged.fml.ModList;

// OCEAN CURRENTS SHAPE A VOYAGE (thee 1.60.0, #79). Atlas (#101) knows where the sea flows and
// how fast; a colony's boat sailing with a current gets there sooner, against one later, and the
// same crossing takes a different time each way.
//
// Plain arithmetic, no tuned factor: a boat makes 20 / boat_ticks_per_block blocks a second
// through the water, the water moves at Atlas's own speed, and along each stretch of the
// surveyed path the two add (the part of the flow that points along the heading). A boat is
// never held to less than a quarter of its own speed, so a path that happens to run up a current
// is slow, not endless. The path itself is not bent toward currents: it is the surveyed one.
//
// Atlas is read by name, with no build dependency either way: without it, or with its currents
// switched off, every voyage takes its still-water time.
public final class SeaCurrents {
    // Blocks between looks at the flow along the path. A current is some 300 blocks wide.
    private static final double STEP = 32.0D;
    private static final double SLOWEST = 0.25D;

    // Blocks a second at a place, {x, z}; null where nothing is known (still water).
    interface Flow {
        double[] at(double x, double z);
    }

    private record Known(int path, double tpb, double ratio) {
    }

    private static final Map<String, Known> RATIOS = new HashMap<>();
    private static MethodHandle atlas;
    private static boolean looked;

    private SeaCurrents() {
    }

    public static void clear() {
        RATIOS.clear();
    }

    // Time under way from `from`'s dock to `to`'s as a share of the still-water time: under 1
    // with the currents, over 1 against them, 1 with none.
    public static double ratio(MinecraftServer server, WaterRoutes routes, UUID from, UUID to, Level level,
            double ticksPerBlock) {
        if (level.dimension() != Level.OVERWORLD) {
            return 1.0D;
        }
        Flow flow = atlasFlow();
        if (flow == null) {
            return 1.0D;
        }
        List<BlockPos> path = routes.path(from, to);
        if (path.size() < 2) {
            return 1.0D;
        }
        String key = from + ">" + to;
        Known known = RATIOS.get(key);
        int hash = path.hashCode();
        if (known != null && known.path() == hash && known.tpb() == ticksPerBlock) {
            return known.ratio();
        }
        double ratio;
        try {
            ratio = ratio(path, 20.0D / Math.max(0.1D, ticksPerBlock), flow);
        } catch (RuntimeException e) {
            theE.LOGGER.warn("[{}] could not read ocean currents; voyages take their still-water time", theE.MODID, e);
            ratio = 1.0D;
        }
        RATIOS.put(key, new Known(hash, ticksPerBlock, ratio));
        return ratio;
    }

    static double ratio(List<BlockPos> path, double boatSpeed, Flow flow) {
        double still = 0.0D;
        double moving = 0.0D;
        for (int i = 0; i + 1 < path.size(); i++) {
            double ax = path.get(i).getX() + 0.5D;
            double az = path.get(i).getZ() + 0.5D;
            double dx = path.get(i + 1).getX() - path.get(i).getX();
            double dz = path.get(i + 1).getZ() - path.get(i).getZ();
            double length = Math.hypot(dx, dz);
            if (length < 1.0e-6D) {
                continue;
            }
            int pieces = Math.max(1, (int) Math.ceil(length / STEP));
            double piece = length / pieces;
            for (int p = 0; p < pieces; p++) {
                double t = (p + 0.5D) / pieces;
                double[] f = flow.at(ax + dx * t, az + dz * t);
                double along = f == null ? 0.0D : (f[0] * dx + f[1] * dz) / length;
                still += piece / boatSpeed;
                moving += piece / Math.max(boatSpeed * SLOWEST, boatSpeed + along);
            }
        }
        return still <= 0.0D ? 1.0D : moving / still;
    }

    // com.gonk.atlas.server.CurrentField.now(x, z): the flow there in blocks a second, worked out
    // on the spot; null when currents are off or the world has no Atlas layout.
    private static Flow atlasFlow() {
        if (!looked) {
            looked = true;
            if (ModList.get() != null && ModList.get().isLoaded("atlas")) {
                try {
                    atlas = MethodHandles.publicLookup().findStatic(
                            Class.forName("com.gonk.atlas.server.CurrentField"), "now",
                            MethodType.methodType(double[].class, double.class, double.class));
                } catch (ReflectiveOperationException e) {
                    theE.LOGGER.warn("[{}] this Atlas has no ocean currents to read: {}", theE.MODID, e.toString());
                }
            }
        }
        final MethodHandle handle = atlas;
        if (handle == null) {
            return null;
        }
        return (x, z) -> {
            try {
                return (double[]) handle.invokeExact(x, z);
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Throwable e) {
                throw new IllegalStateException(e);
            }
        };
    }
}
