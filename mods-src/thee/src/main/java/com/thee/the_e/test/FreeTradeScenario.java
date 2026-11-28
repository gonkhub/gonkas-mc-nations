package com.thee.the_e.test;

import java.util.List;
import java.util.Map;

import com.thee.the_e.caravan.Caravan;
import com.thee.the_e.caravan.CaravanJob;
import com.thee.the_e.caravan.CaravanService;
import com.thee.the_e.caravan.ImperialSupply;
import com.thee.the_e.caravan.RoadRoute;
import com.thee.the_e.colony.ColonyDemand;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.market.Economy;
import com.thee.the_e.market.MarketTransaction;
import com.thee.the_e.nation.NationService;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

// MONEY SHELVED (thee 1.47.0, #11): two colonies with NO money and NO nation can trade.
//
// The user's acceptance test for #11, run with the economy forced OFF whatever the shipped
// config says (Economy.withEconomy), so it keeps meaning the same thing if an operator turns
// money back on. Every other scenario runs with it forced ON (TestScenarios.registerAll), which
// is what keeps the shelved paths covered while they are switched off.
//
// Three colonies on one road network: A and B are linked directly, C only through B. None is in
// a nation, and every treasury is zero. A fourth, D, has no road at all.
//
// Headless, so no Minecolonies: colony requests are stood in for with ColonyDemand.setTestWants
// and roads with RoadRoute.harnessRoad, exactly as ImperialSupplyScenario does.
final class FreeTradeScenario {

    private static final int A_COLONY = -930_001;
    private static final int B_COLONY = -930_002;
    private static final int C_COLONY = -930_003;
    private static final int D_COLONY = -930_004;

    private FreeTradeScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        Economy.withEconomy(false, () -> runShelved(source, report));
    }

    private static void runShelved(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        final SettlementData data = SettlementData.get(server);
        final TestFixtures.Fixture aFix = TestFixtures.settlement(server, null, "FreeA", 0, null, 0);
        final TestFixtures.Fixture bFix = TestFixtures.settlement(server, null, "FreeB", 0, null, 0);
        final TestFixtures.Fixture cFix = TestFixtures.settlement(server, null, "FreeC", 0, null, 0);
        final TestFixtures.Fixture dFix = TestFixtures.settlement(server, null, "FreeRoadless", 0, null, 0);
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
        try {
            check(server, data, report, a, b, c, d, la, lb);
        } finally {
            RoadRoute.clearHarnessRoads();
            ColonyDemand.clearTestWants();
            for (CaravanJob job : List.copyOf(data.stagingJobs())) {
                if (job.originId().equals(a.id()) || job.originId().equals(b.id())) {
                    data.removeStagingJob(job);
                }
            }
            for (Caravan caravan : List.copyOf(data.caravans())) {
                if (caravan.originId().equals(a.id()) || caravan.originId().equals(b.id())) {
                    data.removeCaravan(caravan);
                }
            }
            empty(data, a, la);
            empty(data, b, lb);
            empty(data, c, lc);
            empty(data, d, ld);
        }
    }

    private static void check(MinecraftServer server, SettlementData data, TheeTest.Report report,
            Settlement a, Settlement b, Settlement c, Settlement d, StationLedger la, StationLedger lb) {
        final long now = server.overworld().getGameTime();
        for (Settlement s : List.of(a, b, c, d)) {
            s.addTreasury(-s.treasury());
        }
        report.check("no colony here belongs to a nation",
                NationService.holding(data.nations(), a.id()) == null
                        && NationService.holding(data.nations(), b.id()) == null
                        && NationService.holding(data.nations(), c.id()) == null,
                "nations=" + data.nations().size());
        report.check("the economy reads as shelved", !Economy.enabled() && !Economy.nationsMechanical(),
                "enabled=" + Economy.enabled());

        // ---- a station minimum is supplied by a neighbour, free ---------------------------
        final Item redstone = Items.REDSTONE;
        la.setQuota(redstone, 256);
        data.stock(a).deposit(redstone, 256);
        lb.setQuota(redstone, 256);
        ImperialSupply.tick(server, data, now);
        final CaravanJob first = job(data, a, b, redstone);
        report.check("B, broke and nationless, gets a caravan of redstone from A", first != null,
                "staging jobs=" + data.stagingJobs().size());
        if (first != null) {
            report.equal("the goods cost nothing", 0L, first.payment());
            report.equal("and the freight costs nothing", 0L, first.freight());
        }
        report.equal("B's treasury is untouched at zero", 0L, b.treasury());
        report.equal("and so is A's", 0L, a.treasury());

        // ---- a colony request is supplied by a neighbour, free ----------------------------
        final Item bricks = Items.STONE_BRICKS;
        la.setQuota(bricks, 100);
        data.stock(a).deposit(bricks, 100);
        ColonyDemand.setTestWants(b.id(), List.of(
                new ColonyIntegration.Want(bricks, stack -> stack.is(bricks), 40)));
        ImperialSupply.tick(server, data, now);
        report.equal("a Builder in B short 40 stone bricks gets 40 from A", 40,
                data.inboundCargo(b.id(), bricks));

        // ---- no road, no supply, and no errand nobody can ship ----------------------------
        ColonyDemand.setTestWants(d.id(), List.of(
                new ColonyIntegration.Want(bricks, stack -> stack.is(bricks), 30)));
        ImperialSupply.tick(server, data, now);
        report.equal("a colony with no road to anyone gets nothing", 0, data.inboundCargo(d.id(), bricks));
        report.equal("and A is not asked to fetch for it", 0, la.fetching(bricks));

        // ---- an operator's direct dispatch, buyer broke -----------------------------------
        final Item beef = Items.COOKED_BEEF;
        data.stock(a).deposit(beef, 5);
        final CaravanService.Dispatch direct = CaravanService.dispatch(server, data, a, a, b, beef, 5, now);
        report.check("a direct caravan to a colony with no money leaves", direct.ok(),
                "result=" + direct.result());
        report.equal("charging it nothing", 0L, direct.payment());

        // ---- a relay through a third colony, free end to end ------------------------------
        final Item flint = Items.FLINT;
        data.stock(a).deposit(flint, 16);
        final CaravanService.Dispatch relay = CaravanService.dispatchRelay(server, data, b, a, c, flint, 16, now);
        report.check("A can reach C through B with no money anywhere", relay.ok(), "result=" + relay.result());
        report.equal("and nobody pays a toll or a price", 0L, relay.payment());
        report.equal("B earns nothing for the bridge", 0L, b.treasury());

        // ---- coin trade with a colony is off ------------------------------------------------
        final MarketTransaction.Outcome sale = MarketTransaction.sell(server, b, new SimpleContainer(9),
                redstone, 1);
        report.equal("a player cannot sell to a colony for coins", MarketTransaction.Result.ECONOMY_SHELVED,
                sale.result());
    }

    private static CaravanJob job(SettlementData data, Settlement from, Settlement to, Item item) {
        for (CaravanJob job : data.stagingJobs()) {
            if (job.originId().equals(from.id()) && job.trueDestinationId().equals(to.id()) && job.item() == item) {
                return job;
            }
        }
        return null;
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
        List.copyOf(ledger.stations()).forEach(ledger::removeStation);
        ledger.bindSettlement(null);
    }
}
