package com.gonk.atlas.roll;

import java.util.ArrayList;
import java.util.List;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import com.gonk.atlas.AtlasConfig;

import net.neoforged.neoforge.common.ModConfigSpec;

// Everything a region's rolls are drawn from, as one value (#39): the region presets file and
// every config setting the rolls read. RuleBook keeps one of these per rules version in the world,
// so a continent generated under one version keeps drawing from it after the config, the presets
// or atlas itself change.
//
// `features` is the atlas mechanics generation the rules belong to. LEGACY is everything up to
// atlas 1.5.0: no traits, hazards, boons or intruders, whatever the presets file says. A continent
// frozen on LEGACY behaves exactly as it did under 1.5.0.
public record RuleSet(int features, String presets, JsonObject config) {
    public static final int LEGACY = 1;
    // 2: region effects, traits and intruders (atlas 1.6.0). 3: great rivers (atlas 1.24.0, #100).
    public static final int EFFECTS = 2;
    public static final int RIVERS = 3;
    public static final int CURRENT = 3;

    // Built from the config as it is loaded right now.
    public static RuleSet fromConfig(int features, String presets) {
        final JsonObject c = new JsonObject();
        list(c, "oreDefinitions", AtlasConfig.ORE_DEFINITIONS);
        list(c, "tier1", AtlasConfig.TIER1);
        list(c, "tier2", AtlasConfig.TIER2);
        list(c, "extra", AtlasConfig.EXTRA);
        c.addProperty("extraMin", AtlasConfig.EXTRA_MIN.get());
        c.addProperty("extraMax", AtlasConfig.EXTRA_MAX.get());
        c.addProperty("oreRolledMultiplier", AtlasConfig.ORE_ROLLED_MULTIPLIER.get());
        c.addProperty("oreAbundantChance", AtlasConfig.ORE_ABUNDANT_CHANCE.get());
        c.addProperty("oreAbundantMultiplier", AtlasConfig.ORE_ABUNDANT_MULTIPLIER.get());
        c.addProperty("oreAbsentChance", AtlasConfig.ORE_ABSENT_CHANCE.get());
        c.addProperty("stoneEnabled", AtlasConfig.STONE_ENABLED.get());
        list(c, "stones", AtlasConfig.STONES);
        list(c, "monsters", AtlasConfig.MONSTERS);
        list(c, "creatures", AtlasConfig.CREATURES);
        c.addProperty("monstersMin", AtlasConfig.MONSTERS_MIN.get());
        c.addProperty("monstersMax", AtlasConfig.MONSTERS_MAX.get());
        c.addProperty("creaturesMin", AtlasConfig.CREATURES_MIN.get());
        c.addProperty("creaturesMax", AtlasConfig.CREATURES_MAX.get());
        c.addProperty("mobAbundantChance", AtlasConfig.MOB_ABUNDANT_CHANCE.get());
        c.addProperty("mobAbundantMultiplier", AtlasConfig.MOB_ABUNDANT_MULTIPLIER.get());
        c.addProperty("plantsEnabled", AtlasConfig.PLANTS_ENABLED.get());
        list(c, "plants", AtlasConfig.PLANTS);
        c.addProperty("plantsMin", AtlasConfig.PLANTS_MIN.get());
        c.addProperty("plantsMax", AtlasConfig.PLANTS_MAX.get());
        c.addProperty("plantAbundantChance", AtlasConfig.PLANT_ABUNDANT_CHANCE.get());
        c.addProperty("plantAbundantMultiplier", AtlasConfig.PLANT_ABUNDANT_MULTIPLIER.get());
        c.addProperty("treesEnabled", AtlasConfig.TREES_ENABLED.get());
        list(c, "treesUniversal", AtlasConfig.TREES_UNIVERSAL);
        list(c, "trees", AtlasConfig.TREES);
        c.addProperty("treesMin", AtlasConfig.TREES_MIN.get());
        c.addProperty("treesMax", AtlasConfig.TREES_MAX.get());
        // Parsed and re-written, so whitespace and comments-as-fields never count as a change.
        return new RuleSet(features, JsonParser.parseString(presets).toString(), c);
    }

    private static void list(JsonObject c, String key, ModConfigSpec.ConfigValue<List<? extends String>> value) {
        final JsonArray a = new JsonArray();
        value.get().forEach(a::add);
        c.add(key, a);
    }

    public JsonObject presetsJson() {
        return JsonParser.parseString(presets).getAsJsonObject();
    }

    public List<String> list(String key) {
        final List<String> out = new ArrayList<>();
        if (config.get(key) instanceof JsonArray a) {
            for (JsonElement e : a) {
                out.add(e.getAsString());
            }
        }
        return out;
    }

    public int i(String key) {
        return config.get(key).getAsInt();
    }

    public double d(String key) {
        return config.get(key).getAsDouble();
    }

    public boolean b(String key) {
        return config.get(key).getAsBoolean();
    }

    public String toJson() {
        final JsonObject o = new JsonObject();
        o.addProperty("features", features);
        o.addProperty("presets", presets);
        o.add("config", config);
        return o.toString();
    }

    public static RuleSet fromJson(String json) {
        final JsonObject o = JsonParser.parseString(json).getAsJsonObject();
        return new RuleSet(o.get("features").getAsInt(), o.get("presets").getAsString(),
                o.getAsJsonObject("config"));
    }

    public boolean sameAs(RuleSet other) {
        return other != null && toJson().equals(other.toJson());
    }
}
