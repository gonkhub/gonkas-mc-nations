package com.gonk.atlas.world;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.AtlasConfig;
import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.geo.Hash;
import com.gonk.atlas.roll.RegionPresets;
import com.gonk.atlas.roll.RegionRolls;
import com.gonk.atlas.roll.RuleBook;
import com.gonk.atlas.roll.RuleSet;
import com.gonk.atlas.roll.SeaBook;
import com.gonk.atlas.roll.SeaRolls;
import com.gonk.atlas.server.SeaClimate;

import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.dimension.LevelStem;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;

// Installs the atlas into the overworld's generator, once per server start.
//
// WHY REBIND REGISTRY VALUES, NOT A DATAPACK OVERRIDE. Both files this needs to change are
// already overridden by other mods: Continents owns `density_function/overworld/continents`, and
// Cascades owns `noise_settings/overworld`, which is also where the temperature and humidity
// noise lives (inline, not as a separate file). A third override would have to copy their
// contents - Cascades is CC-BY-NC-ND, so an edited copy may not be shipped - and would then
// depend on resource-pack load order between three mods. Instead, after the datapacks have
// loaded and before any level exists, this WRAPS the two values in place:
//
//   minecraft:overworld/continents   ->  flat_cache(cache_2d(PlateContinents(<Continents' value>)))
//   the overworld's noise settings   ->  the same settings with temperature and vegetation
//                                         wrapped in RegionClimate, and (by default) ore veins off
//
// Holder.Reference#bindValue is made public by our access transformer. Every consumer reads
// these holders lazily - the noise router's references resolve when each level builds its
// RandomState, which happens in createLevels, after ServerAboutToStart - so all of them see the
// wrapped values. The registry is rebuilt from the datapacks on every server start, so the wrap
// is never applied twice; the instanceof checks below are only a guard.
public final class WorldgenHooks {
    private static final ResourceKey<DensityFunction> CONTINENTS = ResourceKey.create(
            Registries.DENSITY_FUNCTION, ResourceLocation.withDefaultNamespace("overworld/continents"));

    // Placed feature -> ore name, by identity, for the ore placement hook.
    private static volatile Map<PlacedFeature, String> oreFeatures = Map.of();
    // Placed feature -> plant, by identity, for the plant gate.
    private static volatile Map<PlacedFeature, RegionRolls.PlantDef> plantFeatures = Map.of();
    // Plant -> its placed features, resolved, for supplying it where the biome lacks it.
    private static volatile Map<RegionRolls.PlantDef, List<PlacedFeature>> plantPlaced = Map.of();
    // Configured feature -> the tree type it grows, by identity, for the tree gate.
    private static volatile Map<ConfiguredFeature<?, ?>, TreeRegions.Tree> treeFeatures = Map.of();
    // Tree type -> the configured feature grown in place of a tree the region lacks.
    private static volatile Map<RegionRolls.TreeDef, ConfiguredFeature<?, ?>> treeSubstitutes = Map.of();

    // Read once per server start: the supply and layout hooks run far too often to ask the
    // config each time.
    private static volatile boolean supplyPlants;

    private WorldgenHooks() {
    }

    static boolean supplyPlants() {
        return supplyPlants;
    }

    public static String oreFor(PlacedFeature feature) {
        return oreFeatures.get(feature);
    }

    public static RegionRolls.PlantDef plantFor(PlacedFeature feature) {
        return plantFeatures.get(feature);
    }

    public static List<PlacedFeature> placedFor(RegionRolls.PlantDef plant) {
        return plantPlaced.getOrDefault(plant, List.of());
    }

    public static TreeRegions.Tree treeFor(ConfiguredFeature<?, ?> feature) {
        return treeFeatures.get(feature);
    }

    public static ConfiguredFeature<?, ?> substituteFor(RegionRolls.TreeDef tree) {
        return treeSubstitutes.get(tree);
    }

    // The atlas seed is derived from the world seed, never the world seed itself: clients are
    // sent the atlas seed so their map can find regions, and it must not hand them the world
    // seed (which would let anyone compute every structure and diamond location).
    public static long atlasSeed(long worldSeed) {
        return Hash.mix(worldSeed ^ 0x41544C4153L);
    }

    public static void onServerAboutToStart(ServerAboutToStartEvent event) {
        final MinecraftServer server = event.getServer();
        final long seed = atlasSeed(server.getWorldData().worldGenOptions().seed());
        final AtlasGeometry geometry = new AtlasGeometry(seed, AtlasConfig.PLATE_SPACING.get(),
                AtlasConfig.LAND_CHANCE.get(), AtlasConfig.SEA_LAYOUT.get());
        final RegistryAccess access = server.registryAccess();
        final Registry<PlacedFeature> placed = access.registryOrThrow(Registries.PLACED_FEATURE);
        final Registry<ConfiguredFeature<?, ?>> configured = access.registryOrThrow(Registries.CONFIGURED_FEATURE);
        // The freeze (#39): continents that already have chunks keep the rules they were made with.
        final RuleSet current = RuleSet.fromConfig(RuleSet.CURRENT, RegionPresets.currentText());
        final RuleBook book = RuleBook.open(server, geometry, current,
                () -> RuleSet.fromConfig(RuleSet.LEGACY, RegionPresets.legacyText()));
        final RegionRolls rolls = RegionRolls.build(seed, placed::containsKey, configured::containsKey, book);
        // Seas (#58): their own freeze book, their climate read from the overworld once it exists.
        final SeaBook seaBook = SeaBook.open(server, geometry, SeaRolls.currentText());
        final SeaRolls seas = SeaRolls.build(seed, (i, j) -> SeaClimate.band(server, geometry, i, j),
                (i, j) -> {
                    final double[] at = geometry.seaAnchor(i, j);
                    return Math.hypot(at[0], at[1]);
                }, seaBook);
        // Sea depth (#59): seas explored before depth existed keep their floor.
        final com.gonk.atlas.roll.DepthBook depth = AtlasConfig.SEA_DEPTH.get()
                ? com.gonk.atlas.roll.DepthBook.open(server, geometry) : null;
        WorldgenState.set(geometry, rolls, seas, depth);
        RiverWater.start(server);
        com.gonk.atlas.server.CurrentField.start(server);
        geometry.rivers().store(RiverWater.store(server, seed));

        wrapContinents(access);
        wrapRidges(access);
        wrapClimate(access);
        indexOres(access, rolls);
        indexPlants(placed, rolls);
        indexTrees(access, placed, configured, rolls);
        supplyPlants = AtlasConfig.PLANTS_ENABLED.get() && AtlasConfig.PLANTS_SUPPLY.get();
        TerraBlenderLayout.start(geometry, AtlasConfig.LOCK_BIOME_LAYOUT.get());
        PresetBiomes.start(server);
        Atlas.LOGGER.info("[atlas] installed: plates {} blocks apart, land chance {}",
                geometry.spacing, geometry.landChance);
    }

    public static void onServerStopped(ServerStoppedEvent event) {
        WorldgenState.clear();
        RiverWater.start(null);
        com.gonk.atlas.server.CurrentField.start(null);
        RegionStats.reset();
        TerraBlenderLayout.start(null, false);
        PresetBiomes.start(null);
        supplyPlants = false;
        oreFeatures = Map.of();
        plantFeatures = Map.of();
        plantPlaced = Map.of();
        treeFeatures = Map.of();
        treeSubstitutes = Map.of();
    }

    private static void wrapContinents(RegistryAccess access) {
        final Optional<Holder.Reference<DensityFunction>> holder =
                access.registryOrThrow(Registries.DENSITY_FUNCTION).getHolder(CONTINENTS);
        if (holder.isEmpty()) {
            Atlas.LOGGER.error("[atlas] no {} density function - continents NOT installed", CONTINENTS.location());
            return;
        }
        final DensityFunction current = holder.get().value();
        if (current instanceof DensityFunctions.MarkerOrMarked m && m.wrapped() instanceof DensityFunctions.MarkerOrMarked m2
                && m2.wrapped() instanceof PlateContinents) {
            return;
        }
        holder.get().bindValue(DensityFunctions.flatCache(DensityFunctions.cache2d(new PlateContinents(current))));
    }

    // The old small rivers come off continents with great rivers (#100); see RiverlessRidges.
    private static final ResourceKey<DensityFunction> RIDGES = ResourceKey.create(
            Registries.DENSITY_FUNCTION, ResourceLocation.withDefaultNamespace("overworld/ridges"));

    private static void wrapRidges(RegistryAccess access) {
        final Optional<Holder.Reference<DensityFunction>> holder =
                access.registryOrThrow(Registries.DENSITY_FUNCTION).getHolder(RIDGES);
        if (holder.isEmpty()) {
            Atlas.LOGGER.error("[atlas] no {} density function - the old rivers stay", RIDGES.location());
            return;
        }
        final DensityFunction current = holder.get().value();
        if (current instanceof DensityFunctions.MarkerOrMarked m && m.wrapped() instanceof RiverlessRidges) {
            return;
        }
        final Optional<Holder.Reference<DensityFunction>> erosion = access.registryOrThrow(Registries.DENSITY_FUNCTION)
                .getHolder(ResourceKey.create(Registries.DENSITY_FUNCTION,
                        ResourceLocation.withDefaultNamespace("overworld/erosion")));
        if (erosion.isEmpty()) {
            Atlas.LOGGER.error("[atlas] no overworld/erosion density function - the old rivers stay");
            return;
        }
        holder.get().bindValue(DensityFunctions.flatCache(new RiverlessRidges(current,
                new DensityFunctions.HolderHolder(erosion.get()))));
        Atlas.LOGGER.info("[atlas] ridges wrapped ({}): no small rivers on continents with great rivers",
                current.getClass().getSimpleName());
    }

    private static void wrapClimate(RegistryAccess access) {
        final Registry<LevelStem> stems = access.registryOrThrow(Registries.LEVEL_STEM);
        final LevelStem overworld = stems.get(LevelStem.OVERWORLD);
        if (overworld == null || !(overworld.generator() instanceof NoiseBasedChunkGenerator noise)) {
            Atlas.LOGGER.error("[atlas] the overworld is not a noise generator - climate regions NOT installed");
            return;
        }
        final Holder<NoiseGeneratorSettings> holder = noise.generatorSettings();
        if (!(holder instanceof Holder.Reference<NoiseGeneratorSettings> ref)) {
            Atlas.LOGGER.error("[atlas] the overworld's noise settings are inline, not a registry entry - "
                    + "climate regions NOT installed");
            return;
        }
        final NoiseGeneratorSettings s = ref.value();
        final NoiseRouter r = s.noiseRouter();
        if (r.temperature() instanceof RegionClimate) {
            return;
        }
        final NoiseRouter router = new NoiseRouter(r.barrierNoise(), r.fluidLevelFloodednessNoise(),
                r.fluidLevelSpreadNoise(), r.lavaNoise(),
                DensityFunctions.flatCache(new RegionClimate(r.temperature(), true)),
                DensityFunctions.flatCache(new RegionClimate(r.vegetation(), false)),
                r.continents(), r.erosion(),
                new SeaDepthShift(r.depth(), DensityFunctions.flatCache(DensityFunctions.cache2d(SeaFloor.Sea.INSTANCE))),
                r.ridges(), seaCut(r.initialDensityWithoutJaggedness()),
                seaCut(r.finalDensity()), r.veinToggle(), r.veinRidged(), r.veinGap());
        final boolean veins = s.oreVeinsEnabled() && !AtlasConfig.DISABLE_ORE_VEINS.get();
        ref.bindValue(new NoiseGeneratorSettings(s.noiseSettings(), s.defaultBlock(), s.defaultFluid(),
                router, s.surfaceRule(), s.spawnTarget(), s.seaLevel(), s.disableMobGeneration(),
                s.aquifersEnabled(), veins, s.useLegacyRandomSource()));
    }

    // The sea floor cut (#59): a no-op wherever SeaFloor says OFF, so it is always installed.
    private static DensityFunction seaCut(DensityFunction f) {
        return new SeaCut(f, DensityFunctions.flatCache(DensityFunctions.cache2d(SeaFloor.INSTANCE)),
                DensityFunctions.flatCache(DensityFunctions.cache2d(RiverWater.Bank.INSTANCE)));
    }

    private static void indexOres(RegistryAccess access, RegionRolls rolls) {
        final Registry<PlacedFeature> features = access.registryOrThrow(Registries.PLACED_FEATURE);
        final Map<PlacedFeature, String> map = new IdentityHashMap<>();
        rolls.ores().forEach((name, def) -> {
            for (ResourceLocation id : def.features()) {
                final PlacedFeature f = features.get(id);
                if (f == null) {
                    Atlas.LOGGER.warn("[atlas] ore '{}' lists placed feature {}, which does not exist", name, id);
                } else {
                    map.put(f, name);
                }
            }
        });
        oreFeatures = map;
    }

    private static void indexPlants(Registry<PlacedFeature> features, RegionRolls rolls) {
        final Map<PlacedFeature, RegionRolls.PlantDef> map = new IdentityHashMap<>();
        final Map<RegionRolls.PlantDef, List<PlacedFeature>> placed = new HashMap<>();
        for (RegionRolls.PlantDef def : rolls.plants()) {
            final List<PlacedFeature> list = new ArrayList<>();
            for (ResourceLocation id : def.features()) {
                final PlacedFeature f = features.get(id);
                if (f != null) {
                    map.put(f, def);
                    list.add(f);
                }
            }
            placed.put(def, List.copyOf(list));
        }
        plantFeatures = map;
        plantPlaced = Map.copyOf(placed);
        Atlas.LOGGER.info("[atlas] {} wild plants in the region pool, {} placed features gated",
                rolls.plants().size(), map.size());
    }

    // FINDING TREES BY TRUNK. Vanilla, Biomes O' Plenty (big_tree, taiga_tree, twiglet_tree...),
    // Thaumaturge (compat_tree) and Places all use their own Feature classes, so "is a TreeFeature"
    // misses most of them. What they share is a `trunk_provider` field in their config. Each
    // configured feature is encoded to JSON ONCE here, at server start, and the first block name
    // under its trunk_provider is its tree type. The result is an identity map, so the hook in
    // ConfiguredFeature#place costs one map lookup and never touches JSON.
    //
    // Configured features written inline inside a placed feature are indexed too. Ones nested
    // deeper (an inline placed feature inside an inline random selector) are not, and are left
    // alone - Thaumaturge's magical-cave trees are the only known case.
    private static void indexTrees(RegistryAccess access, Registry<PlacedFeature> placed,
            Registry<ConfiguredFeature<?, ?>> configured, RegionRolls rolls) {
        final Map<ResourceLocation, RegionRolls.TreeDef> byTrunk = new HashMap<>();
        for (RegionRolls.TreeDef def : rolls.universalTrees()) {
            def.trunks().forEach(t -> byTrunk.put(t, def));
        }
        for (RegionRolls.TreeDef def : rolls.trees()) {
            def.trunks().forEach(t -> byTrunk.putIfAbsent(t, def));
        }
        final Map<ConfiguredFeature<?, ?>, TreeRegions.Tree> map = new IdentityHashMap<>();
        final Map<RegionRolls.TreeDef, ConfiguredFeature<?, ?>> subs = new HashMap<>();
        if (byTrunk.isEmpty()) {
            treeFeatures = map;
            treeSubstitutes = subs;
            return;
        }
        final DynamicOps<JsonElement> ops = access.createSerializationContext(JsonOps.INSTANCE);
        int failed = 0;
        for (Map.Entry<ResourceKey<ConfiguredFeature<?, ?>>, ConfiguredFeature<?, ?>> e : configured.entrySet()) {
            if (!indexTree(e.getValue(), e.getKey().location().getPath(), ops, byTrunk, map)) {
                failed++;
            }
        }
        for (PlacedFeature pf : placed) {
            if (pf.feature() instanceof Holder.Direct<ConfiguredFeature<?, ?>> direct) {
                indexTree(direct.value(), "", ops, byTrunk, map);
            }
        }
        for (RegionRolls.TreeDef def : rolls.universalTrees()) {
            if (def.substitute() != null) {
                subs.put(def, configured.get(def.substitute()));
            }
        }
        for (RegionRolls.TreeDef def : rolls.trees()) {
            if (def.substitute() != null) {
                subs.put(def, configured.get(def.substitute()));
            }
        }
        treeFeatures = map;
        treeSubstitutes = subs;
        Atlas.LOGGER.info("[atlas] {} tree types in the region pool ({} universal), {} configured features "
                + "recognised as trees ({} could not be encoded and are left alone)",
                rolls.trees().size(), rolls.universalTrees().size(), map.size(), failed);
    }

    // False only when the feature could not be encoded at all.
    private static boolean indexTree(ConfiguredFeature<?, ?> cf, String path, DynamicOps<JsonElement> ops,
            Map<ResourceLocation, RegionRolls.TreeDef> byTrunk, Map<ConfiguredFeature<?, ?>, TreeRegions.Tree> out) {
        final JsonElement json;
        try {
            json = ConfiguredFeature.DIRECT_CODEC.encodeStart(ops, cf).result().orElse(null);
        } catch (RuntimeException ex) {
            return false;
        }
        if (json == null) {
            return false;
        }
        if (!(json instanceof JsonObject o) || !(o.get("config") instanceof JsonObject config)
                || !(config.get("trunk_provider") instanceof JsonObject trunk)) {
            return true;
        }
        final String name = firstName(trunk);
        final ResourceLocation id = name == null ? null : ResourceLocation.tryParse(name);
        final RegionRolls.TreeDef def = id == null ? null : byTrunk.get(id);
        if (def != null) {
            out.put(cf, new TreeRegions.Tree(def, path.contains("bush")));
        }
        return true;
    }

    // The first "Name" string anywhere under a block state provider: covers simple, rotated and
    // weighted providers alike (for weighted ones, the first entry decides).
    private static String firstName(JsonElement e) {
        if (e instanceof JsonObject o) {
            if (o.get("Name") instanceof JsonPrimitive p && p.isString()) {
                return p.getAsString();
            }
            for (Map.Entry<String, JsonElement> c : o.entrySet()) {
                final String n = firstName(c.getValue());
                if (n != null) {
                    return n;
                }
            }
        } else if (e instanceof JsonArray a) {
            for (JsonElement c : a) {
                final String n = firstName(c);
                if (n != null) {
                    return n;
                }
            }
        }
        return null;
    }
}
