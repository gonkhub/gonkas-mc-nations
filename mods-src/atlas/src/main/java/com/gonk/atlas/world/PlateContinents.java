package com.gonk.atlas.world;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.geo.ContinentShape;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

// Wraps the overworld's `continents` density function (Continents' own, as the pack ships it)
// so that land only exists inside Atlas's continents. The arithmetic is ContinentShape (pure,
// so it can be checked without a server); this class only feeds it c0 and the atlas sample.
//
// Every downstream user of `continents` (Cascades' terrain splines, the biome climate sampler,
// the aquifer) reads it through the same registry holder, so terrain, biomes and coastlines all
// agree with the layout.
public record PlateContinents(DensityFunction argument) implements DensityFunction {

    public static final MapCodec<PlateContinents> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            DensityFunction.HOLDER_HELPER_CODEC.fieldOf("argument").forGetter(PlateContinents::argument))
            .apply(i, PlateContinents::new));
    public static final KeyDispatchDataCodec<PlateContinents> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

    @Override
    public double compute(FunctionContext ctx) {
        final double c0 = argument.compute(ctx);
        final AtlasGeometry geometry = WorldgenState.geometry();
        if (geometry == null) {
            return c0;
        }
        final double c = ContinentShape.of(c0, geometry.sample(ctx.blockX(), ctx.blockZ()));
        return geometry.seaLayout < 2 ? c
                : ContinentShape.island(c, c0, geometry.islandLand(ctx.blockX(), ctx.blockZ()));
    }

    @Override
    public void fillArray(double[] array, ContextProvider provider) {
        provider.fillAllDirectly(array, this);
    }

    @Override
    public DensityFunction mapAll(Visitor visitor) {
        return visitor.apply(new PlateContinents(argument.mapAll(visitor)));
    }

    @Override
    public double minValue() {
        return Math.min(argument.minValue(), -1.5);
    }

    @Override
    public double maxValue() {
        return Math.max(argument.maxValue(), 1.5);
    }

    @Override
    public KeyDispatchDataCodec<? extends DensityFunction> codec() {
        return CODEC;
    }
}
