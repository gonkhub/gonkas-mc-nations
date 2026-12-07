package com.gonk.atlas.roll;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

// What a region does beyond its rolls (#40, #41): the parts a preset, a trait or an intruder adds
// on top of stone, ores, mobs, plants and trees. A region's Effects are its preset's, merged with
// each trait it rolled and its intruder, if any. Continents frozen on the LEGACY rules (#39) get
// NONE, so nothing here ever reaches land generated before atlas 1.6.0.
//
//   surface        blocks that replace the top layer of the land (grass, dirt, sand, gravel...),
//                  mixed in patches when more than one is given
//   surfaceDepth   how many blocks down the surface goes (default 1)
//   features       placed features added to every chunk: "id", "id*3" (three times), "id%25"
//                  (in a quarter of chunks)
//   treeDensity    trees placed per tree the biome would place (0.5 = half, 3 = three times)
//   plantDensity   multiplies how often the region's wild plants generate
//   monsterCap     multiplies the monster cap for players in the region
//   danger         monster levels added on top of the distance bands (omnifix reads it)
//   champions      multiplies the chance a monster spawns as a Mob Champion
//   hazards        hazard ids (RegionHazards)
//   boons          boon ids (RegionBoons)
//   wanderers      mobs atlas spawns itself near players: "entity,weight,maxNearby[,night|day]"
//   wanderRate     spawn attempts per player per minute for those wanderers
public record Effects(List<String> surface, int surfaceDepth, List<String> features, double treeDensity,
        double plantDensity, double monsterCap, int danger, double champions, List<String> hazards,
        List<String> boons, List<String> wanderers, double wanderRate) {

    public static final Effects NONE = new Effects(List.of(), 1, List.of(), 1, 1, 1, 0, 1, List.of(), List.of(),
            List.of(), 0);

    public static Effects parse(JsonObject o) {
        return new Effects(strings(o, "surface"), o.has("surfaceDepth") ? Math.max(1, Math.min(6,
                o.get("surfaceDepth").getAsInt())) : 1, strings(o, "features"), num(o, "treeDensity", 1),
                num(o, "plantDensity", 1), num(o, "monsterCap", 1), o.has("danger") ? o.get("danger").getAsInt() : 0,
                num(o, "champions", 1), hazards(o), strings(o, "boons"), strings(o, "wanderers"),
                num(o, "wanderRate", 0));
    }

    private static double num(JsonObject o, String key, double def) {
        return o.has(key) ? Math.max(0, o.get(key).getAsDouble()) : def;
    }

    // Hazards no longer in the game. Older preset versions a frozen sea or continent keeps may still
    // list them; they are dropped as they are read. Rough seas went in #70; venom, whispers,
    // miasma and pollen in the quality pass (#91): too slight to notice, or only a nuisance. (Ash fall
    // stayed, as its fog alone: the user's call.)
    private static final java.util.Set<String> RETIRED = java.util.Set.of("rough_seas", "venom", "whispers", "miasma",
            "pollen");

    private static List<String> hazards(JsonObject o) {
        return strings(o, "hazards").stream().filter(h -> !RETIRED.contains(h)).toList();
    }

    static List<String> strings(JsonObject o, String key) {
        if (!(o.get(key) instanceof JsonArray a)) {
            return List.of();
        }
        final List<String> out = new ArrayList<>();
        a.forEach(e -> out.add(e.getAsString().trim()));
        return List.copyOf(out);
    }

    // This region's effects with another's laid over: multipliers multiply, danger adds, lists
    // join. The first surface set wins (a preset's, before any trait's).
    public Effects merge(Effects o) {
        if (o == null || o == NONE) {
            return this;
        }
        if (this == NONE) {
            return o;
        }
        return new Effects(surface.isEmpty() ? o.surface : surface,
                surface.isEmpty() ? o.surfaceDepth : surfaceDepth, join(features, o.features),
                treeDensity * o.treeDensity, plantDensity * o.plantDensity, monsterCap * o.monsterCap,
                danger + o.danger, champions * o.champions, join(hazards, o.hazards), join(boons, o.boons),
                join(wanderers, o.wanderers), Math.max(wanderRate, o.wanderRate));
    }

    private static List<String> join(List<String> a, List<String> b) {
        if (b.isEmpty()) {
            return a;
        }
        if (a.isEmpty()) {
            return b;
        }
        final Set<String> s = new LinkedHashSet<>(a);
        s.addAll(b);
        return List.copyOf(s);
    }

    public boolean hasHazard(String id) {
        return hazards.contains(id);
    }

    public boolean hasBoon(String id) {
        return boons.contains(id);
    }
}
