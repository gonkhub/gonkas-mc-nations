package com.thee.the_e.client;

import net.neoforged.fml.ModList;

// Optional Xaero integration — the "Map" button on the settlement Routes page (item 3,
// second patch, 2026-07-29). Guarded exactly like every other optional integration in this
// mod (NumismaticsIntegration, ColonyIntegration): nothing outside this class ever
// references a Xaero type, so the settlement core works fine with Xaero absent, and class
// loading is lazy enough that XaeroBridge is never even touched unless isAvailable() has
// already passed.
//
// Corrected mid-session, 2026-07-29: the first version of this only dropped a waypoint on
// the minimap (xaerominimap). The actual request was to open the fullscreen zoom/drag map
// (the screen "M" opens) on the settlement's location — a different mod/jar
// (xaeroworldmap), gated on its own presence check here rather than xaerominimap's, since a
// pack could in principle carry one without the other.
//
// Client-only by construction. Only ever called from SettlementMarketScreen, which is
// itself never loaded on a dedicated server — no separate logical-side check is needed here
// for the same reason none of the other client screen classes have one.
//
// Not verified in this session's dev environment: neither Xaero jar is one of the mods that
// environment loads (it mirrors a deliberately small mod set, per §11.1), so this is built
// against the real jars' public classes (verified with javap against
// xaerominimap-neoforge-1.21.1-26.4.2.jar and xaeroworldmap-neoforge-1.21.1-1.44.2.jar) but
// not yet exercised in a running client. Treat it the way §12.3 treats every bridge here:
// pin the versions, re-verify the signatures on any Xaero update, and confirm end-to-end the
// first time it is actually clicked in play.
public final class XaeroIntegration {
    public static final String MINIMAP_MODID = "xaerominimap";
    public static final String WORLDMAP_MODID = "xaeroworldmap";

    private XaeroIntegration() {
    }

    // Both jars, since opening the fullscreen map needs xaeroworldmap and dropping the
    // waypoint that map will show needs xaerominimap — the button is only meaningful with
    // both present.
    public static boolean isAvailable() {
        return ModList.get().isLoaded(MINIMAP_MODID) && ModList.get().isLoaded(WORLDMAP_MODID);
    }

    // Adds a waypoint at the settlement's position if it does not already have one, then
    // opens the fullscreen map with the waypoint list showing it. Silently does nothing if
    // Xaero is not loaded, or has no active session yet (e.g. not fully in a world) — a
    // convenience button failing quietly is correct here; there is nothing a player can do
    // about either case from this screen.
    public static void openMapAt(String name, int x, int y, int z) {
        if (!isAvailable()) {
            return;
        }
        XaeroBridge.openWorldMap(name, x, y, z);
    }

    // The nation territory layer (XaeroTerritoryLayer). Called once from theEClient; does
    // nothing without Xaero's World Map, so a client without it simply sees no territories.
    public static void initTerritoryLayer() {
        if (!isAvailable()) {
            return;
        }
        XaeroTerritoryLayer.init();
    }

    // `/nation border draw` arrived: open the world map in draw mode. Without Xaero there is
    // nowhere to draw, and the player is told so rather than left waiting for a map.
    public static void openTerritoryEditor(String nationName) {
        if (!isAvailable()) {
            ClientTerritory.stopEditing();
            final var mc = net.minecraft.client.Minecraft.getInstance();
            if (mc.player != null) {
                mc.player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                        "Drawing a territory needs Xaero's World Map"), false);
            }
            return;
        }
        XaeroTerritoryLayer.open();
    }
}
