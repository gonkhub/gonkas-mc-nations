package com.thee.the_e.map;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import de.bluecolored.bluemap.api.BlueMapAPI;
import de.bluecolored.bluemap.api.BlueMapMap;
import de.bluecolored.bluemap.api.BlueMapWorld;
import de.bluecolored.bluemap.api.markers.MarkerSet;
import de.bluecolored.bluemap.api.markers.LineMarker;
import de.bluecolored.bluemap.api.markers.ShapeMarker;
import de.bluecolored.bluemap.api.math.Color;
import de.bluecolored.bluemap.api.math.Line;
import de.bluecolored.bluemap.api.math.Shape;

import com.thee.the_e.theE;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

// Touches real BlueMap classes. Reached ONLY through MapIntegration, after its isAvailable()
// guard — never loaded with BlueMap absent. Same pattern as ColonyBridge and RailBridge.
//
// Signatures read off the SHIPPED 5.7 jar rather than taken from MAP.md, which verified them
// against a 2.7.0 javadoc. They match, but a doc four major versions old is not evidence:
//
//   BlueMapAPI.onEnable(Consumer<BlueMapAPI>)       // fires whenever the web map comes up
//   BlueMapAPI.getWorld(Object)  -> Optional<BlueMapWorld>
//   BlueMapWorld.getMaps()       -> Collection<BlueMapMap>
//   BlueMapMap.getMarkerSets()   -> Map<String, MarkerSet>   // MUTABLE, this is the write
//   MarkerSet(String label, boolean toggleable, boolean defaultHidden)
//   MarkerSet.setSorting(int)    // lower sorts first
//   ShapeMarker(String label, Shape shape, float y)
//   ShapeMarker.setColors(Color line, Color fill) / setLineWidth(int)
//   Shape.createRect(double minX, double minZ, double maxX, double maxZ)
//   Color(int r, int g, int b, float alpha)
//
// BlueMap's API is not available the moment our mod loads — the web map starts on its own
// schedule — so everything here runs from an onEnable callback rather than being called
// directly at startup. That is also why the renderer re-reads state on every pass instead of
// caching: the first pass may happen minutes after a world loads.
final class BlueMapBridge {

    // The marker-set id our layer owns. Stable, because writing under a changing id would
    // leave a dead layer behind on the web map every time the mod restarted.
    private static final String SET_ID = "thee_empires";
    private static final String SCULK_SET_ID = "thee_sculk";
    private static final String ROAD_SET_ID = "thee_roads";

    // Lower sorts first, so empire fills sit UNDER anything else a mod adds — Create's track
    // layer and any colony outlines should draw on top of territory, not be buried by it.
    private static final int SORTING = -10;
    // Above everything else. A road is a line a few pixels wide over two area fills; put
    // underneath either of them it is simply not visible.
    private static final int ROAD_SORTING = 0;
    // Above territory. Sculked ground is the more urgent fact about a chunk.
    private static final int SCULK_SORTING = -5;

    // Fill opacity. Deliberately low: territory is context for everything else on the map,
    // not the subject. `mapcolonies` uses 35/15 for own/other colony fills in-game and this
    // sits in the same range.
    private static final float FILL_ALPHA = 0.22f;

    // The y the flat shape is drawn at. BlueMap lays a ShapeMarker on the xz-plane at this
    // height; sea level reads correctly on an overworld map and is what BlueMap's own examples
    // use for region markers.
    private static final float SHAPE_Y = 64.0f;

    private BlueMapBridge() {
    }

    // Registers a callback that redraws whenever BlueMap becomes available. BlueMap calls it
    // on its own thread and again after every reload, so the supplier is asked for fresh data
    // each time rather than being handed a snapshot.
    static void onReady(Runnable redraw) {
        BlueMapAPI.onEnable(api -> {
            theE.LOGGER.info("[{}] BlueMap is up; drawing nation territory", theE.MODID);
            redraw.run();
        });
    }

    // Replaces our marker set on every map of the given dimension.
    //
    // REPLACED WHOLESALE, not diffed. Territory changes shape as colonies grow and as nations
    // gain and lose members, so working out which markers to add and remove would be strictly
    // more code than rebuilding a set that takes microseconds to build. Removing the old set
    // first also means a nation that no longer exists cannot leave its colour behind.

    // The sculk layer.
    //
    // A SEPARATE MARKER SET, so a player can switch politics and sculk independently — they
    // overlap constantly and reading one through the other is the main thing that would make
    // either useless. SCULK.md is explicit that this is not decoration: *"This server is
    // organised around its map; a sculk you cannot see is a sculk nobody fights."*
    //
    // ONE RECTANGLE PER NODE, and no rectangle covering needed at all: a node's zone is a
    // Chebyshev square around its centre (see SculkService.stageAt), so the shape IS a
    // rectangle. The empire layer needs ChunkRects because colony claims are arbitrary; this
    // does not.
    //
    // DRAWN ON TOP OF TERRITORY (a higher sorting value), because sculk-held ground is the more
    // urgent fact about a chunk: at stage 2 nothing can be claimed there at all.
    static void drawSculk(ResourceKey<Level> dimension, List<MapIntegration.SculkShape> nodes) {
        final BlueMapAPI api = BlueMapAPI.getInstance().orElse(null);
        if (api == null) {
            return;
        }
        final BlueMapWorld world = api.getWorld(dimension).orElse(null);
        if (world == null) {
            return;
        }
        for (BlueMapMap map : world.getMaps()) {
            final Map<String, MarkerSet> sets = map.getMarkerSets();
            if (nodes.isEmpty()) {
                sets.remove(SCULK_SET_ID);
                continue;
            }
            final MarkerSet set = new MarkerSet("The Sculk", true, false);
            set.setSorting(SCULK_SORTING);
            int markers = 0;
            for (MapIntegration.SculkShape node : nodes) {
                // DEEPER STAGES ARE MORE OPAQUE, which is the only visual cue that needs to
                // survive being looked at quickly: a faint ring is a nuisance, a solid one is
                // a server problem. Colour is fixed rather than per-node — the Sculk is one
                // antagonist, not a set of factions.
                final float alpha = Math.min(0.55f, 0.12f + 0.11f * node.stage());
                // PURPLE, on request: the sculk should read as a hostile territory at a
                // glance, next to whatever colours the nations happen to have.
                final Color fill = new Color(138, 43, 196, alpha);
                final Shape shape = Shape.createRect(
                        (node.centreChunkX() - node.radiusChunks()) * 16.0D,
                        (node.centreChunkZ() - node.radiusChunks()) * 16.0D,
                        (node.centreChunkX() + node.radiusChunks() + 1) * 16.0D,
                        (node.centreChunkZ() + node.radiusChunks() + 1) * 16.0D);
                final ShapeMarker marker = new ShapeMarker(node.label(), shape, SHAPE_Y);
                // Outlined, unlike territory: one node is one whole shape, so an outline is a
                // real border rather than an internal seam, and the edge is exactly where
                // claiming stops working.
                marker.setColors(new Color(168, 85, 230, 0.9f), fill);
                marker.setLineWidth(2);
                set.getMarkers().put(node.id(), marker);
                markers++;
            }
            sets.put(SCULK_SET_ID, set);
            final int drawn = markers;
            theE.LOGGER.debug("[{}] drew {} sculk zone(s) on map {}",
                    theE.MODID, drawn, map.getId());
        }
    }

    // The roads layer: one polyline per signposted connection.
    //
    // LineMarker rather than a chain of small shapes, because the thing being drawn is a
    // route and a route is a line. The points are the actual sign positions, so the drawn
    // road bends exactly where the player who built it had to bend.
    //
    // DEPTH TEST OFF, so the line stays visible where the road runs through a cutting, a
    // tunnel or a forest. A road you can only see on flat open ground is a road you cannot
    // follow, and the map is how this server is navigated.
    //
    // Drawn at each sign's own y rather than flattened to sea level: BlueMap places line
    // points in 3D, and a mountain road laid at y=64 would hang in the air over the valley
    // it climbs out of.
    static void drawRoads(ResourceKey<Level> dimension, List<MapIntegration.RoadShape> roads) {
        final BlueMapAPI api = BlueMapAPI.getInstance().orElse(null);
        if (api == null) {
            return;
        }
        final BlueMapWorld world = api.getWorld(dimension).orElse(null);
        if (world == null) {
            return;
        }
        for (BlueMapMap map : world.getMaps()) {
            final Map<String, MarkerSet> sets = map.getMarkerSets();
            if (roads.isEmpty()) {
                sets.remove(ROAD_SET_ID);
                continue;
            }
            final MarkerSet set = new MarkerSet("Roads", true, false);
            set.setSorting(ROAD_SORTING);
            for (MapIntegration.RoadShape road : roads) {
                final List<com.flowpowered.math.vector.Vector3d> points = new ArrayList<>();
                for (net.minecraft.core.BlockPos pos : road.path()) {
                    // Centre of the block, so the line runs down the middle of the route
                    // rather than along the corner of every sign's block.
                    points.add(new com.flowpowered.math.vector.Vector3d(
                            pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D));
                }
                final LineMarker marker = new LineMarker(road.label(), new Line(points));
                // Warm stone, so a road reads as built infrastructure next to whatever
                // colours the nations pick and the sculk's purple.
                marker.setLineColor(new Color(222, 184, 122, 0.95f));
                marker.setLineWidth(3);
                marker.setDepthTestEnabled(false);
                set.getMarkers().put(road.id(), marker);
            }
            sets.put(ROAD_SET_ID, set);
            theE.LOGGER.debug("[{}] drew {} road(s) on map {}",
                    theE.MODID, roads.size(), map.getId());
        }
    }

    static void draw(ResourceKey<Level> dimension, List<MapIntegration.EmpireShape> empires) {
        final BlueMapAPI api = BlueMapAPI.getInstance().orElse(null);
        if (api == null) {
            return;
        }
        // getWorld takes an Object and accepts a dimension key among other things, which is
        // why the parameter is untyped in the API. Empty when BlueMap is not rendering this
        // dimension at all — a perfectly normal case for a modded world with many.
        final BlueMapWorld world = api.getWorld(dimension).orElse(null);
        if (world == null) {
            return;
        }

        for (BlueMapMap map : world.getMaps()) {
            final Map<String, MarkerSet> sets = map.getMarkerSets();
            if (empires.isEmpty()) {
                sets.remove(SET_ID);
                continue;
            }
            // Toggleable so a player can switch politics off, and NOT hidden by default: on
            // this server the map is how the place is organised, so territory is the first
            // thing somebody opening it should see.
            final MarkerSet set = new MarkerSet("Nations", true, false);
            set.setSorting(SORTING);

            int markers = 0;
            for (MapIntegration.EmpireShape empire : empires) {
                final Color fill = new Color(
                        (empire.colour() >> 16) & 0xFF,
                        (empire.colour() >> 8) & 0xFF,
                        empire.colour() & 0xFF,
                        FILL_ALPHA);
                for (ChunkRects.Rect rect : empire.rects()) {
                    // Chunk coords to block coords. The far edge is +16 rather than +15 so
                    // abutting rectangles share an exact edge — a 15 would leave a one-block
                    // seam between every pair and the fill would look hatched.
                    final Shape shape = Shape.createRect(
                            rect.minChunkX() * 16.0D,
                            rect.minChunkZ() * 16.0D,
                            (rect.maxChunkX() + 1) * 16.0D,
                            (rect.maxChunkZ() + 1) * 16.0D);
                    final ShapeMarker marker = new ShapeMarker(empire.label(), shape, SHAPE_Y);
                    // Fill only. Each rectangle is a piece of a larger region, so an outline
                    // would draw the internal seams between pieces as if they were borders —
                    // see ChunkRects for why the shape is covered rather than traced.
                    marker.setColors(new Color(0, 0, 0, 0.0f), fill);
                    marker.setLineWidth(0);
                    set.getMarkers().put(empire.id() + "_" + markers, marker);
                    markers++;
                }
            }
            sets.put(SET_ID, set);
            final int drawn = markers;
            theE.LOGGER.debug("[{}] drew {} territory rect(s) for {} nation(s) on map {}",
                    theE.MODID, drawn, empires.size(), map.getId());
        }
    }
}
