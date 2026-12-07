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
        return at(ctx.blockX(), ctx.blockZ());
    }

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
