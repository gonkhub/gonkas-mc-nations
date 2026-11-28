package com.gonk.atlas.world;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.geo.Hash;
import com.gonk.atlas.roll.RegionRolls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.WorldgenRandom;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;

// A region's extra features (#41): the "features" effect. After the chunk's own decoration and the
// region's supplied plants, each listed placed feature runs through its own placement (count,
// spread, heightmap, rarity) as if the biome had it, with vanilla's biome filter let through the
// way PlantRegions does. So "minecraft:forest_rock" scatters mossy boulders at its usual rate
// and "minecraft:forest_rock*3" at three times it.
//
//   "id"      once per chunk          "id*3"    three times per chunk
//   "id%25"   in a quarter of chunks  (both may be combined: "id*2%50")
//
// The chunk's centre decides the region, as for ores and plants. Seeded from the chunk and the
// feature, never from the decoration random, so adding a feature never shifts anything else.
public final class PresetFeatures {
    private record Entry(ResourceLocation id, int times, double chance) {
    }

    private static final Map<String, Entry> PARSED = new ConcurrentHashMap<>();
    private static volatile boolean warned;

    private PresetFeatures() {
    }

    public static void place(WorldGenLevel level, ChunkAccess chunk, ChunkGenerator generator) {
        final AtlasGeometry geometry = WorldgenState.geometry();
        final RegionRolls rolls = WorldgenState.rolls();
        if (geometry == null || rolls == null || level.getLevel().dimension() != Level.OVERWORLD) {
            return;
        }
        final ChunkPos cp = chunk.getPos();
        final AtlasGeometry.Sample s = RegionLookup.chunk(geometry, cp.x, cp.z);
        if (!s.land()) {
            return;
        }
        final List<String> features = rolls.roll(s.plate(), s.region()).effects().features();
        if (features.isEmpty()) {
            return;
        }
        final var registry = level.registryAccess().registryOrThrow(Registries.PLACED_FEATURE);
        final BlockPos origin = new BlockPos(cp.getMinBlockX(), level.getMinBuildHeight(), cp.getMinBlockZ());
        for (String raw : features) {
            final Entry e = PARSED.computeIfAbsent(raw, PresetFeatures::parse);
            if (e == null) {
                continue;
            }
            final PlacedFeature feature = registry.get(e.id());
            if (feature == null) {
                continue;
            }
            final long h = Hash.of(geometry.seed, cp.x, cp.z, e.id().hashCode());
            if (e.chance() < 1 && Hash.unit(Hash.mix(h)) >= e.chance()) {
                continue;
            }
            final WorldgenRandom random = new WorldgenRandom(new XoroshiroRandomSource(h));
            PlantRegions.setSupplying(true);
            try {
                for (int k = 0; k < e.times(); k++) {
                    feature.placeWithBiomeCheck(level, generator, random, origin);
                }
                RegionStats.count("feature " + e.id() + " placed");
            } catch (RuntimeException ex) {
                // A feature failing must never take chunk generation down with it.
                if (!warned) {
                    warned = true;
                    Atlas.LOGGER.error("[atlas] region feature {} failed in chunk {} (logged once)", e.id(), cp, ex);
                }
            } finally {
                PlantRegions.setSupplying(false);
            }
        }
    }

    private static Entry parse(String raw) {
        try {
            String s = raw;
            double chance = 1;
            int times = 1;
            final int pct = s.indexOf('%');
            if (pct >= 0) {
                chance = Double.parseDouble(s.substring(pct + 1)) / 100.0;
                s = s.substring(0, pct);
            }
            final int star = s.indexOf('*');
            if (star >= 0) {
                times = Math.max(1, Math.min(16, Integer.parseInt(s.substring(star + 1))));
                s = s.substring(0, star);
            }
            final ResourceLocation id = ResourceLocation.parse(s.trim());
            return new Entry(id, times, chance);
        } catch (RuntimeException ex) {
            Atlas.LOGGER.warn("[atlas] bad region feature entry '{}' - ignored", raw);
            return null;
        }
    }
}
