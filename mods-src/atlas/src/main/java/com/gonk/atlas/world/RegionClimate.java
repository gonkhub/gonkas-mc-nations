package com.gonk.atlas.world;

import com.gonk.atlas.geo.AtlasGeometry;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.world.level.levelgen.DensityFunction;

// Replaces the overworld's temperature or humidity ("vegetation") noise on land with the climate
// its region rolled. Within a region the value stays inside one of vanilla's five bands, so
// biome selection sees one temperature and one humidity column across the whole region, and the
// biome only changes where terrain does (coast, peaks, rivers, plateaus). That is how a
// continent ends up with three or four biomes instead of every biome.
//
// The original noise is kept as a small wobble inside the band, so the band edges don't look
// stamped. At sea (d > 1.05) the original noise is used, which keeps warm, cold and frozen
// oceans where vanilla would put them - except that sea freezes less (SeaIce, #70).
public record RegionClimate(DensityFunction argument, boolean temperature) implements DensityFunction {

    public static final MapCodec<RegionClimate> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            DensityFunction.HOLDER_HELPER_CODEC.fieldOf("argument").forGetter(RegionClimate::argument),
            Codec.BOOL.fieldOf("temperature").forGetter(RegionClimate::temperature))
            .apply(i, RegionClimate::new));
    public static final KeyDispatchDataCodec<RegionClimate> CODEC = KeyDispatchDataCodec.of(MAP_CODEC);

    @Override
    public double compute(FunctionContext ctx) {
        final double original = argument.compute(ctx);
        final AtlasGeometry geometry = WorldgenState.geometry();
        if (geometry == null) {
            return original;
        }
        final AtlasGeometry.Sample s = geometry.sample(ctx.blockX(), ctx.blockZ());
        if (s.plate() == null || s.d() > 1.05) {
            return temperature ? SeaIce.temperature(geometry, ctx.blockX(), ctx.blockZ(), s, original) : original;
        }
        final var rolls = WorldgenState.rolls();
        // Through the rolls, so a region preset's climate (if it sets one) is the one generated.
        final int band = rolls == null
                ? (temperature ? s.plate().temperature()[s.region()] : s.plate().humidity()[s.region()])
                : (temperature ? rolls.temperature(s.plate(), s.region()) : rolls.humidity(s.plate(), s.region()));
        final double centre = temperature ? AtlasGeometry.TEMPERATURE_CENTRE[band] : AtlasGeometry.HUMIDITY_CENTRE[band];
        final double half = temperature ? AtlasGeometry.TEMPERATURE_HALF[band] : AtlasGeometry.HUMIDITY_HALF[band];
        final double wobble = Math.max(-1, Math.min(1, original));
        return centre + half * 0.55 * wobble;
    }

    @Override
    public void fillArray(double[] array, ContextProvider provider) {
        provider.fillAllDirectly(array, this);
    }

    @Override
    public DensityFunction mapAll(Visitor visitor) {
        return visitor.apply(new RegionClimate(argument.mapAll(visitor), temperature));
    }

    @Override
    public double minValue() {
        return Math.min(argument.minValue(), -1.0);
    }

    @Override
    public double maxValue() {
        return Math.max(argument.maxValue(), 1.0);
    }

    @Override
    public KeyDispatchDataCodec<? extends DensityFunction> codec() {
        return CODEC;
    }
}
