package com.thee.the_e.test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.thee.the_e.caravan.Counter;
import com.thee.the_e.colony.ColonyDemand;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.festival.FestivalData;
import com.thee.the_e.festival.FestivalNetwork;
import com.thee.the_e.festival.Festivals;
import com.thee.the_e.gazette.Gazette;
import com.thee.the_e.gazette.GazetteData;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

// FESTIVALS (thee 1.73.0, gonkhub/gonkas-mc-nations#133, festival/Festivals). One colony with a
// bare-ledger station. Its Town Hall level is stood in for (Festivals.setTestHooks), since the
// rig's colonies are not Minecolonies colonies:
//   - the first time a colony is seen, its level is written down and no fair starts
//   - the same level again starts nothing; a new level starts a fair for one game day
//   - during it the counter pays the bonus more for the same goods, out of the colony's bank and
//     off its budget, which still stops a sale part way
//   - a stranger's new money is not raised by it
//   - a day later the price is what it was
//   - the Gazette has the fair in its words, and the map's list has it while it lasts
//   - a level that goes down starts nothing, nor does a new level with the switch off
//   - with Minecolonies loaded and no stand-in, a colony it does not know reads as no level
final class FestivalScenario {

    private static final int COLONY = -952_001;

    private FestivalScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        final SettlementData data = SettlementData.get(server);
        final TestFixtures.Fixture fix = TestFixtures.settlement(server, null, "Fairton", 0, null, 0);
        if (fix == null) {
            report.skip("settlement fixtures unavailable");
            return;
        }
        final Settlement colony = fix.settlement();
        final StationLedger ledger = data.ledgerForColonyOrCreate(COLONY, colony.dimension());
        ledger.addStation(colony.center());
        ledger.bindSettlement(colony.id());
        ledger.clearCounter();
        final FestivalData book = FestivalData.get(server);
        book.forget(colony.id());
        final Map<java.util.UUID, Integer> levels = new HashMap<>();
        Festivals.setTestHooks(s -> levels.getOrDefault(s.id(), -1));
        try {
            check(server, data, report, book, colony, ledger, levels);
        } finally {
            Festivals.setTestHooks(null);
            book.forget(colony.id());
            for (var entry : Map.copyOf(ledger.goods()).entrySet()) {
                data.stock(colony).withdraw(entry.getKey(), entry.getValue());
            }
            ledger.clearCounter();
            ledger.setCounterBudget(-1L);
            List.copyOf(ledger.stations()).forEach(ledger::removeStation);
            ledger.bindSettlement(null);
        }
        if (ColonyIntegration.isAvailable()) {
            report.equal("with Minecolonies, a colony it does not know has no Town Hall level", -1,
                    Festivals.townHallLevel(data, colony));
        }
    }

    private static void check(MinecraftServer server, SettlementData data, TheeTest.Report report,
            FestivalData book, Settlement colony, StationLedger ledger, Map<java.util.UUID, Integer> levels) {
        report.check("festivals are on", Festivals.enabled());
        report.check("the bonus is a tenth", Math.abs(Festivals.bonus() - 0.10D) < 1e-9, "bonus=" + Festivals.bonus());
        colony.addTreasury(-colony.treasury());
        colony.addTreasury(50_000L);
        // A day well clear of anything the world's own counter spent.
        final long now = (server.overworld().getGameTime() / 24_000L + 1_000L) * 24_000L;
        final Item bricks = Items.STONE_BRICKS;

        final Counter.Quote before = Counter.quote(server, data, colony, bricks, 64, now);
        if (!report.check("the counter buys bricks on an ordinary day", before.ok() && before.filled() == 64,
                "quote=" + before)) {
            return;
        }

        // ---- first sighting ----
        levels.put(colony.id(), 2);
        report.equal("the first look starts no fair", List.of(), Festivals.check(server, now));
        report.equal("but writes the level down", 2, book.level(colony.id()));
        report.check("and the colony is not holding one", !Festivals.holding(server, colony.id(), now));
        report.equal("the same level again starts nothing", List.of(), Festivals.check(server, now + 100));

        // ---- a new level ----
        levels.put(colony.id(), 3);
        final List<Settlement> started = Festivals.check(server, now);
        report.check("a new Town Hall level starts a fair", started.size() == 1 && started.get(0) == colony,
                "started=" + started.size());
        report.check("it is being held", Festivals.holding(server, colony.id(), now));
        report.check("until one game day later", Festivals.holding(server, colony.id(), now + 23_999L)
                && !Festivals.holding(server, colony.id(), now + 24_000L));

        // ---- the counter pays more ----
        final Counter.Quote fair = Counter.quote(server, data, colony, bricks, 64, now);
        final double expected = before.total() * (1.0D + Festivals.bonus());
        report.check("the same bricks pay a tenth more during the fair", fair.ok() && fair.filled() == 64
                && fair.total() >= Math.floor(expected) - 1 && fair.total() <= Math.ceil(expected) + 1,
                "ordinary=" + before.total() + " fair=" + fair.total());
        final Counter.Quote dayAfter = Counter.quote(server, data, colony, bricks, 64, now + 24_000L);
        report.equal("a day later the same bricks pay what they did before", before.total(), dayAfter.total());

        // New money is worked out on the everyday price.
        ColonyDemand.setTestWants(colony.id(), List.of(new ColonyIntegration.Want(bricks,
                stack -> stack.is(bricks), 20)));
        Counter.clearMemo();
        final Counter.Quote strangerFair = Counter.quote(server, data, colony, bricks, 20, now, true);
        final Counter.Quote strangerDay = Counter.quote(server, data, colony, bricks, 20, now + 24_000L, true);
        report.check("a stranger is paid no more new money at a fair", strangerFair.ok() && strangerDay.ok()
                && strangerDay.mint() > 0L
                && strangerFair.mint() <= strangerDay.mint() && strangerFair.total() >= strangerDay.total(),
                "fair=" + strangerFair + " day=" + strangerDay);
        final List<Counter.Wanted> board = Counter.board(server, data, colony, 8);
        ColonyDemand.clearTestWants();
        Counter.clearMemo();
        report.check("the wanted board lists what it asks for", board.stream()
                .anyMatch(line -> line.item() == bricks && line.percent() > 0), "board=" + board);

        // ---- out of the colony's own money ----
        final SimpleContainer pack = new SimpleContainer(9);
        pack.setItem(0, new ItemStack(bricks, 64));
        final long bank = colony.treasury();
        final long[] purse = {0L};
        final Counter.Sale sale = Counter.sell(server, data, colony, pack, spurs -> {
            purse[0] += spurs;
            return 0L;
        }, bricks, 64, now);
        report.check("the sale goes through at the fair price", sale.ok() && sale.spurs() == fair.total(),
                "sale=" + sale);
        report.equal("out of the colony's bank", bank - sale.spurs(), colony.treasury());
        report.equal("and off its budget", Counter.budget(ledger) - sale.spurs(),
                Counter.budgetLeft(colony, ledger, now));
        report.equal("with nothing created", sale.spurs(), purse[0]);

        ledger.setCounterBudget(sale.spurs() + 5L);
        final Counter.Quote tight = Counter.quote(server, data, colony, bricks, 64, now);
        report.check("the budget still stops a sale part way", tight.ok() && tight.total() <= 5L
                && tight.filled() < 64, "quote=" + tight);
        ledger.setCounterBudget(-1L);

        // ---- the map and the Gazette ----
        final FestivalNetwork.Fairs map = FestivalNetwork.current(server);
        report.check("the map's list has the fair at the colony", map.fairs().stream()
                .anyMatch(f -> f.name().equals(colony.name()) && f.x() == colony.center().getX()
                        && f.z() == colony.center().getZ()), "fairs=" + map.fairs().size());
        final GazetteData.Day today = GazetteData.get(server).today();
        report.check("the Gazette has it", today.fairs().contains(colony.name()) && today.newsworthy(),
                "fairs=" + today.fairs());
        report.equal("in its words",
                "Banana is holding a fair for its new Town Hall - its counter pays more today.",
                Gazette.fairLine("Banana"));
        report.equal("and the line made is that one", Festivals.line(colony.name()), Festivals.lastLine());

        // ---- a day later ----
        final long later = now + 24_000L;
        report.check("a day later it is over", !Festivals.holding(server, colony.id(), later));
        report.equal("and pays nothing extra", 1.0D, Festivals.multiplier(server, colony, later));
        Festivals.check(server, later);
        report.check("the fair is dropped once it is over", book.fair(colony.id()) == null);

        // ---- down, back up, and off ----
        final int top = book.level(colony.id());
        levels.put(colony.id(), 0);
        report.equal("a Town Hall picked up starts nothing", List.of(), Festivals.check(server, later));
        report.equal("and the highest level is kept", top, book.level(colony.id()));
        levels.put(colony.id(), top);
        report.equal("built back up to where it was, no second fair", List.of(), Festivals.check(server, later));
        levels.put(colony.id(), top + 1);
        Festivals.withFestivals(false, () -> {
            report.equal("with festivals off a new level starts nothing", List.of(),
                    Festivals.check(server, later));
            report.equal("but is written down", top + 1, book.level(colony.id()));
        });
        levels.put(colony.id(), top + 2);
        final List<Settlement> again = Festivals.check(server, later);
        report.equal("switched back on, the next level starts one", 1, again.size());
        Festivals.withFestivals(false, () -> report.equal("and switched off, it pays nothing extra", 1.0D,
                Festivals.multiplier(server, colony, later)));
        report.equal("while on, it pays the bonus", 1.0D + Festivals.bonus(),
                Festivals.multiplier(server, colony, later));
    }
}
