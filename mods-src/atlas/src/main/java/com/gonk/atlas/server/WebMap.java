package com.gonk.atlas.server;

import net.minecraft.server.MinecraftServer;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

// The web map (BlueMap), from the side that must load without it (#120).
//
// Nothing here names a BlueMap type: those are all in AtlasBlueMap, which is only ever touched
// once ModList says BlueMap is installed. Discovery and Renames call changed() whenever a name or
// a finder changes; the labels are redrawn a few seconds later, on the server thread, all at once.
// Reach calls reachChanged() when the top ten farthest players move (#132); their flags are a set
// of their own, redrawn at most every thirty seconds however far a top-ten explorer rides.
public final class WebMap {
    // How often a pending redraw is looked at. A burst of discoveries is one redraw.
    private static final int EVERY_TICKS = 100;
    private static final int REACH_EVERY_TICKS = 600;

    private static boolean present;
    private static volatile boolean dirty;
    private static volatile boolean reachDirty;

    private WebMap() {
    }

    public static void changed() {
        dirty = true;
    }

    public static void reachChanged() {
        reachDirty = true;
    }

    public static void onServerStarted(ServerStartedEvent event) {
        present = ModList.get().isLoaded("bluemap");
        if (present) {
            AtlasBlueMap.init();
            dirty = true;
            reachDirty = true;
        }
    }

    public static void onServerTick(ServerTickEvent.Post event) {
        final MinecraftServer server = event.getServer();
        if (present && reachDirty && server.getTickCount() % REACH_EVERY_TICKS == 0) {
            reachDirty = false;
            try {
                if (!AtlasBlueMap.drawReach(server)) {
                    reachDirty = true;
                }
            } catch (Throwable error) {
                com.gonk.atlas.Atlas.LOGGER.warn("[atlas] could not draw the farthest reach on the web map", error);
            }
        }
        if (!present || !dirty || server.getTickCount() % EVERY_TICKS != 0) {
            return;
        }
        dirty = false;
        try {
            if (!AtlasBlueMap.draw(server)) {
                // BlueMap is not up yet; it asks again itself when it is.
                dirty = true;
            }
        } catch (Throwable error) {
            // Another mod's map must never take the server down with it.
            com.gonk.atlas.Atlas.LOGGER.warn("[atlas] could not draw names on the web map", error);
        }
    }
}
