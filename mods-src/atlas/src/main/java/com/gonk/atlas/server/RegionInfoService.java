package com.gonk.atlas.server;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.net.RegionInfo;
import com.gonk.atlas.roll.Names;
import com.gonk.atlas.roll.RegionPresets;
import com.gonk.atlas.roll.RegionRolls;
import com.gonk.atlas.roll.SeaRolls;
import com.gonk.atlas.world.AtlasNames;
import com.gonk.atlas.world.WorldgenState;

import net.minecraft.core.Holder;
import net.minecraft.core.QuartPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.levelgen.Heightmap;

// Builds the RegionInfo for a region: names, stone, ores, plants, trees and mobs. The region's
// name ends in a noun that fits its main biome ("Varrow Pines"); the main biome is found by asking
// the overworld's real biome source at a grid of points inside the region and taking the most
// common answer that is not ocean, river or beach - so it is whatever actually generates there,
// Biomes O' Plenty and Thaumaturge included. The biome itself is not sent to players any more
// (see RegionInfo). Cached for the server's life.
//
// The cache holds the GENERATED info. Names an operator set with /atlas rename (AtlasNames) are
// laid over it on every read, so a rename shows at once without rebuilding anything.
public final class RegionInfoService {
    private static final Map<Long, RegionInfo> cache = new ConcurrentHashMap<>();
    private static volatile long cachedSeed;

    private RegionInfoService() {
    }

    // The region's info with any renamed continent or region name applied: what players see.
    public static RegionInfo info(MinecraftServer server, AtlasGeometry.Plate plate, int region) {
        final RegionInfo generated = generated(server, plate, region);
        final AtlasNames names = AtlasNames.get(server);
        final String continent = names.continent(plate.i(), plate.j());
        final String name = names.region(plate.i(), plate.j(), region);
        final AtlasNames.Finder cf = names.continentFinder(plate.i(), plate.j());
        final AtlasNames.Finder rf = names.regionFinder(plate.i(), plate.j(), region);
        if (continent == null && name == null && cf == null && rf == null) {
            return generated;
        }
        return generated.withNames(continent == null ? generated.continent() : continent,
                name == null ? generated.name() : name,
                cf == null ? "" : cf.name(), cf == null ? "" : cf.id().toString(),
                rf == null ? "" : rf.name(), rf == null ? "" : rf.id().toString());
    }

    // The info as generated from the seed, ignoring renames.
    public static RegionInfo generated(MinecraftServer server, AtlasGeometry.Plate plate, int region) {
        final AtlasGeometry g = WorldgenState.geometry();
        if (g.seed != cachedSeed) {
            cache.clear();
            cachedSeed = g.seed;
        }
        return cache.computeIfAbsent(RegionInfo.key(plate.i(), plate.j(), region),
                k -> build(server, g, plate, region));
    }

    private static RegionInfo build(MinecraftServer server, AtlasGeometry g, AtlasGeometry.Plate plate, int region) {
        final String biome = mainBiome(server.overworld(), g, plate, region);
        final RegionRolls rolls = WorldgenState.rolls();
        final String path = biome.contains(":") ? biome.substring(biome.indexOf(':') + 1) : biome;
        final RegionRolls.Roll roll = rolls.roll(plate, region);
        final List<RegionInfo.Entry> ores = new ArrayList<>();
        roll.ores().forEach(p -> ores.add(new RegionInfo.Entry(p.ore().icon().toString(), p.abundant())));
        final List<RegionInfo.Entry> plants = new ArrayList<>();
        roll.plants().forEach(p -> plants.add(new RegionInfo.Entry(p.plant().icon().toString(), p.abundant())));
        // Universal trees first, so the row always opens with the wood every region has.
        final List<RegionInfo.Entry> trees = new ArrayList<>();
        if (roll.universalTrees()) {
            rolls.universalTrees().forEach(t -> trees.add(new RegionInfo.Entry(t.trunks().get(0).toString(), false)));
        }
        roll.trees().forEach(t -> trees.add(new RegionInfo.Entry(t.trunks().get(0).toString(), false)));
        final List<RegionInfo.Entry> monsters = new ArrayList<>();
        roll.monsters().forEach(p -> monsters.add(new RegionInfo.Entry(p.mob().entity().toString(), p.abundant())));
        final List<RegionInfo.Entry> creatures = new ArrayList<>();
        roll.creatures().forEach(p -> creatures.add(new RegionInfo.Entry(p.mob().entity().toString(), p.abundant())));
        // Wanderers and intruders (#41) go in with the region's other mobs, by their category.
        for (net.minecraft.resources.ResourceLocation id : com.gonk.atlas.effects.Wanderers.ids(roll.effects())) {
            final var type = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.get(id);
            final boolean monster = type.getCategory() == net.minecraft.world.entity.MobCategory.MONSTER;
            final List<RegionInfo.Entry> into = monster ? monsters : creatures;
            if (into.stream().noneMatch(e -> e.id().equals(id.toString()))) {
                into.add(new RegionInfo.Entry(id.toString(), false));
            }
        }
        final LevelRange.Range range = LevelRange.of(server, plate, region);
        return new RegionInfo(plate.i(), plate.j(), region, Names.continent(g.seed, plate.i(), plate.j()),
                Names.region(g.seed, plate.i(), plate.j(), region, path),
                roll.stone() == null ? "" : roll.stone().id().toString(), List.copyOf(ores), List.copyOf(plants),
                List.copyOf(trees), List.copyOf(monsters), List.copyOf(creatures),
                roll.preset() == null ? "" : roll.preset().name(),
                roll.preset() == null ? "" : RegionPresets.tierName(roll.preset()), Names.kind(path),
                "", "", "", "", roll.traits(), roll.effects().hazards(), roll.effects().boons(),
                range == null ? -1 : range.min(), range == null ? -1 : range.max(),
                (float) roll.effects().monsterCap());
    }

    // ---- seas (#58) ---------------------------------------------------------------------
    //
    // A sea's info rides the same packet as a region's, with region = RegionInfo.SEA and (i, j) the
    // sea's cell. `continent` is empty, `preset`/`tier` are the sea type, `kind` the water's
    // temperature ("Warm"), and the finder is the sea's. Stone, ores, plants and trees stay empty.

    private static final String[] WATER = {"Frozen", "Cold", "Temperate", "Lukewarm", "Warm"};

    public static RegionInfo sea(MinecraftServer server, AtlasGeometry.Sea sea) {
        final RegionInfo generated = generatedSea(server, sea);
        final AtlasNames names = AtlasNames.get(server);
        final String name = names.sea(sea.i(), sea.j());
        final AtlasNames.Finder f = names.seaFinder(sea.i(), sea.j());
        if (name == null && f == null) {
            return generated;
        }
        return generated.withNames("", name == null ? generated.name() : name, "", "",
                f == null ? "" : f.name(), f == null ? "" : f.id().toString());
    }

    public static RegionInfo generatedSea(MinecraftServer server, AtlasGeometry.Sea sea) {
        final AtlasGeometry g = WorldgenState.geometry();
        if (g.seed != cachedSeed) {
            cache.clear();
            cachedSeed = g.seed;
        }
        final long key = RegionInfo.key(sea.i(), sea.j(), RegionInfo.SEA);
        final RegionInfo cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        final SeaRolls.Roll roll = WorldgenState.seas().roll(sea);
        final List<RegionInfo.Entry> monsters = new ArrayList<>();
        final List<RegionInfo.Entry> creatures = new ArrayList<>();
        for (net.minecraft.resources.ResourceLocation id : com.gonk.atlas.effects.Wanderers.ids(roll.effects())) {
            final var type = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.get(id);
            final boolean monster = type.getCategory() == net.minecraft.world.entity.MobCategory.MONSTER;
            final List<RegionInfo.Entry> into = monster ? monsters : creatures;
            if (into.stream().noneMatch(e -> e.id().equals(id.toString()))) {
                into.add(new RegionInfo.Entry(id.toString(), false));
            }
        }
        final LevelRange.Range range = LevelRange.ofSea(server, g, sea, roll.effects().danger());
        final SeaRolls.SeaType type = roll.type();
        final RegionInfo info = new RegionInfo(sea.i(), sea.j(), RegionInfo.SEA, "",
                Names.sea(g.seed, sea.i(), sea.j(), type.nouns()), "", List.of(), List.of(), List.of(),
                List.copyOf(monsters), List.copyOf(creatures), type.name(), SeaRolls.tierName(type),
                roll.temperature() < 0 ? "" : WATER[roll.temperature()], "", "", "", "", List.of(),
                roll.effects().hazards(), roll.effects().boons(), range == null ? -1 : range.min(),
                range == null ? -1 : range.max(), (float) roll.effects().monsterCap());
        // Not kept until the sea's climate could be read; see SeaRolls#roll.
        if (sea.home() || roll.temperature() >= 0) {
            cache.put(key, info);
        }
        return info;
    }

    // Every biome on the region's land, by share of a fine grid over the whole region (about 3,000
    // surface points). For /atlas biomes: measuring how mixed a region is, which the main biome
    // alone cannot show. Slow-ish (one noise column per point), so operators only.
    static Map<String, Integer> biomeMix(ServerLevel level, AtlasGeometry g, AtlasGeometry.Plate plate, int region) {
        final var generator = level.getChunkSource().getGenerator();
        final var source = generator.getBiomeSource();
        final Climate.Sampler sampler = level.getChunkSource().randomState().sampler();
        final Map<String, Integer> counts = new HashMap<>();
        for (double u = -1.1; u <= 1.1; u += 0.04) {
            for (double v = -1.1; v <= 1.1; v += 0.04) {
                final int x = (int) plate.worldX(u, v);
                final int z = (int) plate.worldZ(u, v);
                final AtlasGeometry.Sample s = g.sample(x, z);
                if (s.plate() != plate || s.region() != region || !s.land()) {
                    continue;
                }
                final int y = generator.getBaseHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, level,
                        level.getChunkSource().randomState());
                final Holder<Biome> biome = source.getNoiseBiome(QuartPos.fromBlock(x),
                        QuartPos.fromBlock(Math.max(y, level.getSeaLevel()) - 1), QuartPos.fromBlock(z), sampler);
                counts.merge(biome.unwrapKey().map(ResourceKey::location).map(Object::toString).orElse("unknown"), 1,
                        Integer::sum);
            }
        }
        return counts;
    }

    static String mainBiome(ServerLevel level, AtlasGeometry g, AtlasGeometry.Plate plate, int region) {
        final var source = level.getChunkSource().getGenerator().getBiomeSource();
        final Climate.Sampler sampler = level.getChunkSource().randomState().sampler();
        final Map<String, Integer> votes = new HashMap<>();
        final Map<String, Integer> fallback = new HashMap<>();
        final double su = plate.seedU()[region];
        final double sv = plate.seedV()[region];
        for (int a = -4; a <= 4; a++) {
            for (int b = -4; b <= 4; b++) {
                final double u = su + a * 0.07;
                final double v = sv + b * 0.07;
                final int x = (int) plate.worldX(u, v);
                final int z = (int) plate.worldZ(u, v);
                final AtlasGeometry.Sample s = g.sample(x, z);
                if (s.plate() != plate || s.region() != region || !s.land()) {
                    continue;
                }
                // At the generator's surface height, not a fixed Y: a fixed Y lands in cave biomes
                // (lush caves, glowing grotto) under hills. getBaseHeight runs the noise for one
                // column without generating a chunk.
                final int y = level.getChunkSource().getGenerator().getBaseHeight(x, z,
                        Heightmap.Types.WORLD_SURFACE_WG, level, level.getChunkSource().randomState());
                final Holder<Biome> biome = source.getNoiseBiome(QuartPos.fromBlock(x),
                        QuartPos.fromBlock(Math.max(y, level.getSeaLevel()) - 1), QuartPos.fromBlock(z), sampler);
                final String id = biome.unwrapKey().map(ResourceKey::location).map(Object::toString).orElse("unknown");
                fallback.merge(id, 1, Integer::sum);
                if (!biome.is(BiomeTags.IS_OCEAN) && !biome.is(BiomeTags.IS_RIVER) && !biome.is(BiomeTags.IS_BEACH)) {
                    votes.merge(id, 1, Integer::sum);
                }
            }
        }
        final Map<String, Integer> pick = votes.isEmpty() ? fallback : votes;
        return pick.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey)
                .orElse("minecraft:plains");
    }
}
