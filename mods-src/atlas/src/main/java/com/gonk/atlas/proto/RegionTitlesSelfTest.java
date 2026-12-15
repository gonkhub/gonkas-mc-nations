package com.gonk.atlas.proto;

import java.util.ArrayList;
import java.util.List;

import com.gonk.atlas.net.RegionInfo;

// Region titles' part of /atlas selftest (#142): the cooldown, and what the title says.
public final class RegionTitlesSelfTest {
    private RegionTitlesSelfTest() {
    }

    public static List<String> run() {
        final List<String> out = new ArrayList<>();
        check(out, "a region never titled is titled", RegionTitles.due(null, 100L, 12000L));
        check(out, "not again inside the cooldown", !RegionTitles.due(100L, 5000L, 12000L));
        check(out, "again once the cooldown is past", RegionTitles.due(100L, 12100L, 12000L));
        check(out, "a clock set back does not hold the title off", RegionTitles.due(5000L, 100L, 12000L));
        final String land = RegionTitles.subtitle(info("Essolea", "Great Desert", "Rare", ""));
        check(out, "a preset region's title names its continent and preset, " + land,
                land.equals("Essolea - Great Desert (Rare)"));
        final String plain = RegionTitles.subtitle(info("Essolea", "", "", ""));
        check(out, "a plain region's names its continent, " + plain, plain.equals("Essolea"));
        return out;
    }

    private static RegionInfo info(String continent, String preset, String tier, String kind) {
        return new RegionInfo(0, 0, 0, continent, "Verur Fields", "", List.of(), List.of(), List.of(), List.of(),
                List.of(), preset, tier, kind, "", "", "", "", List.of(), List.of(), List.of(), -1, -1, 1f, "");
    }

    private static void check(List<String> out, String what, boolean ok) {
        out.add((ok ? "PASS  " : "FAIL  ") + "region titles: " + what);
    }
}
