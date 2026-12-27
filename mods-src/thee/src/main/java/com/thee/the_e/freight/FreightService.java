package com.thee.the_e.freight;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.debug.DebugLog;
import com.thee.the_e.market.MarketConfig;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.market.TreasuryService;
import com.thee.the_e.rail.RailLinks;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;

// RAIL FREIGHT: trade between colonies carried as real cargo on players' Create trains
// (thee 1.42.0). The design decision it implements: "real cargo carried by Create
// infrastructure... the logic to move items around and load/unload trains automatically."
//
// WHO DOES WHAT
//   Players  build the track, the trains and the schedules. A train is theirs; thee never
//            drives, assembles or re-routes one.
//   thee     decides WHAT is traded (the caravan scan, unchanged), and loads and unloads it:
//            when any train stops at a colony's platform, goods sold to a colony the train's
//            schedule visits go into its carriages, and goods addressed to this colony come out
//            onto its export shelf.
//
// A PLATFORM is any Create station within `caravans.rail_station_range` of one of a colony's
// caravan-station huts - the same test that already made two colonies "rail-linked". Nothing
// new to build: the shipped station blueprint puts a Create station one block from the hut.
//
// THE MONEY RULE IS THE CARAVAN'S, unchanged: at sale the goods leave the origin's export shelf
// and the buyer pays goods + freight; on delivery the origin is paid for what arrived; anything
// that never arrives is refunded to the buyer. Only the carrier changed.
//
// NOTHING HERE LOADS A CHUNK. See FreightBridge: carriage cargo is global train data, exactly
// what Create's own station mail uses for trains that are not loaded.
//
// SHIPS (thee 1.46.0, docks since 1.47.0 #9) are the second carrier: players' Sable boats
// docked at a colony's dock. See Vessels. They pick up the same consignments and unload through
// the same code, so a sale does not choose a train or a ship: it waits at the origin and
// whichever carrier serving the route docks first takes it. Everything below that says "train"
// works on a Dock, which is either. On a water route the colony's own NPC boat takes the goods as
// soon as it is provisioned (BoatTrips), through the same unload code, unless rail links the pair.
public final class FreightService {
    private static final long TICKS_PER_DAY = 24000L;

    private FreightService() {
    }

    // A chunk that was loaded may have changed: the sea survey reads it again (WaterChunks).
    public static void onChunkUnload(net.neoforged.neoforge.event.level.ChunkEvent.Unload event) {
        if (event.getLevel() instanceof net.minecraft.server.level.ServerLevel level) {
            WaterChunks.forget(level, event.getChunk().getPos());
        }
    }

    // On server stop: what was read belongs to that world.
    public static void reset() {
        WaterChunks.clear();
        SurveyProbe.reset();
    }

    public static boolean enabled() {
        return MarketData.config().freight().enabled() && (RailLinks.isAvailable() || Vessels.waterEnabled());
    }

    // A carrier standing at a colony: a stopped train or a docked vessel. `carrier` is
    // Waybill.TRAIN or a vessel kind; `goesTo` answers "would this carrier take goods to that
    // colony?" - a train's schedule, or a vessel's learned route.
    record Dock(java.util.UUID carrierId, String carrierName, String carrier, List<IItemHandler> holds,
            java.util.function.Predicate<Settlement> goesTo) {
    }

    // ---- choosing rail over a caravan --------------------------------------------------

    // Should this sale go by rail? Yes when the two colonies share a track network AND either a
    // train's schedule already serves both ends, or there is no road between them (so rail is
    // the only way and the goods wait for a train). A road-linked pair that no train serves keeps
    // using caravans: consigning goods to a platform nothing stops at would strand them for days.
    //
    // Or by water (#9): the pair has a dock each on one body of water. Same rule as rail: the
    // goods go by water when there is no road, or when a player's ship actually serves the pair
    // (docked at both within `vessel_route_days`), which beats the road as a served line does.
    // Waiting goods leave on the origin's own boat once it is provisioned (BoatTrips), so a
    // water-only pair never waits for a player.
    public static boolean shouldFreight(MinecraftServer server, SettlementData data, Settlement from,
            Settlement to) {
        if (!enabled()) {
            return false;
        }
        if (Vessels.linked(server, from, to)) {
            boolean road = com.thee.the_e.colony.ColonyIntegration.isAvailable()
                    && com.thee.the_e.caravan.CaravanService.byRoad(data, from, to);
            if (!road || Vessels.served(server, from, to)) {
                return true;
            }
        }
        if (!RailLinks.isAvailable()) {
            return false;
        }
        MarketConfig.Caravans caravans = MarketData.config().caravans();
        if (!RailLinks.linked(server, data, from, to, caravans.railStationRange())) {
            return false;
        }
        boolean road = com.thee.the_e.colony.ColonyIntegration.isAvailable()
                && com.thee.the_e.caravan.CaravanService.byRoad(data, from, to);
        return !road || served(server, data, from, to);
    }

    // Does any train's schedule name a platform of `from` and a platform of `to`?
    public static boolean served(MinecraftServer server, SettlementData data, Settlement from, Settlement to) {
        List<String> fromNames = platformNames(server, data, from);
        List<String> toNames = platformNames(server, data, to);
        if (fromNames.isEmpty() || toNames.isEmpty()) {
            return false;
        }
        for (List<Pattern> schedule : FreightBridge.allSchedules(server)) {
            if (matchesAny(schedule, fromNames) && matchesAny(schedule, toNames)) {
                return true;
            }
        }
        return false;
    }

    // Called by CaravanService.stageDirect in place of staging a caravan job, AFTER it has taken
    // the goods off the origin's shelf and the money off the buyer. So this only records the
    // consignment; every check and every transfer has already happened in one place.
    public static void consign(MinecraftServer server, Settlement from, Settlement to, Item item, int amount,
            long payment, long freight, long gameTime) {
        FreightData.get(server).addWaiting(Consignment.create(from.id(), to.id(), item, amount, payment,
                freight, gameTime));
        com.thee.the_e.stock.StationStats.sent(com.thee.the_e.settlement.SettlementData.get(server), from.id(), java.util.Map.of(item, amount), false);
        DebugLog.log(server, DebugLog.Channel.FREIGHT, () -> String.format(Locale.ROOT,
                "%s -> %s: %d x %s consigned to freight, waiting for a train or ship (%s spurs held)",
                from.name(), to.name(), amount, path(item), DebugLog.spurs(payment + freight)));
    }

    // One leg of a sale routed through other colonies (thee 1.50.0, #32). No money rides on it:
    // the Shipment holds the sale, and the leg's arrival hands the goods back to TradeNetwork.
    public static void consignLeg(MinecraftServer server, Settlement from, Settlement to, Item item, int amount,
            java.util.UUID shipmentId, long gameTime) {
        FreightData.get(server).addWaiting(Consignment.leg(from.id(), to.id(), item, amount, gameTime, shipmentId));
        DebugLog.log(server, DebugLog.Channel.FREIGHT, () -> String.format(Locale.ROOT,
                "%s -> %s: %d x %s consigned to freight as one leg of a longer sale",
                from.name(), to.name(), amount, path(item)));
    }

    // ---- the tick ----------------------------------------------------------------------

    public static void tick(MinecraftServer server) {
        if (!enabled()) {
            return;
        }
        long gameTime = server.overworld().getGameTime();
        MarketConfig.Freight config = MarketData.config().freight();
        if (Vessels.waterEnabled()) {
            // Every tick, on its own interval: only draws boats near players.
            BoatPresence.tick(server, gameTime);
        }
        if (gameTime % Math.max(1, config.checkIntervalTicks()) != 0L) {
            return;
        }
        SettlementData data = SettlementData.get(server);
        FreightData freight = FreightData.get(server);
        if (Vessels.waterEnabled()) {
            try {
                WaterRoutes.tick(server, data, gameTime);
            } catch (RuntimeException e) {
                theE.LOGGER.error("[{}] water routes: refresh failed", theE.MODID, e);
            }
            BoatTrips.tick(server, data, freight, gameTime);
            SurveyProbe.tick();
        }
        int range = MarketData.config().caravans().railStationRange();

        if (RailLinks.isAvailable()) {
            for (FreightBridge.Stop stop : FreightBridge.stoppedTrains(server)) {
                Settlement here = colonyAt(server, data, stop.stationPos(), stop.dimension(), range);
                if (here == null || stop.holds().isEmpty()) {
                    continue;
                }
                Dock dock = new Dock(stop.trainId(), stop.trainName(), Waybill.TRAIN, stop.holds(),
                        destination -> !stop.destinations().isEmpty() && visits(server, data, stop, destination));
                exchange(server, data, freight, dock, here, gameTime);
            }
        }
        Vessels.tick(server, data, freight, gameTime);
        expire(server, data, freight, config, gameTime);
        // Goods left on a platform nobody works any more land on their own (thee 1.52.0, #35).
        com.thee.the_e.caravan.StationPlatform.tick(server, data, gameTime);
    }

    // Unload before loading, so a carrier that arrives full of this colony's goods has room for
    // what this colony is sending onward.
    static void exchange(MinecraftServer server, SettlementData data, FreightData freight, Dock dock,
            Settlement here, long gameTime) {
        unload(server, data, freight, dock, here, gameTime);
        load(server, data, freight, dock, here, gameTime);
    }

    static void unload(MinecraftServer server, SettlementData data, FreightData freight,
            Dock stop, Settlement destination, long gameTime) {
        for (Waybill waybill : new ArrayList<>(freight.aboard())) {
            if (!waybill.trainId().equals(stop.carrierId()) || !waybill.destinationId().equals(destination.id())) {
                continue;
            }
            Item item = waybill.item();
            int found = extract(stop.holds(), item, waybill.count());
            // A TRAIN's cargo goes through the platform (thee 1.52.0, #35): set down there when the
            // colony has Station Hands at work, landed at once otherwise. Boats unload at the dock
            // as before; nobody walks out to them yet.
            final boolean train = Waybill.TRAIN.equals(stop.carrier());
            // A leg of a routed sale (1.50.0, #32): TradeNetwork takes the goods, to deliver here
            // or send on. Whatever it does not take goes back aboard, as with a full shelf below.
            if (waybill.shipmentId().isPresent()) {
                final java.util.UUID sale = waybill.shipmentId().get();
                int taken = found <= 0 ? 0
                        : train ? com.thee.the_e.caravan.StationPlatform.receive(server, data, destination,
                                new com.thee.the_e.stock.PlatformParcel(item, found, java.util.Optional.of(sale)), gameTime)
                        : com.thee.the_e.caravan.TradeNetwork.arrived(server, data, sale, destination, item, found,
                                gameTime);
                if (taken < found) {
                    insert(stop.holds(), item, found - taken);
                }
                int gone = waybill.count() - found;
                if (gone > 0) {
                    com.thee.the_e.caravan.TradeNetwork.lost(server, sale, gone, "missing from " + stop.carrierName());
                }
                freight.replaceAboard(waybill, waybill.less(taken + gone));
                data.setDirty();
                continue;
            }
            int accepted;
            if (train) {
                accepted = found <= 0 ? 0 : com.thee.the_e.caravan.StationPlatform.receive(server, data, destination,
                        new com.thee.the_e.stock.PlatformParcel(item, found, java.util.Optional.empty()), gameTime);
            } else {
                var stock = data.stock(destination);
                stock.markFreshIfEmpty(item, gameTime);
                accepted = found > 0 ? stock.deposit(item, found) : 0;
                com.thee.the_e.stock.StationStats.received(data, destination.id(), item, accepted);
                com.thee.the_e.caravan.TradeNetwork.countOffOrders(data, destination, item, accepted);
            }
            if (accepted < found) {
                // The shelf is full. What did not fit goes back aboard and stays on the waybill,
                // to be tried again the next time this train stops here.
                int back = insert(stop.holds(), item, found - accepted);
                if (back < found - accepted) {
                    theE.LOGGER.warn("[{}] freight: {} x {} could neither be shelved at {} nor put back on {}",
                            theE.MODID, found - accepted - back, path(item), destination.name(), stop.carrierName());
                }
            }
            int missing = waybill.count() - found;

            // Delivered: the origin is paid for exactly what arrived.
            long paid = waybill.shareOf(waybill.payment(), accepted) + waybill.shareOf(waybill.freight(), accepted);
            Waybill rest = waybill.less(accepted);
            Settlement origin = data.byId(waybill.originId());
            if (accepted > 0 && origin == null) {
                com.thee.the_e.market.EconomyBook.note(com.thee.the_e.market.EconomyBook.Flow.LOST, paid);
            }
            if (accepted > 0 && origin != null && paid > 0L) {
                // Through Economy.settleSale (1.50.0, #32): market fee off the goods, mint on top.
                final long credited = com.thee.the_e.market.Economy.settleSale(server, data, origin, destination,
                        waybill.shareOf(waybill.payment(), accepted), waybill.shareOf(waybill.freight(), accepted),
                        gameTime);
                TreasuryService.recordTrade(origin, credited, gameTime);
                destination.recordBillContribution(origin.id(), origin.name(), paid, true);
            }

            // Missing from the train: somebody took it. The buyer gets back what it paid for the
            // goods that never came, and the origin is paid nothing for them - the caravan rule
            // for goods lost on the road.
            long refunded = 0L;
            if (missing > 0) {
                refunded = rest.shareOf(rest.payment(), missing) + rest.shareOf(rest.freight(), missing);
                destination.addTreasury(refunded);
                com.thee.the_e.stock.StationStats.spent(data, destination.id(), -refunded);
                rest = rest.less(missing);
            }
            freight.replaceAboard(waybill, rest);
            data.setDirty();

            final long refundedFinal = refunded;
            DebugLog.log(server, DebugLog.Channel.FREIGHT, () -> String.format(Locale.ROOT,
                    "%s unloaded %d x %s at %s from %s; %s spurs paid%s",
                    stop.carrierName(), accepted, path(item), destination.name(),
                    origin == null ? "<gone>" : origin.name(), DebugLog.spurs(paid),
                    missing > 0 ? String.format(Locale.ROOT, "; %d missing from the train, %s spurs refunded",
                            missing, DebugLog.spurs(refundedFinal)) : ""));
        }
    }

    static void load(MinecraftServer server, SettlementData data, FreightData freight,
            Dock stop, Settlement origin, long gameTime) {
        for (Consignment consignment : new ArrayList<>(freight.waiting())) {
            if (!consignment.originId().equals(origin.id())) {
                continue;
            }
            Settlement destination = data.byId(consignment.destinationId());
            if (destination == null || destination.id().equals(origin.id()) || !stop.goesTo().test(destination)) {
                continue;
            }
            // With Station Hands at work only what they have carried out to the platform goes aboard
            // a train (thee 1.52.0, #35); everything waiting, otherwise.
            final boolean train = Waybill.TRAIN.equals(stop.carrier());
            final int ready = train ? com.thee.the_e.caravan.StationPlatform.loadable(data, origin, consignment.item(),
                    consignment.amount(), gameTime) : consignment.amount();
            if (ready <= 0) {
                continue;
            }
            int loaded = insert(stop.holds(), consignment.item(), ready);
            if (loaded > 0 && train) {
                com.thee.the_e.caravan.StationPlatform.loaded(data, origin, consignment.item(), loaded);
            }
            if (loaded <= 0) {
                // The train is full. Nothing further down the list fits either, very likely, but
                // a different item might still find a slot with room, so keep going.
                continue;
            }
            Waybill waybill = new Waybill(java.util.UUID.randomUUID(), stop.carrierId(), stop.carrierName(),
                    stop.carrier(), origin.id(), destination.id(), consignment.item(), loaded,
                    consignment.shareOf(consignment.payment(), loaded),
                    consignment.shareOf(consignment.freight(), loaded), gameTime, consignment.shipmentId());
            freight.addAboard(waybill);
            freight.replaceWaiting(consignment, consignment.less(loaded));
            DebugLog.log(server, DebugLog.Channel.FREIGHT, () -> String.format(Locale.ROOT,
                    "%s loaded %d x %s at %s for %s", stop.carrierName(), loaded, path(consignment.item()),
                    origin.name(), destination.name()));
        }
    }

    // Does this stopped train's schedule name one of `destination`'s platforms, other than the
    // station it is standing at?
    private static boolean visits(MinecraftServer server, SettlementData data, FreightBridge.Stop stop,
            Settlement destination) {
        for (FreightBridge.Platform platform : platforms(server, data, destination)) {
            if (platform.pos().equals(stop.stationPos()) && platform.dimension() == stop.dimension()) {
                continue;
            }
            for (Pattern pattern : stop.destinations()) {
                if (pattern.matcher(platform.name()).matches()) {
                    return true;
                }
            }
        }
        return false;
    }

    // ---- expiry ------------------------------------------------------------------------

    private static void expire(MinecraftServer server, SettlementData data, FreightData freight,
            MarketConfig.Freight config, long gameTime) {
        long waitLimit = Math.round(config.waitingExpiryDays() * TICKS_PER_DAY);
        for (Consignment consignment : new ArrayList<>(freight.waiting())) {
            // A water route: the origin provisions and sends its own boat (#9).
            if (BoatTrips.maybeSend(server, data, freight, consignment, gameTime)) {
                continue;
            }
            // Gone or smaller since this walk began: an earlier consignment's boat took it along.
            if (!freight.waiting().contains(consignment)) {
                continue;
            }
            if (gameTime - consignment.createdTick() < waitLimit) {
                continue;
            }
            // A leg of a routed sale: the goods are still at this colony and wait there for
            // another way on (TradeNetwork), not on its shelf.
            if (consignment.shipmentId().isPresent()) {
                freight.replaceWaiting(consignment, null);
                com.thee.the_e.caravan.TradeNetwork.legStalled(server, consignment.shipmentId().get(),
                        consignment.originId(), consignment.amount(), "no train or vessel came");
                data.setDirty();
                continue;
            }
            // No train ever came. Goods back on the origin's shelf, money back to the buyer -
            // exactly CaravanService.refundJob's unwinding for a caravan that never left.
            Settlement origin = data.byId(consignment.originId());
            Settlement buyer = data.byId(consignment.destinationId());
            if (origin != null) {
                int accepted = data.stock(origin).deposit(consignment.item(), consignment.amount());
                if (accepted < consignment.amount()) {
                    theE.LOGGER.warn("[{}] freight: expired consignment lost {} x {}: {} is full",
                            theE.MODID, consignment.amount() - accepted, path(consignment.item()), origin.name());
                }
            }
            if (buyer != null) {
                buyer.addTreasury(consignment.payment() + consignment.freight());
                com.thee.the_e.stock.StationStats.spent(data, buyer.id(), -(consignment.payment() + consignment.freight()));
            }
            freight.replaceWaiting(consignment, null);
            data.setDirty();
            DebugLog.log(server, DebugLog.Channel.FREIGHT, () -> String.format(Locale.ROOT,
                    "%s -> %s: %d x %s waited too long for a train or vessel; returned and refunded",
                    origin == null ? "<gone>" : origin.name(), buyer == null ? "<gone>" : buyer.name(),
                    consignment.amount(), path(consignment.item())));
        }

        long aboardLimit = Math.round(config.aboardExpiryDays() * TICKS_PER_DAY);
        for (Waybill waybill : new ArrayList<>(freight.aboard())) {
            // Only a train can be checked for: a vessel that is merely out of range is unloaded
            // by Sable and looks exactly like one that was taken apart, so vessels go by time.
            boolean trainGone = Waybill.TRAIN.equals(waybill.carrier()) && RailLinks.isAvailable()
                    && !FreightBridge.trainExists(server, waybill.trainId());
            // A colony's own boat is on a clock (BoatTrips): its time aboard counts from when it
            // is due, so an ocean crossing longer than aboard_expiry_days is not written off at sea (#79).
            long due = BoatTrips.BOAT.equals(waybill.carrier()) ? BoatTrips.get(server).arrivalOf(waybill.trainId()) : -1L;
            boolean tooLong = gameTime - Math.max(waybill.loadedTick(), due) >= aboardLimit;
            if (!trainGone && !tooLong) {
                continue;
            }
            // The train was disassembled, or has stopped going to the destination. The goods are
            // physically wherever the train left them, which thee cannot reach; the buyer is made
            // whole and the origin is not paid, the same as a caravan lost on the road.
            if (waybill.shipmentId().isPresent()) {
                freight.replaceAboard(waybill, null);
                com.thee.the_e.caravan.TradeNetwork.lost(server, waybill.shipmentId().get(), waybill.count(),
                        trainGone ? "the train no longer exists" : "not delivered in time");
                data.setDirty();
                continue;
            }
            Settlement buyer = data.byId(waybill.destinationId());
            if (buyer != null) {
                buyer.addTreasury(waybill.payment() + waybill.freight());
                com.thee.the_e.stock.StationStats.spent(data, buyer.id(), -(waybill.payment() + waybill.freight()));
            }
            freight.replaceAboard(waybill, null);
            data.setDirty();
            DebugLog.log(server, DebugLog.Channel.FREIGHT, () -> String.format(Locale.ROOT,
                    "%d x %s aboard %s written off (%s); buyer refunded", waybill.count(),
                    path(waybill.item()), waybill.trainName(),
                    trainGone ? "train no longer exists" : "not delivered in time"));
        }
    }

    // ---- platforms and colonies ---------------------------------------------------------

    // The Create station nearest `near` among this colony's platforms, or null when it has none: where
    // a Station Hand walks to meet the trains (thee 1.52.0, #35).
    @org.jetbrains.annotations.Nullable
    public static BlockPos nearestPlatform(MinecraftServer server, SettlementData data, Settlement settlement,
            BlockPos near) {
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (FreightBridge.Platform platform : platforms(server, data, settlement)) {
            final double d = platform.pos().distSqr(near);
            if (d < bestDistance) {
                bestDistance = d;
                best = platform.pos();
            }
        }
        return best;
    }

    static List<FreightBridge.Platform> platforms(MinecraftServer server, SettlementData data,
            Settlement settlement) {
        StationLedger ledger = data.ledgerForSettlement(settlement.id());
        if (ledger == null || !ledger.hasStation() || !RailLinks.isAvailable()) {
            return List.of();
        }
        int range = MarketData.config().caravans().railStationRange();
        List<FreightBridge.Platform> out = new ArrayList<>();
        for (BlockPos hut : ledger.stations()) {
            for (FreightBridge.Platform platform : FreightBridge.platformsNear(server, ledger.dimension(), hut, range)) {
                if (!out.contains(platform)) {
                    out.add(platform);
                }
            }
        }
        return out;
    }

    // "Northgate Halt @ 120, 64, -30" per platform, for the operator listing.
    public static List<String> describePlatforms(MinecraftServer server, SettlementData data, Settlement settlement) {
        List<String> out = new ArrayList<>();
        for (FreightBridge.Platform platform : platforms(server, data, settlement)) {
            out.add((platform.name().isBlank() ? "<unnamed>" : platform.name()) + " @ " + platform.pos().toShortString());
        }
        return out;
    }

    private static List<String> platformNames(MinecraftServer server, SettlementData data, Settlement settlement) {
        List<String> names = new ArrayList<>();
        for (FreightBridge.Platform platform : platforms(server, data, settlement)) {
            names.add(platform.name());
        }
        return names;
    }

    private static boolean matchesAny(List<Pattern> patterns, List<String> names) {
        for (Pattern pattern : patterns) {
            for (String name : names) {
                if (pattern.matcher(name).matches()) {
                    return true;
                }
            }
        }
        return false;
    }

    // The colony whose caravan station is nearest this Create station, within range. Nearest,
    // because with Minecolonies' 2-chunk minimum spacing two colonies' huts can both be in range.
    @Nullable
    private static Settlement colonyAt(MinecraftServer server, SettlementData data, BlockPos station,
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension, int range) {
        long best = (long) range * (long) range;
        Settlement found = null;
        for (Settlement settlement : data.all()) {
            StationLedger ledger = data.ledgerForSettlement(settlement.id());
            if (ledger == null || !ledger.hasStation() || ledger.dimension() != dimension) {
                continue;
            }
            for (BlockPos hut : ledger.stations()) {
                long d = (long) hut.distSqr(station);
                if (d <= best) {
                    best = d;
                    found = settlement;
                }
            }
        }
        return found;
    }

    // ---- moving items in and out of a train ---------------------------------------------

    // Insert up to `amount` of `item` across the train's carriages. Returns how many went in.
    static int insert(List<IItemHandler> holds, Item item, int amount) {
        int remaining = amount;
        int max = Math.max(1, new ItemStack(item).getMaxStackSize());
        for (IItemHandler hold : holds) {
            while (remaining > 0) {
                ItemStack stack = new ItemStack(item, Math.min(max, remaining));
                ItemStack left = ItemHandlerHelper.insertItemStacked(hold, stack, false);
                int went = stack.getCount() - left.getCount();
                if (went <= 0) {
                    break;
                }
                remaining -= went;
            }
            if (remaining <= 0) {
                break;
            }
        }
        return amount - remaining;
    }

    // Take up to `amount` of plain `item` out of the train. Only stacks with no components beyond
    // the item's defaults: freight loads plain goods, and a player's named or enchanted copy of
    // the same item riding in the same carriage is theirs, not cargo.
    static int extract(List<IItemHandler> holds, Item item, int amount) {
        ItemStack plain = new ItemStack(item);
        int remaining = amount;
        for (IItemHandler hold : holds) {
            for (int slot = 0; slot < hold.getSlots() && remaining > 0; slot++) {
                ItemStack inSlot = hold.getStackInSlot(slot);
                if (inSlot.isEmpty() || !ItemStack.isSameItemSameComponents(inSlot, plain)) {
                    continue;
                }
                ItemStack taken = hold.extractItem(slot, Math.min(remaining, inSlot.getCount()), false);
                remaining -= taken.getCount();
            }
            if (remaining <= 0) {
                break;
            }
        }
        return amount - remaining;
    }

    private static String path(Item item) {
        return BuiltInRegistries.ITEM.getKey(item).getPath();
    }
}
