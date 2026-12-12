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

    // Is there a way along this track network, from a station at one colony's huts to a station
    // at the other's, over track the Sculk does not hold (thee 1.69.0)? The walk itself is
    // SculkRoutes.open; this hands it Create's graph:
    //
    //   GlobalStation.edgeLocation                        -> Couple<TrackNodeLocation>, the two
    //                                                        ends of the piece of track it is on
    //   TrackGraph.locateNode(TrackNodeLocation)          -> TrackNode
    //   TrackGraph.getConnectionsFrom(TrackNode)          -> Map<TrackNode, TrackEdge>
    //   TrackEdge.isInterDimensional()                    -> true for the step through a portal
    //   TrackNode.getLocation()                           -> TrackNodeLocation
    //   TrackNodeLocation.getLocation() / .dimension      -> Vec3 in blocks / the level it is in
    //
    // Each piece of track is taken as the straight line between its two ends. A curve is a few
    // dozen blocks at most and its ends are on it, so a chunk of Sculk it clips is not missed by
    // more than the corner of one.
    //
    // TRUE when the network or either end cannot be read: this only ever takes a link away, and
    // must not take one away on a guess.
    static boolean open(MinecraftServer server, com.thee.the_e.settlement.SettlementData data, UUID graphId,
            String key, ResourceKey<Level> dimensionA, List<BlockPos> hutsA, ResourceKey<Level> dimensionB,
            List<BlockPos> hutsB, int range) {
        final TrackGraph graph = Create.RAILWAYS.sided(server.overworld()).trackNetworks.get(graphId);
        if (graph == null) {
            return true;
        }
        final Set<com.simibubi.create.content.trains.graph.TrackNode> starts = stationNodes(graph, dimensionA, hutsA, range);
        final Set<com.simibubi.create.content.trains.graph.TrackNode> ends = stationNodes(graph, dimensionB, hutsB, range);
        if (starts.isEmpty() || ends.isEmpty()) {
            return true;
        }
        return com.thee.the_e.sculk.SculkRoutes.open(server, data, key, server.overworld().getGameTime(), starts,
                ends::contains, legs(graph));
    }

    // The same walk, answered with the city of the Sculk that stops it, or null when it gets
    // through or cannot be read. Not kept: asked only for the list of cut links.
    @org.jetbrains.annotations.Nullable
    static com.thee.the_e.sculk.SculkNode blocker(MinecraftServer server,
            com.thee.the_e.settlement.SettlementData data, UUID graphId, ResourceKey<Level> dimensionA,
            List<BlockPos> hutsA, ResourceKey<Level> dimensionB, List<BlockPos> hutsB, int range) {
        final TrackGraph graph = Create.RAILWAYS.sided(server.overworld()).trackNetworks.get(graphId);
        if (graph == null) {
            return null;
        }
        final Set<com.simibubi.create.content.trains.graph.TrackNode> starts = stationNodes(graph, dimensionA, hutsA, range);
        final Set<com.simibubi.create.content.trains.graph.TrackNode> ends = stationNodes(graph, dimensionB, hutsB, range);
        if (starts.isEmpty() || ends.isEmpty()) {
            return null;
        }
        return com.thee.the_e.sculk.SculkRoutes.blocker(server, data, starts, ends::contains, legs(graph));
    }

    // Each piece of track out of a node, as a leg for SculkRoutes.
    private static java.util.function.Function<com.simibubi.create.content.trains.graph.TrackNode,
            List<com.thee.the_e.sculk.SculkRoutes.Leg<com.simibubi.create.content.trains.graph.TrackNode>>> legs(
                    TrackGraph graph) {
        return node -> {
            final List<com.thee.the_e.sculk.SculkRoutes.Leg<com.simibubi.create.content.trains.graph.TrackNode>>
                    legs = new java.util.ArrayList<>();
            final var from = node.getLocation();
            final var fromAt = from.getLocation();
            for (var entry : graph.getConnectionsFrom(node).entrySet()) {
                final var to = entry.getKey().getLocation();
                final var toAt = to.getLocation();
                final boolean portal = entry.getValue().isInterDimensional() || from.dimension != to.dimension;
                legs.add(new com.thee.the_e.sculk.SculkRoutes.Leg<>(entry.getKey(),
                        portal ? null : from.dimension, fromAt.x, fromAt.z, toAt.x, toAt.z));
            }
            return legs;
        };
    }

    // The ends of every piece of track on `graph` that has a station within `range` of one of
    // these huts.
    private static Set<com.simibubi.create.content.trains.graph.TrackNode> stationNodes(TrackGraph graph,
            ResourceKey<Level> dimension, List<BlockPos> huts, int range) {
        final Set<com.simibubi.create.content.trains.graph.TrackNode> nodes = new HashSet<>();
        final long rangeSq = (long) range * (long) range;
        for (GlobalStation station : graph.getPoints(EdgePointType.STATION)) {
            final BlockPos at = station.getBlockEntityPos();
            if (at == null || station.getBlockEntityDimension() != dimension || station.edgeLocation == null) {
                continue;
            }
            boolean near = false;
            for (BlockPos hut : huts) {
                if (at.distSqr(hut) <= rangeSq) {
                    near = true;
                    break;
                }
            }
            if (!near) {
                continue;
            }
            for (var end : station.edgeLocation) {
                final var node = graph.locateNode(end);
                if (node != null) {
                    nodes.add(node);
                }
            }
        }
        return nodes;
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
