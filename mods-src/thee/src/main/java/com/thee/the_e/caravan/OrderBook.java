package com.thee.the_e.caravan;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.annotation.Nullable;

import com.thee.the_e.colony.ColonyDemand;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.market.PricingEngine;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.stock.StationOrder;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;

// PLAYER ORDERS, the trade side (thee 1.51.0, gonkhub/gonkas-mc-nations#33).
//
// An order is demand like any other (ColonyDemand.wants), so placing one needs nothing here. This
// class holds the two things orders add: the price cap, checked when a shipment is priced, and the
// estimate a player sees before confirming one.
public final class OrderBook {

    private OrderBook() {
    }

    // May `buyer` pay `unitPrice` a piece for `item`?
    //
    // Always, when its own colony is asking for the item: a Builder's request has no cap, and an
    // order for the same item must not hold the Builder's stone back. Otherwise only player orders
    // want it, and the price must be under the most generous cap among them (zero is no cap).
    // Nothing wants it at all: allowed, since this is only ever asked about a shipment some other
    // rule already chose.
    public static boolean priceAllowed(MinecraftServer server, SettlementData data, Settlement buyer, Item item,
            double unitPrice) {
        final StationLedger ledger = data.ledgerForSettlement(buyer.id());
        if (ledger == null || ledger.orders().isEmpty()) {
            return true;
        }
        for (ColonyIntegration.Want want : ColonyDemand.colonyWants(server, buyer)) {
            if (want.wants(item)) {
                return true;
            }
        }
        long cap = -1L;
        for (StationOrder order : ledger.orders()) {
            if (order.item() != item) {
                continue;
            }
            if (order.maxPrice() <= 0L) {
                return true;
            }
            cap = Math.max(cap, order.maxPrice());
        }
        return cap < 0L || unitPrice <= cap;
    }

    // What an order would cost and where it would come from, for the confirm step in the Imports
    // tab. An estimate: the real price is set when the goods ship, and they may come from
    // somebody else by then.
    public record Estimate(boolean available, String seller, int stops, int sellerHas, long goods, long total,
            long treasury) {
        public static Estimate none(long treasury) {
            return new Estimate(false, "", 0, 0, 0L, 0L, treasury);
        }
    }

    public static Estimate estimate(MinecraftServer server, SettlementData data, Settlement buyer, Item item,
            int amount) {
        final long treasury = buyer.treasury();
        if (amount <= 0) {
            return Estimate.none(treasury);
        }
        // The nearest colony that has it for sale, by path cost - the same seller the scan would
        // most likely use.
        Settlement best = null;
        List<Settlement> bestPath = null;
        int bestHas = 0;
        int bestDistance = Integer.MAX_VALUE;
        for (Settlement other : TradeNetwork.reachable(server, data, buyer)) {
            final StationLedger ledger = data.ledgerForSettlement(other.id());
            if (ledger == null) {
                continue;
            }
            final int has = Math.min(data.stock(other).count(item), ledger.exportTarget(item));
            if (has <= 0) {
                continue;
            }
            final List<Settlement> path = TradeNetwork.path(server, data, other, buyer);
            if (path == null) {
                continue;
            }
            final int distance = TradeNetwork.pathDistance(path);
            if (distance < bestDistance) {
                best = other;
                bestPath = path;
                bestHas = has;
                bestDistance = distance;
            }
        }
        if (best == null) {
            return Estimate.none(treasury);
        }
        final PricingEngine.Quote quote = PricingEngine.quote(server, buyer, item, amount,
                PricingEngine.Direction.SELL_TO_SETTLEMENT);
        final long goods = quote == null || quote.isEmpty() ? 0L : Math.round(quote.total());
        final long freight = CaravanService.roadFreight(data, best, goods, bestDistance);
        final int stops = bestPath.size() - 2;
        final long fees = Math.round(goods * Math.max(0.0D, MarketData.config().economy().transitFee())) * stops;
        return new Estimate(true, best.name(), stops, bestHas, goods, goods + freight + fees, treasury);
    }

    // What an order placed now could draw on (thee 1.61.0, #88): everything for sale at the
    // Stations the buyer can reach, nearest first, the order the pass below fills it in. An order
    // is not tied to one seller, so the quote on the map says how much of it is on offer and from
    // how many colonies, and names only the nearest.
    public record Sourcing(int covered, int sellers, String nearest, int stops, long total, long treasury) {
    }

    public static Sourcing sourcing(MinecraftServer server, SettlementData data, Settlement buyer, Item item,
            int amount) {
        final List<Settlement> sellers = new ArrayList<>();
        final Map<UUID, List<Settlement>> paths = new HashMap<>();
        final Map<UUID, Integer> has = new HashMap<>();
        for (Settlement other : TradeNetwork.reachable(server, data, buyer)) {
            final StationLedger ledger = data.ledgerForSettlement(other.id());
            if (ledger == null) {
                continue;
            }
            final int spare = Math.min(data.stock(other).count(item), ledger.exportTarget(item));
            final List<Settlement> path = spare <= 0 ? null : TradeNetwork.path(server, data, other, buyer);
            if (path != null) {
                sellers.add(other);
                paths.put(other.id(), path);
                has.put(other.id(), spare);
            }
        }
        sellers.sort(java.util.Comparator.comparingInt(other -> TradeNetwork.pathDistance(paths.get(other.id()))));
        final int[] spares = new int[sellers.size()];
        for (int i = 0; i < spares.length; i++) {
            spares[i] = has.get(sellers.get(i).id());
        }
        final int[] plan = plan(amount, spares);
        final Estimate estimate = estimate(server, data, buyer, item, amount);
        final boolean money = com.thee.the_e.market.Economy.enabled();
        return new Sourcing(plan[0], plan[1], sellers.isEmpty() ? "" : sellers.get(0).name(),
                sellers.isEmpty() ? 0 : paths.get(sellers.get(0).id()).size() - 2, money ? estimate.total() : 0L,
                buyer.treasury());
    }

    // {how much of `amount` the sellers cover, how many of them it takes}, drawing on each in turn.
    public static int[] plan(int amount, int[] spares) {
        int need = Math.max(0, amount);
        int used = 0;
        for (int spare : spares) {
            if (need <= 0) {
                break;
            }
            if (spare > 0) {
                need -= Math.min(need, spare);
                used++;
            }
        }
        return new int[] {Math.max(0, amount) - need, used};
    }

    // ---- filling orders (thee 1.51.1) ---------------------------------------------------
    //
    // THE FIRST RELEASE LEFT ORDERS TO THE ORDINARY TRADE SCAN, AND THEY SAT THERE. Reported from
    // play the same night: an order for 16 lead ore never moved. Three things stood in its way, all
    // right for a colony's own requests and wrong for an order a player placed on purpose:
    //   - the scan runs every five minutes;
    //   - a load under min_load (64) waits a game day first;
    //   - a seller only ships what its Station already holds for export, so ore sitting in a
    //     neighbour's Warehouse was invisible unless that neighbour had set a quota for it.
    // So orders get their own pass, every INTERVAL_TICKS, that ships any amount at once from the
    // nearest seller that has the goods at its Station, and otherwise asks the nearest seller whose
    // Warehouse holds them to fetch them up (a Station errand, the same mechanism ImperialSupply
    // uses). The goods still travel, eat and cost exactly as any shipment does.
    //
    // A seller's own colony comes first: nothing its citizens are asking for is fetched for an
    // order, and nothing above its Station's export amount plus errand is shipped.

    public static final long INTERVAL_TICKS = 600L;

    // Station errands for orders, rebuilt every pass; ImperialSupply applies them.
    private static Map<StationLedger, Map<Item, Integer>> errands = Map.of();

    // Why each buyer|item order is waiting, from the last pass, for the Imports tab.
    private static final Map<String, String[]> STATUS = new HashMap<>();

    public static Map<StationLedger, Map<Item, Integer>> errands() {
        return errands;
    }

    // {state, argument} for the Imports tab, or null when the last pass has not looked at it.
    @Nullable
    public static String[] status(UUID buyer, Item item) {
        return STATUS.get(key(buyer, item));
    }

    public static void tick(MinecraftServer server, SettlementData data, long gameTime) {
        final Map<StationLedger, Map<Item, Integer>> next = new HashMap<>();
        STATUS.clear();
        for (Settlement buyer : data.all()) {
            final StationLedger ledger = data.ledgerForSettlement(buyer.id());
            if (ledger == null || ledger.orders().isEmpty() || !data.hasStation(buyer)) {
                continue;
            }
            // What is still wanted, per item, across all this colony's orders.
            final Map<Item, Integer> wanted = new java.util.LinkedHashMap<>();
            for (StationOrder order : ledger.orders()) {
                wanted.merge(order.item(), order.remaining(), Integer::sum);
            }
            // Sellers nearest first by the path the goods would take.
            final List<Settlement> sellers = new ArrayList<>();
            final Map<UUID, List<Settlement>> paths = new HashMap<>();
            for (Settlement other : TradeNetwork.reachable(server, data, buyer)) {
                final List<Settlement> path = TradeNetwork.path(server, data, other, buyer);
                if (path != null && data.hasStation(other)) {
                    sellers.add(other);
                    paths.put(other.id(), path);
                }
            }
            sellers.sort(java.util.Comparator.comparingInt(other -> TradeNetwork.pathDistance(paths.get(other.id()))));

            for (Map.Entry<Item, Integer> entry : wanted.entrySet()) {
                fill(server, data, buyer, entry.getKey(), entry.getValue(), sellers, paths, next, gameTime);
            }
        }
        errands = next;
    }

    private static void fill(MinecraftServer server, SettlementData data, Settlement buyer, Item item, int remaining,
            List<Settlement> sellers, Map<UUID, List<Settlement>> paths,
            Map<StationLedger, Map<Item, Integer>> next, long gameTime) {
        final String key = key(buyer.id(), item);
        int need = remaining - data.inboundCargo(buyer.id(), item);
        if (need <= 0) {
            STATUS.put(key, new String[] {"coming", ""});
            return;
        }
        String lastRefusal = null;
        // 1. Anybody with it at their Station ships now, any amount.
        for (Settlement seller : sellers) {
            if (need <= 0) {
                break;
            }
            final StationLedger sLedger = data.ledgerForSettlement(seller.id());
            if (sLedger == null) {
                continue;
            }
            final int spare = Math.min(data.stock(seller).count(item), sLedger.exportTarget(item) + sLedger.fetching(item));
            if (spare <= 0) {
                continue;
            }
            final List<Settlement> path = paths.get(seller.id());
            // Sized by whoever walks the first leg: the seller, or the colony fetching from a
            // seller that is an outpost (#116).
            final Settlement hauler = CaravanService.hauler(data, seller, path.get(1));
            final int cap = Math.max(64, MarketData.config().caravans().maxLoadFor(
                    com.thee.the_e.colony.ColonyLevel.key(server, hauler), TradeNetwork.pathDistance(path)))
                    + CaravanService.mountCapacity(server, data, hauler);
            final int amount = Math.min(Math.min(spare, need), cap);
            // The owner's own order: never held to the puppet mayor's budget (#121, ruled Q5).
            final CaravanService.Dispatch result = com.thee.the_e.mayor.MayorBudget.ownerOrders(() -> path.size() <= 2
                    ? CaravanService.stageDirect(server, data, buyer, seller, buyer, item, amount, gameTime)
                    : TradeNetwork.stageRouted(server, data, path, item, amount, gameTime));
            if (result.ok()) {
                need -= result.shipped();
                com.thee.the_e.debug.DebugLog.log(server, com.thee.the_e.debug.DebugLog.Channel.CARAVAN,
                        () -> String.format(java.util.Locale.ROOT, "%s -> %s: %d x %s for an order",
                                seller.name(), buyer.name(), result.shipped(),
                                net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item)));
            } else {
                lastRefusal = result.result().name();
            }
        }
        if (need <= 0) {
            STATUS.put(key, new String[] {"coming", ""});
            return;
        }
        if (CaravanService.DispatchResult.BUYER_CANNOT_AFFORD.name().equals(lastRefusal)) {
            STATUS.put(key, new String[] {"cannot_afford", ""});
            return;
        }
        if (CaravanService.DispatchResult.OVER_PRICE_CAP.name().equals(lastRefusal)) {
            STATUS.put(key, new String[] {"over_cap", ""});
            return;
        }
        // 2. Nobody has it at their Station: the nearest Warehouse that holds it fetches it up.
        for (Settlement seller : sellers) {
            final StationLedger sLedger = data.ledgerForSettlement(seller.id());
            if (sLedger == null || wantedAtHome(server, seller, item)) {
                continue;
            }
            final int inWarehouse = ColonyIntegration.warehouseCount(
                    new ColonyIntegration.ColonyRef(sLedger.colonyId(), sLedger.dimension()), item);
            if (inWarehouse <= 0) {
                continue;
            }
            next.computeIfAbsent(sLedger, l -> new HashMap<>()).merge(item, Math.min(need, inWarehouse), Integer::sum);
            STATUS.put(key, new String[] {"fetching", seller.name()});
            return;
        }
        STATUS.put(key, new String[] {"nobody", ""});
    }

    private static boolean wantedAtHome(MinecraftServer server, Settlement seller, Item item) {
        for (ColonyIntegration.Want want : ColonyDemand.colonyWants(server, seller)) {
            if (want.wants(item)) {
                return true;
            }
        }
        return false;
    }

    private static String key(UUID buyer, Item item) {
        return buyer + "|" + net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item);
    }

    // Does `buyer` have a player order open for `item`? Orders skip the small-load wait.
    public static boolean hasOrder(SettlementData data, Settlement buyer, Item item) {
        final StationLedger ledger = data.ledgerForSettlement(buyer.id());
        if (ledger == null) {
            return false;
        }
        for (StationOrder order : ledger.orders()) {
            if (order.item() == item) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    static StationOrder find(StationLedger ledger, UUID id) {
        for (StationOrder order : ledger.orders()) {
            if (order.id().equals(id)) {
                return order;
            }
        }
        return null;
    }
}
