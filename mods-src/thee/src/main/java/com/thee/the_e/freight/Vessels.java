package com.thee.the_e.freight;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.debug.DebugLog;
import com.thee.the_e.market.MarketConfig;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.Item;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.AABB;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.items.IItemHandler;

// SHIPS (thee 1.46.0; reworked for #9 in 1.47.0): trade carried by players' own boats.
//
// In this pack every player-built vehicle that is not a train is a Sable sub-level: a Create
// Aeronautics boat or airship, an Offroad cart. Since #9 only those ON WATER (VesselBridge.kind
// == "ship") carry trade. Airships and carts are still seen and named in logs, but carry nothing
// and link nothing: land trade is a signposted road (#7) or a railway, and air is out of scope.
//
// THE LINK IS INFRASTRUCTURE, NOT A VISIT. Two colonies are linked by water when each has a
// dock and the docks are on one body of water (WaterRoutes). Up to 1.46.0 a link was LEARNED
// from where any vessel had stopped; those learned links are gone. VesselRoutes now only
// remembers which pairs a ship has actually SERVED lately, which decides whether goods wait for
// ships where a road exists too (FreightService.shouldFreight).
//
// DOCKED: a ship within `vessel_dock_range` of one of a colony's docks, moving slower than
// `vessel_max_speed`, for SETTLE_CHECKS checks running. While docked, every check:
//   1. the visit is recorded (VesselRoutes) - that is what "served" reads;
//   2. goods on waybills for this colony come off it onto the export shelf, origin paid;
//   3. goods waiting here for ANY colony water-linked to this one go aboard. A ship does not
//      need to have been somewhere before to take goods there: the docks define the route.
// Steps 2 and 3 are rail freight's own code (FreightService.exchange) on a Dock.
//
// Goods a ship does not take first leave on the colony's own NPC boat once it is provisioned
// (BoatTrips); a ship docking while the boat is still being fed takes them instead.
//
// HOLDS are the storage blocks aboard in the `thee:vessel_cargo` block tag (chests, barrels,
// Create item vaults). Only plain stacks of the waybill's item are ever taken back out, so a
// player's own gear riding in the same chest is safe; see FreightService.extract.
//
// Nothing here loads a chunk or a vehicle. A vessel that nobody is near is not loaded by Sable
// and is simply not seen; it was not moving either.
public final class Vessels {
    static final String SHIP = "ship";
    static final String CART = "cart";
    static final String AIRSHIP = "airship";
    static final String VESSEL = "vessel";

    static final TagKey<Block> CARGO = TagKey.create(Registries.BLOCK,
            ResourceLocation.fromNamespaceAndPath(theE.MODID, "vessel_cargo"));

    // Three checks at the default interval: three seconds standing still at the station.
    private static final int SETTLE_CHECKS = 3;
    private static final long TICKS_PER_DAY = 24000L;

    // How many checks running each vessel has been sitting docked. Transient on purpose: after
    // a restart a docked vessel simply settles again.
    private static final Map<UUID, Integer> SETTLED = new HashMap<>();

    private Vessels() {
    }

    public static boolean isAvailable() {
        return ModList.get() != null && ModList.get().isLoaded("sable");
    }

    // Player ships: needs Sable.
    public static boolean enabled() {
        return waterEnabled() && isAvailable();
    }

    // Water routes and NPC boats: thee's own, no Sable needed.
    public static boolean waterEnabled() {
        MarketConfig.Freight config = MarketData.config().freight();
        return config.enabled() && config.vessels();
    }

    // "ship" when these two colonies are linked by water now (a dock each, one body of water);
    // "" when not. A map lookup on WaterRoutes' cache, cheap enough for the caravan scan.
    public static String linkKind(MinecraftServer server, Settlement a, Settlement b) {
        if (!waterEnabled() || a == null || b == null) {
            return "";
        }
        if (!WaterRoutes.get(server).linked(a.id(), b.id())) {
            return "";
        }
        // A lane the Sculk has spread across is no lane (1.69.0, sculk/SculkRoutes). Asked here
        // because this is the one place every "are these two joined by water" question comes
        // through: the scan, the trade network's links, and the colony boats.
        if (com.thee.the_e.sculk.SculkRoutes.active(server, a.dimension())
                && com.thee.the_e.sculk.SculkRoutes.cut(server,
                        com.thee.the_e.settlement.SettlementData.get(server), a.dimension(),
                        WaterRoutes.get(server).path(a.id(), b.id()))) {
            return "";
        }
        return SHIP;
    }

    public static boolean linked(MinecraftServer server, Settlement a, Settlement b) {
        return !linkKind(server, a, b).isEmpty();
    }

    // Has a player's ship docked at both colonies within `vessel_route_days`? Then the pair is
    // served by ships the way a scheduled train serves a rail pair.
    public static boolean served(MinecraftServer server, Settlement a, Settlement b) {
        return linked(server, a, b)
                && !VesselRoutes.get(server).linkKind(a.id(), b.id(), server.overworld().getGameTime(), window())
                        .isEmpty();
    }

    static long window() {
        return Math.round(MarketData.config().freight().vesselRouteDays() * TICKS_PER_DAY);
    }

    // ---- the tick ----------------------------------------------------------------------

    // Called from FreightService.tick at its interval.
    static void tick(MinecraftServer server, SettlementData data, FreightData freight, long gameTime) {
        if (!enabled()) {
            return;
        }
        MarketConfig.Freight config = MarketData.config().freight();
        VesselRoutes routes = VesselRoutes.get(server);
        WaterRoutes water = WaterRoutes.get(server);
        long window = window();
        Set<UUID> present = new HashSet<>();

        List<VesselBridge.Seen> seen;
        try {
            seen = VesselBridge.loaded(server, CARGO);
        } catch (RuntimeException | LinkageError e) {
            // A Sable update that moved something we read must cost vessel freight, not the
            // server tick. Logged once per occurrence; caravans and trains carry on.
            theE.LOGGER.error("[{}] vessel freight: could not read Sable vehicles", theE.MODID, e);
            return;
        }

        for (VesselBridge.Seen vessel : seen) {
            present.add(vessel.id());
            if (vessel.speed() > config.vesselMaxSpeed()) {
                SETTLED.remove(vessel.id());
                DockReport.tell(server, data, vessel, gameTime, true);
                continue;
            }
            Settlement here = colonyNear(data, water, vessel.dimension(), vessel.box(), config.vesselDockRange());
            if (here == null) {
                SETTLED.remove(vessel.id());
                DockReport.tell(server, data, vessel, gameTime, true);
                continue;
            }
            int checks = SETTLED.merge(vessel.id(), 1, Integer::sum);
            if (checks < SETTLE_CHECKS) {
                continue;
            }
            String kind = vessel.kind().get();
            String name = vessel.name().isBlank() ? "unnamed " + kind : vessel.name();
            if (!SHIP.equals(kind)) {
                // An airship hovering or a cart parked by the dock: seen, never a carrier (#9).
                if (checks == SETTLE_CHECKS) {
                    DebugLog.log(server, DebugLog.Channel.FREIGHT, () -> String.format(Locale.ROOT,
                            "%s (%s) at %s's dock: only ships carry water trade", name, kind, here.name()));
                }
                continue;
            }
            if (checks == SETTLE_CHECKS) {
                DebugLog.log(server, DebugLog.Channel.FREIGHT, () -> String.format(Locale.ROOT,
                        "%s (%s) docked at %s", name, kind, here.name()));
            }
            routes.recordDock(vessel.id(), name, kind, here.id(), gameTime);

            List<IItemHandler> holds = vessel.holds().get();
            if (checks == SETTLE_CHECKS) {
                DockReport.settled(server, vessel, name, here, !holds.isEmpty());
            }
            if (holds.isEmpty()) {
                continue;
            }
            FreightService.Dock dock = new FreightService.Dock(vessel.id(), name, kind, holds,
                    destination -> water.linked(here.id(), destination.id()));
            // FreightService.exchange's two halves, with the manifest and the holds read around
            // each so the crew can be told what moved (#62).
            Map<DockReport.Line, Integer> manifest = DockReport.manifest(freight, vessel.id());
            Map<Item, Integer> hold = DockReport.hold(holds);
            FreightService.unload(server, data, freight, dock, here, gameTime);
            Map<DockReport.Line, Integer> unloaded = DockReport.manifest(freight, vessel.id());
            Map<Item, Integer> holdUnloaded = DockReport.hold(holds);
            FreightService.load(server, data, freight, dock, here, gameTime);
            DockReport.exchanged(vessel.id(), name, here.name(), manifest, hold, unloaded, holdUnloaded,
                    DockReport.manifest(freight, vessel.id()));
            DockReport.tell(server, data, vessel, gameTime, false);
        }

        SETTLED.keySet().retainAll(present);
        DockReport.forgetAllBut(present);
        if (gameTime % (TICKS_PER_DAY / 4L) < Math.max(1, config.checkIntervalTicks())) {
            routes.prune(gameTime, window);
        }
    }

    // The colony whose DOCK is nearest the vessel's hull, within range of it. Measured to the
    // nearest point of the hull's box rather than its centre, so a long ship moored alongside a
    // quay counts however its bow and stern fall.
    @Nullable
    static Settlement colonyNear(SettlementData data, WaterRoutes water, ResourceKey<Level> dimension, AABB hull,
            int range) {
        double best = (double) range * (double) range;
        Settlement found = null;
        for (Settlement settlement : data.all()) {
            StationLedger ledger = data.ledgerForSettlement(settlement.id());
            if (ledger == null || ledger.dimension() != dimension) {
                continue;
            }
            for (BlockPos dock : water.docksOf(settlement.id())) {
                double d = distanceSq(hull, dock.getX() + 0.5D, dock.getY() + 0.5D, dock.getZ() + 0.5D);
                if (d <= best) {
                    best = d;
                    found = settlement;
                }
            }
        }
        return found;
    }

    static double distanceSq(AABB box, double x, double y, double z) {
        double dx = Math.max(0.0D, Math.max(box.minX - x, x - box.maxX));
        double dy = Math.max(0.0D, Math.max(box.minY - y, y - box.maxY));
        double dz = Math.max(0.0D, Math.max(box.minZ - z, z - box.maxZ));
        return dx * dx + dy * dy + dz * dz;
    }

    // ---- operator listing -------------------------------------------------------------

    // "Sea Swallow (ship): Northgate 0.2d ago, Southport 1.1d ago" per remembered vessel.
    public static List<String> describe(MinecraftServer server, SettlementData data) {
        List<String> out = new java.util.ArrayList<>();
        long now = server.overworld().getGameTime();
        for (Map.Entry<UUID, VesselRoutes.Vessel> entry : VesselRoutes.get(server).vessels().entrySet()) {
            VesselRoutes.Vessel vessel = entry.getValue();
            StringBuilder line = new StringBuilder();
            line.append(vessel.name().isBlank() ? "<unnamed>" : vessel.name()).append(" (").append(vessel.kind())
                    .append("):");
            vessel.docks().entrySet().stream()
                    .sorted(Map.Entry.<UUID, Long>comparingByValue().reversed())
                    .forEach(dock -> {
                        Settlement at = data.byId(dock.getKey());
                        line.append(String.format(Locale.ROOT, " %s %.1fd ago;",
                                at == null ? "<gone>" : at.name(), (now - dock.getValue()) / (double) TICKS_PER_DAY));
                    });
            out.add(line.toString());
        }
        return out;
    }
}
