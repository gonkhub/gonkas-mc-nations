package com.thee.the_e.test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.thee.the_e.market.EconomyBook;
import com.thee.the_e.market.EconomyBook.Flow;
import com.thee.the_e.market.EconomyBook.Holdings;
import com.thee.the_e.market.EconomyReport;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.nbt.CompoundTag;

// THE ECONOMY BOOK (thee 1.74.0, gonkhub/gonkas-mc-nations#145), on a book of its own: days add up
// by real date, a save keeps everything, money held by players long gone is told apart, and the
// report says it. That the game's own money paths note what they do is checked where they are
// (trade-network, counter).
final class EconomyBookScenario {

    private static final long DAY = EconomyBook.DAY_MS;

    private EconomyBookScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final EconomyBook fresh = new EconomyBook();
        final long now = fresh.started() + 40L * DAY;
        fresh.add(Flow.GRANT, 25_000L, now - 10L * DAY);
        fresh.close(new Holdings(20_000L, 0L, 5_000L, 0L), now - 10L * DAY);
        fresh.add(Flow.MINT, 300L, now - 6L * DAY);
        fresh.add(Flow.MINT, 200L, now);
        fresh.add(Flow.FEE, 50L, now);
        fresh.add(Flow.TRADE, 1_000L, now);
        fresh.add(Flow.GIFT, 0L, now);
        final UUID gone = UUID.randomUUID();
        final UUID here = UUID.randomUUID();
        final UUID never = UUID.randomUUID();
        fresh.carried(gone, 700L, now - 31L * DAY);
        fresh.carried(here, 900L, now - 2L * DAY);

        final EconomyBook book = EconomyBook.load(fresh.save(new CompoundTag(), source.registryAccess()),
                source.registryAccess());
        report.equal("a week adds up its own days", 500L, book.total(7, now).spurs(Flow.MINT));
        report.equal("and counts them", 2L, book.total(7, now).times(Flow.MINT));
        report.equal("not the grant before it", 0L, book.total(7, now).spurs(Flow.GRANT));
        report.equal("which a fortnight has", 25_000L, book.total(14, now).spurs(Flow.GRANT));
        report.equal("today is one day", 200L, book.total(1, now).spurs(Flow.MINT));
        report.equal("net is made less destroyed; trade is neither", 450L, book.total(7, now).net());
        report.equal("what was held before the week began", new Holdings(20_000L, 0L, 5_000L, 0L),
                book.before(7, now));
        report.check("nothing is known from before the book", book.before(14, now) == null);

        // Accounts: `gone` away, `here` recent, `never` unseen since the book began 40 days ago.
        final List<String> lines = EconomyReport.lines(book, new Holdings(21_000L, 100L, 4_000L, 1_600L), 4,
                Map.of(gone, 1_000L, here, 2_000L, never, 500L), 7, now);
        final String all = String.join("\n", lines);
        report.check("the report says what was made", all.contains("Made: 500 (founding grants 0, on sales 500"), all);
        report.check("what was destroyed", all.contains("Destroyed: 50 (market fee 50"), all);
        report.check("the net", all.contains("Net: +450"), all);
        report.check("what is held, and was", all.contains("Held now: 26,700") && all.contains("from 25,000"), all);
        report.check("and what belongs to players long away: 700 carried, 1,000 and 500 banked",
                all.contains("Of that, 2,200 belongs to 2 players"), all);
        report.check("gifts are counted", all.contains("Gifts sent: 1"), all);
        report.check("no records before the book began are claimed",
                EconomyReport.lines(book, new Holdings(0L, 0L, 0L, 0L), 0, Map.of(), 60, now).get(0)
                        .endsWith("(records go back 41 days)"));
    }
}
