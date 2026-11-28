package com.thee.the_e.rail;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.simibubi.create.Create;
import com.simibubi.create.content.trains.graph.EdgePointType;
import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.content.trains.station.GlobalStation;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;

// Touches real Create classes. Reached ONLY through CreateRailIntegration, after its
// isAvailable() guard — never loaded, let alone executed, with Create absent. Same
// lazy-class-loading pattern as ColonyBridge and XaeroBridge.
//
// Every signature here was read off the shipped jar with javap before it was written, the
// rule this codebase states about itself:
//
//   Create.RAILWAYS                                    -> GlobalRailwayManager  (public field)
//   GlobalRailwayManager.sided(LevelAccessor)           -> the server-side manager
//   GlobalRailwayManager.trackNetworks                  -> Map<UUID, TrackGraph> (public field)
//   TrackGraph.id                                       -> UUID                  (public field)
//   TrackGraph.getPoints(EdgePointType.STATION)          -> Collection<GlobalStation>
//   GlobalStation.getBlockEntityPos()                    -> BlockPos
//   GlobalStation.getBlockEntityDimension()              -> ResourceKey<Level>
//   GlobalStation.name                                   -> String               (public field)
//
// THE WHOLE POINT, AND WHY THIS IS CHEAP: Create already maintains a server-side graph of
// connected track, and a station's position is stored ON the graph rather than read from the
// world. So "are these two places on the same rail network" is a map lookup over in-memory
// data — no pathfinding, no chunk loading, no caching, and no cost that scales with distance.
// NATION-MODEL-SURVEY.md is explicit that this is why rail eligibility gets built before
// water or land: nobody maintains a graph for those, so they cannot be answered this way at
// any price.
//
// It is also the pattern the rest of this pack uses on purpose — derive from a structure
// someone else already maintains. `create_bluemap` reads the same track data to draw it on
// the web map, so there is a working precedent in the pack for reading it.
final class RailBridge {

    private RailBridge() {
    }

    // The ids of every track graph that has a Create station within `range` blocks of `pos`
    // in `dimension`.
    //
    // A SET because one colony can legitimately sit on several networks: a mainline and an
    // unconnected industrial spur are two graphs, and a colony with a platform on each is on
    // both. Two colonies are rail-linked when their sets intersect.
    //
    // `sided(server.overworld())` rather than `Create.RAILWAYS` directly. The field holds the
    // common instance and Create keeps a separate client copy; asking for the sided one is
    // what guarantees this reads the server's graph. Harmless on a dedicated server, correct
    // on an integrated one, which is where it would otherwise have silently read the client's
    // view.
    static Set<UUID> graphsNear(MinecraftServer server, ResourceKey<Level> dimension, BlockPos pos,
            int range) {
        final Set<UUID> found = new HashSet<>();
        final long rangeSq = (long) range * (long) range;

        for (TrackGraph graph : Create.RAILWAYS.sided(server.overworld()).trackNetworks.values()) {
            final Collection<GlobalStation> stations = graph.getPoints(EdgePointType.STATION);
            for (GlobalStation station : stations) {
                final BlockPos at = station.getBlockEntityPos();
                if (at == null || station.getBlockEntityDimension() != dimension) {
                    continue;
                }
                if (at.distSqr(pos) <= rangeSq) {
                    found.add(graph.id);
                    // One match is enough to put this colony on this graph; the rest of this
                    // graph's stations cannot change that answer.
                    break;
                }
            }
        }
        return found;
    }

    // The names of Create stations within range, for operator output. Separate from the
    // graph query because it costs a second walk and nothing but a command wants it.
    static List<String> stationNames(MinecraftServer server, ResourceKey<Level> dimension, BlockPos pos,
            int range) {
        final List<String> names = new java.util.ArrayList<>();
        final long rangeSq = (long) range * (long) range;
        for (TrackGraph graph : Create.RAILWAYS.sided(server.overworld()).trackNetworks.values()) {
            for (GlobalStation station : graph.getPoints(EdgePointType.STATION)) {
                final BlockPos at = station.getBlockEntityPos();
                if (at == null || station.getBlockEntityDimension() != dimension) {
                    continue;
                }
                if (at.distSqr(pos) <= rangeSq) {
                    names.add((station.name == null || station.name.isBlank() ? "<unnamed>" : station.name)
                            + " @ " + at.toShortString());
                }
            }
        }
        return names;
    }
}
