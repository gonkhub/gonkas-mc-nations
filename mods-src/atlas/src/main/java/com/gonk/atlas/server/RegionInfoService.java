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
        // An island chain and its islands are named as islands (#98).
        final boolean isles = AtlasGeometry.isIslands(plate);
        final String continent = isles ? Names.chain(g.seed, plate.i(), plate.j())
                : Names.continent(g.seed, plate.i(), plate.j());
        String name = Names.region(g.seed, plate.i(), plate.j(), region, path);
        if (isles) {
            final AtlasGeometry.Island[] chain = g.islands(plate.i() - AtlasGeometry.ISLE, plate.j() - AtlasGeometry.ISLE);
            name = Names.island(g.seed, plate.i(), plate.j(), region, region < chain.length ? chain[region].r() : 300,
                    plate.temperature()[region]);
        }
        return new RegionInfo(plate.i(), plate.j(), region, continent, name,
                roll.stone() == null ? "" : roll.stone().id().toString(), List.copyOf(ores), List.copyOf(plants),
                List.copyOf(trees), List.copyOf(monsters), List.copyOf(creatures),
                roll.preset() == null ? "" : roll.preset().name(),
                roll.preset() == null ? "" : RegionPresets.tierName(roll.preset()), Names.kind(path),
                "", "", "", "", roll.traits(), roll.effects().hazards(), roll.effects().boons(),
                range == null ? -1 : range.min(), range == null ? -1 : range.max(),
                (float) roll.effects().monsterCap(), rolls.presets().frontier(plate).name());
    }

    // ---- seas (#58) ---------------------------------------------------------------------
    //
    // A sea's info rides the same packet as a region's, with region = RegionInfo.SEA and (i, j) the
    // sea's cell. `continent` is empty, `preset`/`tier` are the sea type, `kind` the water's
    // temperature ("Warm"), and the finder is the sea's. Stone, ores, plants and trees stay empty.

    private static final String[] WATER = {"Frozen", "Cold", "Temperate", "Lukewarm", "Warm"};

    //
    // Bodies (#70): a cell shows the name of the body of water it belongs to (SeaBodies), and the
    // card's sea type, water and hazards stay the cell's own, so one ocean can hold rime and
    // squalls. A rename and the finder are kept on the body's root cell. A cell renamed before
    // bodies existed keeps its name and stays apart from its body.
    //
    // Sea regions (#87): every cell is a sea region with a name, finder and rename of its own, and
    // a body of two cells or more is the ocean (or sea) they lie in, carried in `continent` the way
    // a land region carries its continent. A body of one cell is just that sea: no ocean line.
    private static final List<String> OCEAN = List.of("Ocean");
    private static final List<String> SEA = List.of("Sea");
    private static final List<String> STRAIT = List.of("Strait", "Sound", "Narrows");
    // An open body this many cells or more is an ocean.
    private static final int OCEAN_CELLS = 3;

    // The cell whose rename and finder a sea shows: its own if it was renamed apart, else its root.
    public static AtlasGeometry.Sea named(MinecraftServer server, AtlasGeometry g, AtlasGeometry.Sea sea) {
        if (sea.home()) {
            return sea;
        }
        final AtlasGeometry.Sea root = g.bodies().root(sea);
        if (!root.equals(sea) && AtlasNames.get(server).sea(sea.i(), sea.j()) != null) {
            return sea;
        }
        return root;
    }

    // Who found the sea as shown on its card: the named cell's finder, or else whoever found this
    // cell before it joined a body.
    public static AtlasNames.Finder seaFinder(MinecraftServer server, AtlasGeometry g, AtlasGeometry.Sea sea) {
        final AtlasNames names = AtlasNames.get(server);
        final AtlasGeometry.Sea named = named(server, g, sea);
        final AtlasNames.Finder f = names.seaFinder(named.i(), named.j());
        return f != null ? f : names.seaFinder(sea.i(), sea.j());
    }

    // Whether the cell lies in a body of two cells or more: an ocean with sea regions in it.
    public static boolean inOcean(AtlasGeometry g, AtlasGeometry.Sea sea) {
        return !sea.home() && g.bodies().members(g.bodies().root(sea)).size() >= 2;
    }

    // Who found the sea region: its own finder, else whoever found the cell before regions existed.
    public static AtlasNames.Finder seaRegionFinder(MinecraftServer server, AtlasGeometry.Sea sea) {
        final AtlasNames names = AtlasNames.get(server);
        final AtlasNames.Finder f = names.seaRegionFinder(sea.i(), sea.j());
        return f != null ? f : names.seaFinder(sea.i(), sea.j());
    }

    // Who found the ocean the cell lies in, null for a sea on its own.
    public static AtlasNames.Finder oceanFinder(MinecraftServer server, AtlasGeometry g, AtlasGeometry.Sea sea) {
        if (!inOcean(g, sea)) {
            return null;
        }
        final AtlasGeometry.Sea root = g.bodies().root(sea);
        return AtlasNames.get(server).seaFinder(root.i(), root.j());
    }

    public static RegionInfo sea(MinecraftServer server, AtlasGeometry.Sea sea) {
        final RegionInfo generated = generatedSea(server, sea);
        final AtlasNames names = AtlasNames.get(server);
        final AtlasGeometry g = WorldgenState.geometry();
        final boolean ocean = inOcean(g, sea);
        final AtlasGeometry.Sea root = ocean ? g.bodies().root(sea) : sea;
        // A name given before sea regions existed sits in `seas`: on a root it is the ocean's, on any
        // other cell (renamed apart from its body) or a sea on its own it is that sea's.
        String name = names.seaRegion(sea.i(), sea.j());
        if (name == null && (!ocean || !root.equals(sea))) {
            name = names.sea(sea.i(), sea.j());
        }
        final String oceanName = ocean ? names.sea(root.i(), root.j()) : null;
        final AtlasNames.Finder f = seaRegionFinder(server, sea);
        final AtlasNames.Finder of = ocean ? names.seaFinder(root.i(), root.j()) : null;
        if (name == null && oceanName == null && f == null && of == null) {
            return generated;
        }
        return generated.withNames(oceanName == null ? generated.continent() : oceanName,
                name == null ? generated.name() : name, of == null ? "" : of.name(),
                of == null ? "" : of.id().toString(), f == null ? "" : f.name(), f == null ? "" : f.id().toString());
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
        // A sea's `stone` is its seabed (#70), empty where the floor is the biome's own.
        final boolean ocean = inOcean(g, sea);
        final RegionInfo info = new RegionInfo(sea.i(), sea.j(), RegionInfo.SEA, ocean ? bodyName(g, sea) : "",
                ocean ? Names.sea(com.gonk.atlas.geo.Hash.of(g.seed, 311), sea.i(), sea.j(), type.nouns())
                        : bodyName(g, sea), com.gonk.atlas.world.SeaBed.shown(g, sea), List.of(), List.of(), List.of(),
                List.copyOf(monsters), List.copyOf(creatures), type.name(), SeaRolls.tierName(type),
                roll.temperature() < 0 ? "" : WATER[roll.temperature()], "", "", "", "", List.of(),
                roll.effects().hazards(), roll.effects().boons(), range == null ? -1 : range.min(),
                range == null ? -1 : range.max(), (float) roll.effects().monsterCap(), "");
        // Not kept until the sea's climate could be read; see SeaRolls#roll.
        if (sea.home() || roll.temperature() >= 0) {
            cache.put(key, info);
        }
        return info;
    }

    // The generated name of the body the cell belongs to: the root's proper name, and "Ocean" for a
    // large open body, a strait's word for a strait, or the root's sea-type noun as before.
    private static String bodyName(AtlasGeometry g, AtlasGeometry.Sea sea) {
        if (sea.home()) {
            return Names.sea(g.seed, sea.i(), sea.j(), WorldgenState.seas().roll(sea).type().nouns());
        }
        final com.gonk.atlas.geo.SeaBodies bodies = g.bodies();
        final AtlasGeometry.Sea root = bodies.root(sea);
        final List<String> nouns = switch (bodies.kind(root)) {
            case OPEN -> bodies.members(root).size() >= OCEAN_CELLS ? OCEAN
                    : bodies.members(root).size() >= 2 ? SEA : WorldgenState.seas().roll(root).type().nouns();
            case STRAIT -> STRAIT;
            // A body with sea regions in it is a Sea; a cell on its own keeps its sea-type noun.
            default -> bodies.members(root).size() >= 2 ? SEA : WorldgenState.seas().roll(root).type().nouns();
        };
        return Names.sea(g.seed, root.i(), root.j(), nouns);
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
                final int y = com.gonk.atlas.world.RiverWater.aside(() -> generator.getBaseHeight(x, z,
                        Heightmap.Types.WORLD_SURFACE_WG, level, level.getChunkSource().randomState()));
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
                final int y = com.gonk.atlas.world.RiverWater.aside(() -> level.getChunkSource().getGenerator()
                        .getBaseHeight(x, z, Heightmap.Types.WORLD_SURFACE_WG, level,
                                level.getChunkSource().randomState()));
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
