package com.thee.the_e.rail;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.neoforged.fml.ModList;

// "Are these two colonies joined by rail?"
//
// Guarded facade for Create's railway graph. Nothing outside this package may reference a
// Create type, and RailBridge — the class that actually touches them — is only ever reached
// through here, after isAvailable(). Same arrangement as ColonyIntegration, and for the same
// reason: a Create class on a signature in common code fails at link time, long before any
// runtime check could run.
//
// WHAT RAIL IS FOR, per NATION-MODEL-SURVEY.md: rail is the TRUNK network. A caravan's
// ordinary eligibility is its tier's reach in blocks, which makes distance the only thing
// that decides who can trade with whom. Rail is the thing players build to beat that: two
// colonies on one track graph can trade however far apart they are.
//
// It EXTENDS reach rather than replacing it. The survey's recommended order is explicit that
// the existing distance model is "already working, keep" — so a neighbouring pair still
// trades with no track between them, and rail is what reaches the far ones. Making rail
// mandatory would have switched off every route in a live world the moment this shipped.
//
// NOTHING IS CACHED. The graph is Create's own in-memory server state and the query is a map
// walk over a handful of graphs; a cached link set would go stale the moment a player broke a
// rail, and a stale "yes, these are connected" is worse than a slightly slower "no".
public final class RailLinks {

    private static final String MODID = "create";

    private RailLinks() {
    }

    public static boolean isAvailable() {
        return ModList.get() != null && ModList.get().isLoaded(MODID);
    }

    // Whether these two settlements have a caravan station within reach of a Create station,
    // on a shared track graph.
    //
    // FALSE when Create is absent, when either settlement has no caravan station, or when
    // their graph sets do not intersect. False is the safe answer throughout: it falls back
    // on the distance model, which is what decided every route before this existed.
    public static boolean linked(MinecraftServer server, SettlementData data, Settlement a, Settlement b,
            int stationRange) {
        if (!isAvailable() || stationRange <= 0) {
            return false;
        }
        final Set<UUID> graphsA = graphsFor(server, data, a, stationRange);
        if (graphsA.isEmpty()) {
            return false;
        }
        final Set<UUID> graphsB = graphsFor(server, data, b, stationRange);
        for (UUID graph : graphsB) {
            if (graphsA.contains(graph)) {
                // One network, so joined - unless the Sculk holds every way round it (1.69.0,
                // sculk/SculkRoutes). Only looked into when there is Sculk in the world at all.
                if (!com.thee.the_e.sculk.SculkRoutes.active(server, a.dimension())
                        || openBySculk(server, data, a, b, graph, stationRange)) {
                    return true;
                }
            }
        }
        return false;
    }

    // The city of the Sculk that leaves these two with no open way between them by rail, or null:
    // not on one network at all, or some way round is open. For the list of cut links.
    @org.jetbrains.annotations.Nullable
    public static com.thee.the_e.sculk.SculkNode blockedBy(MinecraftServer server, SettlementData data,
            Settlement a, Settlement b, int stationRange) {
        if (!isAvailable() || stationRange <= 0 || !com.thee.the_e.sculk.SculkRoutes.active(server, a.dimension())) {
            return null;
        }
        final StationLedger ledgerA = data.ledgerForSettlement(a.id());
        final StationLedger ledgerB = data.ledgerForSettlement(b.id());
        if (ledgerA == null || ledgerB == null) {
            return null;
        }
        final Set<UUID> graphsA = graphsFor(server, data, a, stationRange);
        com.thee.the_e.sculk.SculkNode blame = null;
        for (UUID graph : graphsFor(server, data, b, stationRange)) {
            if (!graphsA.contains(graph)) {
                continue;
            }
            final com.thee.the_e.sculk.SculkNode city = RailBridge.blocker(server, data, graph, ledgerA.dimension(),
                    ledgerA.stations(), ledgerB.dimension(), ledgerB.stations(), stationRange);
            if (city == null) {
                // One shared network with a way through is enough.
                return null;
            }
            blame = city;
        }
        return blame;
    }

    private static boolean openBySculk(MinecraftServer server, SettlementData data, Settlement a, Settlement b,
            UUID graph, int stationRange) {
        final StationLedger ledgerA = data.ledgerForSettlement(a.id());
        final StationLedger ledgerB = data.ledgerForSettlement(b.id());
        if (ledgerA == null || ledgerB == null) {
            return true;
        }
        return RailBridge.open(server, data, graph, a.id() + "|" + b.id() + "|" + graph, ledgerA.dimension(),
                ledgerA.stations(), ledgerB.dimension(), ledgerB.stations(), stationRange);
    }

    // Every track graph this settlement's colony has a platform on.
    //
    // KEYED OFF THE CARAVAN STATION HUTS, not off the settlement's centre, and that is the
    // design decision in this file. A colony's frontage onto the trade network is its station
    // huts (stock/StationLedger), so a rail link means "a Create station stands at one of my
    // frontages" — which is what a player building a platform beside a station hut has
    // actually done, and what the shipped `caravanstation1` blueprint lays out: the hut at
    // (4,1,7) and the Create station one block away at (4,1,6).
    //
    // The alternative was a hut field naming a specific Create station, bound by a command or
    // a GUI. More precise, and worth having eventually, but it makes the player do paperwork
    // to describe something the geometry already says.
    //
    // Needs nothing loaded. Hut positions are in the ledger and station positions are on the
    // graph; neither is read from the world.
    public static Set<UUID> graphsFor(MinecraftServer server, SettlementData data, Settlement settlement,
            int stationRange) {
        if (!isAvailable()) {
            return Set.of();
        }
        final StationLedger ledger = data.ledgerForSettlement(settlement.id());
        if (ledger == null || !ledger.hasStation()) {
            return Set.of();
        }
        final Set<UUID> graphs = new java.util.HashSet<>();
        for (BlockPos hut : ledger.stations()) {
            graphs.addAll(RailBridge.graphsNear(server, ledger.dimension(), hut, stationRange));
        }
        return graphs;
    }

    // Create station names near this settlement's frontages, for `/station list`. Operator
    // output only — "why is this not linked" is otherwise unanswerable without reading the
    // graph by hand.
    public static List<String> stationsFor(MinecraftServer server, SettlementData data,
            Settlement settlement, int stationRange) {
        if (!isAvailable()) {
            return List.of();
        }
        final StationLedger ledger = data.ledgerForSettlement(settlement.id());
        if (ledger == null) {
            return List.of();
        }
        final List<String> names = new java.util.ArrayList<>();
        for (BlockPos hut : ledger.stations()) {
            names.addAll(RailBridge.stationNames(server, ledger.dimension(), hut, stationRange));
        }
        return names;
    }
}
