package com.gonk.atlas.server;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.net.AtlasNetwork;
import com.gonk.atlas.net.RegionInfo;
import com.gonk.atlas.roll.Names;
import com.gonk.atlas.world.AtlasNames;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

// Renaming a continent or region (#18), shared by the map card (the discoverer) and
// /atlas rename (operators). Only AtlasNames changes - no chunk, roll or config - and every online
// player is sent the changed infos so their map and cards update at once.
public final class Renames {
    // Long enough for "Great Northern Reach", short enough for the map label and the card. The
    // client's edit box stops at the same length.
    public static final int MAX_NAME = 24;
    // How many plates around a renamed continent are checked for a generated name it would clash
    // with. Generated names are never stored, so they cannot all be checked; 10 covers far past
    // where anyone has been.
    private static final int CLASH_PLATES = 10;

    // What happened, for the player: `ok` and a sentence either way.
    public record Result(boolean ok, String message) {
    }

    // Who is renaming. A player's own rename goes through the word filter and can be stopped
    // (#146); an operator's (`id` null) is theirs to answer for.
    public record By(UUID id, String name) {
        public static By player(ServerPlayer p) {
            return new By(p.getUUID(), p.getGameProfile().getName());
        }

        public static By operator(String name) {
            return new By(null, name);
        }
    }

    private Renames() {
    }

    // Why this player may not give this name, or null.
    private static String refused(MinecraftServer server, By by, String name) {
        if (by.id() == null) {
            return null;
        }
        if (NameLog.get(server).barred(by.id())) {
            return "An operator has stopped you naming places";
        }
        return NameFilter.blocks(name) ? "That name is not allowed here" : null;
    }

    // Collapses runs of spaces and trims; what is stored and what problem() checks.
    public static String clean(String raw) {
        return raw == null ? "" : raw.strip().replaceAll("\\s+", " ");
    }

    // name == null resets to the generated name.
    public static Result apply(MinecraftServer server, AtlasGeometry g, AtlasGeometry.Plate plate, int region,
            boolean continent, String name, By by) {
        final RegionInfo before = RegionInfoService.info(server, plate, region);
        final String old = continent ? before.continent() : before.name();
        final String kind = continent ? "continent" : "region";
        if (name != null) {
            name = clean(name);
            String problem = problem(server, g, plate, region, continent, name);
            if (problem == null) {
                problem = refused(server, by, name);
            }
            if (problem != null) {
                return new Result(false, problem);
            }
            if (name.equals(old)) {
                return new Result(false, "The " + kind + " is already called " + old);
            }
        }
        final AtlasNames names = AtlasNames.get(server);
        if (continent) {
            names.setContinent(plate.i(), plate.j(), name);
        } else {
            names.setRegion(plate.i(), plate.j(), region, name);
        }
        final RegionInfo after = pushPlate(server, plate, continent ? -1 : region);
        final String now = continent ? after.continent() : after.name();
        NameLog.get(server).add(by, continent ? NameLog.CONTINENT : NameLog.REGION,
                continent ? AtlasNames.continentKey(plate.i(), plate.j())
                        : AtlasNames.regionKey(plate.i(), plate.j(), region),
                old, now, continent ? plate.cx() : plate.regionX(region),
                continent ? plate.cz() : plate.regionZ(region));
        Atlas.LOGGER.info("{} renamed {} {} (plate {},{}{}) to {}", by.name(), kind, old, plate.i(), plate.j(),
                continent ? "" : " region " + region, now);
        return new Result(true, name == null
                ? "The " + kind + " " + old + " is back to its generated name, " + now
                : "Renamed the " + kind + " " + old + " to " + now);
    }

    // A sea's rename (#58), name == null resets it. The same rules as a region's, checked against
    // every renamed sea and the generated names of the seas around this one. The name goes on the
    // cell the sea's name comes from (#70): its body's root, so the whole body is renamed.
    public static Result applySea(MinecraftServer server, AtlasGeometry g, AtlasGeometry.Sea at, String name,
            By by) {
        return applySea(server, g, at, name, by, false);
    }

    // `ocean` renames the ocean the sea region lies in (#87), kept on its body's root cell; else
    // the sea region itself.
    public static Result applySea(MinecraftServer server, AtlasGeometry g, AtlasGeometry.Sea at, String name,
            By by, boolean ocean) {
        if (ocean && !RegionInfoService.inOcean(g, at)) {
            return new Result(false, "That sea is not part of an ocean");
        }
        final RegionInfo before = RegionInfoService.sea(server, at);
        final String old = ocean ? before.continent() : before.name();
        final AtlasGeometry.Sea sea = ocean ? g.bodies().root(at) : at;
        if (name != null) {
            name = clean(name);
            String problem = basic(name);
            if (problem == null) {
                problem = seaClash(server, g, sea, name);
            }
            if (problem == null) {
                problem = refused(server, by, name);
            }
            if (problem != null) {
                return new Result(false, problem);
            }
            if (name.equals(old)) {
                return new Result(false, "The sea is already called " + old);
            }
        }
        final boolean whole = ocean || !RegionInfoService.inOcean(g, at);
        if (whole) {
            AtlasNames.get(server).setSea(sea.i(), sea.j(), name);
        } else {
            AtlasNames.get(server).setSeaRegion(sea.i(), sea.j(), name);
        }
        final RegionInfo after = pushSea(server, at);
        final String now = ocean ? after.continent() : after.name();
        final double[] anchor = g.seaAnchor(sea.i(), sea.j());
        NameLog.get(server).add(by, whole ? NameLog.SEA : NameLog.SEA_REGION,
                AtlasNames.continentKey(sea.i(), sea.j()), old, now, anchor[0], anchor[1]);
        Atlas.LOGGER.info("{} renamed {} {} (cell {},{}) to {}", by.name(), ocean ? "ocean" : "sea", old, sea.i(), sea.j(),
                now);
        return new Result(true, name == null ? old + " is back to its generated name, " + now
                : "Renamed " + old + " to " + now);
    }

    // A river's rename (1.38.0, #100). `current` is every river name on the continent as it
    // stands, in order, `index` the one being renamed. Rivers have no finder of their own: the
    // caller has checked that `by` discovered the continent, whose rivers these are.
    public static Result applyRiver(MinecraftServer server, AtlasGeometry.Plate plate, int index,
            List<String> current, String name, By by) {
        name = clean(name);
        String problem = basic(name);
        if (problem == null) {
            problem = refused(server, by, name);
        }
        if (problem != null) {
            return new Result(false, problem);
        }
        final String old = current.get(index);
        if (name.equals(old)) {
            return new Result(false, "It is already called " + old);
        }
        for (int k = 0; k < current.size(); k++) {
            if (k != index && current.get(k).equalsIgnoreCase(name)) {
                return new Result(false, "Another river on this continent is already called " + current.get(k));
            }
        }
        AtlasNames.get(server).setRiver(plate.i(), plate.j(), index, name);
        NameLog.get(server).add(by, NameLog.RIVER, AtlasNames.regionKey(plate.i(), plate.j(), index), old, name,
                plate.cx(), plate.cz());
        Atlas.LOGGER.info("{} renamed {} (plate {},{} river {}) to {}", by.name(), old, plate.i(), plate.j(), index,
                name);
        return new Result(true, "Renamed " + old + " to " + name);
    }

    // Puts back the generated name of every place whose name `player` gave (#146), and returns the
    // names that went. Who gave a name is in the record; a name from before the record is taken to
    // be the finder's, the only player who could have given it.
    public static List<String> revert(MinecraftServer server, AtlasGeometry g, UUID player, By by) {
        final AtlasNames names = AtlasNames.get(server);
        final NameLog log = NameLog.get(server);
        final List<String> gone = new ArrayList<>();
        for (var e : Map.copyOf(names.continents()).entrySet()) {
            final int[] k = ints(e.getKey(), 2);
            if (k != null && log.gave(player, NameLog.CONTINENT, e.getKey(), names.continentFinder(k[0], k[1]))) {
                apply(server, g, g.plate(k[0], k[1]), 0, true, null, by);
                gone.add(e.getValue());
            }
        }
        for (var e : Map.copyOf(names.regions()).entrySet()) {
            final int[] k = ints(e.getKey(), 3);
            if (k != null && log.gave(player, NameLog.REGION, e.getKey(), names.regionFinder(k[0], k[1], k[2]))) {
                apply(server, g, g.plate(k[0], k[1]), k[2], false, null, by);
                gone.add(e.getValue());
            }
        }
        for (var e : Map.copyOf(names.rivers()).entrySet()) {
            final int[] k = ints(e.getKey(), 3);
            if (k != null && log.gave(player, NameLog.RIVER, e.getKey(), names.continentFinder(k[0], k[1]))) {
                final AtlasGeometry.Plate plate = g.plate(k[0], k[1]);
                names.setRiver(k[0], k[1], k[2], null);
                log.add(by, NameLog.RIVER, e.getKey(), e.getValue(), "its generated name", plate.cx(), plate.cz());
                AtlasNetwork.pushRivers(server, g, plate);
                gone.add(e.getValue());
            }
        }
        // A sea's own name, or its ocean's, sits on one cell; a sea region of an ocean on its own.
        for (var e : Map.copyOf(names.seas()).entrySet()) {
            final int[] k = ints(e.getKey(), 2);
            final AtlasNames.Finder ocean = names.seaFinders().get(e.getKey());
            if (k != null && log.gave(player, NameLog.SEA, e.getKey(),
                    ocean != null ? ocean : names.seaRegionFinders().get(e.getKey()))) {
                final AtlasGeometry.Sea sea = new AtlasGeometry.Sea(k[0], k[1]);
                applySea(server, g, sea, null, by, RegionInfoService.inOcean(g, sea));
                gone.add(e.getValue());
            }
        }
        for (var e : Map.copyOf(names.seaRegions()).entrySet()) {
            final int[] k = ints(e.getKey(), 2);
            if (k != null && log.gave(player, NameLog.SEA_REGION, e.getKey(),
                    names.seaRegionFinders().get(e.getKey()))) {
                applySea(server, g, new AtlasGeometry.Sea(k[0], k[1]), null, by, false);
                gone.add(e.getValue());
            }
        }
        return gone;
    }

    // "3,-2" or "3,-2,1" as numbers; null for anything else in the save.
    static int[] ints(String key, int count) {
        final String[] parts = key.split(",");
        if (parts.length != count) {
            return null;
        }
        final int[] out = new int[count];
        try {
            for (int n = 0; n < count; n++) {
                out[n] = Integer.parseInt(parts[n].trim());
            }
        } catch (NumberFormatException odd) {
            return null;
        }
        return out;
    }

    // Sends every online player the sea's info again, and that of every cell of its body (#70),
    // which all show the body's name and finder.
    public static RegionInfo pushSea(MinecraftServer server, AtlasGeometry.Sea sea) {
        final RegionInfo info = RegionInfoService.sea(server, sea);
        final List<RegionInfo> changed = new ArrayList<>();
        changed.add(info);
        final AtlasGeometry g = com.gonk.atlas.world.WorldgenState.geometry();
        if (g != null && !sea.home()) {
            for (AtlasGeometry.Sea m : g.bodies().members(g.bodies().root(sea))) {
                if (!m.equals(sea)) {
                    changed.add(RegionInfoService.sea(server, m));
                }
            }
        }
        AtlasNetwork.pushToAll(changed);
        WebMap.changed();
        return info;
    }

    private static String seaClash(MinecraftServer server, AtlasGeometry g, AtlasGeometry.Sea sea, String name) {
        final AtlasNames names = AtlasNames.get(server);
        for (var e : names.seas().entrySet()) {
            if (!e.getKey().equals(AtlasNames.continentKey(sea.i(), sea.j())) && e.getValue().equalsIgnoreCase(name)) {
                return "Another sea is already called " + e.getValue();
            }
        }
        for (var e : names.seaRegions().entrySet()) {
            if (!e.getKey().equals(AtlasNames.continentKey(sea.i(), sea.j())) && e.getValue().equalsIgnoreCase(name)) {
                return "Another sea is already called " + e.getValue();
            }
        }
        for (int i = sea.i() - CLASH_PLATES; i <= sea.i() + CLASH_PLATES; i++) {
            for (int j = sea.j() - CLASH_PLATES; j <= sea.j() + CLASH_PLATES; j++) {
                // The body's own cells all carry the name being replaced.
                if ((i == sea.i() && j == sea.j()) || names.sea(i, j) != null
                        || (!sea.home() && g.bodies().root(new AtlasGeometry.Sea(i, j)).equals(sea))) {
                    continue;
                }
                if (RegionInfoService.generatedSea(server, new AtlasGeometry.Sea(i, j)).name().equalsIgnoreCase(name)) {
                    return "Another sea is already called " + name;
                }
            }
        }
        return null;
    }

    // The checks every name goes through, whatever it names: null when fine.
    private static String basic(String name) {
        if (name.isEmpty()) {
            return "A name cannot be empty";
        }
        if (name.length() > MAX_NAME) {
            return "That name is " + name.length() + " characters; the most is " + MAX_NAME;
        }
        if (!Character.isLetter(name.codePointAt(0))) {
            return "A name has to start with a letter";
        }
        for (int k = 0; k < name.length(); k++) {
            final char ch = name.charAt(k);
            if (!allowed(ch)) {
                return "A name can only use letters, digits, spaces, apostrophes, hyphens and full stops (not '"
                        + ch + "')";
            }
        }
        return null;
    }

    // Sends every online player the plate's infos again - all regions when `region` is -1, as a
    // continent's name and finder sit in each of them. Returns the first info sent.
    static RegionInfo pushPlate(MinecraftServer server, AtlasGeometry.Plate plate, int region) {
        final List<RegionInfo> changed = new ArrayList<>();
        for (int r = 0; r < plate.regionCount(); r++) {
            if (region < 0 || r == region) {
                changed.add(RegionInfoService.info(server, plate, r));
            }
        }
        AtlasNetwork.pushToAll(changed);
        WebMap.changed();
        return changed.get(0);
    }

    // Why a new name is refused, or null if it is fine. Letters (any language), digits, spaces,
    // apostrophes, hyphens and full stops; starts with a letter; at most MAX_NAME characters; not
    // already the name of another continent (or, for a region, another region on the same
    // continent or any renamed region). Case-insensitive, so "Kaldria" and "kaldria" clash.
    public static String problem(MinecraftServer server, AtlasGeometry g, AtlasGeometry.Plate plate, int region,
            boolean continent, String name) {
        final String basic = basic(name);
        if (basic != null) {
            return basic;
        }
        final AtlasNames names = AtlasNames.get(server);
        if (continent) {
            for (var e : names.continents().entrySet()) {
                if (!e.getKey().equals(AtlasNames.continentKey(plate.i(), plate.j()))
                        && e.getValue().equalsIgnoreCase(name)) {
                    return "Another continent is already called " + e.getValue();
                }
            }
            for (int i = plate.i() - CLASH_PLATES; i <= plate.i() + CLASH_PLATES; i++) {
                for (int j = plate.j() - CLASH_PLATES; j <= plate.j() + CLASH_PLATES; j++) {
                    if ((i == plate.i() && j == plate.j()) || !g.plate(i, j).exists()
                            || names.continent(i, j) != null) {
                        continue;
                    }
                    if (Names.continent(g.seed, i, j).equalsIgnoreCase(name)) {
                        return "Another continent is already called " + name;
                    }
                }
            }
        } else {
            for (var e : names.regions().entrySet()) {
                if (!e.getKey().equals(AtlasNames.regionKey(plate.i(), plate.j(), region))
                        && e.getValue().equalsIgnoreCase(name)) {
                    return "Another region is already called " + e.getValue();
                }
            }
            for (int r = 0; r < plate.regionCount(); r++) {
                if (r != region && RegionInfoService.info(server, plate, r).name().equalsIgnoreCase(name)) {
                    return "Another region on this continent is already called " + name;
                }
            }
        }
        return null;
    }

    // Shared with the client's edit box, so it refuses the same characters as it types.
    public static boolean allowed(char ch) {
        return Character.isLetterOrDigit(ch) || ch == ' ' || ch == '\'' || ch == '-' || ch == '.';
    }
}
