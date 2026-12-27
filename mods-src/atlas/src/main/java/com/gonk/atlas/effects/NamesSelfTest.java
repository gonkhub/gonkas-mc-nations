package com.gonk.atlas.effects;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.server.NameFilter;
import com.gonk.atlas.server.NameLog;
import com.gonk.atlas.server.RegionInfoService;
import com.gonk.atlas.server.Renames;
import com.gonk.atlas.world.AtlasNames;
import com.gonk.atlas.world.WorldgenState;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;

// Naming moderation's part of /atlas selftest (#146). The filter is tried on a made-up word, so
// nothing worse has to be written here; the shipped list is tried on itself and on real places that
// only look like it. The record and the undo run on far places of this world and are put back.
final class NamesSelfTest {
    private static final UUID VANDAL = UUID.nameUUIDFromBytes("atlas:names:vandal".getBytes(StandardCharsets.UTF_8));
    private static final UUID OTHER = UUID.nameUUIDFromBytes("atlas:names:other".getBytes(StandardCharsets.UTF_8));

    private NamesSelfTest() {
    }

    static List<String> run(ServerLevel level) {
        final List<String> out = new ArrayList<>();
        try {
            filter(out);
            record(out, level.getServer());
        } catch (RuntimeException e) {
            out.add("FAIL  naming moderation exception: " + e);
        }
        return out;
    }

    private static void filter(List<String> out) {
        final List<String> whole = List.of("=grobber");
        for (String bad : List.of("Grobber", "Grobbers Hill", "The GR0BBER", "G r o b b e r", "Gr\u00f6bber's Rest",
                "G.r-o.b-b.e.r", "Grobbbberrr", "Gr\u043ebb\u0435r")) {
            out.add(check("a blocked word is refused as \"" + ascii(bad) + "\"", NameFilter.blocks(bad, whole)));
        }
        for (String fine : List.of("Grober", "Grobberton", "Upper Hill", "Grob Ber")) {
            out.add(check("\"" + fine + "\" is not it", !NameFilter.blocks(fine, whole)));
        }
        out.add(check("a word blocked anywhere is refused inside another",
                NameFilter.blocks("Grobberton", List.of("*grobber"))));
        out.add(check("an operator's word needs no mark", NameFilter.blocks("Grobber Bay", List.of("grobber"))));

        final List<String> shipped = NameFilter.shipped();
        out.add(check("the shipped list is read (" + shipped.size() + " words)", shipped.size() > 20));
        out.add(check("and refuses each of its own words",
                shipped.stream().allMatch(w -> NameFilter.blocks("Port " + w.substring(1), shipped))));
        final List<String> caught = new ArrayList<>();
        for (String place : List.of("Scunthorpe", "Niger", "Nigeria", "Cockermouth", "Cumberland", "Essex",
                "Penistone", "Raccoon Bay", "Spicer", "Pakistan", "Rapeseed Fields", "Assam", "Shiitake",
                "Great Northern Reach", "St. John's", "Dijon", "Montenegro", "Nazareth")) {
            if (NameFilter.blocks(place, shipped)) {
                caught.add(place);
            }
        }
        out.add(check("and no ordinary place " + caught, caught.isEmpty()));
    }

    private static void record(List<String> out, MinecraftServer server) {
        final AtlasGeometry g = WorldgenState.geometry();
        if (g == null) {
            out.add("SKIP  naming record: no geometry");
            return;
        }
        AtlasGeometry.Plate plate = null;
        for (int n = 0; n < 200 && plate == null; n++) {
            final int i = 5 + n / 20;
            final int j = n % 20 - 10;
            final AtlasGeometry.Plate p = g.plate(i, j);
            if (p.exists() && p.regionCount() >= 3 && AtlasNames.get(server).continent(i, j) == null
                    && AtlasNames.get(server).region(i, j, 0) == null
                    && AtlasNames.get(server).region(i, j, 1) == null
                    && AtlasNames.get(server).region(i, j, 2) == null) {
                plate = p;
            }
        }
        if (plate == null) {
            out.add("SKIP  naming record: no untouched continent found");
            return;
        }
        final AtlasNames names = AtlasNames.get(server);
        final NameLog log = NameLog.get(server);
        final int i = plate.i();
        final int j = plate.j();
        final Renames.By vandal = new Renames.By(VANDAL, "atlas_vandal");
        final Renames.By other = new Renames.By(OTHER, "atlas_other");
        final Renames.By operator = Renames.By.operator("atlas_operator");
        final String generated = RegionInfoService.info(server, plate, 0).name();
        final int before = log.entries().size();
        try {
            out.add(check("a player's name is taken",
                    Renames.apply(server, g, plate, 0, false, "Vandal Vale", vandal).ok()));
            final NameLog.Entry last = log.entries().get(log.entries().size() - 1);
            out.add(check("and recorded: " + last.name() + ", " + last.from() + " to " + last.to(),
                    log.entries().size() == before + 1 && VANDAL.equals(last.id()) && last.from().equals(generated)
                            && last.to().equals("Vandal Vale") && last.at() > 0L));
            final NameLog back = NameLog.read(log.save(new CompoundTag(), server.registryAccess()));
            out.add(check("the record survives a save", back.entries().equals(log.entries())));

            final String slur = NameFilter.shipped().get(0).substring(1);
            out.add(check("a player's slur is refused",
                    !Renames.apply(server, g, plate, 1, false, slur, vandal).ok()));
            out.add(check("another player names the next region",
                    Renames.apply(server, g, plate, 1, false, "Other Vale", other).ok()));
            Renames.apply(server, g, plate, 0, true, "Vandalia Test", vandal);
            // Named by one, then by an operator: the operator's name is not the player's to lose.
            Renames.apply(server, g, plate, 2, false, "Vandal Fen", vandal);
            Renames.apply(server, g, plate, 2, false, "Operator Fen", operator);

            log.bar(VANDAL, "atlas_vandal", true);
            out.add(check("a barred player names nothing",
                    !Renames.apply(server, g, plate, 0, false, "Vandal Dale", vandal).ok()));
            log.bar(VANDAL, "atlas_vandal", false);
            out.add(check("until allowed again",
                    Renames.apply(server, g, plate, 0, false, "Vandal Dale", vandal).ok()));

            final List<String> gone = Renames.revert(server, g, VANDAL, operator);
            out.add(check("undoing a player puts back both names they gave " + gone, gone.size() == 2
                    && gone.contains("Vandal Dale") && gone.contains("Vandalia Test")
                    && names.region(i, j, 0) == null && names.continent(i, j) == null
                    && RegionInfoService.info(server, plate, 0).name().equals(generated)));
            out.add(check("and nobody else's", "Other Vale".equals(names.region(i, j, 1))
                    && "Operator Fen".equals(names.region(i, j, 2))));
            out.add(check("a second time finds nothing", Renames.revert(server, g, VANDAL, operator).isEmpty()));

            // A name from before the record: nobody on it, so it was the finder's.
            final int[] sea = lonely(names, g);
            if (sea == null) {
                out.add("SKIP  a name from before the record: no untouched sea found");
            } else {
                names.findSeaRegion(sea[0], sea[1], new AtlasNames.Finder(VANDAL, "atlas_vandal"));
                names.setSeaRegion(sea[0], sea[1], "Old Vandal Sea");
                out.add(check("a name from before the record goes with its finder",
                        Renames.revert(server, g, VANDAL, operator).equals(List.of("Old Vandal Sea"))
                                && names.seaRegion(sea[0], sea[1]) == null));
                names.forgetSeaRegionFinder(sea[0], sea[1], VANDAL);
            }
        } finally {
            names.setContinent(i, j, null);
            for (int r = 0; r < 3; r++) {
                names.setRegion(i, j, r, null);
            }
            log.bar(VANDAL, "atlas_vandal", false);
            log.forgetSince(before);
        }
    }

    // A sea region that is part of an ocean, with no name and no finder.
    private static int[] lonely(AtlasNames names, AtlasGeometry g) {
        for (int n = 0; n < 200; n++) {
            final int i = 5 + n / 20;
            final int j = n % 20 - 10;
            if (WorldgenState.seas() != null && names.seaRegion(i, j) == null && names.seaRegionFinder(i, j) == null
                    && RegionInfoService.inOcean(g, new AtlasGeometry.Sea(i, j))) {
                return new int[] {i, j};
            }
        }
        return null;
    }

    private static String ascii(String text) {
        final StringBuilder b = new StringBuilder();
        for (char c : text.toCharArray()) {
            b.append(c < 128 ? String.valueOf(c) : "\\u" + Integer.toHexString(c));
        }
        return b.toString();
    }

    private static String check(String name, boolean ok) {
        return (ok ? "PASS  " : "FAIL  ") + name;
    }
}
