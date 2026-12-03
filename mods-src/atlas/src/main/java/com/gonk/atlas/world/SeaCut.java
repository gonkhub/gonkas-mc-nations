package com.gonk.atlas.world;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

// Cuts terrain down to the sea floor target (#59): min(terrain, (floor - y) / 8). Above the target
// the second term is negative, so the column there is fluid; below it the term grows quickly and
// leaves the terrain (and its caves) as they were. Only ever removes ground. Applied to both the
// final density and the pre-jaggedness density the aquifer and surface estimate read, so the cut
// fills with sea water instead of being treated as an underground pocket.
public record SeaCut(DensityFunction argument, DensityFunction floor) implements DensityFunction {
    public static final MapCodec<SeaCut> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            DensityFunction.HOLDER_HELPER_CODEC.fieldOf("argument").forGetter(SeaCut::argument),
            DensityFunction.HOLDER_HELPER_CODEC.fieldOf("floor").forGetter(SeaCut::floor))
            .apply(i, SeaCut::new));
    public static final KeyDispatchDataCodec<SeaCut> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

    @Override
    public double compute(FunctionContext ctx) {
        final double terrain = argument.compute(ctx);
        final double target = floor.compute(ctx);
        if (target >= SeaFloor.OFF) {
            return terrain;
        }
        return Math.min(terrain, (target - ctx.blockY()) / 8.0);
    }

    @Override
    public void fillArray(double[] array, ContextProvider provider) {
        provider.fillAllDirectly(array, this);
    }

    @Override
    public DensityFunction mapAll(Visitor visitor) {
        return visitor.apply(new SeaCut(argument.mapAll(visitor), floor.mapAll(visitor)));
    }

    @Override
    public double minValue() {
        return Math.min(argument.minValue(), -64);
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
