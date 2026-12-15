package com.gonk.atlas.effects;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.gonk.atlas.content.Specialties;
import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.roll.RegionPresets;
import com.gonk.atlas.roll.RegionRolls;
import com.gonk.atlas.roll.SeaRolls;
import com.gonk.atlas.server.Explorer;
import com.gonk.atlas.world.WorldgenState;

import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.server.level.ServerLevel;

// Discovery advancements' part of /atlas selftest (atlas 1.36.0, #106): every advancement loaded,
// every grant the code can make names a criterion that exists, and the two "every kind" ones cover
// every preset and sea type. Nothing is granted to anyone.
final class ExplorerSelfTest {
    private static final String[] ALL = {"root", "named_place", "uncommon_region", "rare_region", "legendary_region",
            "gazetteer", "new_shores", "frontier", "wilds", "worlds_edge", "first_region", "first_continent",
            "first_sea", "open_water", "uncommon_sea", "rare_sea", "legendary_sea", "all_seas", "trench", "specialty",
            "legendary_specialty", "all_specialties"};

    private ExplorerSelfTest() {
    }

    static List<String> run(ServerLevel level) {
        final List<String> out = new ArrayList<>();
        try {
            final List<String> missing = new ArrayList<>();
            for (String id : ALL) {
                if (holder(level, id) == null) {
                    missing.add(id);
                }
            }
            out.add(check("all " + ALL.length + " discovery advancements are loaded " + missing, missing.isEmpty()));
            final AtlasGeometry g = WorldgenState.geometry();
            final RegionRolls rolls = WorldgenState.rolls();
            final SeaRolls seas = WorldgenState.seas();
            if (g == null || rolls == null || seas == null || !missing.isEmpty()) {
                return out;
            }
            // Against every entry in the presets file, not only the loaded ones: a preset or sea type
            // whose `requires` mod is missing is left out of the roll, but the advancement still
            // lists it (the pack has every such mod), and a test rig without them must not fail.
            final Set<String> presets = new HashSet<>();
            for (RegionPresets.Preset p : rolls.presets().all()) {
                presets.add(p.id());
            }
            covers(out, "the gazetteer has a criterion for every region preset", criteria(level, "gazetteer"),
                    presets, ids(RegionPresets.currentText(), "presets"));
            final Set<String> types = new HashSet<>();
            for (SeaRolls.SeaType t : seas.types()) {
                types.add(t.id());
            }
            covers(out, "the seas advancement has a criterion for every sea type", criteria(level, "all_seas"),
                    types, ids(SeaRolls.currentText(), "types"));
            final Set<String> items = new HashSet<>();
            for (Specialties.Def d : Specialties.all()) {
                items.add(d.id());
            }
            out.add(check("the connoisseur has a criterion for every specialty",
                    criteria(level, "all_specialties").equals(items)));

            // The starter continent is worth the root and nothing a traveller earns.
            final List<Explorer.Grant> home = Explorer.forLand(rolls, g.plate(0, 0), 0);
            out.add(check("the starter continent grants only the root",
                    home.equals(List.of(new Explorer.Grant("root", Explorer.DONE)))));
            // Every grant across the continents and seas around the origin lands on a real criterion.
            final List<String> bad = new ArrayList<>();
            final Set<String> seen = new HashSet<>();
            for (int i = -12; i <= 12; i++) {
                for (int j = -12; j <= 12; j++) {
                    final AtlasGeometry.Plate plate = g.plate(i, j);
                    if (plate != null && plate.exists()) {
                        for (int r = 0; r < plate.regionCount(); r++) {
                            vet(level, Explorer.forLand(rolls, plate, r), bad, seen);
                        }
                    }
                    final double[] a = g.seaAnchor(i, j);
                    final AtlasGeometry.Sea sea = g.sea(a[0], a[1], g.sample(a[0], a[1]));
                    if (sea != null) {
                        vet(level, Explorer.forSea(seas, sea), bad, seen);
                    }
                }
            }
            out.add(check("every grant names a real criterion " + bad, bad.isEmpty()));
            frontierSeas(out, g, seas);
            finishUp(out, rolls);
            out.add(check("travel reaches other continents, named regions and other seas",
                    seen.contains("new_shores") && seen.contains("named_place") && seen.contains("open_water")));
        } catch (RuntimeException e) {
            out.add("FAIL  discovery advancements exception: " + e);
        }
        return out;
    }

    // Frontier seas (#107): seas past 100,000 blocks roll rare and legendary types far more often
    // than seas inside 30,000, and each belongs to the tier its distance says.
    private static void frontierSeas(List<String> out, AtlasGeometry g, SeaRolls seas) {
        final int[] rare = new int[2];
        final int[] count = new int[2];
        boolean tiers = true;
        for (int i = -70; i <= 70; i++) {
            for (int j = -70; j <= 70; j++) {
                final double[] a = g.seaAnchor(i, j);
                final AtlasGeometry.Sea sea = g.sea(a[0], a[1], g.sample(a[0], a[1]));
                if (sea == null || sea.home() || sea.i() != i || sea.j() != j
                        || seas.book().indexOf(i, j) != seas.book().current()) {
                    continue;
                }
                final double d = Math.hypot(a[0], a[1]);
                final SeaRolls.Frontier f = seas.frontier(sea);
                tiers &= d < 30000 ? f == null : f != null && d >= f.from();
                final int k = d < 30000 ? 0 : d >= 100000 ? 1 : -1;
                if (k >= 0) {
                    count[k]++;
                    final String tier = seas.roll(sea).type().tier();
                    if (tier.equals("rare") || tier.equals("legendary")) {
                        rare[k]++;
                    }
                }
            }
        }
        out.add(check("every sea is in the frontier tier its distance gives", tiers));
        out.add(check("seas past 100,000 blocks roll rare types far more often (" + rare[1] + " of " + count[1]
                + ") than seas inside 30,000 (" + rare[0] + " of " + count[0] + ")",
                count[0] >= 10 && count[1] >= 20 && rare[1] * (long) count[0] >= 2L * rare[0] * count[1]
                        && rare[1] * 4 >= count[1]));
    }

    // Oil Country and the Scorching Sun are rolled by a trait each (#107).
    private static void finishUp(List<String> out, RegionRolls rolls) {
        boolean oil = false;
        boolean sun = false;
        for (RegionPresets.Trait t : rolls.presets().traits()) {
            oil |= t.effects().boons().contains("oil_country") && !t.effects().features().isEmpty();
            sun |= t.effects().hazards().contains("scorching") && t.frontier() >= 1;
        }
        out.add(check("a trait rolls Oil Country with its oil deposits", oil));
        out.add(check("a frontier trait rolls the Scorching Sun", sun));
    }

    private static void vet(ServerLevel level, List<Explorer.Grant> grants, List<String> bad, Set<String> seen) {
        for (Explorer.Grant grant : grants) {
            seen.add(grant.advancement());
            if (!criteria(level, grant.advancement()).contains(grant.criterion()) && bad.size() < 8) {
                bad.add(grant.advancement() + "/" + grant.criterion());
            }
        }
    }

    // The advancement's criteria are exactly the file's entries, and so include every loaded one.
    private static void covers(List<String> out, String what, Set<String> criteria, Set<String> loaded,
            Set<String> listed) {
        final Set<String> missing = new java.util.TreeSet<>(listed);
        missing.addAll(loaded);
        missing.removeAll(criteria);
        final Set<String> extra = new java.util.TreeSet<>(criteria);
        extra.removeAll(listed);
        out.add(check(what + (missing.isEmpty() ? "" : "; no criterion for " + missing)
                + (extra.isEmpty() ? "" : "; criteria for nothing " + extra), missing.isEmpty() && extra.isEmpty()));
    }

    // The ids of the entries in a presets file's array `key`, whatever mods they require.
    private static Set<String> ids(String text, String key) {
        final Set<String> out = new HashSet<>();
        final com.google.gson.JsonObject root = com.google.gson.JsonParser.parseString(text).getAsJsonObject();
        if (root.get(key) instanceof com.google.gson.JsonArray arr) {
            for (com.google.gson.JsonElement e : arr) {
                if (e instanceof com.google.gson.JsonObject o && o.has("id")) {
                    out.add(o.get("id").getAsString());
                }
            }
        }
        return out;
    }

    private static AdvancementHolder holder(ServerLevel level, String id) {
        return level.getServer().getAdvancements().get(Explorer.id(id));
    }

    private static Set<String> criteria(ServerLevel level, String id) {
        final AdvancementHolder h = holder(level, id);
        return h == null ? Set.of() : h.value().criteria().keySet();
    }

    private static String check(String what, boolean ok) {
        return ChitinSelfTest.check(what, ok);
    }
}
