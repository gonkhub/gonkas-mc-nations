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
            final Set<String> presets = new HashSet<>();
            for (RegionPresets.Preset p : rolls.presets().all()) {
                presets.add(p.id());
            }
            out.add(check("the gazetteer has a criterion for every region preset",
                    criteria(level, "gazetteer").equals(presets)));
            final Set<String> types = new HashSet<>();
            for (SeaRolls.SeaType t : seas.types()) {
                types.add(t.id());
            }
            out.add(check("the seas advancement has a criterion for every sea type",
                    criteria(level, "all_seas").equals(types)));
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
            out.add(check("travel reaches other continents, named regions and other seas",
                    seen.contains("new_shores") && seen.contains("named_place") && seen.contains("open_water")));
        } catch (RuntimeException e) {
            out.add("FAIL  discovery advancements exception: " + e);
        }
        return out;
    }

    private static void vet(ServerLevel level, List<Explorer.Grant> grants, List<String> bad, Set<String> seen) {
        for (Explorer.Grant grant : grants) {
            seen.add(grant.advancement());
            if (!criteria(level, grant.advancement()).contains(grant.criterion()) && bad.size() < 8) {
                bad.add(grant.advancement() + "/" + grant.criterion());
            }
        }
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
