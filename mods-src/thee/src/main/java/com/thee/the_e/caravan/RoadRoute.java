package com.thee.the_e.caravan;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;

// The way a caravan actually walks between two colonies: sign to sign along Minecolonies
// colony connections (#7).
//
// WHY THIS EXISTS. Up to 1.47.0 a porter was drawn on the straight line between the two
// settlements, and any pair joined by road, rail OR vessel could send a caravan. Now a caravan
// may only go where somebody built a signposted road, and it follows that road. A pair with no
// sign path is not eligible for caravan trade at all - there is no straight-line fallback (the
// user's ruling). Rail and vessel pairs still trade; FreightService carries those goods.
//
// THE GRAPH. Every road is one chain of signs from a gatehouse of `fromColony` to a gatehouse
// of `toColony` (ColonyBridge.chainsIn). Colonies are nodes, chains are edges weighted by their
// walked length, and the route is the shortest chain of chains. Passing THROUGH a colony
// (A -> B -> C) walks from the gatehouse B's first road ends at to the gatehouse its second road
// starts from: a straight step across B's own streets.
//
// CACHED, because reading the chains serialises every colony's connection manager. Refreshed
// at most once a minute, the same cadence the BlueMap road layer redraws on. A road built a
// moment ago is usable within a minute; a road cut a moment ago stops new caravans within a
// minute, and Minecolonies' own areConnected (checked first, uncached) usually stops them sooner.
public final class RoadRoute {
    private static final long REFRESH_TICKS = 1200L;

    private static List<ColonyIntegration.Road> roads = List.of();
    private static long refreshedAt = Long.MIN_VALUE;

    private RoadRoute() {
    }

    // Dropped on server stop, like every other static cache in the mod.
    public static void reset() {
        roads = List.of();
        refreshedAt = Long.MIN_VALUE;
        HARNESS.clear();
        harnessSigns = null;
    }

    // ---- test hook ------------------------------------------------------------------------
    //
    // Scenarios on a console with no Minecolonies have no way to build a signposted road, and
    // since #7 no road means no caravan. These give two fixture settlements a straight one-leg
    // road for the length of a scenario. Never set outside the test harness.
    private static final Map<String, List<BlockPos>> HARNESS = new HashMap<>();

    public static void harnessRoad(Settlement a, Settlement b) {
        HARNESS.put(a.id() + "|" + b.id(), List.of(a.center(), b.center()));
        HARNESS.put(b.id() + "|" + a.id(), List.of(b.center(), a.center()));
    }

    public static void clearHarnessRoads() {
        HARNESS.clear();
        harnessSigns = null;
    }

    // Sign chains for the length of a scenario, in place of the ones Minecolonies would report.
    // An outpost's road is found among these, so this is how a scenario lays one.
    @Nullable
    private static List<ColonyIntegration.Road> harnessSigns;

    public static void harnessSigns(List<ColonyIntegration.Road> chains) {
        harnessSigns = List.copyOf(chains);
    }

    private static List<ColonyIntegration.Road> roads(MinecraftServer server) {
        if (harnessSigns != null) {
            return harnessSigns;
        }
        final long now = server.overworld().getGameTime();
        if (refreshedAt == Long.MIN_VALUE || now - refreshedAt >= REFRESH_TICKS || now < refreshedAt) {
            roads = ColonyIntegration.roads(server);
            refreshedAt = now;
        }
        return roads;
    }

    // The sign path from `from`'s centre to `to`'s centre, or null when there is none.
    //
    // Null covers every way there can be no road: no Minecolonies, a settlement without a
    // colony, different dimensions, Minecolonies saying the two are not connected, or the chain
    // itself not parsing. All of them mean the same thing to a caravan: it does not go.
    @Nullable
    public static List<BlockPos> find(MinecraftServer server, SettlementData data, Settlement from, Settlement to) {
        final List<BlockPos> harness = HARNESS.get(from.id() + "|" + to.id());
        if (harness != null) {
            return harness;
        }
        if (!from.dimension().equals(to.dimension())) {
            return null;
        }
        final var ledgerA = data.ledgerForSettlement(from.id());
        final var ledgerB = data.ledgerForSettlement(to.id());
        if (ledgerA == null || ledgerB == null) {
            return null;
        }
        if (ledgerA.isOutpost() || ledgerB.isOutpost()) {
            return outpostRoad(server, from, to, ledgerA, ledgerB);
        }
        if (!ColonyIntegration.isAvailable() || !CaravanService.byRoad(data, from, to)) {
            return null;
        }
        final List<BlockPos> signs = signPath(roads(server), from.dimension(), ledgerA.colonyId(), ledgerB.colonyId());
        if (signs == null) {
            return null;
        }
        final List<BlockPos> path = new ArrayList<>(signs.size() + 2);
        append(path, from.center());
        for (BlockPos sign : signs) {
            append(path, sign);
        }
        append(path, to.center());
        return path.size() >= 2 ? List.copyOf(path) : null;
    }

    private static void append(List<BlockPos> path, BlockPos pos) {
        if (path.isEmpty() || !path.get(path.size() - 1).equals(pos)) {
            path.add(pos);
        }
    }

    // ---- an outpost's road (thee 1.72.0, gonkhub/gonkas-mc-nations#116) --------------------
    //
    // THE USER'S RULING, 2026-12-12: "Being near a road is enough." An outpost has no colony, so
    // no gatehouse, so Minecolonies can never run a sign chain TO it. Instead an outpost is on a
    // road when the road passes within `claims.outpost_road_range` blocks of its block, measured
    // on the ground to the line between one sign and the next. Nothing is built at the outpost.
    //
    // WHICH ROADS. Any chain of colony signs, finished or not. A colony's signs go down one at a
    // time from its gatehouse and the chain exists as far as it has got, so a spur a colony ran
    // out to an outpost and stopped counts exactly as a road between two colonies that happens
    // to pass one does.
    //
    // WHO IT JOINS. The outpost and every colony that can walk to that chain: the colony whose
    // gatehouse it starts at, the colony it reaches if it reaches one, and any colony joined to
    // either by roads of its own - a chain of roads is one network, for an outpost as for a
    // colony. The crew walks its own roads to the chain, along it to the point nearest the
    // outpost, and across to the block.
    //
    // NEVER TWO OUTPOSTS. A road leg is walked by a colony's crew (CaravanService.hauler) and
    // between two outposts there is none, so there is no road between them however near one
    // they both stand. They trade through a colony, or by rail.
    @Nullable
    private static List<BlockPos> outpostRoad(MinecraftServer server, Settlement from, Settlement to,
            com.thee.the_e.stock.StationLedger ledgerFrom, com.thee.the_e.stock.StationLedger ledgerTo) {
        if (ledgerFrom.isOutpost() && ledgerTo.isOutpost()) {
            return null;
        }
        final boolean outward = ledgerTo.isOutpost();
        final Settlement colony = outward ? from : to;
        final Settlement outpost = outward ? to : from;
        final int colonyId = (outward ? ledgerFrom : ledgerTo).colonyId();
        final List<BlockPos> walk = outpostWalk(roads(server), colony.dimension(), colonyId, outpost.center(),
                // A frontier camp reaches farther (#130): Outposts.roadRange.
                com.thee.the_e.outpost.Outposts.roadRange(outpost.dimension(), outpost.center()));
        if (walk == null) {
            return null;
        }
        final List<BlockPos> path = new ArrayList<>(walk.size() + 2);
        append(path, colony.center());
        for (BlockPos pos : walk) {
            append(path, pos);
        }
        append(path, outpost.center());
        if (!outward) {
            java.util.Collections.reverse(path);
        }
        return path.size() >= 2 ? List.copyOf(path) : null;
    }

    // The signs a crew from `colony` passes on its way to an outpost at `outpost`, ending at the
    // point of the road nearest it; null when no road the colony can walk comes within `range`.
    // The shortest way wins. Public for the test harness, which feeds it synthetic chains.
    @Nullable
    public static List<BlockPos> outpostWalk(List<ColonyIntegration.Road> roads,
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension, int colony,
            BlockPos outpost, int range) {
        List<BlockPos> best = null;
        double bestLength = Double.MAX_VALUE;
        for (ColonyIntegration.Road road : roads) {
            if (!road.dimension().equals(dimension) || road.fromColony() == 0 || road.path().size() < 2) {
                continue;
            }
            final List<BlockPos> chain = road.path();
            int segment = -1;
            double nearest = Double.MAX_VALUE;
            BlockPos point = null;
            for (int i = 1; i < chain.size(); i++) {
                final BlockPos foot = footOn(chain.get(i - 1), chain.get(i), outpost);
                final double away = distance(foot, outpost);
                if (away < nearest) {
                    nearest = away;
                    segment = i;
                    point = foot;
                }
            }
            if (point == null || nearest > range) {
                continue;
            }
            // Walked from either end: from its builder's gatehouse, or back from the colony it
            // reaches. An unfinished chain has only the first.
            for (int end = 0; end < 2; end++) {
                final int endColony = end == 0 ? road.fromColony() : road.toColony();
                if (endColony == 0) {
                    continue;
                }
                final List<BlockPos> lead;
                if (endColony == colony) {
                    lead = List.of();
                } else if (ColonyIntegration.areConnected(new ColonyIntegration.ColonyRef(colony, dimension),
                        new ColonyIntegration.ColonyRef(endColony, dimension))) {
                    lead = signPath(roads, dimension, colony, endColony);
                } else {
                    lead = null;
                }
                if (lead == null) {
                    continue;
                }
                final List<BlockPos> walk = new ArrayList<>(lead);
                if (end == 0) {
                    for (int i = 0; i < segment; i++) {
                        append(walk, chain.get(i));
                    }
                } else {
                    for (int i = chain.size() - 1; i >= segment; i--) {
                        append(walk, chain.get(i));
                    }
                }
                append(walk, point);
                final double length = length(walk) + nearest;
                if (length < bestLength) {
                    bestLength = length;
                    best = walk;
                }
            }
        }
        return best == null ? null : List.copyOf(best);
    }

    // The point of the stretch a - b nearest `from`, on the ground.
    private static BlockPos footOn(BlockPos a, BlockPos b, BlockPos from) {
        final double dx = b.getX() - a.getX();
        final double dz = b.getZ() - a.getZ();
        final double span = dx * dx + dz * dz;
        if (span <= 0.0D) {
            return a;
        }
        final double t = Math.max(0.0D, Math.min(1.0D,
                ((from.getX() - a.getX()) * dx + (from.getZ() - a.getZ()) * dz) / span));
        return BlockPos.containing(a.getX() + dx * t, a.getY() + (b.getY() - a.getY()) * t, a.getZ() + dz * t);
    }

    private record Edge(int to, List<BlockPos> path, double length) {
    }

    // Dijkstra over colonies. Package-visible for the test harness, which feeds it synthetic
    // roads rather than needing two colonies with a real sign chain between them.
    @Nullable
    public static List<BlockPos> signPath(List<ColonyIntegration.Road> roads,
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension, int fromColony,
            int toColony) {
        if (fromColony == toColony) {
            return List.of();
        }
        final Map<Integer, List<Edge>> graph = new HashMap<>();
        for (ColonyIntegration.Road road : roads) {
            if (!road.dimension().equals(dimension) || road.fromColony() == 0 || road.toColony() == 0
                    || road.fromColony() == road.toColony() || road.path().size() < 2) {
                continue;
            }
            final double length = length(road.path());
            graph.computeIfAbsent(road.fromColony(), k -> new ArrayList<>())
                    .add(new Edge(road.toColony(), road.path(), length));
            final List<BlockPos> reversed = new ArrayList<>(road.path());
            java.util.Collections.reverse(reversed);
            graph.computeIfAbsent(road.toColony(), k -> new ArrayList<>())
                    .add(new Edge(road.fromColony(), List.copyOf(reversed), length));
        }
        if (!graph.containsKey(fromColony) || !graph.containsKey(toColony)) {
            return null;
        }

        final Map<Integer, Double> best = new HashMap<>();
        final Map<Integer, Edge> via = new HashMap<>();
        final Map<Integer, Integer> parent = new HashMap<>();
        final PriorityQueue<double[]> queue = new PriorityQueue<>((x, y) -> Double.compare(x[0], y[0]));
        best.put(fromColony, 0.0D);
        queue.add(new double[] {0.0D, fromColony});
        while (!queue.isEmpty()) {
            final double[] head = queue.poll();
            final int colony = (int) head[1];
            if (head[0] > best.getOrDefault(colony, Double.MAX_VALUE)) {
                continue;
            }
            if (colony == toColony) {
                break;
            }
            for (Edge edge : graph.getOrDefault(colony, List.of())) {
                // The step across the colony between the last road's gatehouse and this one's.
                double cross = 0.0D;
                final Edge arrivedBy = via.get(colony);
                if (arrivedBy != null) {
                    cross = distance(arrivedBy.path().get(arrivedBy.path().size() - 1), edge.path().get(0));
                }
                final double cost = head[0] + cross + edge.length();
                if (cost < best.getOrDefault(edge.to(), Double.MAX_VALUE)) {
                    best.put(edge.to(), cost);
                    via.put(edge.to(), edge);
                    parent.put(edge.to(), colony);
                    queue.add(new double[] {cost, edge.to()});
                }
            }
        }
        if (!via.containsKey(toColony)) {
            return null;
        }
        final List<List<BlockPos>> legs = new ArrayList<>();
        int at = toColony;
        // Bounded by the colony count: a parent map from Dijkstra cannot loop, but this is
        // walking data built from another mod's NBT, and an unbounded walk is a hang.
        for (int guard = 0; at != fromColony && guard <= graph.size(); guard++) {
            legs.add(via.get(at).path());
            at = parent.get(at);
        }
        if (at != fromColony) {
            return null;
        }
        java.util.Collections.reverse(legs);
        final List<BlockPos> out = new ArrayList<>();
        for (List<BlockPos> leg : legs) {
            for (BlockPos pos : leg) {
                append(out, pos);
            }
        }
        return out;
    }

    // ---- geometry ----------------------------------------------------------------------

    public static double distance(BlockPos a, BlockPos b) {
        final double dx = a.getX() - b.getX();
        final double dz = a.getZ() - b.getZ();
        return Math.sqrt(dx * dx + dz * dz);
    }

    // Horizontal walked length. Height is ignored on purpose: the porter is stood on the ground
    // wherever it is, and a hill road is not slower than the same road on the flat.
    public static double length(List<BlockPos> path) {
        double total = 0.0D;
        for (int i = 1; i < path.size(); i++) {
            total += distance(path.get(i - 1), path.get(i));
        }
        return total;
    }

    // Where along `path` a walker is at `fraction` of its length: {x, z, dx, dz} with (dx, dz)
    // the direction of the segment it is on, for facing.
    public static double[] pointAt(List<BlockPos> path, double fraction) {
        if (path.isEmpty()) {
            return new double[] {0.0D, 0.0D, 1.0D, 0.0D};
        }
        if (path.size() == 1) {
            final BlockPos only = path.get(0);
            return new double[] {only.getX() + 0.5D, only.getZ() + 0.5D, 1.0D, 0.0D};
        }
        final double total = length(path);
        double remaining = Math.max(0.0D, Math.min(1.0D, fraction)) * total;
        for (int i = 1; i < path.size(); i++) {
            final BlockPos a = path.get(i - 1);
            final BlockPos b = path.get(i);
            final double segment = distance(a, b);
            if (remaining <= segment || i == path.size() - 1) {
                final double t = segment <= 0.0D ? 1.0D : Math.min(1.0D, remaining / segment);
                return new double[] {
                        a.getX() + 0.5D + (b.getX() - a.getX()) * t,
                        a.getZ() + 0.5D + (b.getZ() - a.getZ()) * t,
                        b.getX() - a.getX(), b.getZ() - a.getZ()};
            }
            remaining -= segment;
        }
        final BlockPos last = path.get(path.size() - 1);
        return new double[] {last.getX() + 0.5D, last.getZ() + 0.5D, 1.0D, 0.0D};
    }
}
