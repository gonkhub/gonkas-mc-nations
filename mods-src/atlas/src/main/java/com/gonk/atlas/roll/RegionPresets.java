package com.gonk.atlas.roll;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.geo.Hash;

import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;

// REGION PRESETS (#10). Some regions roll a preset: a theme that steers the whole region -
// its climate, which biomes it may use, and what its stone, ore, mob, plant, tree and structure
// rolls draw from. Most regions roll no preset and stay pure random rolls, side effects and all.
//
// WHERE THEY COME FROM. config/atlas-presets.json when it exists, otherwise the defaults in the
// jar (atlas/region_presets.json). Same format; copy the jar's file out to start editing. A
// continent that already has chunks keeps the presets it was generated with (RuleBook, #39), so
// editing this only ever changes continents nobody has reached.
//
// THE ROLL. A stream of its own (stream 8), so adding presets never changes any other roll of a
// region that rolled none. `chance` decides whether a region gets one at all; then a tier is
// picked by the tier weights, then a preset inside the tier by its own weight. Presets whose
// `requires` mods are missing are left out of the draw.
//
// THE STARTER CONTINENT, plate (0, 0), never rolls a preset. Everyone has built on it.
//
// WHAT A PRESET MAY SET. Every field is optional; one left out keeps the region's normal roll
// for that part (drawn with the preset's climate, if it sets one).
//   temperature, humidity   climate band 0..4, as the region roll uses (0 frozen/arid, 4 hot/wet)
//   biomes                  biome ids or #tags the region may use; any other biome is swapped for
//                           the allowed biome nearest in climate. Cave biomes are kept.
//   keepWater               default true: oceans and rivers stay as generated
//   stones                  block ids, one picked per region
//   ores                    ore names from the ore definitions ("name!" = abundant)
//   monsters, creatures     entries in the mob pool's format (",abundant" as an extra tag)
//   onlyMobs                drop every other natural mob of those categories, modded ones too
//   plants, trees           names from the plant and tree pools ("name!" = abundant plant)
//   oak                     default true: the universal tree grows here
//   structuresOnly          ids or #tags: only these structures start in the region
//   structuresBlock         ids or #tags: these never start in the region
//   requires                mod ids that must be installed for the preset to roll
public final class RegionPresets {
    public record Preset(String id, String name, String tier, int weight, Integer temperature, Integer humidity,
            List<String> biomes, boolean keepWater, List<String> stones, List<String> ores, List<String> monsters,
            List<String> creatures, boolean onlyMobs, List<String> plants, List<String> trees, boolean oak,
            List<String> structuresOnly, List<String> structuresBlock, Effects effects, int frontier) {
    }

    // A region trait (#41): a small modifier an ordinary region (one with no preset) can roll, on
    // continents generated under atlas 1.6.0 or later. `climate` takes the pool's climate tags
    // (hot, cold, wet, dry, temperate, nothot, notcold); all must hold.
    // `frontier` is the lowest frontier tier the trait rolls in (0: anywhere), as for a preset.
    public record Trait(String id, String name, int weight, java.util.Set<String> climate, Effects effects,
            int frontier) {
    }

    // FRONTIER TIERS (#99). A continent's tier comes from how far its centre lies from the world's
    // origin: the "frontier" list gives each tier's name and the distance it starts at, nearest
    // first. Inside the first distance a continent has no tier (level 0) and rolls as the file's
    // top-level numbers say. A tier may set its own `chance`, `tiers` weights, `traitCounts` and
    // `intruderChance` (each falls back to the top-level one), and `oreAbundant`, which multiplies
    // the chance that a rolled ore comes up abundant. A preset or trait with "frontier": n only
    // rolls on continents of tier n or beyond. Island chains have tiers as continents do.
    public record Frontier(int level, String name, double from, double chance, Map<String, Integer> tiers,
            List<Integer> traitCounts, double intruderChance, double oreAbundant) {
    }

    private static final String FILE = "atlas-presets.json";
    private static final String DEFAULTS = "/atlas/region_presets.json";
    // The presets as atlas 1.5.0 shipped them: what every continent generated before 1.6.0 keeps.
    private static final String LEGACY = "/atlas/region_presets_v1.json";

    private final long seed;
    private final double chance;
    private final Map<String, Integer> tierWeights;
    private final Map<String, List<Preset>> byTier;
    private final List<Preset> all;
    private final List<String> structureExempt;
    private final List<Trait> traits;
    private final List<Integer> traitCounts;
    private final double intruderChance;
    private final double intruderRate;
    private final List<String> intruderPool;
    private final List<Frontier> frontier;
    private final Frontier home;
    // Values are Optional-like: NONE for "no preset", since ConcurrentHashMap takes no nulls.
    private final ConcurrentHashMap<Long, Object> cache = new ConcurrentHashMap<>();
    private static final Object NONE = new Object();
    // Set on the current rules' presets only: sends a frozen continent to the presets it keeps (#39).
    private volatile Function<AtlasGeometry.Plate, RegionPresets> router;

    public RegionPresets(long seed, JsonObject root) {
        this.seed = seed;
        this.chance = root.has("chance") ? root.get("chance").getAsDouble() : 0.0;
        this.tierWeights = new LinkedHashMap<>();
        if (root.get("tiers") instanceof JsonObject t) {
            t.entrySet().forEach(e -> tierWeights.put(e.getKey(), e.getValue().getAsInt()));
        }
        this.structureExempt = strings(root, "structureExempt");
        this.byTier = new LinkedHashMap<>();
        final List<Preset> list = new ArrayList<>();
        if (root.get("presets") instanceof JsonArray arr) {
            for (JsonElement e : arr) {
                try {
                    final Preset p = parse(e.getAsJsonObject());
                    if (p == null) {
                        continue;
                    }
                    if (!tierWeights.containsKey(p.tier())) {
                        Atlas.LOGGER.warn("[atlas] preset '{}' names tier '{}', which has no weight - skipped",
                                p.id(), p.tier());
                        continue;
                    }
                    list.add(p);
                    byTier.computeIfAbsent(p.tier(), k -> new ArrayList<>()).add(p);
                } catch (RuntimeException ex) {
                    Atlas.LOGGER.warn("[atlas] bad region preset {} - ignored ({})", e, ex.toString());
                }
            }
        }
        this.all = List.copyOf(list);
        final List<Trait> tl = new ArrayList<>();
        if (root.get("traits") instanceof JsonArray arr) {
            for (JsonElement e : arr) {
                try {
                    final JsonObject o = e.getAsJsonObject();
                    final String id = o.get("id").getAsString();
                    tl.add(new Trait(id, o.has("name") ? o.get("name").getAsString() : id,
                            o.has("weight") ? Math.max(0, o.get("weight").getAsInt()) : 1,
                            java.util.Set.copyOf(strings(o, "climate")), Effects.parse(o),
                            o.has("frontier") ? Math.max(0, o.get("frontier").getAsInt()) : 0));
                } catch (RuntimeException ex) {
                    Atlas.LOGGER.warn("[atlas] bad region trait {} - ignored ({})", e, ex.toString());
                }
            }
        }
        this.traits = List.copyOf(tl);
        final List<Integer> counts = new ArrayList<>();
        if (root.get("traitCounts") instanceof JsonArray a) {
            a.forEach(e -> counts.add(Math.max(0, e.getAsInt())));
        }
        this.traitCounts = List.copyOf(counts);
        if (root.get("intruders") instanceof JsonObject in) {
            this.intruderChance = in.has("chance") ? in.get("chance").getAsDouble() : 0;
            this.intruderRate = in.has("rate") ? in.get("rate").getAsDouble() : 0;
            this.intruderPool = strings(in, "pool");
        } else {
            this.intruderChance = 0;
            this.intruderRate = 0;
            this.intruderPool = List.of();
        }
        this.home = new Frontier(0, "", 0, chance, tierWeights, traitCounts, intruderChance, 1);
        final List<Frontier> fl = new ArrayList<>();
        if (root.get("frontier") instanceof JsonArray arr) {
            for (JsonElement e : arr) {
                try {
                    final JsonObject o = e.getAsJsonObject();
                    Map<String, Integer> tw = tierWeights;
                    if (o.get("tiers") instanceof JsonObject t) {
                        final Map<String, Integer> m = new LinkedHashMap<>();
                        t.entrySet().forEach(x -> m.put(x.getKey(), x.getValue().getAsInt()));
                        tw = m;
                    }
                    List<Integer> tc = traitCounts;
                    if (o.get("traitCounts") instanceof JsonArray a) {
                        final List<Integer> c = new ArrayList<>();
                        a.forEach(x -> c.add(Math.max(0, x.getAsInt())));
                        tc = List.copyOf(c);
                    }
                    fl.add(new Frontier(0, o.get("name").getAsString(), o.get("from").getAsDouble(),
                            o.has("chance") ? o.get("chance").getAsDouble() : chance, tw, tc,
                            o.has("intruderChance") ? o.get("intruderChance").getAsDouble() : intruderChance,
                            o.has("oreAbundant") ? Math.max(0, o.get("oreAbundant").getAsDouble()) : 1));
                } catch (RuntimeException ex) {
                    Atlas.LOGGER.warn("[atlas] bad frontier tier {} - ignored ({})", e, ex.toString());
                }
            }
        }
        fl.sort(java.util.Comparator.comparingDouble(Frontier::from));
        final List<Frontier> levelled = new ArrayList<>();
        for (Frontier t : fl) {
            levelled.add(new Frontier(levelled.size() + 1, t.name(), t.from(), t.chance(), t.tiers(), t.traitCounts(),
                    t.intruderChance(), t.oreAbundant()));
        }
        this.frontier = List.copyOf(levelled);
        Atlas.LOGGER.info("[atlas] {} region presets loaded, preset chance {}, {} frontier tiers", all.size(), chance,
                frontier.size());
    }

    // The presets text new continents use: config/atlas-presets.json when it exists, else the jar's.
    public static String currentText() {
        return load(DEFAULTS);
    }

    // The presets text continents from before atlas 1.6.0 were generated with: the config file
    // when there is one (it was in use then too), else 1.5.0's defaults.
    public static String legacyText() {
        return load(LEGACY);
    }

    private static String load(String resource) {
        final Path file = FMLPaths.CONFIGDIR.get().resolve(FILE);
        try {
            if (Files.exists(file)) {
                Atlas.LOGGER.warn("[atlas] {} overrides the jar's region presets, for new AND old continents",
                        file);
                try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    return JsonParser.parseReader(r).getAsJsonObject().toString();
                }
            }
            try (InputStream in = RegionPresets.class.getResourceAsStream(resource)) {
                if (in == null) {
                    Atlas.LOGGER.error("[atlas] {} is missing from the jar - no region presets", resource);
                    return "{}";
                }
                return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject()
                        .toString();
            }
        } catch (Exception e) {
            Atlas.LOGGER.error("[atlas] could not read region presets - none will roll", e);
            return "{}";
        }
    }

    void route(Function<AtlasGeometry.Plate, RegionPresets> router) {
        this.router = router;
    }

    private static Preset parse(JsonObject o) {
        for (String mod : strings(o, "requires")) {
            if (!ModList.get().isLoaded(mod)) {
                Atlas.LOGGER.info("[atlas] preset '{}' needs {}, which is not installed - skipped",
                        o.get("id").getAsString(), mod);
                return null;
            }
        }
        final String id = o.get("id").getAsString();
        return new Preset(id, o.has("name") ? o.get("name").getAsString() : id,
                o.has("tier") ? o.get("tier").getAsString() : "common",
                o.has("weight") ? Math.max(0, o.get("weight").getAsInt()) : 1,
                band(o, "temperature"), band(o, "humidity"), strings(o, "biomes"),
                !o.has("keepWater") || o.get("keepWater").getAsBoolean(), strings(o, "stones"), strings(o, "ores"),
                strings(o, "monsters"), strings(o, "creatures"),
                o.has("onlyMobs") && o.get("onlyMobs").getAsBoolean(), strings(o, "plants"), strings(o, "trees"),
                !o.has("oak") || o.get("oak").getAsBoolean(), strings(o, "structuresOnly"),
                strings(o, "structuresBlock"), Effects.parse(o),
                o.has("frontier") ? Math.max(0, o.get("frontier").getAsInt()) : 0);
    }

    private static Integer band(JsonObject o, String key) {
        return o.has(key) ? Math.max(0, Math.min(4, o.get(key).getAsInt())) : null;
    }

    private static List<String> strings(JsonObject o, String key) {
        if (!(o.get(key) instanceof JsonArray a)) {
            return List.of();
        }
        final List<String> out = new ArrayList<>();
        a.forEach(e -> out.add(e.getAsString().trim()));
        return List.copyOf(out);
    }

    public List<Preset> all() {
        return all;
    }

    public List<String> structureExempt() {
        return structureExempt;
    }

    public static boolean starter(AtlasGeometry.Plate plate) {
        return plate.i() == 0 && plate.j() == 0;
    }

    // The frontier tier a continent belongs to under the rules it was generated with; level 0 with
    // an empty name for the starter continent and everything inside the first tier's distance.
    public Frontier frontier(AtlasGeometry.Plate plate) {
        final Function<AtlasGeometry.Plate, RegionPresets> r = router;
        if (r != null) {
            final RegionPresets other = r.apply(plate);
            if (other != this) {
                return other.frontier(plate);
            }
        }
        if (starter(plate)) {
            return home;
        }
        final double d = Math.hypot(plate.cx(), plate.cz());
        Frontier out = home;
        for (Frontier t : frontier) {
            if (d >= t.from()) {
                out = t;
            }
        }
        return out;
    }

    public List<Frontier> frontierTiers() {
        return frontier;
    }

    // The preset a region rolled, or null.
    public Preset at(AtlasGeometry.Plate plate, int region) {
        final Function<AtlasGeometry.Plate, RegionPresets> r = router;
        if (r != null) {
            final RegionPresets other = r.apply(plate);
            if (other != this) {
                return other.at(plate, region);
            }
        }
        if (starter(plate) || all.isEmpty() || chance <= 0) {
            return null;
        }
        final Object v = cache.computeIfAbsent(Hash.of(plate.i(), plate.j(), region), k -> {
            final Preset p = draw(plate, region);
            return p == null ? NONE : p;
        });
        return v == NONE ? null : (Preset) v;
    }

    private Preset draw(AtlasGeometry.Plate plate, int region) {
        final Hash.Seq rng = new Hash.Seq(Hash.of(seed, 8, plate.i(), plate.j()) ^ Hash.mix(region + 101));
        final Frontier f = frontier(plate);
        if (rng.nextDouble() >= f.chance()) {
            return null;
        }
        // Only tiers that have a preset in them take part, so a tier with every preset skipped
        // (its mods missing, or kept for a farther frontier) never turns a preset roll into nothing.
        final Map<String, List<Preset>> open = new LinkedHashMap<>();
        byTier.forEach((tier, list) -> {
            final List<Preset> ok = list.stream().filter(p -> p.frontier() <= f.level()).toList();
            if (weightOf(ok) > 0) {
                open.put(tier, ok);
            }
        });
        int total = 0;
        for (Map.Entry<String, Integer> t : f.tiers().entrySet()) {
            if (open.containsKey(t.getKey())) {
                total += Math.max(0, t.getValue());
            }
        }
        if (total <= 0) {
            return null;
        }
        int r = rng.nextInt(total);
        String tier = null;
        for (Map.Entry<String, Integer> t : f.tiers().entrySet()) {
            if (!open.containsKey(t.getKey())) {
                continue;
            }
            r -= Math.max(0, t.getValue());
            if (r < 0) {
                tier = t.getKey();
                break;
            }
        }
        final List<Preset> in = open.get(tier);
        int w = rng.nextInt(weightOf(in));
        for (Preset p : in) {
            w -= p.weight();
            if (w < 0) {
                return p;
            }
        }
        return null;
    }

    private static int weightOf(List<Preset> list) {
        int total = 0;
        for (Preset p : list) {
            total += p.weight();
        }
        return total;
    }

    public List<Trait> traits() {
        return traits;
    }

    // The traits an ordinary region rolled, on a stream of its own (stream 10). The number comes
    // from `traitCounts` (weights for 0, 1, 2... traits); each is drawn by weight from the traits
    // its climate allows, never the same one twice.
    public List<Trait> traitsAt(AtlasGeometry.Plate plate, int region, int temperature, int humidity) {
        final Frontier f = frontier(plate);
        final List<Integer> traitCounts = f.traitCounts();
        if (starter(plate) || traits.isEmpty() || traitCounts.isEmpty()) {
            return List.of();
        }
        final Hash.Seq rng = new Hash.Seq(Hash.of(seed, 10, plate.i(), plate.j()) ^ Hash.mix(region + 131));
        int total = 0;
        for (int c : traitCounts) {
            total += c;
        }
        if (total <= 0) {
            return List.of();
        }
        int r = rng.nextInt(total);
        int count = 0;
        for (int k = 0; k < traitCounts.size(); k++) {
            r -= traitCounts.get(k);
            if (r < 0) {
                count = k;
                break;
            }
        }
        final List<Trait> pool = new ArrayList<>();
        for (Trait t : traits) {
            if (t.weight() > 0 && t.frontier() <= f.level()
                    && RegionRolls.fitsClimate(t.climate(), temperature, humidity)) {
                pool.add(t);
            }
        }
        final List<Trait> out = new ArrayList<>();
        while (out.size() < count && !pool.isEmpty()) {
            int w = 0;
            for (Trait t : pool) {
                w += t.weight();
            }
            int x = rng.nextInt(w);
            for (int k = 0; k < pool.size(); k++) {
                x -= pool.get(k).weight();
                if (x < 0) {
                    out.add(pool.remove(k));
                    break;
                }
            }
        }
        return List.copyOf(out);
    }

    // The intruder an ordinary region rolled (a wanderer entry), or null. Stream 11. Only entries
    // whose climate tags (any tag after the third field other than night/day) fit the region.
    public String intruderAt(AtlasGeometry.Plate plate, int region, int temperature, int humidity) {
        final double intruderChance = frontier(plate).intruderChance();
        if (starter(plate) || intruderPool.isEmpty() || intruderChance <= 0) {
            return null;
        }
        final Hash.Seq rng = new Hash.Seq(Hash.of(seed, 11, plate.i(), plate.j()) ^ Hash.mix(region + 149));
        if (rng.nextDouble() >= intruderChance) {
            return null;
        }
        final List<String> fits = new ArrayList<>();
        for (String entry : intruderPool) {
            final String[] p = entry.split(",");
            final java.util.Set<String> tags = new java.util.HashSet<>();
            for (int n = 3; n < p.length; n++) {
                final String t = p[n].trim();
                if (!t.equals("night") && !t.equals("day")) {
                    tags.add(t);
                }
            }
            if (RegionRolls.fitsClimate(tags, temperature, humidity)) {
                fits.add(entry);
            }
        }
        return fits.isEmpty() ? null : fits.get(rng.nextInt(fits.size()));
    }

    public double intruderRate() {
        return intruderRate;
    }

    // The tier's display name, "legendary" -> "Legendary".
    public static String tierName(Preset p) {
        final String t = p.tier();
        return t.isEmpty() ? t : Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }
}
