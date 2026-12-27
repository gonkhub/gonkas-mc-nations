package com.thee.the_e.test;

import java.util.UUID;

import com.thee.the_e.market.Economy;
import com.thee.the_e.market.MarketConfig;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;

// ONE PLAYER AT BOTH ENDS OF A SALE (thee 1.74.0, gonkhub/gonkas-mc-nations#148). The same goods sold
// from one of their places to the other ten times over: with economy.mint_same_owner on, their two
// banks end up with more than they started with; with it off, never. A sale to somebody else's
// place, and one from a place nobody owns, mint either way.
final class SameOwnerSalesScenario {

    private static final long PRICE = 1_000L;
    private static final int TRIPS = 10;

    private SameOwnerSalesScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        final SettlementData data = SettlementData.get(server);
        final TestFixtures.Fixture aFix = TestFixtures.settlement(server, null, "OwnA", 0, null, 0);
        final TestFixtures.Fixture bFix = TestFixtures.settlement(server, null, "OwnB", 20, null, 0);
        if (aFix == null || bFix == null) {
            report.skip("settlement fixtures unavailable");
            return;
        }
        final Settlement a = aFix.settlement();
        final Settlement b = bFix.settlement();
        final UUID me = UUID.randomUUID();
        final UUID other = UUID.randomUUID();
        final MarketConfig.Economy config = MarketData.config().economy();
        final long fee = Math.round(PRICE * config.marketFee());
        final long bonus = Math.round(PRICE * config.mintFraction());
        // A day of its own for each round, so no daily limit from an earlier one is in the way.
        final long day = server.overworld().getGameTime() + 24_000L * 1_000L;

        // A bank stops at zero, which would hide what a buyer paid.
        a.addTreasury(100_000L);
        b.addTreasury(100_000L);
        a.setOwner(me);
        b.setOwner(me);
        report.equal("one owner, setting on: ten trips make the bonus less the fee each time",
                TRIPS * (bonus - fee), trips(server, data, a, b, day, true));
        report.equal("one owner, setting off: the same trips only cost the fee", -TRIPS * fee,
                trips(server, data, a, b, day + 24_000L, false));
        b.setOwner(other);
        report.equal("two owners, setting off: the bonus is paid as ever", TRIPS * (bonus - fee),
                trips(server, data, a, b, day + 48_000L, false));
        a.setOwner(null);
        b.setOwner(null);
        report.equal("two places nobody owns are not one owner", TRIPS * (bonus - fee),
                trips(server, data, a, b, day + 72_000L, false));
        report.check("the setting ships as things have always been", config.mintSameOwner());
    }

    // What the two banks together gained from the goods going A to B ten times. The buyer pays at
    // dispatch, as the carriers do it.
    private static long trips(MinecraftServer server, SettlementData data, Settlement seller, Settlement buyer,
            long gameTime, boolean sameOwnerMints) {
        final long before = seller.treasury() + buyer.treasury();
        for (int i = 0; i < TRIPS; i++) {
            buyer.addTreasury(-PRICE);
            Economy.settleSale(server, data, seller, buyer, PRICE, 0L, gameTime, sameOwnerMints);
        }
        return seller.treasury() + buyer.treasury() - before;
    }
}
