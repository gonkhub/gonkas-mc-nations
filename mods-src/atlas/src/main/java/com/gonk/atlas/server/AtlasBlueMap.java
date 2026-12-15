package com.gonk.atlas.server;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.net.RegionInfo;
import com.gonk.atlas.world.AtlasNames;
import com.gonk.atlas.world.WorldgenState;

import de.bluecolored.bluemap.api.BlueMapAPI;
import de.bluecolored.bluemap.api.BlueMapMap;
import de.bluecolored.bluemap.api.BlueMapWorld;
import de.bluecolored.bluemap.api.markers.HtmlMarker;
import de.bluecolored.bluemap.api.markers.MarkerSet;
import de.bluecolored.bluemap.api.markers.POIMarker;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;

// NAMES AND DISCOVERERS ON THE WEB MAP (1.38.0, gonkhub/gonkas-mc-nations#120).
//
// The design brief calls the public BlueMap "the advertisement": a map of a permanent world with
// the names its players gave it and who found what. Everything it needs was already kept by
// AtlasNames - the names, and the first player into each continent, region, ocean and sea. This
// draws them.
//
// ONLY WHAT SOMEBODY HAS FOUND. A place with no finder has no label: the web map shows the world
// as far as its players have been, like the map in the game.
//
// TWO SETS, BY ZOOM, as the game's own map does it: continents and oceans from far off, regions
// and seas close in. Each can be switched off in BlueMap's menu, and BlueMap's marker list for
// either reads as the list of who discovered what, since each label's entry says so.
//
// REPLACED WHOLESALE on every change, like the nation layer in thee: a few hundred labels take no
// time to build, and nothing can be left behind by a rename.
//
// Every BlueMap type in the mod is in this class. WebMap is the only caller, and only when BlueMap
// is installed.
final class AtlasBlueMap {
    private static final String FAR_SET = "atlas_far";
    private static final String NEAR_SET = "atlas_near";
    private static final String REACH_SET = "atlas_reach";
    // The label's height: sea level, where BlueMap's own examples put flat markers.
    private static final double Y = 64.0D;
    // Camera distances, in blocks. Continents are 14,000 apart, so their names want to appear
    // about where one fills the screen and regions' names to take over below that.
    private static final double SWITCH = 9_000.0D;
    private static final double FAR_MAX = 400_000.0D;

    private record Label(String id, String name, String finder, double x, double z, boolean far, boolean water) {
    }

    private AtlasBlueMap() {
    }

    static void init() {
        // BlueMap calls this on its own thread, and again after every reload: only a flag is set,
        // and the server thread does the drawing.
        BlueMapAPI.onEnable(api -> {
            WebMap.changed();
            WebMap.reachChanged();
        });
    }

    // False when BlueMap is not up, so the caller keeps the redraw pending.
    static boolean draw(MinecraftServer server) {
        final BlueMapAPI api = BlueMapAPI.getInstance().orElse(null);
        if (api == null) {
            return false;
        }
        final AtlasGeometry g = WorldgenState.geometry();
        final BlueMapWorld world = api.getWorld(Level.OVERWORLD).orElse(null);
        if (g == null || world == null) {
            return true;
        }
        final List<Label> labels = labels(server, g);
        for (BlueMapMap map : world.getMaps()) {
            final Map<String, MarkerSet> sets = map.getMarkerSets();
            final MarkerSet far = new MarkerSet("Continents and oceans", true, false);
            final MarkerSet near = new MarkerSet("Regions and seas", true, false);
            for (Label label : labels) {
                final HtmlMarker marker = HtmlMarker.builder()
                        .label(label.name() + " - discovered by " + label.finder())
                        .position(label.x(), Y, label.z())
                        .html(html(label))
                        .minDistance(label.far() ? SWITCH : 0.0D)
                        .maxDistance(label.far() ? FAR_MAX : SWITCH)
                        .build();
                (label.far() ? far : near).getMarkers().put(label.id(), marker);
            }
            sets.put(FAR_SET, far);
            sets.put(NEAR_SET, near);
        }
        Atlas.LOGGER.debug("[atlas] drew {} names on the web map", labels.size());
        return true;
    }

    // The farthest reach (#132): a flag at each of the ten farthest players' farthest point, the
    // farthest first in BlueMap's list. False when BlueMap is not up.
    static boolean drawReach(MinecraftServer server) {
        final BlueMapAPI api = BlueMapAPI.getInstance().orElse(null);
        if (api == null) {
            return false;
        }
        final BlueMapWorld world = api.getWorld(Level.OVERWORLD).orElse(null);
        if (world == null) {
            return true;
        }
        final List<Reach.Mark> top = Reach.get(server).top(Reach.TOP);
        for (BlueMapMap map : world.getMaps()) {
            final MarkerSet set = new MarkerSet("Farthest reach", true, false);
            int rank = 0;
            for (Reach.Mark m : top) {
                rank++;
                final String blocks = Reach.blocks(m.distance());
                set.getMarkers().put("reach_" + m.id(), POIMarker.builder()
                        .label(m.name() + " \u2014 " + blocks + " blocks")
                        .detail("<b>" + rank + ". " + escape(m.name()) + "</b><br>" + blocks
                                + " blocks from the middle of the world")
                        .position(m.x() + 0.5D, m.y(), m.z() + 0.5D)
                        .sorting(rank)
                        .build());
            }
            map.getMarkerSets().put(REACH_SET, set);
        }
        return true;
    }

    private static List<Label> labels(MinecraftServer server, AtlasGeometry g) {
        final AtlasNames names = AtlasNames.get(server);
        final List<Label> out = new ArrayList<>();
        for (String key : names.continentFinders().keySet()) {
            final int[] k = ints(key, 2);
            final AtlasGeometry.Plate plate = k == null ? null : g.plate(k[0], k[1]);
            if (plate == null || !plate.exists()) {
                continue;
            }
            final RegionInfo info = RegionInfoService.info(server, plate, 0);
            if (!info.continentFinder().isEmpty()) {
                out.add(new Label("c_" + k[0] + "_" + k[1], info.continent(), info.continentFinder(), plate.cx(),
                        plate.cz(), true, false));
            }
        }
        for (String key : names.regionFinders().keySet()) {
            final int[] k = ints(key, 3);
            final AtlasGeometry.Plate plate = k == null ? null : g.plate(k[0], k[1]);
            if (plate == null || !plate.exists() || k[2] < 0 || k[2] >= plate.regionCount()) {
                continue;
            }
            final RegionInfo info = RegionInfoService.info(server, plate, k[2]);
            if (!info.regionFinder().isEmpty()) {
                out.add(new Label("r_" + k[0] + "_" + k[1] + "_" + k[2], info.name(), info.regionFinder(),
                        plate.regionX(k[2]), plate.regionZ(k[2]), false, false));
            }
        }
        if (WorldgenState.seas() == null) {
            return out;
        }
        // A sea cell with a finder of either kind: the sea region there, and - on the cell an
        // ocean's name is kept on - the ocean.
        final java.util.Set<String> cells = new java.util.LinkedHashSet<>(names.seaRegionFinders().keySet());
        cells.addAll(names.seaFinders().keySet());
        for (String key : cells) {
            final int[] k = ints(key, 2);
            if (k == null) {
                continue;
            }
            final AtlasGeometry.Sea sea = new AtlasGeometry.Sea(k[0], k[1]);
            final RegionInfo info = RegionInfoService.sea(server, sea);
            final double[] at = g.seaAnchor(k[0], k[1]);
            if (!info.regionFinder().isEmpty()) {
                out.add(new Label("s_" + k[0] + "_" + k[1], info.name(), info.regionFinder(), at[0], at[1], false,
                        true));
            }
            if (!info.continentFinder().isEmpty() && !info.continent().isEmpty() && RegionInfoService.inOcean(g, sea)
                    && g.bodies().root(sea).equals(sea)) {
                out.add(new Label("o_" + k[0] + "_" + k[1], info.continent(), info.continentFinder(), at[0], at[1],
                        true, true));
            }
        }
        return out;
    }

    // "3,-2" or "3,-2,1" as numbers; null for anything else in the save.
    private static int[] ints(String key, int count) {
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

    // The label as it sits on the map: the name, and under it who found the place. Gold for
    // land and blue for water, the colours the game's map uses; capitals for the far set.
    private static String html(Label label) {
        final String colour = label.water() ? "#9ad0ff" : label.far() ? "#f2d27a" : "#ffffff";
        final String name = escape(label.far() ? label.name().toUpperCase(java.util.Locale.ROOT) : label.name());
        return "<div style=\"transform:translate(-50%,-50%);text-align:center;white-space:nowrap;"
                + "pointer-events:none;font-family:sans-serif;text-shadow:0 0 3px #000,0 0 3px #000;color:" + colour
                + ";font-weight:bold;font-size:" + (label.far() ? 20 : 14) + "px\">" + name
                + "<div style=\"font-weight:normal;font-size:11px;color:#dddddd\">Discovered by "
                + escape(label.finder()) + "</div></div>";
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
