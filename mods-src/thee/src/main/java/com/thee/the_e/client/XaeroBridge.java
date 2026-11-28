package com.thee.the_e.client;

import java.util.ArrayList;

import xaero.common.XaeroMinimapSession;
import xaero.common.minimap.waypoints.Waypoint;
import xaero.common.minimap.waypoints.WaypointSet;
import xaero.common.minimap.waypoints.WaypointWorld;
import xaero.common.minimap.waypoints.WaypointsManager;
import xaero.map.WorldMapSession;
import xaero.map.gui.GuiMap;

import net.minecraft.client.Minecraft;

// Touches real Xaero Minimap/World Map classes — public but UNPUBLISHED internals, same
// caution §12.3 gives VendorBridge. Verified against the actual
// shipped jars with javap before writing this, not guessed.
//
// Waypoints (xaerominimap, xaerominimap-neoforge-1.21.1-26.4.2.jar): there is no dedicated
// "addWaypoint" method anywhere in the chain —
//   XaeroMinimapSession.getCurrentSession().getWaypointsManager().getCurrentWorld()
//       .getCurrentSet().getList()
// is a plain ArrayList<Waypoint>, and a mod adds a waypoint by adding to it directly.
//
// The fullscreen map (xaeroworldmap, xaeroworldmap-neoforge-1.21.1-1.44.2.jar,
// xaero.map.gui.GuiMap — the screen "M" already opens) is a SEPARATE mod/jar from the
// minimap, sharing the same waypoint data but with its own session
// (xaero.map.WorldMapSession.getCurrentSession()). Corrected mid-session, 2026-07-29: the
// first version of this bridge only dropped a waypoint; the user's actual ask was to open
// this screen, on the settlement's location, which needed a second jar and a second pass
// of reading the real classes.
//
// GuiMap's own camera-pan-to-a-point machinery (cameraDestination,
// cameraDestinationAnimX/Z) is PRIVATE with no public setter — reflecting into it would be
// a step past what even the unpublished-but-public methods this project otherwise relies on
// are willing to risk (§12.3 pins versions and re-verifies public signatures on every bump;
// private fields carry no compatibility expectation at all). Opening with `waypointMenu =
// true` instead — a genuinely PUBLIC field — puts the new waypoint straight in front of the
// player, one click from centering on it, without that risk.
//
// Only ever called from XaeroIntegration, after its own isAvailable() guard — this class is
// never loaded, let alone executed, with Xaero absent. Same lazy-class-loading pattern that
// makes every other bridge in this mod safe to reference from a guarded facade.
final class XaeroBridge {
    private XaeroBridge() {
    }

    // Opaque light blue — arbitrary but stable, so every route waypoint this mod drops
    // looks the same on the map rather than picking a colour per call. Not yet confirmed
    // against a running client whether Xaero expects 0xRRGGBB or 0xAARRGGBB here — the
    // first real test of this whole bridge is still pending, per XaeroIntegration's class
    // comment.
    private static final int WAYPOINT_COLOR = 0xFF3399FF;
    private static final String WAYPOINT_SYMBOL = "T";

    // Adds a waypoint if this settlement does not already have one, then opens the
    // fullscreen map with the waypoint list showing it. Both halves of "add the waypoint if
    // they don't already have it, then pull up the map" from one call, since neither half
    // is any use to a caller without the other.
    static void openWorldMap(String name, int x, int y, int z) {
        addWaypointIfMissing(name, x, y, z);

        WorldMapSession mapSession = WorldMapSession.getCurrentSession();
        if (mapSession == null || !mapSession.isUsable()) {
            return;
        }
        Minecraft client = Minecraft.getInstance();
        if (client.player == null) {
            return;
        }
        GuiMap guiMap = new GuiMap(client.screen, client.screen, mapSession.getMapProcessor(), client.player);
        guiMap.waypointMenu = true;
        client.setScreen(guiMap);
    }

    // Deduped by NAME, not position — settlement names are unique across the world
    // (ECONOMY_DESIGN.md §6.1a), so re-clicking "Map" on the same route repeatedly does not
    // pile up duplicate waypoints at the same spot.
    private static void addWaypointIfMissing(String name, int x, int y, int z) {
        WaypointSet set = currentWaypointSet();
        if (set == null) {
            return;
        }
        ArrayList<Waypoint> list = set.getList();
        for (Waypoint existing : list) {
            if (name.equals(existing.getName())) {
                return;
            }
        }
        // Deliberately NOT resolving a specific dimension here. getCurrentWorld() (below,
        // inside currentWaypointSet) always answers for the CLIENT'S CURRENT dimension,
        // which is correct for the common case (almost every settlement is overworld) but
        // would misplace a waypoint for the rare cross-dimension route (Township-only, per
        // CaravanService's cross-dimension notional distance). Resolving a specific
        // WaypointWorld by dimension key needs more of Xaero's world/container id scheme
        // than this pass verified — a known limitation to close later, not an oversight to
        // hide.
        list.add(new Waypoint(x, y, z, name, WAYPOINT_SYMBOL, WAYPOINT_COLOR));
    }

    private static WaypointSet currentWaypointSet() {
        XaeroMinimapSession session = XaeroMinimapSession.getCurrentSession();
        if (session == null) {
            return null;
        }
        WaypointsManager manager = session.getWaypointsManager();
        if (manager == null) {
            return null;
        }
        WaypointWorld world = manager.getCurrentWorld();
        return world == null ? null : world.getCurrentSet();
    }
}
