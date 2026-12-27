package com.thee.the_e.test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.thee.the_e.caravan.CaravanJob;
import com.thee.the_e.caravan.CaravanService;
import com.thee.the_e.caravan.RoadRoute;
import com.thee.the_e.caravan.Shipment;
import com.thee.the_e.caravan.TradeNetwork;
import com.thee.the_e.caravan.TradeNetworkData;
import com.thee.the_e.colony.ColonyDemand;
import com.thee.the_e.market.Economy;
import com.thee.the_e.market.EconomyBook;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

// THE TRADE NETWORK (thee 1.50.0, gonkhub/gonkas-mc-nations#32), with money on.
//
// Four colonies: A - B - C joined by roads in a chain, D on its own. A sells to C, which it has no
// road to, so the goods must go through B. Checked here, with no Minecolonies needed (the roads
// are harness roads and the stations bare ledgers, as FreeTradeScenario does it):
//   - the path is A, B, C, and D is unreachable
//   - the founding grant is paid once per player (1.64.0, #108): not to a colony with no owner,
//     not to a second colony of an owner who has had it, and again only by an operator
//   - the buyer pays goods + freight + B's transit fee up front, and none of it is the seller's yet
//   - the goods count as coming for C and NOT for B, which they only pass through
//   - reaching B pays B its fee once and starts a B -> C leg
//   - reaching C shelves the goods and pays A, less the market fee, plus the mint
//   - the mint stops at the daily cap
//   - goods lost on a leg are refunded to the buyer
//   - goods held at a colony too long go back to the seller, buyer refunded
final class TradeNetworkScenario {

    private static final int A_COLONY = -950_001;
    private static final int B_COLONY = -950_002;
    private static final int C_COLONY = -950_003;
    private static final int D_COLONY = -950_004;

    private TradeNetworkScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        final SettlementData data = SettlementData.get(server);
        final TestFixtures.Fixture aFix = TestFixtures.settlement(server, null, "NetA", 0, null, 0);
        final TestFixtures.Fixture bFix = TestFixtures.settlement(server, null, "NetB", 20, null, 0);
        final TestFixtures.Fixture cFix = TestFixtures.settlement(server, null, "NetC", 40, null, 0);
        final TestFixtures.Fixture dFix = TestFixtures.settlement(server, null, "NetD", 80, null, 0);
        if (aFix == null || bFix == null || cFix == null || dFix == null) {
            report.skip("settlement fixtures unavailable");
            return;
        }
        final Settlement a = aFix.settlement();
        final Settlement b = bFix.settlement();
        final Settlement c = cFix.settlement();
        final Settlement d = dFix.settlement();
        final StationLedger la = station(data, a, A_COLONY);
        final StationLedger lb = station(data, b, B_COLONY);
        final StationLedger lc = station(data, c, C_COLONY);
        final StationLedger ld = station(data, d, D_COLONY);
        RoadRoute.harnessRoad(a, b);
        RoadRoute.harnessRoad(b, c);
        TradeNetwork.invalidate();
        try {
            check(server, data, report, a, b, c, d, la);
        } finally {
            RoadRoute.clearHarnessRoads();
            TradeNetwork.invalidate();
            ColonyDemand.clearTestWants();
            final java.util.Set<UUID> ours = java.util.Set.of(a.id(), b.id(), c.id(), d.id());
            for (CaravanJob job : List.copyOf(data.stagingJobs())) {
                if (ours.contains(job.originId())) {
                    data.removeStagingJob(job);
                }
            }
            final TradeNetworkData network = TradeNetworkData.get(server);
            for (Shipment shipment : List.copyOf(network.shipments())) {
                if (ours.contains(shipment.buyerId())) {
                    TradeNetwork.lost(server, shipment.id(), shipment.remaining(), "test cleanup");
                }
            }
            empty(data, a, la);
            empty(data, b, lb);
            empty(data, c, lc);
            empty(data, d, ld);
        }
    }

    private static void check(MinecraftServer server, SettlementData data, TheeTest.Report report,
            Settlement a, Settlement b, Settlement c, Settlement d, StationLedger la) {
        final long now = server.overworld().getGameTime();
        report.check("money is on for this scenario", Economy.enabled(), "enabled=" + Economy.enabled());

        // ---- the path ----
        final List<Settlement> path = TradeNetwork.path(server, data, a, c);
        report.check("A reaches C through B", path != null && path.size() == 3 && path.get(1) == b,
                "path=" + names(path));
        report.check("D, with no road, is unreachable", TradeNetwork.path(server, data, a, d) == null, "");
        report.check("A's reach is B and C", TradeNetwork.reachable(server, data, a).size() == 2,
                "reach=" + names(TradeNetwork.reachable(server, data, a)));

        // ---- the founding grant ----
        for (Settlement s : List.of(a, b, c, d)) {
            s.addTreasury(-s.treasury());
        }
        // From here on, what everybody holds between them may change only by what EconomyBook says
        // was made or destroyed (#145). Checked at every step a sale goes through.
        final long held0 = EconomyBook.current(server).look(server).total();
        final java.util.function.Consumer<String> balanced = step -> {
            final EconomyBook book = EconomyBook.current(server);
            report.equal("the books balance " + step, held0 + book.total(1, System.currentTimeMillis()).net(),
                    book.look(server).total());
        };
        // Fresh owners every run: a player who has had the grant is remembered for good, so a
        // fixed stand-in would be paid on the first run in a world and never again.
        final long grant = MarketData.config().economy().foundingGrant();
        final UUID cOwner = UUID.randomUUID();
        a.setOwner(UUID.randomUUID());
        b.setOwner(UUID.randomUUID());
        c.setOwner(cOwner);
        d.setOwner(null);
        Economy.grantFounders(server, data);
        report.equal("C is granted its founding money", grant, c.treasury());
        report.equal("D, with no owner, waits", 0L, d.treasury());
        Economy.grantFounders(server, data);
        report.equal("and only once", grant, c.treasury());
        d.setOwner(cOwner);
        Economy.grantFounders(server, data);
        report.equal("a second colony of C's owner gets nothing", 0L, d.treasury());
        report.equal("an operator can pay it all the same", grant, Economy.regrant(server, data, d));
        report.equal("which is the whole grant, once", grant, d.treasury());
        Economy.grantFounders(server, data);
        report.equal("and the next pass adds nothing", grant, d.treasury());
        balanced.accept("after the grants");

        // ---- a routed sale ----
        final Item bricks = Items.STONE_BRICKS;
        la.setQuota(bricks, 200);
        data.stock(a).deposit(bricks, 200);
        final long aBefore = a.treasury();
        final long bBefore = b.treasury();
        final long cBefore = c.treasury();
        final CaravanService.Dispatch sale = TradeNetwork.stageRouted(server, data, path, bricks, 150, now);
        report.check("the sale is accepted", sale.ok(), "result=" + sale.result());
        if (!sale.ok() || path == null) {
            return;
        }
        final TradeNetworkData network = TradeNetworkData.get(server);
        Shipment shipment = null;
        for (Shipment s : network.shipments()) {
            if (s.buyerId().equals(c.id()) && s.item() == bricks) {
                shipment = s;
            }
        }
        report.check("a shipment is recorded", shipment != null, "");
        if (shipment == null) {
            return;
        }
        balanced.accept("with the sale on its way");
        final UUID id = shipment.id();
        final long goods = shipment.payment();
        final long freight = shipment.freight();
        final long fee = shipment.feeEach();
        report.equal("C pays goods + freight + one transit fee", cBefore - (goods + freight + fee), c.treasury());
        report.equal("A has not been paid yet", aBefore, a.treasury());
        report.equal("150 bricks are coming to C", 150, data.inboundCargo(c.id(), bricks));
        report.equal("and none to B, which only carries them", 0, data.inboundCargo(b.id(), bricks));
        report.check("the first leg stages at A for B", leg(data, a, b, id) != null, "jobs=" + data.stagingJobs().size());

        // ---- through B ----
        data.removeStagingJob(leg(data, a, b, id));
        final int atB = TradeNetwork.arrived(server, data, id, b, bricks, 150, now);
        report.equal("B takes all 150 into its care", 150, atB);
        report.equal("B earns the transit fee", bBefore + fee, b.treasury());
        report.check("and sends a leg on to C", leg(data, b, c, id) != null, "");
        TradeNetwork.arrived(server, data, id, b, bricks, 0, now);
        report.equal("B is paid its fee once", bBefore + fee, b.treasury());
        balanced.accept("once B has its fee");
        report.equal("B's own shelf gets none of the bricks", 0, data.stock(b).count(bricks));

        // ---- delivered ----
        data.removeStagingJob(leg(data, b, c, id));
        final int atC = TradeNetwork.arrived(server, data, id, c, bricks, 150, now);
        report.equal("C shelves all 150", 150, atC);
        report.equal("C's station holds them", 150, data.stock(c).count(bricks));
        final long marketFee = Math.round(goods * MarketData.config().economy().marketFee());
        final long paid = a.treasury() - aBefore;
        report.check("A is paid goods less the market fee, plus freight, plus a mint",
                paid >= goods - marketFee + freight && paid > goods - marketFee,
                "paid=" + paid + " goods=" + goods + " fee=" + marketFee + " freight=" + freight);
        balanced.accept("once A is paid");
        final EconomyBook.Day today = EconomyBook.current(server).total(1, System.currentTimeMillis());
        report.equal("one delivery is on the books", 1L, today.times(EconomyBook.Flow.TRADE));
        report.equal("for the price of the goods", goods, today.spurs(EconomyBook.Flow.TRADE));
        report.equal("with its market fee", marketFee, today.spurs(EconomyBook.Flow.FEE));
        report.equal("and B's transit fee", fee, today.spurs(EconomyBook.Flow.TRANSIT));
        report.equal("grants made in the ordinary way are grants",
                grant * today.times(EconomyBook.Flow.GRANT), today.spurs(EconomyBook.Flow.GRANT));
        report.equal("and the operator's is an operator's", grant, today.spurs(EconomyBook.Flow.OPERATOR));
        report.check("the sale is closed", network.shipments().stream().noneMatch(s -> s.id().equals(id)), "");

        // ---- the mint cap ----
        final long cap = MarketData.config().economy().mintDailyCap();
        final UUID seller = UUID.randomUUID();
        report.equal("the mint pays up to the cap", cap, network.mint(seller, cap * 3, cap, now));
        report.equal("and nothing more that day", 0L, network.mint(seller, 100L, cap, now));
        report.equal("a new day starts fresh", 100L, network.mint(seller, 100L, cap, now + 24_000L));

        // ---- lost on a leg ----
        data.stock(a).deposit(bricks, 64);
        final long cBeforeLost = c.treasury();
        final CaravanService.Dispatch second = TradeNetwork.stageRouted(server, data, path, bricks, 64, now);
        final Shipment lostOne = latest(network, c, bricks);
        report.check("a second sale goes out", second.ok() && lostOne != null, "result=" + second.result());
        if (lostOne != null) {
            data.removeStagingJob(leg(data, a, b, lostOne.id()));
            TradeNetwork.lost(server, lostOne.id(), 64, "test");
            report.equal("goods lost on the road are refunded to C in full", cBeforeLost, c.treasury());
            balanced.accept("after goods are lost");
        }

        // ---- held too long ----
        data.stock(a).deposit(bricks, 64);
        final int aStock = data.stock(a).count(bricks);
        final long cBeforeHeld = c.treasury();
        TradeNetwork.stageRouted(server, data, path, bricks, 64, now);
        final Shipment held = latest(network, c, bricks);
        if (held != null) {
            data.removeStagingJob(leg(data, a, b, held.id()));
            TradeNetwork.legStalled(server, held.id(), b.id(), 64, "test");
            RoadRoute.clearHarnessRoads();
            TradeNetwork.invalidate();
            final long later = now + Math.round(MarketData.config().caravans().routeHoldDays() * 24_000L) + 1L;
            TradeNetwork.tick(server, data, later);
            report.equal("goods with no way on go back to A", aStock, data.stock(a).count(bricks));
            report.check("and C gets everything back, the unearned fee included", c.treasury() == cBeforeHeld,
                    "before=" + cBeforeHeld + " after=" + c.treasury());
            balanced.accept("after goods go back");
        } else {
            report.check("a third sale goes out", false, "");
        }
    }

    private static CaravanJob leg(SettlementData data, Settlement from, Settlement to, UUID shipment) {
        for (CaravanJob job : data.stagingJobs()) {
            if (job.originId().equals(from.id()) && job.destinationId().equals(to.id())
                    && job.shipmentId().map(shipment::equals).orElse(false)) {
                return job;
            }
        }
        return null;
    }

    private static Shipment latest(TradeNetworkData network, Settlement buyer, Item item) {
        Shipment found = null;
        for (Shipment s : network.shipments()) {
            if (s.buyerId().equals(buyer.id()) && s.item() == item) {
                found = s;
            }
        }
        return found;
    }

    private static String names(List<Settlement> path) {
        if (path == null) {
            return "none";
        }
        final StringBuilder out = new StringBuilder();
        for (Settlement s : path) {
            out.append(out.length() == 0 ? "" : " > ").append(s.name());
        }
        return out.toString();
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
        ledger.setFetching(Map.of());
        ledger.setAutoExport(Map.of());
        List.copyOf(ledger.stations()).forEach(ledger::removeStation);
        ledger.bindSettlement(null);
    }
}
