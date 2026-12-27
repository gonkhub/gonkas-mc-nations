package com.thee.the_e.market;

import com.thee.the_e.settlement.Settlement;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

// A complete settlement trade: price it, move the goods, move the coins
// (ECONOMY_DESIGN.md §6.3, §4C).
//
// This is the server half of the settlement trade menu. The menu is a view over this;
// nothing here knows or cares about screens, which is what lets the whole money path be
// exercised headlessly against a chest instead of only with a client session open.
//
// Written against Container so the counterparty may be a player inventory, a chest, or
// anything else — the same code path either way.
public final class MarketTransaction {
    public enum Result {
        OK,
        NOT_TRADED_HERE,
        NO_STOCK,
        NO_ROOM,
        PLAYER_LACKS_GOODS,
        PLAYER_CANNOT_AFFORD,
        SETTLEMENT_CANNOT_AFFORD,
        PLAYER_INVENTORY_FULL,
        // Money is shelved (#11, MarketConfig.Economy): colonies hold no treasury to pay a
        // player from, so coin trade with a colony is off in both directions until it returns.
        ECONOMY_SHELVED
    }

    // `spurs` is the whole bill either way; `fromCard` is how much of it a Numismatics bank
    // account covered rather than coins, and is 0 for every sale and for any purchase paid
    // entirely in cash. Carried out to callers because money leaving a bank account with no
    // stack disappearing from an inventory is otherwise invisible — the player has to be
    // told, and only the caller knows how to tell them.
    public record Outcome(Result result, int moved, long spurs, long fromCard) {
        public boolean ok() {
            return result == Result.OK;
        }
    }

    private static final Outcome FAILED(Result result) {
        return new Outcome(result, 0, 0L, 0L);
    }

    private MarketTransaction() {
    }

    // Player sells goods to the settlement and is paid in coins.
    public static Outcome sell(MinecraftServer server, Settlement settlement, Container purse,
            Item item, int count) {
        return sell(server, settlement, purse, item, count, null);
    }

    // `contributor` earns standing when the good is one the settlement's project still wants —
    // null for headless and operator paths, which have no player to credit. Standing is only
    // for goods actually NEEDED: selling a hub its ten-thousandth cobblestone is trade, not
    // contribution, and a board that counted it would rank whoever dumped the most junk.
    public static Outcome sell(MinecraftServer server, Settlement settlement, Container purse,
            Item item, int count, @org.jetbrains.annotations.Nullable ServerPlayer contributor) {
        return sell(server, settlement, purse, item, count,
                contributor == null ? null : contributor.getUUID(),
                contributor == null ? null : contributor.getName().getString());
    }

    // Same trade, credited to a contributor identified by id and name rather than by a live
    // ServerPlayer. The Mechanical Broker needs this: an automated sale happens whether or not
    // the hall's owner is online, and crediting nobody would make automating your deliveries
    // silently cost you your standing on the board — the one thing that would push players
    // straight back to the counter. The name is passed alongside the id for the same reason
    // Standing denormalizes it: the board renders client-side, where a UUID cannot be resolved.
    public static Outcome sell(MinecraftServer server, Settlement settlement, Container purse,
            Item item, int count, @org.jetbrains.annotations.Nullable java.util.UUID contributorId,
            @org.jetbrains.annotations.Nullable String contributorName) {
        return sell(server, settlement, purse, item, count, contributorId, contributorName, true);
    }

    // A settlement buying goods it does NOT need, at the price it would pay for a good that
    // is not on its bill at all — the merchant leg of broker.BrokerTradeService, justified by
    // demand at some OTHER settlement it can reach (CaravanService.resaleDemand).
    //
    // Two things are suppressed together here, and they are the same decision seen from two
    // sides. The PREMIUM goes, because a settlement should not pay its own scarcity markup on
    // goods it is only passing through — see PricingEngine.quote's overload for why that is
    // safe for the no-arbitrage invariant. The CONTRIBUTION goes with it, because a bill
    // contribution is a claim on a project that these goods are not going to be built into:
    // they are going on a wagon. Crediting standing for stock bought at the un-premiumed rate
    // and immediately exported would pay a player twice for a delivery the project never got.
    //
    // Everything else is the ordinary sale path, unchanged and deliberately so: same spread,
    // same marginal bulk pricing, same roundTripMargin backstop, same tier capacity, same
    // treasury bound, same gear locker, same freshness clock.
    public static Outcome sellAtStandardPrice(MinecraftServer server, Settlement settlement,
            Container purse, Item item, int count,
            @org.jetbrains.annotations.Nullable java.util.UUID contributorId,
            @org.jetbrains.annotations.Nullable String contributorName) {
        return sell(server, settlement, purse, item, count, contributorId, contributorName, false);
    }

    private static Outcome sell(MinecraftServer server, Settlement settlement, Container purse,
            Item item, int count, @org.jetbrains.annotations.Nullable java.util.UUID contributorId,
            @org.jetbrains.annotations.Nullable String contributorName, boolean applyBillPremium) {
        if (!Economy.enabled()) {
            return FAILED(Result.ECONOMY_SHELVED);
        }
        PricingEngine.Quote quote = PricingEngine.quote(server, settlement, item, count,
                PricingEngine.Direction.SELL_TO_SETTLEMENT, applyBillPremium);
        if (quote == null) {
            return FAILED(Result.NOT_TRADED_HERE);
        }
        if (quote.isEmpty()) {
            return FAILED(Result.NO_ROOM);
        }

        // Read BEFORE the sale: PricingEngine.execute does not change the bill, but the draw
        // that follows a delivery can, and "was this wanted when I sold it" is the honest
        // question.
        boolean onBill = applyBillPremium && PricingEngine.onProjectBill(server, settlement, item);
        int available = countItem(purse, item);
        int moving = Math.min(quote.filled(), available);
        if (moving <= 0) {
            return FAILED(Result.PLAYER_LACKS_GOODS);
        }

        // Re-quote at the amount actually being moved, so the payout matches the goods.
        PricingEngine.Quote finalQuote = PricingEngine.quote(server, settlement, item, moving,
                PricingEngine.Direction.SELL_TO_SETTLEMENT, applyBillPremium);
        if (finalQuote == null || finalQuote.isEmpty()) {
            return FAILED(Result.NO_ROOM);
        }
        // FLOOR, not round. Rounding must never favour the player, because a fractional
        // edge repeated a thousand times is a money printer. A good worth 0.6 spurs sold
        // one at a time used to pay a whole spur each — a 67% overpay, and strictly better
        // than selling the same goods in bulk, which is exactly backwards. See §6.3e.
        long payout = (long) Math.floor(finalQuote.total());

        // Check every precondition before mutating anything — a half-applied trade that
        // took goods without paying would be far worse than a refused one.
        if (!settlement.canPay(payout)) {
            return FAILED(Result.SETTLEMENT_CANNOT_AFFORD);
        }

        // Item 5: set aside any actual stack carrying real component data (enchantments,
        // trims, attribute modifiers, whatever a pack layers on) BEFORE it is generically
        // shrunk away below. The plain count ledger still gets the full `moving` added by
        // PricingEngine.execute() exactly as before — this is a side channel holding a
        // SUBSET of that count, not a replacement for it.
        captureGear(settlement, purse, item, moving);
        removeItem(purse, item, moving);
        // Consolidated, not plain deposit() - reported live: repeated small sales left the
        // player holding growing loose stacks of spurs/bevels/cogs that never combined into
        // higher denominations, because plain deposit() only minimises the NEW amount, never
        // the total already sitting in the purse. See CoinPurse.depositConsolidated.
        long unpaid = CoinPurse.depositConsolidated(purse, payout);
        long actuallyPaid = payout - unpaid;

        PricingEngine.execute(server, settlement, item, moving, PricingEngine.Direction.SELL_TO_SETTLEMENT);
        if (contributorId != null && onBill) {
            // Held against the project rather than paid now - it vests when the project
            // completes. See SettlementProject.Contribution.
            settlement.recordBillContribution(contributorId,
                    contributorName == null ? "?" : contributorName, actuallyPaid, false);
        }
        settlement.addTreasury(-actuallyPaid);
        EconomyBook.note(EconomyBook.Flow.BROKER_SOLD, actuallyPaid);
        TreasuryService.recordTrade(settlement, actuallyPaid, server.overworld().getGameTime());
        return new Outcome(Result.OK, moving, actuallyPaid, 0L);
    }

    // Player buys goods from the settlement, paying in coins.
    public static Outcome buy(MinecraftServer server, Settlement settlement, Container purse,
            Item item, int count) {
        // Cast because the player and account-resolver overloads below both accept a bare
        // null. The player one is the right default: a caller with no payer has no card.
        return buy(server, settlement, purse, item, count, (ServerPlayer) null);
    }

    // Same purchase, with a `payer` whose Numismatics bank card may cover what the coins in
    // `purse` cannot. Null for the headless and operator paths: a chest can physically hold a
    // card, but a card is a credential and there is nobody there for the account to authorise.
    //
    // COINS FIRST, card for the shortfall. Two reasons it is that way round and not the
    // reverse: a purchase that coins alone could pay behaves EXACTLY as it did before this
    // existed, so nothing about the cash economy changes for a player who never crafts a
    // card; and physical currency stays the thing you spend, with the account as the reserve
    // behind it rather than a way to stop carrying coins at all.
    //
    // No money is created here. The account is a ledger and the settlement treasury is a
    // ledger, so a card payment moves spurs between two of them — exactly as a coin payment
    // burns the item and credits the treasury. See §6.3f on why that symmetry matters.
    public static Outcome buy(MinecraftServer server, Settlement settlement, Container purse,
            Item item, int count, @org.jetbrains.annotations.Nullable ServerPlayer payer) {
        return buy(server, settlement, purse, item, count,
                shortfall -> NumismaticsIntegration.payingAccount(payer, shortfall));
    }

    // The same purchase, with the choice of account handed to the caller rather than looked
    // up from a player's pockets.
    //
    // Added for the Mechanical Broker (broker/BrokerTradeService), which has no player at
    // all: its account comes off a card sitting in a slot, and the "which of my cards should
    // pay" question payingAccount answers does not arise when there is exactly one. The
    // resolver is handed the SHORTFALL rather than the whole bill because that is the only
    // number an account has to be able to cover — coins are still spent first, for both the
    // reasons the player path spends them first, and a fully-cash purchase never looks at
    // the bank at all. Returning null from the resolver means "no account can cover this",
    // which is what refuses the trade.
    public static Outcome buy(MinecraftServer server, Settlement settlement, Container purse,
            Item item, int count, java.util.function.LongFunction<java.util.UUID> accountForShortfall) {
        if (!Economy.enabled()) {
            return FAILED(Result.ECONOMY_SHELVED);
        }
        PricingEngine.Quote quote = PricingEngine.quote(server, settlement, item, count,
                PricingEngine.Direction.BUY_FROM_SETTLEMENT);
        if (quote == null) {
            return FAILED(Result.NOT_TRADED_HERE);
        }
        if (quote.isEmpty()) {
            return FAILED(Result.NO_STOCK);
        }

        // CEIL, for the mirror of the reason payouts floor — and this side was worse than
        // an overpay. Anything asking under half a spur rounded to a cost of ZERO, so a
        // stick (asking ~0.42) could be taken one at a time, for nothing, until the shelf
        // was bare. Ceiling also guarantees every purchase costs at least one spur.
        long cost = (long) Math.ceil(quote.total());

        // Decide the whole payment before touching anything. `fromCard` is what the loose
        // coins fall short by, and payingAccount() answers null both when there is no usable
        // card and when the shortfall is zero — so a fully-cash purchase never looks at the
        // bank at all.
        long fromCard = Math.max(0L, cost - CoinPurse.totalSpurs(purse));
        java.util.UUID account = fromCard <= 0L ? null : accountForShortfall.apply(fromCard);
        if (fromCard > 0L && account == null) {
            return FAILED(Result.PLAYER_CANNOT_AFFORD);
        }
        if (!hasRoomFor(purse, item, quote.filled())) {
            return FAILED(Result.PLAYER_INVENTORY_FULL);
        }

        // Card first, because a refused charge leaves nothing to undo. The coin withdrawal
        // that follows is already known to be affordable — the shortfall was measured from
        // that same container a moment ago — so the refund below is a safety net for an
        // impossible case rather than an expected path.
        if (fromCard > 0L && !NumismaticsIntegration.chargeAccount(account, fromCard)) {
            return FAILED(Result.PLAYER_CANNOT_AFFORD);
        }
        if (!CoinPurse.withdraw(purse, cost - fromCard)) {
            NumismaticsIntegration.refundAccount(account, fromCard);
            return FAILED(Result.PLAYER_CANNOT_AFFORD);
        }
        PricingEngine.execute(server, settlement, item, quote.filled(), PricingEngine.Direction.BUY_FROM_SETTLEMENT);
        giveItem(purse, item, quote.filled());
        settlement.addTreasury(cost);
        EconomyBook.note(EconomyBook.Flow.BROKER_BOUGHT, cost);
        TreasuryService.recordTrade(settlement, cost, server.overworld().getGameTime());
        return new Outcome(Result.OK, quote.filled(), cost, fromCard);
    }

    // Copies aside up to `count` units of `item` that carry real component data, so a
    // villager (or a later buyer) can get the actual stack back rather than a blank
    // reconstruction (item 5). Skipped entirely for anything that is not gear — most goods
    // are fungible commodities with nothing worth preserving, and checking components on
    // every ore/stone/food sale would be pure overhead for no benefit.
    //
    // Gear's vanilla max stack size is 1, so in practice this almost always finds at most
    // one stack of one unit — but it is written to cope with a modded stack size regardless.
    private static void captureGear(Settlement settlement, Container purse, Item item, int count) {
        if (!GearGoods.isGear(item) || count <= 0) {
            return;
        }
        int remaining = count;
        for (int slot = 0; slot < purse.getContainerSize() && remaining > 0; slot++) {
            ItemStack stack = purse.getItem(slot);
            if (!stack.is(item) || stack.isComponentsPatchEmpty()) {
                continue;
            }
            int take = Math.min(remaining, stack.getCount());
            for (int i = 0; i < take; i++) {
                ItemStack single = stack.copy();
                single.setCount(1);
                settlement.addGear(single);
            }
            remaining -= take;
        }
    }

    private static int countItem(Container container, Item item) {
        int total = 0;
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            if (stack.is(item)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    private static void removeItem(Container container, Item item, int count) {
        int remaining = count;
        for (int slot = 0; slot < container.getContainerSize() && remaining > 0; slot++) {
            ItemStack stack = container.getItem(slot);
            if (!stack.is(item)) {
                continue;
            }
            int taken = Math.min(remaining, stack.getCount());
            stack.shrink(taken);
            container.setItem(slot, stack.isEmpty() ? ItemStack.EMPTY : stack);
            remaining -= taken;
        }
        container.setChanged();
    }

    // canPlaceItem is consulted here and in giveItem below, and both are a no-op for every
    // caller that predates the Mechanical Broker: Container.canPlaceItem defaults to true,
    // and a player inventory and a chest both accept
    // anything anywhere. It is load-bearing for the Broker, whose one container is two
    // sections — goods slots and a coin till (broker/BrokerVault) — and which would
    // otherwise have goods delivered into its till and its coins scattered through its goods
    // slots by a purchase, breaking the one-good invariant the whole block is built on.
    private static boolean hasRoomFor(Container container, Item item, int count) {
        int room = 0;
        ItemStack prototype = new ItemStack(item);
        int maxStack = prototype.getMaxStackSize();
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            if (!container.canPlaceItem(slot, prototype)) {
                continue;
            }
            if (stack.isEmpty()) {
                room += maxStack;
            } else if (stack.is(item)) {
                room += Math.max(0, stack.getMaxStackSize() - stack.getCount());
            }
            if (room >= count) {
                return true;
            }
        }
        return false;
    }

    private static void giveItem(Container container, Item item, int count) {
        int remaining = count;
        ItemStack prototype = new ItemStack(item);
        for (int slot = 0; slot < container.getContainerSize() && remaining > 0; slot++) {
            ItemStack stack = container.getItem(slot);
            if (stack.is(item) && stack.getCount() < stack.getMaxStackSize()) {
                int room = Math.min(remaining, stack.getMaxStackSize() - stack.getCount());
                stack.grow(room);
                container.setItem(slot, stack);
                remaining -= room;
            }
        }
        for (int slot = 0; slot < container.getContainerSize() && remaining > 0; slot++) {
            if (!container.canPlaceItem(slot, prototype)) {
                continue;
            }
            if (container.getItem(slot).isEmpty()) {
                ItemStack stack = new ItemStack(item);
                int room = Math.min(remaining, stack.getMaxStackSize());
                stack.setCount(room);
                container.setItem(slot, stack);
                remaining -= room;
            }
        }
        container.setChanged();
    }
}
