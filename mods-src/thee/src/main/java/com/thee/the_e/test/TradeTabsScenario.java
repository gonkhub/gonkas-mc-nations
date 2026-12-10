package com.thee.the_e.test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.thee.the_e.caravan.CaravanJob;
import com.thee.the_e.caravan.CaravanService;
import com.thee.the_e.caravan.OrderBook;
import com.thee.the_e.caravan.RoadRoute;
import com.thee.the_e.caravan.Shipment;
import com.thee.the_e.caravan.TradeNetwork;
import com.thee.the_e.caravan.TradeNetworkData;
import com.thee.the_e.caravan.TradeReport;
import com.thee.the_e.colony.ColonyDemand;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.market.Economy;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.stock.StationOrder;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

// THE STATION'S TRADE TABS, server side (thee 1.51.0, gonkhub/gonkas-mc-nations#33).
//
// Everything a tab shows comes from TradeReport, and everything an order does goes through the
// ledger, OrderBook and colony demand, none of which need Minecolonies or a client. Checked here on
// the same A - B - C road chain TradeNetworkScenario uses:
//   - Network: C sees A through B, by road, and what A sells
//   - Exports: an automatic export, and Never taking it off sale
//   - Imports: an order becomes colony demand, the estimate names the seller, delivery counts it
//     down, cancelling removes it
//   - the price cap holds back a shipment only an order wants, and never one a colony request wants
//   - Shipments: a routed sale shows for buyer and seller, with the leg it is on
final class TradeTabsScenario {

    private static final int A_COLONY = -960_001;
    private static final int B_COLONY = -960_002;
    private static final int C_COLONY = -960_003;

    private TradeTabsScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        final SettlementData data = SettlementData.get(server);
        final TestFixtures.Fixture aFix = TestFixtures.settlement(server, null, "TabA", 0, null, 0);
        final TestFixtures.Fixture bFix = TestFixtures.settlement(server, null, "TabB", 20, null, 0);
        final TestFixtures.Fixture cFix = TestFixtures.settlement(server, null, "TabC", 40, null, 0);
        if (aFix == null || bFix == null || cFix == null) {
            report.skip("settlement fixtures unavailable");
            return;
        }
        final Settlement a = aFix.settlement();
        final Settlement b = bFix.settlement();
        final Settlement c = cFix.settlement();
        final StationLedger la = station(data, a, A_COLONY);
        final StationLedger lb = station(data, b, B_COLONY);
        final StationLedger lc = station(data, c, C_COLONY);
        RoadRoute.harnessRoad(a, b);
        RoadRoute.harnessRoad(b, c);
        TradeNetwork.invalidate();
        try {
            check(server, data, report, a, b, c, la, lc);
        } finally {
            RoadRoute.clearHarnessRoads();
            TradeNetwork.invalidate();
            ColonyDemand.clearTestWants();
            final java.util.Set<UUID> ours = java.util.Set.of(a.id(), b.id(), c.id());
            for (CaravanJob job : List.copyOf(data.stagingJobs())) {
                if (ours.contains(job.originId())) {
                    data.removeStagingJob(job);
                }
            }
            for (Shipment shipment : List.copyOf(TradeNetworkData.get(server).shipments())) {
                if (ours.contains(shipment.buyerId())) {
                    TradeNetwork.lost(server, shipment.id(), shipment.remaining(), "test cleanup");
                }
            }
            empty(data, a, la);
            empty(data, b, lb);
            empty(data, c, lc);
        }
    }

    private static void check(MinecraftServer server, SettlementData data, TheeTest.Report report,
            Settlement a, Settlement b, Settlement c, StationLedger la, StationLedger lc) {
        final long now = server.overworld().getGameTime();
        report.check("money is on for this scenario", Economy.enabled(), "");
        for (Settlement s : List.of(a, b, c)) {
            s.addTreasury(-s.treasury());
            s.addTreasury(100_000L);
        }
        final Item granite = Items.GRANITE;

        // ---- Exports ----
        la.setAutoExport(Map.of(granite, 300));
        data.stock(a).deposit(granite, 300);
        List<TradeReport.ExportRow> exports = TradeReport.exports(data, la);
        report.check("A's automatic granite export is listed",
                exports.size() == 1 && exports.get(0).auto() == 300 && !exports.get(0).never(), "rows=" + exports);
        report.equal("and is for sale", 300, la.exportTarget(granite));
        la.setNeverExport(granite, true);
        exports = TradeReport.exports(data, la);
        report.check("Never marks the row", exports.size() == 1 && exports.get(0).never(), "rows=" + exports);
        report.equal("and takes it off sale", 0, la.exportTarget(granite));
        la.setQuota(granite, 100);
        report.equal("a quota the player sets still sells", 100, la.exportTarget(granite));
        la.setQuota(granite, 0);
        la.setNeverExport(granite, false);

        // ---- luxury goods (#104) ----
        report.check("no luxuries is plain contentment", com.thee.the_e.stock.Luxuries.factor(0) == 1.0D, "");
        report.check("every kind in stock adds the same",
                Math.abs(com.thee.the_e.stock.Luxuries.factor(4) - 1.5D) < 1.0E-9, "");
        report.check("and kinds past the full set add nothing more",
                com.thee.the_e.stock.Luxuries.factor(40) == com.thee.the_e.stock.Luxuries.MAX_FACTOR, "");
        report.equal("a small colony uses one of each a day", 1, com.thee.the_e.stock.Luxuries.dailyUse(3));
        report.equal("sixty citizens use three", 3, com.thee.the_e.stock.Luxuries.dailyUse(60));
        final List<Item> luxuries = com.thee.the_e.stock.Luxuries.all();
        if (!luxuries.isEmpty()) {
            final Item pearl = luxuries.get(0);
            report.check("a luxury has the luxury price",
                    com.thee.the_e.market.MarketData.baseFor(pearl) == com.thee.the_e.stock.Luxuries.BASE_PRICE,
                    "base=" + com.thee.the_e.market.MarketData.baseFor(pearl));
            report.check("a colony with a station wants every kind",
                    com.thee.the_e.stock.Luxuries.wants(la).size() == luxuries.size(), "");
            data.stock(a).deposit(pearl, 20);
            report.equal("a colony keeps eight and sells the rest", 12, la.exportTarget(pearl));
            report.equal("and none of it goes to the Warehouse", 20, la.keep(pearl));
            report.equal("one kind in stock", 1, com.thee.the_e.stock.Luxuries.kinds(la));
            report.check("the kind it has enough of is no longer wanted",
                    com.thee.the_e.stock.Luxuries.wants(la).size() == luxuries.size() - 1, "");
            report.equal("a day uses up one from a small colony", 1,
                    com.thee.the_e.stock.Luxuries.consume(la, 4));
            data.stock(a).withdraw(pearl, 19);
            report.equal("and the shelf is clear again", 0, la.count(pearl));
        }

        // ---- Network ----
        final List<TradeReport.NetworkRow> network = TradeReport.network(server, data, c);
        TradeReport.NetworkRow toA = null;
        for (TradeReport.NetworkRow row : network) {
            if (row.name().equals(a.name())) {
                toA = row;
            }
        }
        report.check("C's network lists A", toA != null, "rows=" + network);
        if (toA != null) {
            report.equal("one stop away", 1, toA.stops());
            report.equal("through B", b.name(), toA.via());
            report.equal("by road", "road", toA.mode());
            report.check("selling granite", toA.sells().contains(granite), "sells=" + toA.sells());
        }

        // ---- Imports: an order ----
        lc.addOrder(StationOrder.create(granite, 200, 0L, now));
        report.check("the order is colony demand", ColonyDemand.wants(server, c).stream()
                .anyMatch(w -> w.wants(granite) && w.count() == 200), "");
        report.check("but not one of the colony's own requests",
                ColonyDemand.colonyWants(server, c).stream().noneMatch(w -> w.wants(granite)), "");
        final OrderBook.Estimate estimate = OrderBook.estimate(server, data, c, granite, 200);
        report.check("the estimate names A as the seller", estimate.available() && estimate.seller().equals(a.name()),
                "estimate=" + estimate);
        report.equal("one stop away", 1, estimate.stops());

        // ---- the map's quote (#88): how much is on offer, from how many colonies ----------
        final int[] one = OrderBook.plan(200, new int[] {500, 300});
        report.check("the nearest seller covers an order it has enough for", one[0] == 200 && one[1] == 1,
                java.util.Arrays.toString(one));
        final int[] two = OrderBook.plan(700, new int[] {500, 300});
        report.check("a bigger order draws on the next colony too", two[0] == 700 && two[1] == 2,
                java.util.Arrays.toString(two));
        final int[] shortfall = OrderBook.plan(1000, new int[] {500, 0, 300});
        report.check("what nobody has is left to ship later", shortfall[0] == 800 && shortfall[1] == 2,
                java.util.Arrays.toString(shortfall));
        final OrderBook.Sourcing sourcing = OrderBook.sourcing(server, data, c, granite, 200);
        report.check("the map quote names A as the nearest seller",
                sourcing.sellers() >= 1 && sourcing.nearest().equals(a.name()) && sourcing.stops() == 1,
                "sourcing=" + sourcing);
        report.check("and never promises more than was asked for", sourcing.covered() <= 200, "sourcing=" + sourcing);
        report.check("and prices it", estimate.total() > estimate.goods() && estimate.goods() > 0,
                "estimate=" + estimate);

        // ---- the price cap ----
        lc.cancelOrder(lc.orders().get(0).id());
        lc.addOrder(StationOrder.create(granite, 200, 1L, now));
        report.check("a 1-spur cap blocks a sale only the order wants",
                !OrderBook.priceAllowed(server, data, c, granite, 10.0D), "");
        ColonyDemand.setTestWants(c.id(), List.of(
                new ColonyIntegration.Want(granite, stack -> stack.is(granite), 50)));
        report.check("but not once a Builder asks for it too",
                OrderBook.priceAllowed(server, data, c, granite, 10.0D), "");
        ColonyDemand.clearTestWants();
        lc.cancelOrder(lc.orders().get(0).id());
        report.check("cancelling removes the order", lc.orders().isEmpty(), "orders=" + lc.orders());

        // ---- delivery counts an order down ----
        lc.addOrder(StationOrder.create(granite, 200, 0L, now));
        lc.delivered(granite, 150);
        report.equal("150 delivered leaves 50 to go", 50, lc.orders().get(0).remaining());
        lc.delivered(granite, 80);
        report.check("and the order closes when filled", lc.orders().isEmpty(), "orders=" + lc.orders());

        // ---- Shipments ----
        final List<Settlement> path = TradeNetwork.path(server, data, a, c);
        final CaravanService.Dispatch sale = path == null ? null
                : TradeNetwork.stageRouted(server, data, path, granite, 128, now);
        report.check("a routed sale goes out", sale != null && sale.ok(), "result=" + (sale == null ? "no path" : sale.result()));
        final List<TradeReport.ShipmentRow> atC = TradeReport.shipments(server, data, c);
        final List<TradeReport.ShipmentRow> atA = TradeReport.shipments(server, data, a);
        report.check("C sees it coming from A, packing at A for B",
                atC.size() == 1 && !atC.get(0).outbound() && atC.get(0).other().equals(a.name())
                        && atC.get(0).state().equals("packing") && atC.get(0).via().contains(b.name()),
                "rows=" + atC);
        report.check("A sees it leaving for C", atA.size() == 1 && atA.get(0).outbound()
                && atA.get(0).other().equals(c.name()) && atA.get(0).count() == 128, "rows=" + atA);
        report.check("B, only carrying it, sees nothing of the sale",
                TradeReport.shipments(server, data, b).isEmpty(), "rows=" + TradeReport.shipments(server, data, b));

        // ---- the order pass (thee 1.51.1): a small order ships at once ----
        final int inboundBefore = data.inboundCargo(c.id(), granite);
        lc.addOrder(StationOrder.create(granite, inboundBefore + 16, 0L, now));
        OrderBook.tick(server, data, now);
        report.equal("an order for 16 more granite ships them at once, no day's wait", inboundBefore + 16,
                data.inboundCargo(c.id(), granite));
        final List<TradeReport.OrderRow> rows = TradeReport.orders(data, c, lc);
        report.check("and the Imports tab says it is on its way",
                rows.size() == 1 && rows.get(0).state().equals("coming"), "rows=" + rows);
        lc.addOrder(StationOrder.create(Items.NETHER_STAR, 1, 0L, now));
        OrderBook.tick(server, data, now);
        final String[] star = OrderBook.status(c.id(), Items.NETHER_STAR);
        report.check("an order nobody can fill says so", star != null && star[0].equals("nobody"),
                "status=" + (star == null ? "none" : star[0]));
    }

    private static StationLedger station(SettlementData data, Settlement settlement, int colony) {
        final StationLedger ledger = data.ledgerForColonyOrCreate(colony, settlement.dimension());
        ledger.addStation(settlement.center());
        ledger.bindSettlement(settlement.id());
        return ledger;
    }

    private static void empty(SettlementData data, Settlement settlement, StationLedger ledger) {
        for (var entry : Map.copyOf(ledger.goods()).entrySet()) {
            data.stock(settlement).withdraw(entry.getKey(), entry.getValue());
        }
        List.copyOf(ledger.quotas().keySet()).forEach(item -> ledger.setQuota(item, 0));
        List.copyOf(ledger.neverExports()).forEach(item -> ledger.setNeverExport(item, false));
        List.copyOf(ledger.orders()).forEach(order -> ledger.cancelOrder(order.id()));
        ledger.setFetching(Map.of());
        ledger.setAutoExport(Map.of());
        List.copyOf(ledger.stations()).forEach(ledger::removeStation);
        ledger.bindSettlement(null);
    }
}
