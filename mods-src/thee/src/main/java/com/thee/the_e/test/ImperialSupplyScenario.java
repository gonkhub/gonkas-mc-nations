package com.thee.the_e.test;

import java.util.List;
import java.util.Map;

import com.thee.the_e.caravan.Caravan;
import com.thee.the_e.caravan.CaravanJob;
import com.thee.the_e.caravan.CaravanService;
import com.thee.the_e.caravan.ImperialSupply;
import com.thee.the_e.colony.ColonyDemand;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.nation.Nation;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

// Same-nation supply (thee 1.45.0): free caravans between colonies of one nation, decided as
// soon as a sister has the goods, still staged and provisioned like any caravan.
//
// Headless, so no Minecolonies: the colony's request queues are stood in for with
// ColonyDemand.setTestWants, and Warehouse fetching (which needs racks) is not covered here.
final class ImperialSupplyScenario {

    private static final int A_COLONY = -920_001;
    private static final int B_COLONY = -920_002;
    private static final int C_COLONY = -920_003;

    private ImperialSupplyScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        final SettlementData data = SettlementData.get(server);
        final TestFixtures.Fixture aFix = TestFixtures.settlement(server, null, "SupplyA", 0, null, 0);
        final TestFixtures.Fixture bFix = TestFixtures.settlement(server, null, "SupplyB", 0, null, 0);
        final TestFixtures.Fixture cFix = TestFixtures.settlement(server, null, "SupplyOutsider", 0, null, 0);
        if (aFix == null || bFix == null || cFix == null) {
            report.skip("settlement fixtures unavailable");
            return;
        }
        final Settlement a = aFix.settlement();
        final Settlement b = bFix.settlement();
        final Settlement c = cFix.settlement();
        final Nation nation = TestFixtures.nation(server, "SupplyRealm", a, TestFixtures.ALICE);
        if (nation == null || !TestFixtures.join(server, nation, b)) {
            report.skip("could not found a nation of two");
            return;
        }
        final StationLedger la = station(data, a, A_COLONY);
        final StationLedger lb = station(data, b, B_COLONY);
        final StationLedger lc = station(data, c, C_COLONY);
        // Roads between the sisters and to the outsider (#7: no road, no caravan).
        com.thee.the_e.caravan.RoadRoute.harnessRoad(a, b);
        com.thee.the_e.caravan.RoadRoute.harnessRoad(a, c);
        com.thee.the_e.caravan.RoadRoute.harnessRoad(b, c);
        try {
            check(server, data, report, a, b, c, la, lb);
        } finally {
            com.thee.the_e.caravan.RoadRoute.clearHarnessRoads();
            ColonyDemand.clearTestWants();
            for (CaravanJob job : List.copyOf(data.stagingJobs())) {
                if (job.originId().equals(a.id()) || job.originId().equals(b.id())) {
                    data.removeStagingJob(job);
                }
            }
            for (Caravan caravan : List.copyOf(data.caravans())) {
                if (caravan.originId().equals(a.id())) {
                    data.removeCaravan(caravan);
                }
            }
            empty(data, a, la);
            empty(data, b, lb);
            empty(data, c, lc);
        }
    }

    private static void check(MinecraftServer server, SettlementData data, TheeTest.Report report,
            Settlement a, Settlement b, Settlement c, StationLedger la, StationLedger lb) {
        final Item redstone = Items.REDSTONE;
        final long now = server.overworld().getGameTime();

        // ---- minimum stock, shared down to an even split ----------------------------------
        la.setQuota(redstone, 256);
        data.stock(a).deposit(redstone, 256);
        lb.setQuota(redstone, 256);
        b.addTreasury(-b.treasury());

        ImperialSupply.tick(server, data, now);
        final CaravanJob first = job(data, a, b, redstone);
        report.check("B keeping 256 redstone gets a caravan from A without asking", first != null,
                "staging jobs=" + data.stagingJobs().size());
        if (first == null) {
            return;
        }
        report.equal("it charges nothing for the goods", 0L, first.payment());
        report.equal("nor any freight", 0L, first.freight());
        report.equal("and B, with an empty treasury, paid nothing", 0L, b.treasury());
        final int food = CaravanService.provisionsRequired(data, first, MarketData.config().caravanStaging());
        report.check("but it still needs food for the road", food > 0, "provisions required=" + food);
        // What A's station asks its Couriers for on the caravan's behalf (#22).
        report.equal("A's station knows its staged caravan still lacks that food", food,
                CaravanService.provisionShortfall(data, a.id()));
        report.equal("and B, which staged nothing, needs none", 0, CaravanService.provisionShortfall(data, b.id()));

        ImperialSupply.tick(server, data, now);
        ImperialSupply.tick(server, data, now);
        ImperialSupply.tick(server, data, now);
        final int sent = data.inboundCargo(b.id(), redstone);
        report.equal("two stations keeping the same good settle at an even split, not ping-pong",
                128, sent);
        report.equal("A keeps its half", 128, data.stock(a).count(redstone));

        // ---- what A's station fetched for a sister goes in full --------------------------
        // One pass, as production runs it: the errand is set (normally by the previous pass,
        // from what A's Warehouse holds) and the goods have come up. Headless there is no
        // Warehouse, so the pass itself clears the errand again afterwards.
        la.setFetching(Map.of(redstone, 64));
        data.stock(a).deposit(redstone, 64);
        ImperialSupply.tick(server, data, now);
        report.equal("redstone A fetched for B is sent on top of the even split", 192,
                data.inboundCargo(b.id(), redstone));
        report.equal("and A's own half is untouched", 128, data.stock(a).count(redstone));

        // ---- the colony's own requests ----------------------------------------------------
        final Item bricks = Items.STONE_BRICKS;
        la.setQuota(bricks, 100);
        data.stock(a).deposit(bricks, 100);
        ColonyDemand.setTestWants(b.id(), List.of(
                new ColonyIntegration.Want(bricks, stack -> stack.is(bricks), 40)));
        ImperialSupply.tick(server, data, now);
        report.equal("a Builder short 40 stone bricks gets 40 from a sister", 40, data.inboundCargo(b.id(), bricks));
        ImperialSupply.tick(server, data, now);
        report.equal("and not twice while they are on the way", 40, data.inboundCargo(b.id(), bricks));

        // A request any food satisfies is filled with whatever food the sister holds.
        la.setQuota(Items.COOKED_BEEF, 30);
        data.stock(a).deposit(Items.COOKED_BEEF, 30);
        ColonyDemand.setTestWants(b.id(), List.of(new ColonyIntegration.Want(Items.BREAD,
                stack -> stack.has(net.minecraft.core.component.DataComponents.FOOD), 12)));
        ImperialSupply.tick(server, data, now);
        report.equal("a request for any food is filled with A's cooked beef", 12,
                data.inboundCargo(b.id(), Items.COOKED_BEEF));

        // ---- outsiders are not supplied ---------------------------------------------------
        ColonyDemand.setTestWants(c.id(), List.of(
                new ColonyIntegration.Want(bricks, stack -> stack.is(bricks), 30)));
        ImperialSupply.tick(server, data, now);
        report.equal("a colony outside the nation gets nothing free", 0, data.inboundCargo(c.id(), bricks));

        // ---- lifetime stats ----------------------------------------------------------------
        final int departedBefore = la.stats().departed();
        final long sentBefore = la.stats().sent().getOrDefault(Items.COOKED_BEEF, 0L);
        data.stock(a).deposit(Items.COOKED_BEEF, 5);
        final CaravanService.Dispatch direct = CaravanService.dispatch(server, data, a, a, b,
                Items.COOKED_BEEF, 5, now);
        report.check("a caravan can leave A directly", direct.ok(), "result=" + direct.result());
        report.equal("the station counts the departure", departedBefore + 1, la.stats().departed());
        report.equal("and the goods sent", sentBefore + 5, (long) la.stats().sent().getOrDefault(Items.COOKED_BEEF, 0L));
        report.equal("a free trade earns and costs nothing", 0L, la.stats().earned() - la.stats().spent());

        final var encoded = StationLedger.CODEC.encodeStart(net.minecraft.nbt.NbtOps.INSTANCE, la).result();
        final StationLedger decoded = encoded.flatMap(tag ->
                StationLedger.CODEC.parse(net.minecraft.nbt.NbtOps.INSTANCE, tag).result()).orElse(null);
        report.check("the stats survive a save and load", decoded != null
                        && decoded.stats().departed() == la.stats().departed()
                        && decoded.stats().sent().equals(la.stats().sent()),
                decoded == null ? "did not round-trip" : "departed=" + decoded.stats().departed());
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
