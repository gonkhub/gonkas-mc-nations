package com.thee.the_e.test;

import java.util.List;
import java.util.Map;

import com.thee.the_e.caravan.Counter;
import com.thee.the_e.caravan.RoadRoute;
import com.thee.the_e.caravan.TradeNetwork;
import com.thee.the_e.colony.ColonyDemand;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.market.Economy;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.market.PricingEngine;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

// THE COUNTER (thee 1.65.0, gonkhub/gonkas-mc-nations#113), with money on.
//
// Two colonies joined by a road, A and B. A player sells stone bricks at A. Checked here with no
// Minecolonies and no Numismatics (harness road, bare ledgers, a chest for a pack and a tally for
// a purse):
//   - goods nobody asked for are bought at a small part of the ordinary price
//   - goods B is asking for are bought at several times that, and counted as wanted
//   - the sale pays what was quoted, out of A's bank and off A's budget for the day
//   - the goods become station stock, held at the counter, for sale, and not for the Warehouse
//   - a stack with a name on it is not taken
//   - buying the same goods straight back costs more than was paid
//   - what A already holds for sale counts against what B still needs
//   - the budget stops a sale part way, and zero closes the counter
//   - the owner's margin moves the price
//   - what A itself asked for is not held back from it, and held stock it comes to need is let go
//   - what is held never stands above what is on the shelf, and survives a save
//   - a stranger selling what A itself asked for is paid new money on top, a member is not, and
//     goods only a far colony asked for mint nothing here (thee 1.66.0, #115)
//   - the wanted board lists what is asked for and nothing else (#114)
final class CounterScenario {

    private static final int A_COLONY = -950_011;
    private static final int B_COLONY = -950_012;

    private CounterScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        final SettlementData data = SettlementData.get(server);
        final TestFixtures.Fixture aFix = TestFixtures.settlement(server, null, "CtrA", 0, null, 0);
        final TestFixtures.Fixture bFix = TestFixtures.settlement(server, null, "CtrB", 20, null, 0);
        if (aFix == null || bFix == null) {
            report.skip("settlement fixtures unavailable");
            return;
        }
        final Settlement a = aFix.settlement();
        final Settlement b = bFix.settlement();
        final StationLedger la = station(data, a, A_COLONY);
        final StationLedger lb = station(data, b, B_COLONY);
        empty(data, a, la, false);
        empty(data, b, lb, false);
        RoadRoute.harnessRoad(a, b);
        TradeNetwork.invalidate();
        try {
            check(server, data, report, a, b, la);
        } finally {
            RoadRoute.clearHarnessRoads();
            TradeNetwork.invalidate();
            ColonyDemand.clearTestWants();
            empty(data, a, la, true);
            empty(data, b, lb, true);
        }
    }

    private static void check(MinecraftServer server, SettlementData data, TheeTest.Report report, Settlement a,
            Settlement b, StationLedger la) {
        final long now = server.overworld().getGameTime();
        final Item bricks = Items.STONE_BRICKS;
        for (Settlement s : List.of(a, b)) {
            s.addTreasury(-s.treasury());
            s.addTreasury(50_000L);
        }
        report.equal("a counter opens on the pack's budget", MarketData.config().economy().counterBudget(),
                Counter.budget(la));

        // ---- nobody is asking ----
        final Counter.Quote junk = Counter.quote(server, data, a, bricks, 64, now);
        final PricingEngine.Quote plain = PricingEngine.quote(server, a, bricks, 64,
                PricingEngine.Direction.SELL_TO_SETTLEMENT, false);
        if (!report.check("goods nobody asked for are still quoted", junk.ok() && junk.filled() == 64 && plain != null,
                "quote=" + junk)) {
            return;
        }
        report.equal("none of them as wanted", 0, junk.wanted());
        report.check("and at a small part of the ordinary price",
                junk.total() > 0L && junk.total() <= plain.total() * 0.15D,
                "counter=" + junk.total() + " ordinary=" + plain.total());

        // ---- B is asking ----
        asks(b.id(), List.of(want(bricks, 100)));
        final Counter.Quote asked = Counter.quote(server, data, a, bricks, 64, now);
        report.equal("goods a colony down the road asks for are all wanted", 64, asked.wanted());
        report.check("and pay several times as much", asked.total() >= junk.total() * 5L,
                "wanted=" + asked.total() + " unwanted=" + junk.total());

        // ---- the sale ----
        final SimpleContainer pack = new SimpleContainer(9);
        pack.setItem(0, new ItemStack(bricks, 64));
        final ItemStack named = new ItemStack(bricks, 10);
        named.set(DataComponents.CUSTOM_NAME, Component.literal("keepsake"));
        pack.setItem(1, named);
        final long[] purse = {0L};
        final long bank = a.treasury();
        final Counter.Sale sale = Counter.sell(server, data, a, pack, spurs -> {
            purse[0] += spurs;
            return 0L;
        }, bricks, 1_000, now);
        if (!report.check("the sale goes through", sale.ok(), "result=" + sale.result())) {
            return;
        }
        report.equal("all 64 plain bricks are taken", 64, sale.moved());
        report.equal("the stack with a name on it is left alone", 10, pack.getItem(1).getCount());
        report.equal("the seller is paid what was quoted", asked.total(), sale.spurs());
        report.equal("all of it", sale.spurs(), purse[0]);
        report.equal("out of the colony's bank", bank - sale.spurs(), a.treasury());
        report.equal("and off today's budget", Counter.budget(la) - sale.spurs(), Counter.budgetLeft(a, la, now));
        report.equal("the bricks are station stock", 64, data.stock(a).count(bricks));
        report.equal("held at the counter", 64, la.counterHeld(bricks));
        report.check("for sale to the network", la.exportTarget(bricks) >= 64, "target=" + la.exportTarget(bricks));
        report.equal("with none to hand on to the Warehouse", 0, data.stock(a).count(bricks) - la.keep(bricks));

        // ---- no round trip ----
        final PricingEngine.Quote back = PricingEngine.quote(server, a, bricks, 64,
                PricingEngine.Direction.BUY_FROM_SETTLEMENT);
        report.check("buying them straight back costs more than was paid",
                back != null && back.filled() == 64 && Math.ceil(back.total()) > sale.spurs(),
                "back=" + (back == null ? "none" : back.total()) + " paid=" + sale.spurs());

        // ---- what A holds counts against what B still needs ----
        final Counter.Quote more = Counter.quote(server, data, a, bricks, 64, now);
        report.equal("with 64 on the shelf only B's other 36 are wanted", 36, more.wanted());

        // ---- the budget ----
        la.setCounterBudget(sale.spurs() + 10L);
        final Counter.Quote tight = Counter.quote(server, data, a, bricks, 64, now);
        report.check("10 spurs of budget left buys 10 spurs' worth",
                tight.ok() && tight.total() <= 10L && tight.filled() < 64, "quote=" + tight);
        la.setCounterBudget(0L);
        report.equal("a budget of zero closes the counter", Counter.Result.CLOSED,
                Counter.quote(server, data, a, bricks, 64, now).result());
        la.setCounterBudget(-1L);

        // ---- the owner's margin ----
        la.setCounterMargin(50);
        final Counter.Quote half = Counter.quote(server, data, a, bricks, 36, now);
        la.setCounterMargin(0);
        final Counter.Quote whole = Counter.quote(server, data, a, bricks, 36, now);
        la.setCounterMargin(-1);
        report.check("a margin of 50 pays about half what a margin of 0 does",
                half.ok() && whole.ok() && half.total() * 10L >= whole.total() * 4L
                        && half.total() * 10L <= whole.total() * 6L,
                "50%=" + half.total() + " 0%=" + whole.total());

        // ---- A itself is asking ----
        asks(a.id(), List.of(want(bricks, 20)));
        pack.setItem(0, new ItemStack(bricks, 30));
        final Counter.Sale own = Counter.sell(server, data, a, pack, spurs -> 0L, bricks, 30, now);
        report.equal("30 more are sold", 30, own.moved());
        report.equal("the 20 the colony asked for are not held back from it", 74, la.counterHeld(bricks));
        report.equal("and stand ready for the Warehouse", 20, data.stock(a).count(bricks) - la.keep(bricks));

        asks(a.id(), List.of(want(bricks, 50)));
        Counter.releaseForColony(server, data, a, la);
        report.equal("held stock the colony comes to need is let go to it", 44, la.counterHeld(bricks));

        // ---- the figure and the shelf ----
        la.setCounterBudget(777L);
        la.setCounterMargin(12);
        data.stock(a).withdraw(bricks, data.stock(a).count(bricks) - 10);
        report.equal("what is held never stands above what is there", 10, la.counterHeld(bricks));
        final StationLedger saved = StationLedger.CODEC.encodeStart(NbtOps.INSTANCE, la).result()
                .flatMap(tag -> StationLedger.CODEC.parse(NbtOps.INSTANCE, tag).result()).orElse(null);
        report.check("the counter survives a save", saved != null && saved.counterHeld(bricks) == 10
                && saved.counterBudget() == 777L && saved.counterMargin() == 12
                && saved.counterSpent(Counter.day(now)) == la.counterSpent(Counter.day(now)),
                saved == null ? "did not load" : "held=" + saved.counterHeld(bricks) + " budget="
                        + saved.counterBudget() + " margin=" + saved.counterMargin());

        // ---- new money (#115) ----
        la.setCounterBudget(-1L);
        la.setCounterMargin(-1);
        asks(a.id(), List.of(want(Items.COBBLESTONE, 40)));
        final Item cobble = Items.COBBLESTONE;
        final Counter.Quote member = Counter.quote(server, data, a, cobble, 40, now, false);
        final Counter.Quote stranger = Counter.quote(server, data, a, cobble, 40, now, true);
        report.check("a member selling what the colony asked for creates no money",
                member.ok() && member.mint() == 0L, "quote=" + member);
        report.equal("a stranger costs the colony exactly the same", member.total(), stranger.total());
        final long fifth = (long) Math.floor(stranger.total() * MarketData.config().economy().mintFraction());
        report.check("and is paid about a fifth more, created", stranger.mint() > 0L
                && stranger.mint() <= fifth + 1L && stranger.mint() >= fifth - 1L,
                "mint=" + stranger.mint() + " a fifth=" + fifth);
        pack.setItem(0, new ItemStack(cobble, 40));
        final long[] got = {0L};
        final long before = a.treasury();
        final Counter.Sale minted = Counter.sell(server, data, a, pack, spurs -> {
            got[0] += spurs;
            return 0L;
        }, cobble, 40, now, true);
        report.equal("the sale mints what was quoted", stranger.mint(), minted.minted());
        report.equal("the seller gets the price and the new money", minted.spurs() + minted.minted(), got[0]);
        report.equal("the bank is charged the price alone", before - minted.spurs(), a.treasury());
        final Counter.Quote far = Counter.quote(server, data, a, bricks, 20, now, true);
        report.check("goods only a far colony asked for mint nothing here", far.ok() && far.wanted() > 0
                && far.mint() == 0L, "quote=" + far);

        // ---- the board (#114) ----
        asks(a.id(), List.of(want(Items.OAK_PLANKS, 12)));
        final List<Counter.Wanted> board = Counter.board(server, data, a, 24);
        report.check("the board lists what A asks for and what B asks for",
                board.stream().anyMatch(line -> line.item() == Items.OAK_PLANKS && line.units() == 12)
                        && board.stream().anyMatch(line -> line.item() == bricks),
                "board=" + board);
        report.check("and nothing nobody asked for", board.stream().noneMatch(line -> line.item() == cobble),
                "board=" + board);
        report.check("every line pays something", board.stream().allMatch(line -> line.percent() > 0),
                "board=" + board);

        // ---- money off ----
        Economy.withEconomy(false, () -> report.equal("with money off there is no counter",
                Counter.Result.ECONOMY_SHELVED, Counter.quote(server, data, a, bricks, 64, now).result()));
    }

    // What a colony asks for changes between one tick and the next; here it changes inside one,
    // so the counter is told to look again.
    private static void asks(java.util.UUID colony, List<ColonyIntegration.Want> wants) {
        ColonyDemand.setTestWants(colony, wants);
        Counter.clearMemo();
    }

    private static ColonyIntegration.Want want(Item item, int count) {
        return new ColonyIntegration.Want(item, stack -> stack.is(item), count);
    }

    private static StationLedger station(SettlementData data, Settlement settlement, int colony) {
        final StationLedger ledger = data.ledgerForColonyOrCreate(colony, settlement.dimension());
        ledger.addStation(settlement.center());
        ledger.bindSettlement(settlement.id());
        return ledger;
    }

    // Fixture ledgers are found again by colony id on the next run, so they are emptied going in
    // as well as coming out.
    private static void empty(SettlementData data, Settlement settlement, StationLedger ledger, boolean unbind) {
        for (var entry : Map.copyOf(ledger.goods()).entrySet()) {
            data.stock(settlement).withdraw(entry.getKey(), entry.getValue());
        }
        List.copyOf(ledger.quotas().keySet()).forEach(item -> ledger.setQuota(item, 0));
        ledger.setFetching(Map.of());
        ledger.setAutoExport(Map.of());
        ledger.clearCounter();
        if (unbind) {
            List.copyOf(ledger.stations()).forEach(ledger::removeStation);
            ledger.bindSettlement(null);
        }
    }
}
