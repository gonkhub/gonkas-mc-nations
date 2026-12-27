package com.thee.the_e.broker;

import java.util.Optional;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.caravan.CaravanService;
import com.thee.the_e.debug.DebugLog;
import com.thee.the_e.market.CoinPurse;
import com.thee.the_e.market.MarketAccess;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.market.MarketTransaction;
import com.thee.the_e.market.NumismaticsIntegration;
import com.thee.the_e.settlement.Settlement;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

// What a Mechanical Broker actually does when its scan comes round.
//
// THIS CLASS ADDS NO ECONOMICS. Same statement the deleted hall counter made, and true here
// for the same reason: every line it runs is a MarketTransaction against the settlement's own
// PricingEngine, and everything downstream of that — spread, marginal bulk pricing,
// roundTripMargin, treasury bounds, tier capacity, the gear locker, freshness,
// coins-are-never-goods — comes along unchanged. All this decides is WHICH lines to attempt
// and when to stop.
//
// THE SELL LEG IS DEFICIT-GATED, exactly as the hall's is, and that is the load-bearing
// safety property of the whole block. CaravanService.doorstepDemand is the caravan scan's
// deficit brain evaluated at distance zero: a settlement buys only what its project bill or
// its larder is genuinely short of, netted against goods already on the road to it. That is
// the faucet bound. An unattended factory cannot dump ten thousand cobblestone into a town
// and drain its treasury, because the town's want for cobblestone is a finite number that the
// first shipment satisfies. The price of that bound is real and worth stating plainly: a
// Broker will NOT sell a settlement things a player standing at its counter could sell it.
// That is the deliberate cost of leaving a machine running while nobody is watching.
//
// THE SECOND BUYER IS SOMEBODY ELSE'S DEFICIT. `resell` below adds a merchant leg: a Town or
// Township may also buy goods it does not itself need, at the un-premiumed price, because a
// settlement IT CAN REACH is short of them — and then the ordinary export scan resells them
// at that buyer's rate. That is what makes a factory worth building next to a town whose own
// project wants nothing it produces, and it does NOT loosen the bound above. The gate is
// still a deficit; it is simply a deficit measured somewhere else, and every clamp that
// applies to it — finite bill demand, inbound-cargo netting, tier capacity, a treasury
// reserve and a minimum margin — is spelled out at CaravanService.resaleDemand.
//
// THE BUY LEG IS A STANDING ORDER, not a spending spree: keep `buyTarget` of the filtered
// good on hand, buy the shortfall, stop. It is bounded three ways over — by the target, by
// what the settlement actually has on its shelf (PricingEngine fills a purchase only out of
// real stock), and by the money the Broker can reach. It is NOT deficit-gated, because a
// deficit is a thing a settlement has and a Broker buying from one is the settlement's
// SURPLUS moving, which the spread already prices correctly.
//
// TRAVEL IS NOT SKIPPED. A Broker is a physical block standing inside the settlement's trade
// range. Goods still have to be hauled to it and coin carried away from it. This automates
// the counter, not the journey — the same line the hall's header draws.
public final class BrokerTradeService {
    // Safety valve rather than a gameplay limit: each successful line satisfies the deficit
    // it, so the loop terminates on its own and this only bounds a pathological config. Much
    // smaller than the hall's 64 because a Broker deals in ONE good — there are no other
    // candidate lines to walk when this one stops paying.
    private static final int MAX_PASSES = 16;

    // How many times the buy leg will halve its order looking for something it can afford.
    // Eight halvings covers the whole range from a full vault down to a single unit. Without
    // this a Broker that could afford 40 of the 64 it wanted would buy nothing at all and
    // report NO_FUNDS, which is both useless and misleading.
    private static final int MAX_AFFORDABILITY_STEPS = 8;

    private BrokerTradeService() {
    }

    // Rides the caravan scan interval rather than owning a cadence of its own — one tuning
    // knob for "how often does trade happen in this world", not three. Rotation gates a
    // Broker on and off; it deliberately does not make one trade faster than a hall.
    public static int scanInterval() {
        return MarketData.config().caravans().scanIntervalTicks();
    }

    // ------------------------------------------------------------------------------------
    // Status, kept fresh between scans.

    // Everything that stops a Broker before the settlement is even looked up, in the order a
    // player would check them. Null means the block is free to trade.
    @Nullable
    private static BrokerStatus blockingStatus(MechanicalBrokerBlockEntity broker) {
        if (broker.arrestedByRedstone()) {
            return BrokerStatus.ARRESTED;
        }
        if (!broker.running()) {
            return BrokerStatus.STOPPED;
        }
        if (!NumismaticsIntegration.isAvailable()) {
            return BrokerStatus.NO_CURRENCY;
        }
        // Money off, or the Brokers' own switch off (#111): either way no Broker trades, and the
        // readout says the same thing for both.
        if (!com.thee.the_e.market.Economy.brokers()) {
            return BrokerStatus.MONEY_SHELVED;
        }
        return null;
    }

    // Called on the lazy tick so the dialogue answers a lever within a second instead of
    // making the player wait out a five-minute interval to find out why nothing happened.
    //
    // Deliberately narrow: it only ever sets a blocking status, or clears one that no longer
    // applies. It must not overwrite NOT_NEEDED or TRADED with IDLE, because those are the
    // findings of the last real scan and are the most useful thing on the readout.
    public static void refreshIdleStatus(MechanicalBrokerBlockEntity broker) {
        // BEFORE the blocking check, deliberately. Which settlement a Broker stands in is a
        // fact about WHERE IT IS, not about whether it can currently act, and resolving it
        // only inside serve() had two consequences reported from play: an unpowered or
        // redstone-held Broker never resolved one at all, and a working one still insisted
        // "No settlement in range" for up to a full scan interval after being placed. It is
        // also why this is not persisted — it is re-derived every second from the settlement
        // registry, so a stored copy could only ever be a staler answer to the same question.
        refreshServingName(broker);

        BrokerStatus blocking = blockingStatus(broker);
        if (blocking != null) {
            if (broker.status() != blocking) {
                broker.setStatus(blocking, "");
                broker.notifyUpdate();
            }
        } else if (broker.status() == BrokerStatus.ARRESTED || broker.status() == BrokerStatus.STOPPED
                || broker.status() == BrokerStatus.NO_CURRENCY
                || broker.status() == BrokerStatus.MONEY_SHELVED) {
            broker.setStatus(BrokerStatus.IDLE, "");
            broker.notifyUpdate();
        }

        // Everything else the dialogue draws — the till, the card, how much is stored — is
        // derived state that nothing else pushes. See MechanicalBrokerBlockEntity.lastSynced*.
        broker.syncSummaryIfChanged();
    }

    // Resolved fresh rather than stored: a stored binding goes stale the moment a nearer
    // settlement is chartered or the serving one is removed, and would then have to be
    // repaired by hand. The deleted hall registry learned that the same way.
    private static void refreshServingName(MechanicalBrokerBlockEntity broker) {
        if (!(broker.getLevel() instanceof ServerLevel level)) {
            return;
        }
        broker.setServingName(MarketAccess
                .nearestTo(level.getServer(), level.dimension(), broker.getBlockPos())
                .map(Settlement::name)
                .orElse(""));
    }

    // ------------------------------------------------------------------------------------
    // One scan.

    public static void serve(MechanicalBrokerBlockEntity broker) {
        if (!(broker.getLevel() instanceof ServerLevel level)) {
            return;
        }
        BrokerStatus blocking = blockingStatus(broker);
        if (blocking != null) {
            finish(broker, blocking, "");
            return;
        }

        MinecraftServer server = level.getServer();
        // Resolved again here rather than trusting the lazy tick's copy: this one decides a
        // trade, and a name refreshed up to a second ago is a display value, not a party to a
        // transaction.
        Optional<Settlement> serving = MarketAccess.nearestTo(server, level.dimension(), broker.getBlockPos());
        if (serving.isEmpty()) {
            broker.setServingName("");
            finish(broker, BrokerStatus.NO_SETTLEMENT, "");
            return;
        }
        Settlement settlement = serving.get();
        broker.setServingName(settlement.name());

        // AT AN OUTPOST THE BROKER IS THE OWNER'S HANDS (thee 1.72.0, #116). An outpost trades
        // like a colony and has no colonists, so what a colony's workers do at its station - put
        // goods up for sale, carry deliveries away - its owner's Brokers do here. Nothing is
        // bought or sold in this step: it is one person moving their own goods on and off their
        // own shelf. The sale happens later, between the outpost and whoever buys.
        if (com.thee.the_e.outpost.Outposts.isOutpost(server, settlement.id())) {
            atOutpost(server, broker, settlement);
            return;
        }

        if (broker.mode() == BrokerMode.SELL) {
            sell(server, broker, settlement);
        } else {
            buy(server, broker, settlement);
        }
    }

    // SELL shelves the Broker's goods for sale at the outpost; BUY keeps the Broker topped up to
    // its target with the filtered good from what has arrived there. Only for a Broker placed by
    // somebody the outpost welcomes - anyone else's could not have been placed inside the claim,
    // and one that was there before the claim does nothing.
    private static void atOutpost(MinecraftServer server, MechanicalBrokerBlockEntity broker, Settlement outpost) {
        final com.thee.the_e.outpost.Outpost record =
                com.thee.the_e.outpost.OutpostData.get(server).byId(outpost.id());
        final UUID owner = broker.owner();
        if (record == null || owner == null || !record.welcomes(owner)) {
            finish(broker, BrokerStatus.NO_SETTLEMENT, "");
            return;
        }
        if (broker.mode() == BrokerMode.SELL) {
            final Item good = broker.vault().storedGood();
            if (good == Items.AIR) {
                finish(broker, broker.filteredItem() == Items.AIR ? BrokerStatus.NO_FILTER : BrokerStatus.EMPTY, "");
                return;
            }
            final int moved = com.thee.the_e.outpost.Outposts.shelve(server, outpost, broker.vault(), good,
                    broker.vault().countOf(good));
            if (moved <= 0) {
                finish(broker, BrokerStatus.SETTLEMENT_FULL, "");
                return;
            }
            final String detail = "put " + moved + " " + name(good) + " up for sale at " + outpost.name();
            finish(broker, BrokerStatus.TRADED, detail);
            log(server, broker, detail);
            return;
        }
        final Item good = broker.filteredItem();
        if (good == Items.AIR) {
            finish(broker, BrokerStatus.NO_FILTER, "");
            return;
        }
        final int shortfall = broker.buyTarget() - broker.vault().countOf(good);
        if (shortfall <= 0) {
            finish(broker, BrokerStatus.STOCKED, "");
            return;
        }
        final int moved = com.thee.the_e.outpost.Outposts.collect(server, outpost, broker.vault(), good, shortfall);
        if (moved <= 0) {
            finish(broker, BrokerStatus.NOT_NEEDED, "");
            return;
        }
        final String detail = "collected " + moved + " " + name(good) + " from " + outpost.name();
        finish(broker, BrokerStatus.TRADED, detail);
        log(server, broker, detail);
    }

    // ------------------------------------------------------------------------------------
    // Sell: the settlement takes what it is short of off the Broker's shelf and pays for it.

    private static void sell(MinecraftServer server, MechanicalBrokerBlockEntity broker, Settlement settlement) {
        // Banked first as well as last. A till left full from the previous scan would
        // otherwise cap this scan's payout: MarketTransaction.sell pays what fits and credits
        // only what it actually paid, so a full till means the settlement quietly keeps the
        // difference. Emptying it before the sale means that can only happen to a Broker with
        // no card at all, which is the case where the coins are visibly the player's to come
        // and collect.
        bankTakings(broker);

        Item good = broker.vault().storedGood();
        if (good == Items.AIR) {
            finish(broker, broker.filteredItem() == Items.AIR ? BrokerStatus.NO_FILTER : BrokerStatus.EMPTY, "");
            return;
        }

        int loadCap = CaravanService.doorstepLoadCap(server, settlement);
        int moved = 0;
        long paid = 0L;
        BrokerStatus ending = BrokerStatus.NOT_NEEDED;

        for (int pass = 0; pass < MAX_PASSES; pass++) {
            CaravanService.Appetite want = CaravanService.doorstepDemand(server, settlement, good);
            if (!want.any()) {
                break;
            }
            int amount = Math.min(Math.min(want.amount(), broker.vault().countOf(good)), loadCap);
            if (amount <= 0) {
                ending = BrokerStatus.EMPTY;
                break;
            }
            // Credited to whoever placed the block when the good is on the project bill, so
            // automating a delivery does not cost a player the standing that hand-delivering
            // it earns. Same call, same reasoning, as the deleted hall counter used.
            UUID owner = broker.owner();
            MarketTransaction.Outcome outcome = MarketTransaction.sell(server, settlement, broker.vault(),
                    good, amount, owner, owner == null ? null : broker.ownerName());
            if (!outcome.ok()) {
                ending = translate(outcome.result());
                break;
            }
            moved += outcome.moved();
            paid += outcome.spurs();
        }

        // The merchant leg, AFTER the settlement's own need is satisfied and never instead of
        // it. Order matters both ways round: the settlement's own bill deficit is what earns
        // the premium and vests the player's standing, so taking that first is what stops a
        // resale opportunity quietly downgrading a delivery the town actually needed - and
        // running it second means `doorstepDemand` has already been driven to zero, so the
        // two legs cannot both buy the same shortfall.
        MerchantLine resale = resell(server, broker, settlement, good);

        bankTakings(broker);

        if (moved > 0 || resale.moved() > 0) {
            String detail = describe(settlement, good, moved, paid, resale);
            finish(broker, BrokerStatus.TRADED, detail);
            log(server, broker, detail);
            return;
        }
        finish(broker, ending, "");
    }

    // What one merchant purchase actually moved, so the status line can name the buyer the
    // goods were bought FOR - which is the whole point of the leg and completely invisible
    // otherwise. A player watching a town buy four hundred lanterns it has no use for
    // deserves to be told where they are going.
    private record MerchantLine(int moved, long paid, String buyer) {
        static final MerchantLine NONE = new MerchantLine(0, 0L, "");
    }

    // One resale purchase per scan, deliberately - the same trickle the caravan scan keeps
    // to for the same reason. `resaleDemand` has already applied the route's own load ceiling
    // (which is the BULK one for a long haul, so a distant buyer really can be served by the
    // pallet), the reserve trim and the margin test, so nothing here re-decides any of that.
    // All this does is bound the purchase by what is physically in the vault.
    private static MerchantLine resell(MinecraftServer server, MechanicalBrokerBlockEntity broker,
            Settlement settlement, Item good) {
        CaravanService.Resale resale = CaravanService.resaleDemand(server, settlement, good);
        if (!resale.any()) {
            return MerchantLine.NONE;
        }
        int amount = Math.min(resale.amount(), broker.vault().countOf(good));
        if (amount <= 0) {
            return MerchantLine.NONE;
        }
        // sellAtStandardPrice, not sell: the settlement must not pay its own scarcity premium
        // on goods it is only passing through, and must not vest a bill contribution for
        // stock that is going on a wagon rather than into the project.
        UUID owner = broker.owner();
        MarketTransaction.Outcome outcome = MarketTransaction.sellAtStandardPrice(server, settlement,
                broker.vault(), good, amount, owner, owner == null ? null : broker.ownerName());
        if (!outcome.ok()) {
            // Deliberately NOT surfaced as the Broker's status. The doorstep leg's answer is
            // the one a player is asking about when they look at this block; a refused
            // speculative purchase - most often the treasury reserve biting - is the
            // settlement declining a bet, not the Broker failing.
            return MerchantLine.NONE;
        }
        return new MerchantLine(outcome.moved(), outcome.spurs(), resale.buyer());
    }

    private static String describe(Settlement settlement, Item good, int moved, long paid, MerchantLine resale) {
        StringBuilder out = new StringBuilder();
        if (moved > 0) {
            out.append(settlement.name()).append(" took ").append(moved).append(' ').append(name(good))
                    .append(" for ").append(DebugLog.spurs(paid));
        }
        if (resale.moved() > 0) {
            if (out.length() > 0) {
                out.append("; ");
            } else {
                out.append(settlement.name()).append(' ');
            }
            out.append("bought ").append(resale.moved()).append(' ').append(name(good))
                    .append(" for ").append(DebugLog.spurs(resale.paid()))
                    .append(" to resell to ").append(resale.buyer());
        }
        return out.toString();
    }

    // ------------------------------------------------------------------------------------
    // Buy: the Broker tops itself up to its target out of the settlement's surplus.

    // Public for test/BrokerScenario, which has no water wheel to turn one with.
    public static void buy(MinecraftServer server, MechanicalBrokerBlockEntity broker, Settlement settlement) {
        Item good = broker.filteredItem();
        if (good == Items.AIR) {
            finish(broker, BrokerStatus.NO_FILTER, "");
            return;
        }
        int shortfall = broker.buyTarget() - broker.vault().countOf(good);
        if (shortfall <= 0) {
            finish(broker, BrokerStatus.STOCKED, "");
            return;
        }
        // ONLY WHAT IS FOR SALE (thee 1.74.0, #111), the same answer the trade network gets: the
        // export target, not the whole shelf. The rest of what a station holds is the colony's own -
        // deliveries it has paid for on their way to its Warehouse, and goods its owner marked never
        // to be exported - and a Broker used to buy those too. It also keeps goods a colony paid its
        // request premium for from being bought back at the ordinary price once the request closes.
        final int forSale = CaravanService.doorstepSurplus(server, settlement, good).amount();
        if (forSale <= 0) {
            finish(broker, BrokerStatus.NO_STOCK, "");
            return;
        }
        // Capped at the settlement's own doorstep load, so one Broker cannot strip a shelf in
        // a single tick just because its target is large. It will come back next scan.
        int wanted = Math.min(Math.min(shortfall, forSale), CaravanService.doorstepLoadCap(server, settlement));

        // Possession of the card is the authorisation on this path — see BankBridge.accountOf
        // on why no player is consulted. Coins in the till are still spent first;
        // MarketTransaction only asks this resolver for the SHORTFALL they could not cover.
        java.util.function.LongFunction<UUID> account = spurs -> broker.account();

        int attempt = wanted;
        MarketTransaction.Outcome outcome = null;
        for (int step = 0; step < MAX_AFFORDABILITY_STEPS && attempt >= 1; step++) {
            outcome = MarketTransaction.buy(server, settlement, broker.vault(), good, attempt, account);
            if (outcome.ok() || outcome.result() != MarketTransaction.Result.PLAYER_CANNOT_AFFORD) {
                break;
            }
            attempt /= 2;
        }

        if (outcome == null || !outcome.ok()) {
            finish(broker, outcome == null ? BrokerStatus.NO_FUNDS : translate(outcome.result()), "");
            return;
        }

        String detail = "bought " + outcome.moved() + " " + name(good) + " from " + settlement.name()
                + " for " + DebugLog.spurs(outcome.spurs())
                + (outcome.fromCard() > 0L ? " (" + DebugLog.spurs(outcome.fromCard()) + " on card)" : "");
        // PART_FUNDED rather than TRADED when the order had to be trimmed, so a Broker that
        // is quietly buying eight at a time because it cannot afford sixty-four says so
        // instead of looking like it is working perfectly.
        finish(broker, outcome.moved() < wanted ? BrokerStatus.PART_FUNDED : BrokerStatus.TRADED, detail);
        log(server, broker, detail);
    }

    // ------------------------------------------------------------------------------------
    // Money plumbing.

    // Sweeps the Broker's till into its carded account.
    //
    // No spurs are created or destroyed: the coins are physically removed from the vault and
    // the same value is credited to the ledger, which is precisely what a Numismatics
    // Andesite Depositor does. Without a card this does nothing at all and the coins stay in
    // the till for a player to collect.
    //
    // The headroom check is not paranoia. BankAccount balances are ints, BankBridge.credit
    // refuses anything past Integer.MAX_VALUE, and the coins are destroyed by the withdrawal
    // BEFORE the credit — so banking more than an account can hold without checking first
    // would delete a player's money outright.
    private static void bankTakings(MechanicalBrokerBlockEntity broker) {
        UUID account = broker.account();
        if (account == null) {
            return;
        }
        long coins = broker.vault().coinValue();
        if (coins <= 0L) {
            return;
        }
        long headroom = Integer.MAX_VALUE - NumismaticsIntegration.accountBalance(account);
        long amount = Math.min(coins, headroom);
        if (amount <= 0L) {
            return;
        }
        if (!CoinPurse.withdraw(broker.vault(), amount)) {
            return;
        }
        NumismaticsIntegration.creditAccount(account, amount);
    }

    // ------------------------------------------------------------------------------------
    // Reporting.

    // MarketTransaction speaks from the PLAYER's point of view; a Broker is the player in
    // every one of these trades, so PLAYER_LACKS_GOODS means the vault is empty and
    // PLAYER_INVENTORY_FULL means it is full. The rename happens here so nothing downstream
    // of this class has to hold that inversion in its head.
    private static BrokerStatus translate(MarketTransaction.Result result) {
        return switch (result) {
            case OK -> BrokerStatus.TRADED;
            case NOT_TRADED_HERE -> BrokerStatus.NOT_TRADED;
            case NO_STOCK -> BrokerStatus.NO_STOCK;
            case NO_ROOM -> BrokerStatus.SETTLEMENT_FULL;
            case PLAYER_LACKS_GOODS -> BrokerStatus.EMPTY;
            case PLAYER_CANNOT_AFFORD -> BrokerStatus.NO_FUNDS;
            case SETTLEMENT_CANNOT_AFFORD -> BrokerStatus.SETTLEMENT_BROKE;
            case PLAYER_INVENTORY_FULL -> BrokerStatus.VAULT_FULL;
            case ECONOMY_SHELVED -> BrokerStatus.MONEY_SHELVED;
        };
    }

    private static void finish(MechanicalBrokerBlockEntity broker, BrokerStatus status, String detail) {
        broker.setStatus(status, detail);
        broker.notifyUpdate();
    }

    private static void log(MinecraftServer server, MechanicalBrokerBlockEntity broker, String detail) {
        DebugLog.log(server, DebugLog.Channel.BROKER,
                () -> "broker at " + broker.getBlockPos().toShortString() + ": " + detail);
    }

    private static String name(Item item) {
        return BuiltInRegistries.ITEM.getKey(item).getPath();
    }
}
