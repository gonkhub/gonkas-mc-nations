package com.thee.the_e.map;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.nation.Nation;
import com.thee.the_e.nation.NationService;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.theE;

import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

// Nation territory on the web map.
//
// Guarded facade for BlueMap: nothing outside this package references a BlueMap type, and
// BlueMapBridge — the class that does — is only reached after isAvailable(). Same arrangement
// as ColonyIntegration and RailLinks.
//
// WHY THIS LAYER AND NOT THE OTHERS MAP.md LISTS. That document specced four layers and then
// recorded a blocker: *"The political layer cannot be built yet, because its source of truth
// does not exist… `thee` has no nation and no empire model."* Its own sequence was: enable
// Create's track layer (config), then build the nation model, then write the marker service.
// The nation model now exists, so step three is unblocked — and the political layer is the one
// nothing else in the pack can draw. `mapcolonies` already renders colony claims in-game and
// `create_bluemap` already renders rails; neither has any concept above a single colony.
//
// MAP.md's reasoning for putting this on BlueMap rather than Xaero is also worth keeping:
// Xaero exposes no public API for drawing shapes, and `thee`'s own XaeroBridge already records
// that it refused to reflect into the private camera machinery. A web map is also readable by
// people who are not logged in, which matters for seven intermittent players and for
// diplomacy conducted outside the game.
public final class MapIntegration {

    private static final String MODID = "bluemap";

    // One empire's territory, ready to draw. `colour` is the seat nation's, because an empire
    // is drawn as one polity — a vassal keeps its own colour in `/nation list` and on its own
    // colony outline, but the territory fill shows who it answers to. That is the whole point
    // of the layer: it makes the political shape of the map legible at a glance.
    public record EmpireShape(String id, String label, int colour, List<ChunkRects.Rect> rects) {
    }

    // One sculk node's zone, ready to draw. A square around a centre, which is exactly what
    // SculkService.stageAt tests, so no rectangle covering is needed.
    public record SculkShape(String id, String label, int stage, int centreChunkX,
            int centreChunkZ, int radiusChunks) {
    }

    private MapIntegration() {
    }

    public static boolean isAvailable() {
        return net.neoforged.fml.ModList.get() != null
                && net.neoforged.fml.ModList.get().isLoaded(MODID);
    }

    // Asks BlueMap to call us back when its web map comes up, which is not when our mod loads.
    // Called once from theE's constructor.
    public static void register() {
        if (!isAvailable()) {
            return;
        }
        BlueMapBridge.onReady(MapIntegration::redrawAll);
    }

    // Set by theE on server start, because BlueMap's callback arrives on its own schedule and
    // carries no server reference. Cleared on stop so a callback firing after shutdown cannot
    // touch a dead server's data.
    private static volatile MinecraftServer server;

    public static void setServer(MinecraftServer running) {
        server = running;
    }

    // How often territory is re-drawn.
    //
    // A TIMER AND NOT AN EVENT, which is the one design choice in this file worth defending.
    // The obvious alternative is to redraw after each nation command — founding, accepting
    // vassalage, seceding, dissolving. That would be immediate and cheap, and it would still
    // be wrong, because the commonest way territory changes has nothing to do with nations:
    // a COLONY CLAIM GROWS as its player adds buildings, and no command of ours fires. An
    // event-driven layer would show a nation's borders frozen at the moment it was founded.
    //
    // One minute. The work is a claim-map read plus a rectangle sweep per dimension — cheap,
    // but not free, and a web map nobody is watching does not need to be a second fresh.
    private static final long REDRAW_INTERVAL_TICKS = 1200L;

    public static void tick(MinecraftServer running) {
        if (running.overworld().getGameTime() % REDRAW_INTERVAL_TICKS != 0L) {
            return;
        }
        redrawAll();
    }

    // Redraws every dimension that has territory in it. Safe to call at any time; does nothing
    // when BlueMap is absent, Minecolonies is absent, or no server is running.
    public static void redrawAll() {
        final MinecraftServer running = server;
        if (running == null || !isAvailable()) {
            return;
        }
        // THE BLIGHT LAYER FIRST, AND UNCONDITIONALLY. It needs neither nations nor
        // Minecolonies — a node in an unsettled dimension is exactly the kind of thing the map
        // exists to warn about, and the political checks below would skip it. This ordering is
        // deliberate: the earlier version returned early on "no nations yet" and would have
        // hidden the sculk on precisely the world where it matters most, a new one.
        drawSculk(running);

        if (!ColonyIntegration.isAvailable()) {
            return;
        }
        // ROADS BEFORE POLITICS, for the same reason the blight comes before both: a
        // road is built by two colonies and does not need either of them to be in a
        // nation, so gating it on the nation list below would hide the roads of exactly
        // the unaligned colonies most likely to be building them.
        drawRoads(running);

        final SettlementData data = SettlementData.get(running);
        if (data.nations().isEmpty()) {
            // Still redraw, so dissolving the last nation clears the layer rather than
            // leaving a stale one on the web map forever.
            for (ResourceKey<Level> dimension : dimensionsWithSettlements(data)) {
                BlueMapBridge.draw(dimension, List.of());
            }
            return;
        }
        for (ResourceKey<Level> dimension : dimensionsWithSettlements(data)) {
            BlueMapBridge.draw(dimension, empiresIn(running, data, dimension));
        }
    }

    // One road, ready to draw: the chain of sign positions between two gatehouses.
    public record RoadShape(String id, String label, List<net.minecraft.core.BlockPos> path) {
    }

    // The roads layer.
    //
    // A SEPARATE MARKER SET from territory and the sculk, for the same reason those two are
    // separate: roads cross both constantly, and a layer you cannot switch off is a layer
    // that eventually makes the other two unreadable.
    //
    // DRAWN AS THE ACTUAL SIGN CHAIN, not a straight line between the colonies. The whole
    // point of a Minecolonies connection is that somebody walked the route and planted a
    // sign every fifty blocks; a straight line would draw the one thing about it that is not
    // true. See ColonyBridge.roads for how the chain is read.
    private static volatile boolean roadsBroken;

    private static void drawRoads(MinecraftServer running) {
        if (roadsBroken) {
            return;
        }
        final java.util.Map<ResourceKey<Level>, List<RoadShape>> byDimension = new HashMap<>();
        int index = 0;
        for (ColonyIntegration.Road road : ColonyIntegration.roads(running)) {
            if (road.path().size() < 2) {
                continue;
            }
            byDimension.computeIfAbsent(road.dimension(), key -> new ArrayList<>())
                    .add(new RoadShape("road_" + index++, road.label(), road.path()));
        }
        // Every dimension that has settlements OR roads, so the layer clears after the last
        // road in a world is pulled up rather than being stranded on the web map.
        final Set<ResourceKey<Level>> dimensions = new HashSet<>(byDimension.keySet());
        dimensions.addAll(dimensionsWithSettlements(SettlementData.get(running)));
        for (ResourceKey<Level> dimension : dimensions) {
            try {
                BlueMapBridge.drawRoads(dimension,
                        byDimension.getOrDefault(dimension, List.of()));
            } catch (LinkageError missing) {
                // THE ONE THING IN THIS FILE WITH A TRANSITIVE DEPENDENCY. BlueMap's
                // LineMarker takes a flow-math Vector3d, which BlueMap ships as a
                // nested jar rather than as part of its own api package - unlike
                // Shape.createRect, which the other two layers use and which takes
                // plain doubles. If a future BlueMap stops exposing that class, the
                // roads layer must fail alone: territory and the sculk are drawn from
                // this same pass and are far more important than a road.
                roadsBroken = true;
                theE.LOGGER.error("[{}] roads layer disabled: {}", theE.MODID,
                        missing.toString());
                return;
            }
        }
    }

    // The sculk layer, over EVERY dimension that has a node — not only the ones with
    // settlements. A node in a dimension nobody has settled is exactly the kind of thing the
    // map exists to warn about.
    private static void drawSculk(MinecraftServer running) {
        final com.thee.the_e.sculk.SculkData sculk =
                com.thee.the_e.sculk.SculkData.get(running);
        final java.util.Map<ResourceKey<Level>, List<SculkShape>> byDimension = new HashMap<>();
        for (com.thee.the_e.sculk.SculkNode node : sculk.all()) {
            // Shelved (#80): draw nothing, which also clears the layer already on the web map.
            final int stage = com.thee.the_e.sculk.SculkSwitch.enabled()
                    ? com.thee.the_e.sculk.SculkService.stage(node) : 0;
            if (stage <= 0) {
                // Stage 0 is "Ancient City as vanilla" — nothing to warn anyone about, and
                // drawing it would mark every city a player has ever walked past.
                continue;
            }
            final ChunkPos centre = new ChunkPos(node.pos());
            byDimension.computeIfAbsent(node.dimension(), key -> new ArrayList<>())
                    .add(new SculkShape(
                            node.pos().getX() + "_" + node.pos().getZ(),
                            "The Sculk - stage " + stage,
                            stage, centre.x, centre.z,
                            com.thee.the_e.sculk.SculkService.radiusChunks(node)));
        }
        // Every dimension that has settlements OR nodes, so a layer can be cleared after its
        // last node is put down rather than stranded on the web map.
        final Set<ResourceKey<Level>> dimensions = new HashSet<>(byDimension.keySet());
        dimensions.addAll(dimensionsWithSettlements(SettlementData.get(running)));
        for (ResourceKey<Level> dimension : dimensions) {
            BlueMapBridge.drawSculk(dimension, byDimension.getOrDefault(dimension, List.of()));
        }
    }

    private static Set<ResourceKey<Level>> dimensionsWithSettlements(SettlementData data) {
        final Set<ResourceKey<Level>> dimensions = new HashSet<>();
        for (Settlement settlement : data.all()) {
            dimensions.add(settlement.dimension());
        }
        return dimensions;
    }

    // Groups one dimension's claimed chunks by the empire that holds them.
    //
    // THE CHAIN, and every link already exists:
    //
    //   chunk -> colony id        Minecolonies' own claim map (exact, nothing loaded)
    //   colony id -> settlement   the station ledger's recorded binding
    //   settlement -> nation      NationService.holding
    //
    // Keyed on the NATION (since the 2026-11-22 membership rework there is no empire above
    // it), so every member colony's ground is drawn in its nation's colour as one shape. An unaligned city contributes
    // nothing: it is not part of any empire, and `mapcolonies` already draws it as a colony.
    private static List<EmpireShape> empiresIn(MinecraftServer running, SettlementData data,
            ResourceKey<Level> dimension) {
        final Map<ChunkPos, Integer> claims = ColonyIntegration.claimedChunks(dimension);
        if (claims.isEmpty()) {
            return List.of();
        }

        // colony id -> the empire seat holding it. Built once rather than resolved per chunk:
        // a claim map can be thousands of chunks and the settlement list is a handful.
        final Map<Integer, Nation> seatByColony = new HashMap<>();
        for (Settlement settlement : data.all()) {
            if (settlement.dimension() != dimension) {
                continue;
            }
            final StationLedger ledger = data.ledgerForSettlement(settlement.id());
            if (ledger == null) {
                continue;
            }
            final Nation holder = NationService.holding(data.nations(), settlement.id());
            if (holder == null) {
                continue;
            }
            seatByColony.put(ledger.colonyId(), holder);
        }
        if (seatByColony.isEmpty()) {
            return List.of();
        }

        final Map<UUID, Set<ChunkPos>> byEmpire = new HashMap<>();
        for (Map.Entry<ChunkPos, Integer> claim : claims.entrySet()) {
            final Nation seat = seatByColony.get(claim.getValue());
            if (seat == null) {
                continue;
            }
            byEmpire.computeIfAbsent(seat.id(), id -> new HashSet<>()).add(claim.getKey());
        }

        final List<EmpireShape> out = new ArrayList<>();
        for (Map.Entry<UUID, Set<ChunkPos>> entry : byEmpire.entrySet()) {
            final Nation seat = NationService.byId(data.nations(), entry.getKey());
            if (seat == null) {
                continue;
            }
            final List<ChunkRects.Rect> rects = ChunkRects.cover(entry.getValue());
            final int members = seat.size();
            final String label = members > 1
                    ? seat.name() + " (" + members + " colonies)"
                    : seat.name();
            out.add(new EmpireShape(seat.id().toString(), label, seat.colour(), rects));
            theE.LOGGER.debug("[{}] {}: {} chunk(s) -> {} rect(s) in {}", theE.MODID,
                    seat.name(), entry.getValue().size(), rects.size(), dimension.location());
        }
        return out;
    }
}
