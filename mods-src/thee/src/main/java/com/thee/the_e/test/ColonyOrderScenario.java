package com.thee.the_e.test;

import com.thee.the_e.caravan.CaravanJob;
import com.thee.the_e.caravan.CaravanService;
import com.thee.the_e.market.PricingEngine;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

// COLONY A ORDERS STONE BRICKS FROM COLONY B (thee 1.44.0).
//
// The half of an inter-colony order that does not need a live Minecolonies colony, which is
// most of the money path. What this cannot reach headless is the demand itself -- a colony's
// open requests come from its request manager -- and the road between the two, which is a
// Minecolonies colony connection. Both are covered in the pack, in game.
//
// Each check pins one of the four defects 1.44.0 fixes:
//   - goods with no export quota are not for sale, and the quota is ALL for sale (the old
//     `held - adequate x 1.5` rule held stock back and grew with every export);
//   - a buyer must cover goods PLUS freight before anything moves (the freight used to go
//     unchecked, and an unfunded share of it was minted to the seller on arrival);
//   - a sold load is withdrawn, charged, and counted as inbound to the buyer at once, which
//     is what keeps the next scan from ordering it twice.
//
// The station ledgers are made by hand with negative colony ids no Minecolonies colony can
// have, because a fixture colony needs a player to own it and this runs from the console.
final class ColonyOrderScenario {

    private static final int SELLER_COLONY = -910_001;
    private static final int BUYER_COLONY = -910_002;

    private ColonyOrderScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        final SettlementData data = SettlementData.get(server);
        final TestFixtures.Fixture sellerFix = TestFixtures.settlement(server, null, "OrderSeller", 0, null, 0);
        final TestFixtures.Fixture buyerFix = TestFixtures.settlement(server, null, "OrderBuyer", 40, null, 0);
        if (sellerFix == null || buyerFix == null) {
            report.check("fixtures were created", false, "settlement fixtures unavailable");
            return;
        }
        final Settlement seller = sellerFix.settlement();
        final Settlement buyer = buyerFix.settlement();
        final StationLedger sellerLedger = station(data, seller, SELLER_COLONY);
        final StationLedger buyerLedger = station(data, buyer, BUYER_COLONY);
        final Item bricks = Items.STONE_BRICKS;

        // A road between the two (#7: no road, no caravan). Minecolonies is not here to build one.
        com.thee.the_e.caravan.RoadRoute.harnessRoad(seller, buyer);
        try {
            check(server, data, report, seller, buyer, sellerLedger, bricks);
        } finally {
            com.thee.the_e.caravan.RoadRoute.clearHarnessRoads();
            // Unwind what TestFixtures.cleanUp does not know about: the hand-made ledgers and
            // anything staged between the two fixtures.
            for (CaravanJob job : java.util.List.copyOf(data.stagingJobs())) {
                if (job.originId().equals(seller.id()) || job.trueDestinationId().equals(buyer.id())) {
                    data.removeStagingJob(job);
                }
            }
            empty(data, seller, sellerLedger);
            empty(data, buyer, buyerLedger);
        }
    }

    // Goods, quotas and frontages out, binding cleared. The ledger record itself stays --
    // SettlementData has no way to delete one -- but an empty, unbound ledger with no station
    // is invisible to every scan, and the next run reuses it by colony id.
    private static void empty(SettlementData data, Settlement settlement, StationLedger ledger) {
        for (var entry : java.util.Map.copyOf(ledger.goods()).entrySet()) {
            data.stock(settlement).withdraw(entry.getKey(), entry.getValue());
        }
        java.util.List.copyOf(ledger.quotas().keySet()).forEach(item -> ledger.setQuota(item, 0));
        java.util.List.copyOf(ledger.stations()).forEach(ledger::removeStation);
        ledger.bindSettlement(null);
    }

    private static StationLedger station(SettlementData data, Settlement settlement, int colony) {
        final StationLedger ledger = data.ledgerForColonyOrCreate(colony, settlement.dimension());
        ledger.addStation(settlement.center());
        ledger.bindSettlement(settlement.id());
        return ledger;
    }

    private static void check(MinecraftServer server, SettlementData data, TheeTest.Report report,
            Settlement seller, Settlement buyer, StationLedger sellerLedger, Item bricks) {
        report.check("both fixtures have a station", data.hasStation(seller) && data.hasStation(buyer),
                "seller=" + data.hasStation(seller) + " buyer=" + data.hasStation(buyer));

        final int stocked = data.stock(seller).deposit(bricks, 80);
        report.check("the seller's station takes 80 stone bricks", stocked == 80, "accepted " + stocked);

        // ---- what is for sale ----------------------------------------------------------
        final int unquoted = CaravanService.doorstepSurplus(server, seller, bricks).amount();
        report.check("stone bricks with no export quota are not for sale", unquoted == 0,
                "spare=" + unquoted + " (they are on their way to the seller's own Warehouse)");
        sellerLedger.setQuota(bricks, 64);
        final int quoted = CaravanService.doorstepSurplus(server, seller, bricks).amount();
        report.check("with a quota of 64, exactly 64 are for sale", quoted == 64,
                "spare=" + quoted + " (the 16 above quota are not; the old rule offered 78)");

        // ---- who can pay ---------------------------------------------------------------
        final PricingEngine.Quote goods = PricingEngine.quote(server, buyer, bricks, 64,
                PricingEngine.Direction.SELL_TO_SETTLEMENT);
        if (goods == null || goods.isEmpty()) {
            report.check("stone bricks have a price", false, "no quote, so there is nothing to pay");
            return;
        }
        final long goodsOnly = Math.round(goods.total());
        final long gameTime = server.overworld().getGameTime();

        buyer.addTreasury(-buyer.treasury());
        final CaravanService.Dispatch broke = CaravanService.stageDirect(server, data, seller, seller, buyer,
                bricks, 64, gameTime);
        report.check("a buyer with no money is refused",
                broke.result() == CaravanService.DispatchResult.BUYER_CANNOT_AFFORD, "result=" + broke.result());
        final long due = broke.payment();
        report.check("the refusal quotes goods plus freight", due > goodsOnly,
                "due=" + due + " goods=" + goodsOnly);

        buyer.addTreasury(goodsOnly);
        final CaravanService.Dispatch shortFreight = CaravanService.stageDirect(server, data, seller, seller,
                buyer, bricks, 64, gameTime);
        report.check("a buyer who can pay for the goods but not the freight is refused",
                shortFreight.result() == CaravanService.DispatchResult.BUYER_CANNOT_AFFORD,
                "result=" + shortFreight.result() + " with " + goodsOnly + " of " + due);
        report.check("and nothing left the seller", data.stock(seller).count(bricks) == 80,
                "held=" + data.stock(seller).count(bricks));

        buyer.addTreasury(due - buyer.treasury());
        final CaravanService.Dispatch sold = CaravanService.stageDirect(server, data, seller, seller, buyer,
                bricks, 64, gameTime);
        report.check("a buyer who can cover goods and freight is sold the load", sold.ok(),
                "result=" + sold.result());
        if (!sold.ok()) {
            return;
        }
        report.check("all 64 were shipped", sold.shipped() == 64, "shipped=" + sold.shipped());
        report.check("the buyer paid exactly what it was quoted", buyer.treasury() == 0L,
                "left=" + buyer.treasury());
        report.check("the seller's station is down to 16", data.stock(seller).count(bricks) == 16,
                "held=" + data.stock(seller).count(bricks));
        report.check("the load counts as inbound, so it is not ordered twice",
                data.inboundCargo(buyer.id(), bricks) == 64, "inbound=" + data.inboundCargo(buyer.id(), bricks));
        final boolean staged = data.stagingJobs().stream().anyMatch(job ->
                job.originId().equals(seller.id()) && job.trueDestinationId().equals(buyer.id()))
                || com.thee.the_e.freight.FreightData.get(server).inbound(buyer.id(), bricks) == 64;
        report.check("a caravan (or a rail consignment) is waiting to leave", staged,
                "staging jobs=" + data.stagingJobs().size());
    }
}
