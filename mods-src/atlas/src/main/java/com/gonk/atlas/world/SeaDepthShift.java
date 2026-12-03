package com.gonk.atlas.world;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

// Keeps biomes right on a cut sea floor (#59). The noise router's `depth` is how far below the
// surface a point is, and biomes are picked by it: vanilla's depth falls 1/128 per block, so on a
// floor cut 36 blocks below the old one (about Y 32) every biome sample there read as underground
// and a cave biome could land on open seabed. Here depth is shifted back by the cut, so the new
// floor reads as the old floor did.
public record SeaDepthShift(DensityFunction argument, DensityFunction floor) implements DensityFunction {
    // The ocean floor before the cut: flat at about Y 32 everywhere (measured).
    static final double OLD_FLOOR = 32;

    public static final MapCodec<SeaDepthShift> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            DensityFunction.HOLDER_HELPER_CODEC.fieldOf("argument").forGetter(SeaDepthShift::argument),
            DensityFunction.HOLDER_HELPER_CODEC.fieldOf("floor").forGetter(SeaDepthShift::floor))
            .apply(i, SeaDepthShift::new));
    public static final KeyDispatchDataCodec<SeaDepthShift> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

    @Override
    public double compute(FunctionContext ctx) {
        final double depth = argument.compute(ctx);
        final double target = floor.compute(ctx);
        if (target >= SeaFloor.OFF || target >= OLD_FLOOR) {
            return depth;
        }
        return depth - (OLD_FLOOR - target) / 128.0;
    }

    @Override
    public void fillArray(double[] array, ContextProvider provider) {
        provider.fillAllDirectly(array, this);
    }

    @Override
    public DensityFunction mapAll(Visitor visitor) {
        return visitor.apply(new SeaDepthShift(argument.mapAll(visitor), floor.mapAll(visitor)));
    }

    @Override
    public double minValue() {
        return argument.minValue() - (OLD_FLOOR - com.gonk.atlas.geo.SeaDepth.LOWEST) / 128.0;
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
