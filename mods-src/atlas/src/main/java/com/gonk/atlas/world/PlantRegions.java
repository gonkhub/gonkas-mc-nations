package com.gonk.atlas.world;

import java.util.List;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.AtlasConfig;
import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.geo.Hash;
import com.gonk.atlas.roll.RegionRolls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeGenerationSettings;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

// Region wild plants. Two halves, because a region's biomes and its plant roll are independent:
//
// THE GATE (times). Every wild-plant placed feature in the plant pool runs through
// PlacedFeature#placeWithBiomeCheck, the same hook the ore roll uses. In a region that did not
// roll the plant it runs 0 times; rolled, once; rolled abundant, abundantMultiplier times. That
// alone would make the roll a lie in many regions: Farmer's Delight adds wild cabbages to
// beaches only, wild rice to wet biomes only, wild onions to biomes between 0.4 and 0.9
// temperature. A region could roll onions and have none of the biomes onions are added to.
//
// THE SUPPLY. So once a chunk is decorated (ChunkGeneratorMixin, at the tail of
// applyBiomeDecoration), each plant the region rolled whose features the chunk's biome does NOT
// carry is placed here, once (or abundantMultiplier times), through the plant's own placed
// feature - its own rarity, spread, heightmap and block checks, so it turns up at the same rate
// as where it is native and only where it can actually stand. The one check skipped is
// vanilla's BiomeFilter, which would refuse it for exactly the reason it is being supplied;
// BiomeFilterMixin lets it through while SUPPLYING is set.
//
// Neither half touches anything a player does: seeds from grass, loot, drops and anything planted
// grow as they always did. Only chunks generated with this in place are affected.
public final class PlantRegions {
    private static final ThreadLocal<Boolean> SUPPLYING = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static volatile boolean warned;

    private PlantRegions() {
    }

    // For PresetFeatures, which places through the same biome-check bypass.
    static void setSupplying(boolean on) {
        SUPPLYING.set(on);
    }

    public static boolean supplying() {
        return SUPPLYING.get();
    }

    // How many times to run a placed feature: 1 means "not a plant, or nothing special".
    public static int times(PlacedFeature feature, WorldGenLevel level, BlockPos origin) {
        final RegionRolls.PlantDef plant = WorldgenHooks.plantFor(feature);
        if (plant == null || OreRegions.reentering() || SUPPLYING.get()) {
            return 1;
        }
        final AtlasGeometry geometry = WorldgenState.geometry();
        final RegionRolls rolls = WorldgenState.rolls();
        if (geometry == null || rolls == null || level.getLevel().dimension() != Level.OVERWORLD) {
            return 1;
        }
        final AtlasGeometry.Sample s = RegionLookup.chunk(geometry, origin.getX() >> 4, origin.getZ() >> 4);
        if (s.plate() == null) {
            return 1;
        }
        final RegionRolls.PlantPick pick = rolls.roll(s.plate(), s.region()).plant(plant.name());
        RegionStats.count("plant " + plant.name() + (pick == null ? " blocked" : " allowed"));
        return pick == null ? 0 : pick.multiplier();
    }

    public static void supply(WorldGenLevel level, ChunkAccess chunk, ChunkGenerator generator) {
        final AtlasGeometry geometry = WorldgenState.geometry();
        final RegionRolls rolls = WorldgenState.rolls();
        if (geometry == null || rolls == null || !WorldgenHooks.supplyPlants()
                || level.getLevel().dimension() != Level.OVERWORLD) {
            return;
        }
        final ChunkPos cp = chunk.getPos();
        final AtlasGeometry.Sample s = RegionLookup.chunk(geometry, cp.x, cp.z);
        if (!s.land()) {
            return;
        }
        final List<RegionRolls.PlantPick> picks = rolls.roll(s.plate(), s.region()).plants();
        if (picks.isEmpty()) {
            return;
        }
        try {
            // Same origin vanilla decoration uses: the chunk's corner at the bottom of the world.
            final BlockPos origin = new BlockPos(cp.getMinBlockX(), level.getMinBuildHeight(), cp.getMinBlockZ());
            final int mx = cp.getMiddleBlockX();
            final int mz = cp.getMiddleBlockZ();
            final Holder<Biome> biome = level.getBiome(
                    new BlockPos(mx, level.getHeight(Heightmap.Types.WORLD_SURFACE_WG, mx, mz), mz));
            final BiomeGenerationSettings settings = generator.getBiomeGenerationSettings(biome);
            for (RegionRolls.PlantPick pick : picks) {
                final List<PlacedFeature> features = WorldgenHooks.placedFor(pick.plant());
                if (features.isEmpty() || nativeHere(settings, features)) {
                    continue;
                }
                // Seeded from the chunk and the plant, never drawn from the decoration random,
                // so supplying one plant never shifts anything else in the chunk.
                final WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(
                        Hash.of(geometry.seed, cp.x, cp.z, pick.plant().name().hashCode())));
                SUPPLYING.set(Boolean.TRUE);
                try {
                    for (int k = 0; k < pick.multiplier(); k++) {
                        final boolean placed = features.get(0).placeWithBiomeCheck(level, generator, random, origin);
                        RegionStats.count("plant " + pick.plant().name() + (placed ? " supplied" : " supply-tried"));
                    }
                } finally {
                    SUPPLYING.set(Boolean.FALSE);
                }
            }
        } catch (RuntimeException e) {
            // A plant failing to place must never take chunk generation down with it.
            if (!warned) {
                warned = true;
                Atlas.LOGGER.error("[atlas] supplying region plants failed in chunk {} (logged once)", cp, e);
            }
        }
    }

    private static boolean nativeHere(BiomeGenerationSettings settings, List<PlacedFeature> features) {
        for (PlacedFeature f : features) {
            if (settings.hasFeature(f)) {
                return true;
            }
        }
        return false;
    }
}
