package com.gonk.atlas.world;

import com.gonk.atlas.geo.Rivers;
import com.mojang.serialization.MapCodec;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.DensityFunction;

// The parts of a great river (#100) that need the world: the natural height of the land its levels
// are read from, the bank that holds raised water in, and the water itself.
public final class RiverWater {
    private static volatile MinecraftServer server;
    // Set while natural() is reading the land: every river hook stands aside, so what comes back is
    // the ground as it would be with no rivers at all (and so the reading can never ask for the
    // very network it is being made for).
    private static final ThreadLocal<Boolean> RAW = ThreadLocal.withInitial(() -> false);

    private RiverWater() {
    }

    static void start(MinecraftServer s) {
        server = s;
    }

    static boolean ready() {
        final MinecraftServer s = server;
        return s != null && s.overworld() != null;
    }

    static boolean raw() {
        return RAW.get();
    }

    // The Y of the first free block above the natural ground at a column (under any water), to
    // within a few blocks.
    //
    // Read straight from the terrain's final density: the highest Y at which it is solid, stepping
    // down eight blocks at a time and then closing in. Asking the generator for a column's height
    // instead builds a whole noise chunk for every call, several milliseconds each, and a
    // continent's rivers need thousands of readings: the first version did that and stalled chunk
    // generation for minutes. (The generator's own quick estimate, the base density without
    // jaggedness, reads ten blocks and more under the real ground here, which made every river
    // sit that much deeper than it needed to.)
    private static final double SOLID = 0.0;
    private static final int TOP = 304;

    public static double natural(double x, double z) {
        final MinecraftServer s = server;
        final ServerLevel level = s == null ? null : s.overworld();
        if (level == null) {
            throw new IllegalStateException("[atlas] river levels asked for before the overworld exists");
        }
        final DensityFunction base = level.getChunkSource().randomState().router().finalDensity();
        final int bx = (int) Math.floor(x);
        final int bz = (int) Math.floor(z);
        final int bottom = level.getMinBuildHeight();
        RAW.set(true);
        try {
            int y = TOP;
            while (y > bottom && base.compute(new DensityFunction.SinglePointContext(bx, y, bz)) <= SOLID) {
                y -= 8;
            }
            // Solid at y, free at y + 8: the surface is in between.
            int free = y + 8;
            while (free > y + 1 && base.compute(new DensityFunction.SinglePointContext(bx, free - 1, bz)) <= SOLID) {
                free--;
            }
            return free;
        } finally {
            RAW.set(false);
        }
    }

    // The generator's own answer for the same column, with no rivers: slow, for checking natural().
    public static int exact(ServerLevel level, int x, int z) {
        RAW.set(true);
        try {
            return level.getChunkSource().getGenerator().getBaseHeight(x, z,
                    net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR_WG, level,
                    level.getChunkSource().randomState());
        } finally {
            RAW.set(false);
        }
    }

    // THE BANK as a density function: the height the ground is raised to beside a raised reach, or
    // far below the world where there is none. SeaCut applies it after the cut.
    public static final class Bank implements DensityFunction.SimpleFunction {
        public static final Bank INSTANCE = new Bank();
        public static final MapCodec<Bank> MAP_CODEC = MapCodec.unit(INSTANCE);
        public static final KeyDispatchDataCodec<Bank> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);
        public static final double NONE = -SeaFloor.OFF;

        private Bank() {
        }

        @Override
        public double compute(FunctionContext ctx) {
            final Rivers.At at = SeaFloor.river(ctx.blockX(), ctx.blockZ());
            return at == null ? NONE : at.bank();
        }

        @Override
        public double minValue() {
            return NONE;
        }

        @Override
        public double maxValue() {
            return 512;
        }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() {
            return CODEC;
        }
    }

    // THE WATER. At sea level the generator floods a river itself; above it nothing would, so
    // every column of a raised reach is filled here, from its water level down to the bed, before
    // the surface is laid (so the bed gets a riverbed, not turf). A column of the bank right at the
    // water's edge is filled too where the ground came out lower than the water, since terrain is
    // smoothed over four blocks and the channel's edge is not.
    //
    // THE FALLS. Where a column's neighbour belongs to a lower reach, its water from the lower
    // level up is open to the air on that side. Those blocks are marked for an update when the
    // chunk is finished, which is what sets them flowing: the fall pours on its own, from the
    // first time anyone sees it.
    // Whether a column is within two blocks of that reach's own water. The bank also runs along the
    // side of a lower reach's gorge below a fall, and water put there would hang on the cliff.
    private static boolean beside(int x, int z, double level) {
        for (int n = 0; n < 8; n++) {
            final int r = 1 + (n >> 2);
            final Rivers.At near = SeaFloor.river(x + ((n & 3) == 0 ? r : (n & 3) == 1 ? -r : 0),
                    z + ((n & 3) == 2 ? r : (n & 3) == 3 ? -r : 0));
            if (near != null && near.raised() && Math.abs(near.level() - level) < 0.5) {
                return true;
            }
        }
        return false;
    }

    public static void fill(ChunkAccess chunk) {
        if (WorldgenState.geometry() == null) {
            return;
        }
        final BlockState water = Blocks.WATER.defaultBlockState();
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        final int x0 = chunk.getPos().getMinBlockX();
        final int z0 = chunk.getPos().getMinBlockZ();
        final int bottom = chunk.getMinBuildHeight();
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                final int x = x0 + dx;
                final int z = z0 + dz;
                final Rivers.At at = SeaFloor.river(x, z);
                if (at == null) {
                    continue;
                }
                final double level;
                final double floor;
                if (at.raised()) {
                    level = at.level();
                    floor = at.target() - 3;
                } else if (!at.water() && at.bankLevel() > Rivers.SEA + 0.5 && at.bank() >= at.bankLevel() + 1.5
                        && beside(x, z, at.bankLevel())) {
                    level = at.bankLevel();
                    floor = level - 4;
                } else {
                    continue;
                }
                double low = level;
                for (int n = 0; n < 4; n++) {
                    final Rivers.At near = SeaFloor.river(x + (n == 0 ? 1 : n == 1 ? -1 : 0),
                            z + (n == 2 ? 1 : n == 3 ? -1 : 0));
                    if (near != null && near.water() && near.level() < low) {
                        low = near.level();
                    }
                }
                for (int y = (int) level - 1; y >= bottom && y >= floor; y--) {
                    final BlockState state = chunk.getBlockState(pos.set(x, y, z));
                    if (!state.isAir()) {
                        if (state.getFluidState().isEmpty()) {
                            break;
                        }
                        continue;
                    }
                    chunk.setBlockState(pos, water, false);
                    if (y >= low) {
                        chunk.markPosForPostprocessing(pos);
                    }
                }
            }
        }
    }
}
