package com.thee.the_e.market;

import java.util.UUID;

import com.thee.the_e.nation.Nation;
import com.thee.the_e.nation.NationService;

// The one question every shelved money path asks (thee 1.47.0, #11). See MarketConfig.Economy
// for what the switch covers and why it is off. Every guarded call site goes through here, so
// `grep Economy.` lists exactly what comes back when `economy.enabled` is set to true.
public final class Economy {

    private Economy() {
    }

    // TEST ONLY: the scenario harness forces the answer for the length of one scenario, so the
    // money paths stay covered while shipped config has them off, and #11's own scenario runs
    // with them off whatever an operator set. Null - always, outside `withEconomy` - defers to
    // config. Server-thread only, like every scenario.
    private static Boolean testOverride;

    // Is the money economy running? False by default: treasuries and coin trade are shelved.
    public static boolean enabled() {
        final Boolean forced = testOverride;
        return forced != null ? forced : MarketData.config().economy().enabled();
    }

    // Runs `body` with the economy forced on or off, restoring whatever was there before even
    // if it throws. For test scenarios only.
    public static void withEconomy(boolean enabled, Runnable body) {
        final Boolean previous = testOverride;
        testOverride = enabled;
        try {
            body.run();
        } finally {
            testOverride = previous;
        }
    }

    // Does trade between these two settlements go free - no price, no freight, no toll, no
    // treasury check? Always, while money is shelved; otherwise only inside one nation, which
    // is the rule thee 1.45.0 introduced and the one that comes back with the switch.
    //
    // Since 1.50.0 (#32) the inside-a-nation half needs `economy.nations` as well: money came
    // back, nation mechanics did not.
    public static boolean freeBetween(Iterable<Nation> nations, UUID a, UUID b) {
        return !enabled() || (nationsMechanical() && NationService.sameNation(nations, a, b));
    }

    // Does nation membership carry mechanical weight (pooled research, leases, seat rights, free
    // trade inside the nation)? Only with money running AND `economy.nations` on (1.50.0, #32).
    // A scenario that forces the economy forces this the same way, so the nation scenarios
    // written while the two were one switch keep testing what they were written to test.
    public static boolean nationsMechanical() {
        final Boolean forced = testOverride;
        if (forced != null) {
            return forced;
        }
        return enabled() && MarketData.config().economy().nations();
    }

    // Do Mechanical Brokers trade? With money running and `economy.broker` on (1.68.0, #111).
    // A scenario that forces the economy forces this with it, as for nationsMechanical.
    public static boolean brokers() {
        final Boolean forced = testOverride;
        if (forced != null) {
            return forced;
        }
        return enabled() && MarketData.config().economy().broker();
    }

    // ---- where money comes from and where it goes (1.50.0, #32) -------------------------

    // Pays the seller for goods that have reached their buyer, and returns what was credited.
    //
    // THE ONE PLACE a completed sale turns into money for the seller, so the fee and the mint
    // cannot drift apart between caravans, trains and boats:
    //   - `freight` is the haul's charge and goes over whole: it pays for carrying, not goods.
    //   - the goods payment loses `market_fee`, which nobody receives. That is the sink.
    //   - on top, `mint_fraction` of the goods payment is created, up to `mint_daily_cap` per
    //     seller per day (TradeNetworkData keeps the tally). New money only ever appears here,
    //     on goods that reached a buyer whose colony asked for them.
    // The buyer paid goods + freight at dispatch; nothing here touches the buyer.
    public static long settleSale(net.minecraft.server.MinecraftServer server,
            com.thee.the_e.settlement.SettlementData data, com.thee.the_e.settlement.Settlement seller,
            com.thee.the_e.settlement.Settlement buyer, long goodsPayment, long freight, long gameTime) {
        return settleSale(server, data, seller, buyer, goodsPayment, freight, gameTime,
                MarketData.config().economy().mintSameOwner());
    }

    // `sameOwnerMints` is economy.mint_same_owner (#148), a parameter so a scenario can try both.
    // False: a sale between two places one player owns creates nothing, the rule the walk-up counter
    // has had since #115. Without it the owner carries the goods back and sells them again, and every
    // trip is the mint less the fee, for as many places as they own. A place with no owner is nobody's
    // own, so it mints either way.
    public static long settleSale(net.minecraft.server.MinecraftServer server,
            com.thee.the_e.settlement.SettlementData data, com.thee.the_e.settlement.Settlement seller,
            com.thee.the_e.settlement.Settlement buyer, long goodsPayment, long freight, long gameTime,
            boolean sameOwnerMints) {
        if (goodsPayment <= 0L && freight <= 0L) {
            return 0L;
        }
        final MarketConfig.Economy config = MarketData.config().economy();
        final long fee = Math.round(Math.max(0L, goodsPayment) * clamp01(config.marketFee()));
        final boolean mints = sameOwnerMints || seller.owner().isEmpty() || !seller.owner().equals(buyer.owner());
        final long minted = !mints ? 0L : com.thee.the_e.caravan.TradeNetworkData.get(server).mint(seller.id(),
                Math.round(Math.max(0L, goodsPayment) * Math.max(0.0D, config.mintFraction())),
                config.mintDailyCap(), gameTime);
        final long credited = Math.max(0L, goodsPayment - fee) + Math.max(0L, freight) + minted;
        seller.addTreasury(credited);
        EconomyBook.note(EconomyBook.Flow.TRADE, goodsPayment);
        EconomyBook.note(EconomyBook.Flow.FREIGHT, freight);
        EconomyBook.note(EconomyBook.Flow.FEE, Math.min(fee, goodsPayment));
        EconomyBook.note(EconomyBook.Flow.MINT, minted);
        com.thee.the_e.stock.StationStats.earned(data, seller.id(), credited);
        if (goodsPayment > 0L) {
            com.thee.the_e.goals.TradeGoals.delivered(server, seller, buyer);
        }
        return credited;
    }

    // The founding grant: once per PLAYER, paid to the first of their colonies to have a station
    // (1.50.0, #32; per player since 1.64.0, #108).
    //
    // Two guards, both kept by TradeNetworkData. The colony one is the original, and is why a
    // restart, a broken and rebuilt station or a colony that leaves and rejoins a nation never
    // pays twice. The player one is what #108 added: with only the first, and colonies unlimited,
    // founding a colony and putting a station in it was worth the whole grant every time.
    //
    // WHOEVER OWNS A GRANTED COLONY HAS HAD THEIR GRANT. That is re-established on every pass
    // rather than migrated once, so the colonies paid before 1.64.0 cover their owners with no
    // migration step to go wrong on a day an owner was not yet known. A colony with no owner
    // waits: there is nobody to count it against.
    public static void grantFounders(net.minecraft.server.MinecraftServer server,
            com.thee.the_e.settlement.SettlementData data) {
        if (!enabled()) {
            return;
        }
        final long grant = MarketData.config().economy().foundingGrant();
        if (grant <= 0L) {
            return;
        }
        final com.thee.the_e.caravan.TradeNetworkData network = com.thee.the_e.caravan.TradeNetworkData.get(server);
        for (com.thee.the_e.settlement.Settlement settlement : data.all()) {
            if (network.isGranted(settlement.id())) {
                settlement.owner().ifPresent(network::markPlayerGranted);
            }
        }
        for (com.thee.the_e.settlement.Settlement settlement : data.all()) {
            if (!data.hasStation(settlement) || network.isGranted(settlement.id())) {
                continue;
            }
            // NOT AN OUTPOST (1.72.0, #116). A player's first outpost is free and its owner can
            // draw its money out as coin, so a grant paid to one would be 25,000 spurs in the
            // hand of every new account that placed a block. The grant is for founding a colony.
            if (com.thee.the_e.outpost.Outposts.isOutpost(server, settlement.id())) {
                continue;
            }
            final UUID owner = settlement.owner().orElse(null);
            if (owner == null || !network.markPlayerGranted(owner)) {
                continue;
            }
            network.markGranted(settlement.id());
            settlement.addTreasury(grant);
            EconomyBook.note(EconomyBook.Flow.GRANT, grant);
            data.setDirty();
            com.thee.the_e.theE.LOGGER.info("[{}] founding grant: {} received {} spurs",
                    com.thee.the_e.theE.MODID, settlement.name(), grant);
        }
    }

    // The grant paid again by an operator (1.64.0, #108), and returns what was paid. Nothing a
    // player does earns a second grant, so this is the repair when one went to the wrong colony
    // or was lost. It pays now, whatever the guards say and station or no station, and leaves
    // both guards set.
    public static long regrant(net.minecraft.server.MinecraftServer server,
            com.thee.the_e.settlement.SettlementData data, com.thee.the_e.settlement.Settlement settlement) {
        final long grant = MarketData.config().economy().foundingGrant();
        if (!enabled() || grant <= 0L) {
            return 0L;
        }
        final com.thee.the_e.caravan.TradeNetworkData network = com.thee.the_e.caravan.TradeNetworkData.get(server);
        network.markGranted(settlement.id());
        settlement.owner().ifPresent(network::markPlayerGranted);
        settlement.addTreasury(grant);
        EconomyBook.note(EconomyBook.Flow.OPERATOR, grant);
        data.setDirty();
        com.thee.the_e.theE.LOGGER.info("[{}] founding grant: {} received {} spurs again, by operator",
                com.thee.the_e.theE.MODID, settlement.name(), grant);
        return grant;
    }

    private static double clamp01(double value) {
        return Math.max(0.0D, Math.min(1.0D, value));
    }
}
