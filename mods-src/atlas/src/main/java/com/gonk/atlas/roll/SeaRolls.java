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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntBinaryOperator;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.geo.Hash;

import net.neoforged.fml.ModList;
import net.neoforged.fml.loading.FMLPaths;

// SEA ROLLS (#58). Every sea but the home waters rolls one sea type: what the sea does to the
// people on it. A type carries the same effects a region preset does (hazards, boons, monsterCap,
// danger, champions, wanderers), plus the nouns its name may end in. Types can be limited to a
// sea's climate by temperature tag (cold, hot, temperate, nothot, notcold), read from the ocean's
// own temperature at the sea's seed point - the same value that makes vanilla pick frozen, cold,
// lukewarm or warm ocean there.
//
// WHERE THEY COME FROM. config/atlas-seas.json when it exists, else the jar's atlas/sea_presets.json.
// A sea with chunks keeps the version it was rolled under (SeaBook).
//
// THE ROLL. Stream 24 on the sea's cell: a tier by the tier weights (only tiers with a type the
// sea's climate allows), then a type in the tier by weight.
public final class SeaRolls {
    public record SeaType(String id, String name, String tier, int weight, Set<String> climate, List<String> nouns,
            Effects effects) {
    }

    // `temperature` is the climate band 0..4, -1 when it could not be read.
    public record Roll(SeaType type, int temperature, Effects effects) {
    }

    public static final SeaType HOME = new SeaType("home", "Home Waters", "", 0, Set.of(),
            List.of("Sea", "Waters", "Bay"), Effects.NONE);

    private static final String FILE = "atlas-seas.json";
    private static final String DEFAULTS = "/atlas/sea_presets.json";

    private final long seed;
    private final IntBinaryOperator temperature;
    private final Map<String, Integer> tierWeights = new LinkedHashMap<>();
    private final List<SeaType> types;
    private final ConcurrentHashMap<Long, Roll> cache = new ConcurrentHashMap<>();
    private volatile SeaBook book;
    private volatile SeaRolls[] versions;

    private SeaRolls(long seed, IntBinaryOperator temperature, String text) {
        this.seed = seed;
        this.temperature = temperature;
        final JsonObject root = JsonParser.parseString(text).getAsJsonObject();
        if (root.get("tiers") instanceof JsonObject t) {
            t.entrySet().forEach(e -> tierWeights.put(e.getKey(), e.getValue().getAsInt()));
        }
        final List<SeaType> list = new ArrayList<>();
        if (root.get("types") instanceof JsonArray arr) {
            for (JsonElement e : arr) {
                try {
                    final SeaType type = parse(e.getAsJsonObject());
                    if (type == null) {
                        continue;
                    }
                    if (!tierWeights.containsKey(type.tier())) {
                        Atlas.LOGGER.warn("[atlas] sea type '{}' names tier '{}', which has no weight - skipped",
                                type.id(), type.tier());
                        continue;
                    }
                    list.add(type);
                } catch (RuntimeException ex) {
                    Atlas.LOGGER.warn("[atlas] bad sea type {} - ignored ({})", e, ex.toString());
                }
            }
        }
        this.types = List.copyOf(list);
    }

    private static SeaType parse(JsonObject o) {
        final String id = o.get("id").getAsString();
        for (String mod : Effects.strings(o, "requires")) {
            if (!ModList.get().isLoaded(mod)) {
                Atlas.LOGGER.info("[atlas] sea type '{}' needs {}, which is not installed - skipped", id, mod);
                return null;
            }
        }
        return new SeaType(id, o.has("name") ? o.get("name").getAsString() : id,
                o.has("tier") ? o.get("tier").getAsString() : "common",
                o.has("weight") ? Math.max(0, o.get("weight").getAsInt()) : 1, Set.copyOf(Effects.strings(o, "climate")),
                Effects.strings(o, "nouns"), Effects.parse(o));
    }

    // The current file's rolls, with every older version in the book behind them.
    public static SeaRolls build(long seed, IntBinaryOperator temperature, SeaBook book) {
        final List<String> texts = book.texts();
        final SeaRolls[] all = new SeaRolls[texts.size()];
        for (int k = 0; k < texts.size(); k++) {
            all[k] = new SeaRolls(seed, temperature, texts.get(k));
        }
        final SeaRolls top = all[book.current()];
        top.book = book;
        top.versions = all;
        Atlas.LOGGER.info("[atlas] {} sea types loaded", top.types.size());
        return top;
    }

    public SeaBook book() {
        return book;
    }

    public List<SeaType> types() {
        return types;
    }

    public Roll roll(AtlasGeometry.Sea sea) {
        if (sea.home()) {
            return new Roll(HOME, -1, Effects.NONE);
        }
        final SeaBook b = book;
        if (b != null && b.indexOf(sea.i(), sea.j()) != b.current()) {
            return versions[b.indexOf(sea.i(), sea.j())].roll(sea);
        }
        final long key = SeaBook.key(sea.i(), sea.j());
        final Roll cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        final int band = temperature.applyAsInt(sea.i(), sea.j());
        final Roll r = compute(sea, band);
        // Not cached until the climate could be read (the overworld exists), so an early ask
        // never pins a sea to the wrong climate.
        if (band >= 0) {
            cache.put(key, r);
        }
        return r;
    }

    private Roll compute(AtlasGeometry.Sea sea, int band) {
        final int t = band < 0 ? 2 : band;
        final Map<String, List<SeaType>> byTier = new LinkedHashMap<>();
        for (SeaType type : types) {
            // Humidity 2 never passes "wet" or "dry": seas have no humidity.
            if (type.weight() > 0 && RegionRolls.fitsClimate(type.climate(), t, 2)) {
                byTier.computeIfAbsent(type.tier(), k -> new ArrayList<>()).add(type);
            }
        }
        final Hash.Seq rng = new Hash.Seq(Hash.of(seed, 24, sea.i(), sea.j()));
        int total = 0;
        for (Map.Entry<String, Integer> e : tierWeights.entrySet()) {
            if (byTier.containsKey(e.getKey())) {
                total += Math.max(0, e.getValue());
            }
        }
        if (total <= 0) {
            return new Roll(HOME, band, Effects.NONE);
        }
        int r = rng.nextInt(total);
        String tier = null;
        for (Map.Entry<String, Integer> e : tierWeights.entrySet()) {
            if (!byTier.containsKey(e.getKey())) {
                continue;
            }
            r -= Math.max(0, e.getValue());
            if (r < 0) {
                tier = e.getKey();
                break;
            }
        }
        final List<SeaType> in = byTier.get(tier);
        int w = 0;
        for (SeaType type : in) {
            w += type.weight();
        }
        int x = rng.nextInt(w);
        for (SeaType type : in) {
            x -= type.weight();
            if (x < 0) {
                return new Roll(type, band, type.effects());
            }
        }
        return new Roll(in.get(in.size() - 1), band, in.get(in.size() - 1).effects());
    }

    public static String tierName(SeaType t) {
        final String s = t.tier();
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    // The sea presets text: config/atlas-seas.json when it exists, else the jar's. Parsed and
    // re-written, so whitespace never counts as a change in the book.
    public static String currentText() {
        final Path file = FMLPaths.CONFIGDIR.get().resolve(FILE);
        try {
            if (Files.exists(file)) {
                Atlas.LOGGER.warn("[atlas] {} overrides the jar's sea presets", file);
                try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    return JsonParser.parseReader(r).getAsJsonObject().toString();
                }
            }
            try (InputStream in = SeaRolls.class.getResourceAsStream(DEFAULTS)) {
                if (in == null) {
                    Atlas.LOGGER.error("[atlas] {} is missing from the jar - seas roll nothing", DEFAULTS);
                    return "{}";
                }
                return JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject()
                        .toString();
            }
        } catch (Exception e) {
            Atlas.LOGGER.error("[atlas] could not read the sea presets - seas roll nothing", e);
            return "{}";
        }
    }
}
