package com.thee.the_e.caravan;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.UUID;

import javax.annotation.Nullable;

import com.thee.the_e.debug.DebugLog;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.market.PricingEngine;
import com.thee.the_e.market.TreasuryService;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.theE;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;

// THE TRADE NETWORK (thee 1.50.0, gonkhub/gonkas-mc-nations#32).
//
// Every colony with a caravan station is a node; every pair something can carry goods between
// right now (a road a caravan can walk, a train or vessel serving the pair) is an edge. A sale
// between two colonies that are not neighbours takes the shortest path over those edges, through
// as many colonies as it needs, and the goods really go that way: each colony on the path takes
// custody, feeds the next leg from its own station and sends it on with its own crew or carrier.
//
// This replaces the 1.19.0 relay, which allowed exactly ONE bridge and required both legs to be
// walked. The user's design brief for it, 2026-11-26: colonies "sending goods on the best
// available route, potentially through multiple other colonies because that's how the roads
// connect, or using water routes to trade over extremely long distances".
//
// HUBS ARE NOT A THING HERE, ON PURPOSE. Nothing in this class or anywhere else names a colony a
// hub. A colony where many roads meet sits on many shortest paths, so goods flow through it,
// its station feeds the legs that leave it, and it earns a transit fee from each sale that
// passes. A hub is what that looks like from outside. The user was explicit: emergent, never a
// building, a menu or a title.
//
// ROUTING IS RE-DECIDED AT EVERY STOP. The path chosen at the sale only names the first leg; each
// colony that receives the goods asks for the best way on from where they actually are. A road
// cut while goods were travelling is routed around rather than waited out, and a new rail line
// is used by goods already on their way.
//
// A DIRECT trade (neighbours) never comes here: CaravanService.stageDirect carries it exactly as
// it did before, money and all. Only a path of three or more colonies is a Shipment.
public final class TradeNetwork {

    private TradeNetwork() {
    }

    // How much cheaper a mile is by train or ship than on foot, for choosing paths. Not a travel
    // time - legs are timed by their own carriers - only a preference: given the choice, goods
    // take the railway.
    private static final double FREIGHT_WEIGHT = 0.4D;

    // The edge set is rebuilt at most this often. Asking every pair "can anything carry goods
    // between you" walks Create's track graphs and Minecolonies' road map; a minute-old answer is
    // as good as a fresh one for choosing a path, and every leg re-checks its own link when it
    // actually leaves.
    private static final long GRAPH_TTL_TICKS = 1_200L;

    // `mode` is road, rail or water: what would carry goods along this edge (TradeReport and the
    // map draw it; routing only uses the weight).
    private record Edge(UUID to, double weight, String mode) {
    }

    private static Map<UUID, List<Edge>> graph = Map.of();
    private static long graphBuiltAt = Long.MIN_VALUE;

    // ---- the graph --------------------------------------------------------------------

    private static Map<UUID, List<Edge>> graph(MinecraftServer server, SettlementData data) {
        final long now = server.overworld().getGameTime();
        if (graphBuiltAt != Long.MIN_VALUE && now - graphBuiltAt >= 0 && now - graphBuiltAt < GRAPH_TTL_TICKS) {
            return graph;
        }
        final List<Settlement> nodes = new ArrayList<>();
        for (Settlement settlement : data.all()) {
            if (data.hasStation(settlement)) {
                nodes.add(settlement);
            }
        }
        final Map<UUID, List<Edge>> built = new HashMap<>();
        for (Settlement a : nodes) {
            final List<Edge> out = new ArrayList<>();
            for (Settlement b : nodes) {
                if (a == b) {
                    continue;
                }
                final boolean freight = com.thee.the_e.freight.FreightService.shouldFreight(server, data, a, b);
                if (!freight && CaravanService.caravanRoute(server, data, a, b) == null) {
                    continue;
                }
                final double miles = Math.max(1, CaravanService.distanceBetween(a, b));
                out.add(new Edge(b.id(), freight ? miles * FREIGHT_WEIGHT : miles,
                        freight ? TradeReport.edgeMode(server, data, a, b) : "road"));
            }
            built.put(a.id(), out);
        }
        graph = built;
        graphBuiltAt = now;
        // A pair joined for the first time ever is news (#126). After the cache is set, so the
        // links it reads are these.
        final List<Link> joined = links(server, data);
        com.thee.the_e.roads.RoadNews.linksBuilt(server, joined);
        com.thee.the_e.goals.TradeGoals.linksBuilt(server, joined);
        return built;
    }

    // Forget the cached edges, so the next question sees a road or railway that changed this tick.
    // For tests and for the operator command.
    public static void invalidate() {
        graphBuiltAt = Long.MIN_VALUE;
    }

    // The cheapest path from `from` to `to`, both ends included, or null when the network does not
    // join them. A path of two is a direct link.
    @Nullable
    public static List<Settlement> path(MinecraftServer server, SettlementData data, Settlement from,
            Settlement to) {
        if (from.id().equals(to.id())) {
            return null;
        }
        final Map<UUID, List<Edge>> edges = graph(server, data);
        if (!edges.containsKey(from.id()) || !edges.containsKey(to.id())) {
            return null;
        }
        final Map<UUID, Double> best = new HashMap<>();
        final Map<UUID, UUID> previous = new HashMap<>();
        final PriorityQueue<Map.Entry<UUID, Double>> open =
                new PriorityQueue<>(Map.Entry.comparingByValue());
        best.put(from.id(), 0.0D);
        open.add(Map.entry(from.id(), 0.0D));
        while (!open.isEmpty()) {
            final Map.Entry<UUID, Double> head = open.poll();
            final UUID at = head.getKey();
            if (head.getValue() > best.getOrDefault(at, Double.MAX_VALUE)) {
                continue;
            }
            if (at.equals(to.id())) {
                break;
            }
            for (Edge edge : edges.getOrDefault(at, List.of())) {
                final double cost = head.getValue() + edge.weight();
                if (cost < best.getOrDefault(edge.to(), Double.MAX_VALUE)) {
                    best.put(edge.to(), cost);
                    previous.put(edge.to(), at);
                    open.add(Map.entry(edge.to(), cost));
                }
            }
        }
        if (!best.containsKey(to.id())) {
            return null;
        }
        final List<Settlement> path = new ArrayList<>();
        for (UUID at = to.id(); at != null; at = previous.get(at)) {
            final Settlement settlement = data.byId(at);
            if (settlement == null) {
                return null;
            }
            path.add(settlement);
        }
        Collections.reverse(path);
        return path;
    }

    // Every link in the network once (a-b, never also b-a), for the map (thee 1.51.0, #33).
    public record Link(Settlement a, Settlement b, String mode) {
    }

    public static List<Link> links(MinecraftServer server, SettlementData data) {
        final List<Link> out = new ArrayList<>();
        final java.util.Set<String> seen = new java.util.HashSet<>();
        for (Map.Entry<UUID, List<Edge>> entry : graph(server, data).entrySet()) {
            final Settlement a = data.byId(entry.getKey());
            if (a == null) {
                continue;
            }
            for (Edge edge : entry.getValue()) {
                final Settlement b = data.byId(edge.to());
                final String key = entry.getKey().compareTo(edge.to()) < 0
                        ? entry.getKey() + "|" + edge.to() : edge.to() + "|" + entry.getKey();
                if (b != null && seen.add(key)) {
                    out.add(new Link(a, b, edge.mode()));
                }
            }
        }
        return out;
    }

    // Every colony `from` can reach over the network, for the scan.
    public static List<Settlement> reachable(MinecraftServer server, SettlementData data, Settlement from) {
        final Map<UUID, List<Edge>> edges = graph(server, data);
        final List<Settlement> found = new ArrayList<>();
        final java.util.Set<UUID> seen = new java.util.HashSet<>();
        final java.util.ArrayDeque<UUID> queue = new java.util.ArrayDeque<>();
        seen.add(from.id());
        queue.add(from.id());
        while (!queue.isEmpty()) {
            final UUID at = queue.poll();
            for (Edge edge : edges.getOrDefault(at, List.of())) {
                if (seen.add(edge.to())) {
                    queue.add(edge.to());
                    final Settlement settlement = data.byId(edge.to());
                    if (settlement != null) {
                        found.add(settlement);
                    }
                }
            }
        }
        return found;
    }

    // How far the goods actually travel along a path, for freight and for the long-haul load cap.
    public static int pathDistance(List<Settlement> path) {
        int total = 0;
        for (int i = 1; i < path.size(); i++) {
            total += CaravanService.distanceBetween(path.get(i - 1), path.get(i));
        }
        return total;
    }

    // ---- a routed sale ----------------------------------------------------------------

    // Sells `amount` of `item` from path[0] to path[last] over the colonies between. Priced and
    // paid for exactly as a direct sale is (CaravanService.stageDirect), plus a transit fee for
    // each colony in between, all charged to the buyer now and held on the Shipment.
    public static CaravanService.Dispatch stageRouted(MinecraftServer server, SettlementData data,
            List<Settlement> path, Item item, int amount, long gameTime) {
        final Settlement from = path.get(0);
        final Settlement to = path.get(path.size() - 1);
        if (path.size() < 3) {
            return CaravanService.stageDirect(server, data, to, from, to, item, amount, gameTime);
        }
        if (!data.hasStation(from) || !data.hasStation(to)) {
            return refused(CaravanService.DispatchResult.NO_STATION, 0L);
        }
        final com.thee.the_e.stock.SettlementStock fromStock = data.stock(from);
        final int available = Math.min(amount, fromStock.count(item));
        if (available <= 0) {
            return refused(CaravanService.DispatchResult.NOTHING_TO_SEND, 0L);
        }
        final boolean free = com.thee.the_e.market.Economy.freeBetween(data.nations(), from.id(), to.id());
        long payment = 0L;
        long freight = 0L;
        long feeEach = 0L;
        int ship = available;
        if (!free) {
            final PricingEngine.Quote quote = PricingEngine.quote(server, to, item, available,
                    PricingEngine.Direction.SELL_TO_SETTLEMENT);
            if (quote == null || quote.isEmpty()) {
                return refused(CaravanService.DispatchResult.NOTHING_TO_SEND, 0L);
            }
            ship = quote.filled();
            payment = Math.round(quote.total());
            if (!OrderBook.priceAllowed(server, data, to, item, quote.averageUnit())) {
                return refused(CaravanService.DispatchResult.OVER_PRICE_CAP, 0L);
            }
            // No freight on goods a colony's crew fetches from an outpost (#116); a train or a
            // vessel that takes the first leg is paid as ever.
            freight = CaravanService.isOutpost(data, from)
                    && !com.thee.the_e.freight.FreightService.shouldFreight(server, data, from, path.get(1))
                            ? 0L : MarketData.config().caravanStaging().freight(payment, pathDistance(path));
            feeEach = Math.round(payment * Math.max(0.0D, MarketData.config().economy().transitFee()));
        }
        final int waypoints = path.size() - 2;
        final long due = payment + freight + feeEach * waypoints;
        if (!free && !to.canPay(due)) {
            return refused(CaravanService.DispatchResult.BUYER_CANNOT_AFFORD, due);
        }
        if (com.thee.the_e.mayor.MayorBudget.refuses(server, data, to, due)) {
            return refused(CaravanService.DispatchResult.MAYOR_BUDGET_SPENT, due);
        }
        final int shipped = fromStock.withdraw(item, ship);
        if (shipped <= 0) {
            return refused(CaravanService.DispatchResult.NOTHING_TO_SEND, 0L);
        }
        fromStock.markFresh(item, gameTime);
        if (due > 0L) {
            to.addTreasury(-due);
            com.thee.the_e.stock.StationStats.spent(data, to.id(), due);
            com.thee.the_e.mayor.MayorBudget.charged(server, data, to, due);
            TreasuryService.recordTrade(to, due, gameTime);
        }
        final Shipment shipment = Shipment.create(from.id(), to.id(), item, shipped, payment, freight, feeEach,
                waypoints, gameTime);
        TradeNetworkData.get(server).addShipment(shipment);
        if (!startLeg(server, data, shipment, from, path.get(1), shipped, gameTime)) {
            shipment.hold(from.id(), shipped, gameTime);
        }
        data.setDirty();
        return new CaravanService.Dispatch(CaravanService.DispatchResult.OK, shipped,
                CaravanService.footTicks(pathDistance(path)), due);
    }

    // ---- a gift (thee 1.73.0, #131) ---------------------------------------------------

    // Sends `amount` of `item` from path[0] to path[last] as part of gift `giftId`: a Shipment like
    // a routed sale's, with no money on it, so it goes leg by leg with real carriers and real travel
    // time, even between neighbours. The goods leave path[0]'s station now. Returns how many left,
    // 0 when nothing could be sent.
    public static int stageGift(MinecraftServer server, SettlementData data, List<Settlement> path, UUID giftId,
            Item item, int amount, long gameTime) {
        if (path == null || path.size() < 2) {
            return 0;
        }
        final Settlement from = path.get(0);
        final Settlement to = path.get(path.size() - 1);
        if (!data.hasStation(from) || !data.hasStation(to)) {
            return 0;
        }
        final com.thee.the_e.stock.SettlementStock fromStock = data.stock(from);
        final int shipped = fromStock.withdraw(item, Math.min(amount, fromStock.count(item)));
        if (shipped <= 0) {
            return 0;
        }
        fromStock.markFresh(item, gameTime);
        final Shipment shipment = Shipment.gift(giftId, from.id(), to.id(), item, shipped, gameTime);
        TradeNetworkData.get(server).addShipment(shipment);
        if (!startLeg(server, data, shipment, from, path.get(1), shipped, gameTime)) {
            shipment.hold(from.id(), shipped, gameTime);
        }
        data.setDirty();
        return shipped;
    }

    private static CaravanService.Dispatch refused(CaravanService.DispatchResult why, long payment) {
        return new CaravanService.Dispatch(why, 0, 0L, payment);
    }

    // Puts `count` goods of `shipment` on the road (or the platform, or the dock) from `from` to
    // its neighbour `next`. False when nothing can carry them there right now.
    private static boolean startLeg(MinecraftServer server, SettlementData data, Shipment shipment,
            Settlement from, Settlement next, int count, long gameTime) {
        if (count <= 0) {
            return true;
        }
        if (com.thee.the_e.freight.FreightService.shouldFreight(server, data, from, next)) {
            com.thee.the_e.freight.FreightService.consignLeg(server, from, next, shipment.item(), count,
                    shipment.id(), gameTime);
        } else if (CaravanService.caravanRoute(server, data, from, next) != null) {
            data.addStagingJob(CaravanJob.leg(from.id(), next.id(), shipment.item(), count, gameTime,
                    CaravanService.reserveHorseFor(server, data, CaravanService.hauler(data, from, next)),
                    shipment.id()));
        } else {
            return false;
        }
        DebugLog.log(server, DebugLog.Channel.CARAVAN, () -> String.format(Locale.ROOT,
                "%s -> %s: %d x %s on the next leg of a sale for %s", from.name(), next.name(), count,
                path(shipment.item()), name(data, shipment.buyerId())));
        return true;
    }

    // ---- what the carriers call -------------------------------------------------------

    // Goods of a routed sale have reached `here`. Returns how many were taken off the carrier:
    // all of them at a waypoint (custody passes on, onward or held), as many as the shelf has room
    // for at the buyer (the rest stay aboard and are offered again, the ordinary full-shelf rule).
    public static int arrived(MinecraftServer server, SettlementData data, UUID shipmentId, Settlement here,
            Item item, int count, long gameTime) {
        final TradeNetworkData network = TradeNetworkData.get(server);
        final Shipment shipment = network.shipment(shipmentId);
        if (shipment == null) {
            // A sale already closed (an operator removed it, or a save from a build that lost it).
            // The goods still exist; put them on this colony's shelf rather than in the void.
            theE.LOGGER.warn("[{}] goods of unknown sale {} arrived at {}; shelved there",
                    theE.MODID, shipmentId, here.name());
            return data.stock(here).deposit(item, count);
        }
        if (here.id().equals(shipment.buyerId())) {
            return deliver(server, data, network, shipment, here, count, gameTime);
        }

        // A colony on the way. It earns its transit fee the first time this sale reaches it.
        // An outpost on the way earns none (#116): the user turned down a toll for standing on a
        // road, and an outpost carries nothing on - the next colony's crew comes for the goods.
        // The fee stays on the sale and goes back to the buyer when it closes (releaseFees).
        final long fee = CaravanService.isOutpost(data, here) ? 0L : shipment.takeFee(here.id());
        if (fee > 0L) {
            here.addTreasury(fee);
            com.thee.the_e.market.EconomyBook.note(com.thee.the_e.market.EconomyBook.Flow.TRANSIT, fee);
            com.thee.the_e.stock.StationStats.earned(data, here.id(), fee);
            TreasuryService.recordTrade(here, fee, gameTime);
        }
        network.setDirty();
        forward(server, data, shipment, here, count, gameTime);
        return count;
    }

    private static int deliver(MinecraftServer server, SettlementData data, TradeNetworkData network,
            Shipment shipment, Settlement buyer, int count, long gameTime) {
        final Item item = shipment.item();
        data.stock(buyer).markFreshIfEmpty(item, gameTime);
        final int accepted = data.stock(buyer).deposit(item, Math.min(count, shipment.remaining()));
        if (accepted <= 0) {
            return 0;
        }
        CaravanService.rememberDelivery(buyer.id(), item, accepted, gameTime);
        countOffOrders(data, buyer, item, accepted);
        com.thee.the_e.stock.StationStats.received(data, buyer.id(), item, accepted);
        final long[] money = shipment.close(accepted);
        final Settlement seller = data.byId(shipment.sellerId());
        if (shipment.gift().isPresent()) {
            com.thee.the_e.mayor.Envoys.received(server, shipment.gift().get(), item, accepted);
        }
        if (seller != null && (money[0] > 0L || money[1] > 0L)) {
            final long paid = com.thee.the_e.market.Economy.settleSale(server, data, seller, buyer, money[0], money[1],
                    gameTime);
            buyer.recordBillContribution(seller.id(), seller.name(), money[0], true);
            TreasuryService.recordTrade(seller, paid, gameTime);
        } else if (seller == null) {
            // The colony that sold it is gone, and the money with it.
            com.thee.the_e.market.EconomyBook.note(com.thee.the_e.market.EconomyBook.Flow.LOST, money[0] + money[1]);
        }
        DebugLog.log(server, DebugLog.Channel.CARAVAN, () -> String.format(Locale.ROOT,
                "%d x %s delivered to %s from %s over the network; %s spurs to the seller",
                accepted, path(item), buyer.name(), name(data, shipment.sellerId()), DebugLog.spurs(money[0])));
        finishIfDone(server, data, network, shipment);
        data.setDirty();
        return accepted;
    }

    // Sends goods sitting at `here` on toward the buyer, by whatever way is best from here now.
    private static void forward(MinecraftServer server, SettlementData data, Shipment shipment, Settlement here,
            int count, long gameTime) {
        final Settlement buyer = data.byId(shipment.buyerId());
        if (buyer == null) {
            // Nobody to deliver to. Back to the seller, the buyer's money with the buyer (gone).
            giveBack(server, data, shipment, count, "the buyer no longer exists");
            return;
        }
        final List<Settlement> onward = path(server, data, here, buyer);
        if (onward == null || onward.size() < 2
                || !startLeg(server, data, shipment, here, onward.get(1), count, gameTime)) {
            shipment.hold(here.id(), count, gameTime);
            TradeNetworkData.get(server).setDirty();
            DebugLog.log(server, DebugLog.Channel.CARAVAN, () -> String.format(Locale.ROOT,
                    "%s: holding %d x %s for %s, no way onward right now", here.name(), count,
                    path(shipment.item()), buyer.name()));
        }
    }

    // A leg could not leave (no food in time, no train came, the road was cut): the goods are
    // still at `at`, and wait there for another way on.
    public static void legStalled(MinecraftServer server, UUID shipmentId, UUID at, int count, String why) {
        final TradeNetworkData network = TradeNetworkData.get(server);
        final Shipment shipment = network.shipment(shipmentId);
        if (shipment == null || count <= 0) {
            return;
        }
        shipment.hold(at, count, server.overworld().getGameTime());
        network.setDirty();
        DebugLog.log(server, DebugLog.Channel.CARAVAN, () -> String.format(Locale.ROOT,
                "%s: a leg of a sale stalled (%s); %d x %s held there", name(SettlementData.get(server), at), why,
                count, path(shipment.item())));
    }

    // Goods of a routed sale taken on the road, missing from a train, or written off aboard. The
    // caravan rule: the buyer is refunded for them, the seller is not paid.
    public static void lost(MinecraftServer server, UUID shipmentId, int count, String why) {
        final TradeNetworkData network = TradeNetworkData.get(server);
        final Shipment shipment = network.shipment(shipmentId);
        if (shipment == null || count <= 0) {
            return;
        }
        final SettlementData data = SettlementData.get(server);
        final long[] money = shipment.close(count);
        refundBuyer(data, shipment, money[0] + money[1]);
        DebugLog.log(server, DebugLog.Channel.CARAVAN, () -> String.format(Locale.ROOT,
                "%d x %s of a sale for %s lost (%s); %s spurs refunded", count, path(shipment.item()),
                name(data, shipment.buyerId()), why, DebugLog.spurs(money[0] + money[1])));
        finishIfDone(server, data, network, shipment);
        data.setDirty();
    }

    // ---- the tick ---------------------------------------------------------------------

    // Retries goods held at colonies and gives up on any held past `route_hold_days`. Runs on
    // the caravan check interval; costs nothing when no sale is held anywhere.
    public static void tick(MinecraftServer server, SettlementData data, long gameTime) {
        final TradeNetworkData network = TradeNetworkData.get(server);
        if (network.shipments().isEmpty()) {
            return;
        }
        final long holdLimit = Math.round(Math.max(0.0D, MarketData.config().caravans().routeHoldDays()) * 24_000L);
        for (Shipment shipment : List.copyOf(network.shipments())) {
            for (Shipment.Held held : shipment.held()) {
                final Settlement at = data.byId(held.at());
                if (at == null) {
                    shipment.clearHeld(held.at());
                    lost(server, shipment.id(), held.count(), "the colony holding them no longer exists");
                    continue;
                }
                if (gameTime - held.since() >= holdLimit) {
                    shipment.clearHeld(held.at());
                    giveBack(server, data, shipment, held.count(), "no way onward from " + at.name());
                    continue;
                }
                final Settlement buyer = data.byId(shipment.buyerId());
                final List<Settlement> onward = buyer == null ? null : path(server, data, at, buyer);
                if (onward != null && onward.size() >= 2
                        && startLeg(server, data, shipment, at, onward.get(1), held.count(), gameTime)) {
                    shipment.clearHeld(held.at());
                    network.setDirty();
                }
            }
        }
    }

    // ---- closing a sale ---------------------------------------------------------------

    // Goods that cannot reach the buyer go back to the seller's shelf, and the buyer is refunded
    // for them. Used when they have sat with no way onward too long, or the buyer is gone.
    private static void giveBack(MinecraftServer server, SettlementData data, Shipment shipment, int asked,
            String why) {
        int taken = asked;
        final Settlement seller = data.byId(shipment.sellerId());
        if (seller != null) {
            final int accepted = data.stock(seller).deposit(shipment.item(), asked);
            if (accepted < asked) {
                // What the full shelf will not take stays the sale's, held at the seller, and goes
                // back (or on) when there is room. Up to 1.72.0 it was destroyed while the buyer
                // was refunded for it, so the seller simply lost the goods.
                shipment.hold(seller.id(), asked - accepted, server.overworld().getGameTime());
                TradeNetworkData.get(server).setDirty();
                theE.LOGGER.info("[{}] sale {}: {} x {} held at {} until its shelf has room", theE.MODID,
                        shipment.id(), asked - accepted, path(shipment.item()), seller.name());
                taken = accepted;
                if (taken <= 0) {
                    return;
                }
            }
        }
        final int count = taken;
        final long[] money = shipment.close(count);
        refundBuyer(data, shipment, money[0] + money[1]);
        DebugLog.log(server, DebugLog.Channel.CARAVAN, () -> String.format(Locale.ROOT,
                "%d x %s returned to %s (%s); %s spurs refunded to %s", count, path(shipment.item()),
                name(data, shipment.sellerId()), why, DebugLog.spurs(money[0] + money[1]),
                name(data, shipment.buyerId())));
        finishIfDone(server, data, TradeNetworkData.get(server), shipment);
        data.setDirty();
    }

    private static void finishIfDone(MinecraftServer server, SettlementData data, TradeNetworkData network,
            Shipment shipment) {
        if (!shipment.done()) {
            network.setDirty();
            return;
        }
        refundBuyer(data, shipment, shipment.releaseFees());
        network.removeShipment(shipment);
        shipment.gift().ifPresent(gift -> com.thee.the_e.mayor.Envoys.closed(server, gift));
    }

    private static void refundBuyer(SettlementData data, Shipment shipment, long amount) {
        if (amount <= 0L) {
            return;
        }
        final Settlement buyer = data.byId(shipment.buyerId());
        if (buyer != null) {
            buyer.addTreasury(amount);
            com.thee.the_e.stock.StationStats.spent(data, buyer.id(), -amount);
        }
    }

    // Goods reaching a colony count against the orders its players placed (thee 1.51.0, #33). Called
    // from every place a delivery is shelved: here, CaravanService.unload and FreightService.unload.
    public static void countOffOrders(SettlementData data, Settlement buyer, Item item, int count) {
        final com.thee.the_e.stock.StationLedger ledger = data.ledgerForSettlement(buyer.id());
        if (ledger != null && count > 0 && !ledger.orders().isEmpty()) {
            ledger.delivered(item, count);
        }
    }

    private static String name(SettlementData data, UUID id) {
        final Settlement settlement = data.byId(id);
        return settlement == null ? "<gone>" : settlement.name();
    }

    private static String path(Item item) {
        return BuiltInRegistries.ITEM.getKey(item).getPath();
    }
}
