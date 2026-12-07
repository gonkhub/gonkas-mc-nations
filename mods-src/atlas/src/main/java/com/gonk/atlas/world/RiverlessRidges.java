package com.gonk.atlas.world;

import com.gonk.atlas.geo.AtlasGeometry;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

// Takes the old small rivers off continents that have great rivers (#100). Wraps the overworld's
// `ridges` density function - the "weirdness" noise. Terrain and biomes both read a river out of it
// where it passes through zero: the terrain splines sink a valley there and the biome table puts
// the river biome in it. Here the value is kept at least MIN away from zero on either side, so
// that band never occurs. Everything else the noise shapes reads it folded (by its distance from
// zero), so stepping from -MIN to +MIN leaves no seam in the land.
//
// Only on continents generated under rules that have great rivers, and eased off across the coast,
// so the open sea and every continent with chunks from before are exactly as they were.
public record RiverlessRidges(DensityFunction argument) implements DensityFunction {
    // The river band is |ridges| < 0.05.
    static final double MIN = 0.1;

    public static final MapCodec<RiverlessRidges> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            DensityFunction.HOLDER_HELPER_CODEC.fieldOf("argument").forGetter(RiverlessRidges::argument))
            .apply(i, RiverlessRidges::new));
    public static final KeyDispatchDataCodec<RiverlessRidges> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

    @Override
    public double compute(FunctionContext ctx) {
        final double w = argument.compute(ctx);
        if (w >= MIN || w <= -MIN) {
            return w;
        }
        final double min = MIN * strength(ctx.blockX(), ctx.blockZ());
        return w >= 0 ? Math.max(w, min) : Math.min(w, -min);
    }

    // 1 on the land of a continent with great rivers, falling to 0 just off its coast.
    static double strength(double x, double z) {
        final AtlasGeometry g = WorldgenState.geometry();
        final com.gonk.atlas.roll.RegionRolls rolls = WorldgenState.rolls();
        if (g == null || rolls == null) {
            return 0;
        }
        final AtlasGeometry.Sample s = g.sample(x, z);
        if (s.plate() == null || s.keep() > 0 || AtlasGeometry.isIslands(s.plate()) || s.d() >= 1.14
                || rolls.features(s.plate()) < com.gonk.atlas.roll.RuleSet.RIVERS) {
            return 0;
        }
        final double t = (1.14 - s.d()) / 0.12;
        return t >= 1 ? 1 : t * t * (3 - 2 * t);
    }

    @Override
    public void fillArray(double[] array, ContextProvider provider) {
        provider.fillAllDirectly(array, this);
    }

    @Override
    public DensityFunction mapAll(Visitor visitor) {
        return visitor.apply(new RiverlessRidges(argument.mapAll(visitor)));
    }

    @Override
    public double minValue() {
        return argument.minValue();
    }

    @Override
    public double maxValue() {
        return argument.maxValue();
    }

    @Override
    public KeyDispatchDataCodec<? extends DensityFunction> codec() {
        return CODEC;
    }
}
