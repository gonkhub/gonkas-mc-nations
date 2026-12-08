package com.gonk.atlas.world;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.geo.SeaDepth;
import com.gonk.atlas.roll.DepthBook;
import com.mojang.serialization.MapCodec;

import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

// The sea floor target Y per column (#59), or a huge value where atlas leaves the floor alone.
// Wrapped in flat_cache(cache_2d(...)) so it is worked out once per column. SeaCut reads it.
public final class SeaFloor implements DensityFunction.SimpleFunction {
    public static final SeaFloor INSTANCE = new SeaFloor();
    public static final MapCodec<SeaFloor> MAP_CODEC = MapCodec.unit(INSTANCE);
    public static final KeyDispatchDataCodec<SeaFloor> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);
    // What "untouched" looks like as a number: far above any build height.
    public static final double OFF = 4096;

    private SeaFloor() {
    }

    @Override
    public double compute(FunctionContext ctx) {
        final double sea = at(ctx.blockX(), ctx.blockZ());
        final com.gonk.atlas.geo.Rivers.At river = river(ctx.blockX(), ctx.blockZ());
        return river == null ? sea : Math.min(sea, river.target());
    }

    // The sea floor alone, without rivers: for SeaDepthShift, which only cares about floors far
    // deeper than any river bed. It matters which one that asks: depth is a climate parameter, so
    // every biome lookup anywhere computes it (a stronghold ring at world load, a /locate, an
    // explorer map), and through the full floor each of those worked out the whole river network
    // of whatever continent it landed on: eighteen seconds of it before the first chunk of a new
    // world.
    public static final class Sea implements DensityFunction.SimpleFunction {
        public static final Sea INSTANCE = new Sea();
        public static final MapCodec<Sea> MAP_CODEC = MapCodec.unit(INSTANCE);
        public static final KeyDispatchDataCodec<Sea> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

        private Sea() {
        }

        @Override
        public double compute(FunctionContext ctx) {
            return at(ctx.blockX(), ctx.blockZ());
        }

        @Override
        public double minValue() {
            return SeaFloor.INSTANCE.minValue();
        }

        @Override
        public double maxValue() {
            return OFF;
        }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() {
            return CODEC;
        }
    }

    // GREAT RIVERS (#100): the river cut at a column, or null. Only on continents generated under
    // rules that have rivers (RuleBook, #39): a continent with chunks from before keeps its land as
    // it is, so no river is ever cut off at the edge of an old chunk. Never on the starter continent.
    public static com.gonk.atlas.geo.Rivers.At river(double x, double z) {
        final AtlasGeometry g = WorldgenState.geometry();
        final com.gonk.atlas.roll.RegionRolls rolls = WorldgenState.rolls();
        if (g == null || rolls == null || RiverWater.raw()) {
            return null;
        }
        // The cut, the bank and the water each ask about the same column in turn.
        final Memo last = MEMO.get();
        if (last != null && last.x == x && last.z == z && last.g == g) {
            return last.at;
        }
        final AtlasGeometry.Sample s = g.sample(x, z);
        com.gonk.atlas.geo.Rivers.At at = null;
        if (s.plate() != null && s.keep() <= 0 && !AtlasGeometry.isIslands(s.plate())
                && rolls.features(s.plate()) >= com.gonk.atlas.roll.RuleSet.RIVERS) {
            // Working a network out takes seconds. Chunk generation, on its worker threads, waits
            // for it; the server thread never does (a region card, a self-test, a spawn search): it
            // sees the rivers of a continent only once they exist.
            final com.gonk.atlas.geo.Rivers.Network network = RiverWater.onServerThread()
                    ? g.rivers().ready(s.plate()) : g.rivers().network(s.plate(), RiverWater::natural);
            at = network == null ? null : network.at(x, z);
        }
        MEMO.set(new Memo(g, x, z, at));
        return at;
    }

    // The river's LAYOUT at a column, with every reach taken as sea level: for biome lookups. Working
    // out a continent's real levels reads the land thousands of times, and biome lookups come from
    // far away (a /locate, a structure search, an explorer map) long before anyone generates a chunk
    // there; they must not each cost seconds. Where a channel runs is the same either way. (Before
    // the overworld exists there is no land to read and so no layout: no river biomes yet.)
    public static com.gonk.atlas.geo.Rivers.At riverLayout(double x, double z) {
        final AtlasGeometry g = WorldgenState.geometry();
        final com.gonk.atlas.roll.RegionRolls rolls = WorldgenState.rolls();
        if (g == null || rolls == null || !RiverWater.ready()) {
            return null;
        }
        final AtlasGeometry.Sample s = g.sample(x, z);
        if (s.plate() == null || s.keep() > 0 || AtlasGeometry.isIslands(s.plate())
                || rolls.features(s.plate()) < com.gonk.atlas.roll.RuleSet.RIVERS) {
            return null;
        }
        return g.rivers().layout(s.plate(), RiverWater::natural).at(x, z);
    }

    private record Memo(AtlasGeometry g, double x, double z, com.gonk.atlas.geo.Rivers.At at) {
    }

    private static final ThreadLocal<Memo> MEMO = new ThreadLocal<>();

    public static double at(double x, double z) {
        final AtlasGeometry g = WorldgenState.geometry();
        final DepthBook book = WorldgenState.depth();
        if (g == null || book == null) {
            return OFF;
        }
        final double y = SeaDepth.floor(g, x, z, book::deepens, book::steep, book::trenchAnywhere);
        return y == SeaDepth.NONE ? OFF : y;
    }

    @Override
    public double minValue() {
        return SeaDepth.LOWEST;
    }

    @Override
    public double maxValue() {
        return OFF;
    }

    @Override
    public KeyDispatchDataCodec<? extends DensityFunction> codec() {
        return CODEC;
    }
}
