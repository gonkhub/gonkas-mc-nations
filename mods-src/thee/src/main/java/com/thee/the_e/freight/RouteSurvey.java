package com.thee.the_e.freight;

import java.util.List;

import net.minecraft.core.BlockPos;

// One water survey between two colonies' docks, run a slice at a time (WaterRoutes.step).
// WaterSurvey searches column by column and suits rivers and short crossings; SeaSurvey searches
// chunk by chunk and suits an ocean (#79).
interface RouteSurvey {
    // Spend up to `nodes` expansions and `loads` reads from disk. Returns the result so far.
    WaterSurvey.Result step(int nodes, int loads);

    // The route from A's side to B's side as waypoints (y = 0), empty unless CONNECTED.
    List<BlockPos> path();

    // Its length in blocks, 0 unless CONNECTED.
    int length();

    int expanded();

    int chunksLoaded();
}
