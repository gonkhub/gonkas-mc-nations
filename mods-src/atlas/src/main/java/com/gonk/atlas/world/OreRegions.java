package com.gonk.atlas.world;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.geo.Hash;
import com.gonk.atlas.roll.RegionRolls;

import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

// Decides how many times an ore's placed feature runs in a chunk, from the region the chunk is
// in. Called from PlacedFeatureMixin at the head of PlacedFeature#placeWithBiomeCheck, which is
// what ChunkGenerator#applyBiomeDecoration calls once per feature per chunk:
//
//   region did not roll the ore   0 times (or 1, with configured absentChance)
//   region rolled it              1 time, as vanilla
//   region rolled it abundant     abundantMultiplier times
//
// Running a feature N times multiplies everything about it - vein count, and for features that
// place on a chance, the chance - which is the simplest faithful reading of "spawns even more
// veins". Only the overworld is touched; nether gold and quartz keep their own features anyway.
public final class OreRegions {
    // Set while we re-enter placeWithBiomeCheck for the extra runs, so the hook passes through.
    private static final ThreadLocal<Boolean> REENTRY = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private OreRegions() {
    }

    // True while placeExtra is re-running a feature; the plant gate passes those through too.
    static boolean reentering() {
        return REENTRY.get();
    }

    // Returns how many times to run the feature: 1 means "do nothing special".
    public static int times(PlacedFeature feature, WorldGenLevel level, BlockPos origin) {
        if (REENTRY.get()) {
            return 1;
        }
        final String ore = WorldgenHooks.oreFor(feature);
        if (ore == null) {
            return 1;
        }
        final AtlasGeometry geometry = WorldgenState.geometry();
        final RegionRolls rolls = WorldgenState.rolls();
        if (geometry == null || rolls == null || level.getLevel().dimension() != Level.OVERWORLD) {
            return 1;
        }
        final AtlasGeometry.Sample s = geometry.sample(origin.getX() + 8, origin.getZ() + 8);
        RegionRolls.OrePick pick = null;
        if (s.plate() != null) {
            pick = rolls.roll(s.plate(), s.region()).ore(ore);
        }
        if (pick != null) {
            return pick.multiplier();
        }
        final double absent = rolls.oreAbsentChance(s.plate());
        if (absent <= 0) {
            return 0;
        }
        // Keyed by chunk and ore, not drawn from the decoration random, so this roll does not
        // shift every feature placed after it.
        final long h = Hash.of(geometry.seed, origin.getX() >> 4, origin.getZ() >> 4, ore.hashCode());
        return Hash.unit(h) < absent ? 1 : 0;
    }

    public static void placeExtra(PlacedFeature feature, WorldGenLevel level, ChunkGenerator generator,
            RandomSource random, BlockPos origin, int extra) {
        REENTRY.set(Boolean.TRUE);
        try {
            for (int k = 0; k < extra; k++) {
                feature.placeWithBiomeCheck(level, generator, random, origin);
            }
        } finally {
            REENTRY.set(Boolean.FALSE);
        }
    }
}
