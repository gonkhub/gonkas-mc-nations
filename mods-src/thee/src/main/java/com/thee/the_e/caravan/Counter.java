package com.thee.the_e.caravan;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongUnaryOperator;

import com.thee.the_e.colony.ColonyDemand;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.market.CoinPurse;
import com.thee.the_e.market.Economy;
import com.thee.the_e.market.MarketConfig;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.market.NumismaticsIntegration;
import com.thee.the_e.market.PricingEngine;
import com.thee.the_e.market.TreasuryService;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.stock.StationStats;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

// THE COUNTER (thee 1.65.0, gonkhub/gonkas-mc-nations#113): any player sells goods to the colony
// they are standing in and is paid on the spot.
//
//   - PAID FROM THE COLONY'S OWN BANK. A colony can only pay out what it has earned, so there is
//     no item that can be farmed into spurs without end. The one exception is the mint below.
//   - THE GOODS LAND AS STATION STOCK. They are for sale to the network at once and never reach
//     the Warehouse unless the colony itself asks for them (StationLedger.counterHeld).
//   - ONE BUDGET. The owner sets spurs a day (StationLedger.counterBudget); zero closes it.
//   - THE PRICE COMES FROM THE NETWORK, less transit, less the colony's margin - worked out unit
//     by unit in lot() below.
//
// WHAT A UNIT IS WORTH. In this order, as far as each runs:
//   1. THIS colony is asking for it (its own requests and orders, less what is already coming):
//      its own bid, request premium and all, less the margin.
//   2. A colony this one can reach is asking for it and can pay: what that colony would pay,
//      less the freight and transit fees of getting it there, less the margin. Best payer first,
//      and less whatever this station already holds for sale, which serves those needs first.
//   3. Nobody is asking: this colony's plain bid less counter_margin_unwanted. That is most of
//      the price gone, on purpose - it is what keeps a day's budget from going on oak leaves.
//
// AND NEVER MORE THAN PricingEngine.SaleCurve.ceiling. Step 2 pays a price from another colony's
// book, and the Mechanical Broker can buy out of this colony's stock at this colony's price. With
// no ceiling, buying here and selling straight back here would pay the difference every time,
// out of the colony's budget, with no goods added to the world. The ceiling makes a round trip
// at one colony lose money whatever the far colony is paying.
//
// THE MARGIN an owner sets by hand replaces counter_margin only. The unwanted margin is never
// lower than the config's: the junk filter is not something a setting can switch off.
//
// NEW MONEY (thee 1.66.0, #115). When the seller is a STRANGER to the colony and the goods are
// ones the colony itself is asking for (step 1), mint_fraction of their price is created and paid
// to the seller ON TOP: the colony pays what it would have paid anyway and the stranger gets
// about a fifth more. The subsidy buys a better price, never a fatter margin. It counts against
// the colony's mint_daily_cap, the same tally its sales to other colonies use
// (TradeNetworkData.mint), and it stays under the ceiling like everything else here.
//   - Not for a member of the colony: an owner with a build queued would sell his own colony his
//     own iron, be paid from his own bank, and keep the new money.
//   - Not for goods a FAR colony is asking for (step 2): those mint when they get there
//     (Economy.settleSale), and would otherwise mint twice.
//
// NO MINECOLONIES AND NO NUMISMATICS TYPES. Who may sell, where, and whether they are a stranger
// is CounterNetwork's question; the coins are paid through `pay`, so a scenario can run all of
// this with neither mod.
public final class Counter {

    public enum Result {
        OK,
        // Money is switched off (#11).
        ECONOMY_SHELVED,
        NO_STATION,
        // The owner's budget is zero.
        CLOSED,
        // No price, or it is money.
        NOT_DEALT_IN,
        NO_GOODS,
        NO_ROOM,
        // Today's budget, or the colony's bank, is used up.
        BUDGET_SPENT,
        // The lot comes to less than one spur.
        WORTHLESS
    }

    // `filled` of `requested` would be bought: the colony pays `total` spurs and `mint` more are
    // created for the seller. `wanted` of them are priced as goods somebody is asking for, and
    // `forColony` of those are for this colony itself.
    public record Quote(Result result, Item item, int requested, int filled, long total, long mint, int wanted,
            int forColony) {
        public boolean ok() {
            return result == Result.OK;
        }

        static Quote refused(Result why, Item item, int requested) {
            return new Quote(why, item, requested, 0, 0L, 0L, 0, 0);
        }
    }

    // `spurs` came out of the colony's bank and `minted` were created; the seller got both.
    public record Sale(Result result, int moved, long spurs, long minted, int wanted) {
        public boolean ok() {
            return result == Result.OK;
        }

        public static Sale refused(Result why) {
            return new Sale(why, 0, 0L, 0L, 0);
        }
    }

    // One line of a colony's wanted board (#114): goods somebody it can reach is asking for, what
    // its counter pays a stranger for the first of them as a percentage of the normal price, and
    // how many are asked for.
    public record Wanted(Item item, int percent, int units) {
    }

    private static final long TICKS_PER_DAY = 24_000L;
    // Kinds of goods looked at for one board.
    private static final int BOARD_CANDIDATES = 128;

    private Counter() {
    }

    public static long day(long gameTime) {
        return gameTime / TICKS_PER_DAY;
    }

    // Spurs a day this colony's counter may spend: the owner's figure, or the pack's default
    // until they set one.
    //
    // AN OUTPOST'S COUNTER IS SHUT UNTIL ITS OWNER SETS ONE (1.72.0, #116; the user's ruling,
    // 2026-12-12: "shut until set"). Its bank is coins its owner put there by hand to pay for
    // their own orders, and a default would spend them on whatever a passer-by was carrying.
    public static long budget(StationLedger ledger) {
        if (ledger.counterBudget() >= 0L) {
            return ledger.counterBudget();
        }
        return ledger.isOutpost() ? 0L : Math.max(0L, MarketData.config().economy().counterBudget());
    }

    // What the counter can still pay out today: the rest of the budget, or the bank if smaller.
    public static long budgetLeft(Settlement colony, StationLedger ledger, long gameTime) {
        return Math.max(0L, Math.min(budget(ledger) - ledger.counterSpent(day(gameTime)), colony.treasury()));
    }

    // A stack the counter will take: plain goods. Anything carrying its own data - damage, an
    // enchantment, a name, contents - would go on the ledger as a bare count and come off it as a
    // new item, which is a free repair for a worn tool and the loss of everything in a full box.
    public static boolean sellable(ItemStack stack) {
        return !stack.isEmpty() && stack.isComponentsPatchEmpty() && !isMoney(stack.getItem());
    }

    private static boolean isMoney(Item item) {
        return NumismaticsIntegration.isAvailable() && CoinPurse.isCoin(item);
    }

    public static int sellableCount(Container goods, Item item) {
        int total = 0;
        for (int slot = 0; slot < goods.getContainerSize(); slot++) {
            final ItemStack stack = goods.getItem(slot);
            if (stack.is(item) && sellable(stack)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    // A quote for a member of the colony: no new money.
    public static Quote quote(MinecraftServer server, SettlementData data, Settlement colony, Item item, int count,
            long gameTime) {
        return quote(server, data, colony, item, count, gameTime, false);
    }

    // `stranger`: the seller is not one of this colony's own people, so goods it asked for mint.
    public static Quote quote(MinecraftServer server, SettlementData data, Settlement colony, Item item, int count,
            long gameTime, boolean stranger) {
        if (!Economy.enabled()) {
            return Quote.refused(Result.ECONOMY_SHELVED, item, count);
        }
        final StationLedger ledger = data.ledgerForSettlement(colony.id());
        if (ledger == null || !ledger.hasStation()) {
            return Quote.refused(Result.NO_STATION, item, count);
        }
        if (budget(ledger) <= 0L) {
            return Quote.refused(Result.CLOSED, item, count);
        }
        if (count <= 0) {
            return Quote.refused(Result.NO_GOODS, item, count);
        }
        if (isMoney(item)) {
            return Quote.refused(Result.NOT_DEALT_IN, item, count);
        }
        final PricingEngine.SaleCurve curve = PricingEngine.saleCurve(server, colony, item);
        if (curve == null) {
            return Quote.refused(Result.NOT_DEALT_IN, item, count);
        }
        final long left = budgetLeft(colony, ledger, gameTime);
        if (left <= 0L) {
            return Quote.refused(Result.BUDGET_SPENT, item, count);
        }
        final int units = Math.min(count, data.stock(colony).remainingCapacity());
        if (units <= 0) {
            return Quote.refused(Result.NO_ROOM, item, count);
        }

        final int own = Math.min(units, ownNeed(server, data, colony, item));
        final List<double[]> remote = units > own
                ? remoteNeeds(server, data, colony, ledger, item, units - own) : List.of();
        final Lot lot = lot(curve, units, own, remote, ledger, left,
                com.thee.the_e.festival.Festivals.multiplier(server, colony, gameTime));
        if (lot.filled() <= 0) {
            return Quote.refused(Result.BUDGET_SPENT, item, count);
        }
        final long payout = (long) Math.floor(lot.total());
        if (payout <= 0L) {
            return Quote.refused(Result.WORTHLESS, item, count);
        }
        // Never at an outpost (#116): what it asks for is an order its owner typed, not a
        // shortage, and paying new money for that would let an owner and a friend make spurs.
        final long mint = !stranger || ledger.isOutpost() ? 0L : TradeNetworkData.get(server).mintRoom(colony.id(),
                (long) Math.floor(lot.mintable()), MarketData.config().economy().mintDailyCap(), gameTime);
        return new Quote(Result.OK, item, count, lot.filled(), payout, mint, lot.wanted(),
                Math.min(own, lot.filled()));
    }

    // A sale worked out and not yet rounded: `filled` units for `total` spurs from the bank, with
    // up to `mintable` more that may be created for a stranger.
    private record Lot(int filled, double total, int wanted, double mintable) {
    }

    // Prices `units` one at a time, until `left` spurs are spent: the first `own` as goods this
    // colony asks for, then through `remote` ({spurs a unit, units}, best first, used up as it
    // goes), then as goods nobody asks for.
    //
    // `festival` multiplies every price while the colony holds a fair (#133, festival/Festivals):
    // 1 otherwise. Still under the ceiling, and still paid out of `left`. The new money a stranger
    // may be paid is worked out on the price without it, so a fair creates no more than any day.
    private static Lot lot(PricingEngine.SaleCurve curve, int units, int own, List<double[]> remote,
            StationLedger ledger, long left, double festival) {
        final MarketConfig.Economy config = MarketData.config().economy();
        final double margin = ledger.counterMargin() >= 0 ? ledger.counterMargin() / 100.0D
                : clamp01(config.counterMargin());
        final double unwantedMargin = Math.max(margin, clamp01(config.counterMarginUnwanted()));
        final double mintFraction = Math.max(0.0D, config.mintFraction());

        double total = 0.0D;
        double mintable = 0.0D;
        int filled = 0;
        int wanted = 0;
        int at = 0;
        for (int unit = 0; unit < units; unit++) {
            double price;
            boolean asked = true;
            if (unit < own) {
                price = curve.bid(unit, true) * (1.0D - margin);
            } else {
                while (at < remote.size() && remote.get(at)[1] < 1.0D) {
                    at++;
                }
                if (at < remote.size()) {
                    price = remote.get(at)[0] * (1.0D - margin);
                    remote.get(at)[1] -= 1.0D;
                } else {
                    price = curve.bid(unit, false) * (1.0D - unwantedMargin);
                    asked = false;
                }
            }
            final double ceiling = curve.ceiling(unit);
            final double everyday = Math.max(0.0D, Math.min(price, ceiling));
            price = Math.max(0.0D, Math.min(price * festival, ceiling));
            // FLOOR, as MarketTransaction pays: rounding never favours the seller.
            if (Math.floor(total + price) > left) {
                break;
            }
            total += price;
            filled++;
            if (asked) {
                wanted++;
            }
            if (unit < own) {
                // New money sits on top of the price and under the same ceiling.
                mintable += Math.max(0.0D, Math.min(everyday * mintFraction, ceiling - price));
            }
        }
        return new Lot(filled, total, wanted, mintable);
    }

    // A sale by a member of the colony: no new money.
    public static Sale sell(MinecraftServer server, SettlementData data, Settlement colony, Container goods,
            LongUnaryOperator pay, Item item, int count, long gameTime) {
        return sell(server, data, colony, goods, pay, item, count, gameTime, false);
    }

    // Sells up to `count` plain `item` out of `goods` to `colony`. `pay` is handed every spur the
    // seller is due, the colony's and the minted, and pays them; the colony is charged its part
    // whatever `pay` does with it.
    public static Sale sell(MinecraftServer server, SettlementData data, Settlement colony, Container goods,
            LongUnaryOperator pay, Item item, int count, long gameTime, boolean stranger) {
        final int have = sellableCount(goods, item);
        if (have <= 0) {
            return Sale.refused(Result.NO_GOODS);
        }
        final Quote quote = quote(server, data, colony, item, Math.min(count, have), gameTime, stranger);
        if (!quote.ok()) {
            return Sale.refused(quote.result());
        }
        final StationLedger ledger = data.ledgerForSettlement(colony.id());
        final int moving = quote.filled();
        final long payout = quote.total();

        // Every check is behind us: from here nothing can refuse, so nothing is left half done.
        remove(goods, item, moving);
        // Shelves the goods and banks the price pressure the curve assumed.
        PricingEngine.execute(server, colony, item, moving, PricingEngine.Direction.SELL_TO_SETTLEMENT);
        if (quote.forColony() > 0) {
            // What the colony itself asked for is an arrival like any other: it goes on to the
            // Warehouse, counts off its orders, and is remembered so the scan does not order it
            // again while it walks there.
            CaravanService.rememberDelivery(colony.id(), item, quote.forColony(), gameTime);
            TradeNetwork.countOffOrders(data, colony, item, quote.forColony());
        }
        ledger.holdAtCounter(item, moving - quote.forColony());

        colony.addTreasury(-payout);
        ledger.counterSpend(day(gameTime), payout);
        StationStats.spent(data, colony.id(), payout);
        StationStats.received(data, colony.id(), item, moving);
        TreasuryService.recordTrade(colony, payout, gameTime);
        final long minted = quote.mint() <= 0L ? 0L : TradeNetworkData.get(server).mint(colony.id(), quote.mint(),
                MarketData.config().economy().mintDailyCap(), gameTime);
        pay.applyAsLong(payout + minted);
        return new Sale(Result.OK, moving, payout, minted, quote.wanted());
    }

    // Counter stock the colony itself has come to ask for stops being held, so the Station Hands
    // carry it in. Run by the station's own pass, which is when the colony is awake to want it.
    public static void releaseForColony(MinecraftServer server, SettlementData data, Settlement colony,
            StationLedger ledger) {
        for (Item item : List.copyOf(ledger.counterHeldAll().keySet())) {
            final int held = ledger.counterHeld(item);
            if (held <= 0) {
                continue;
            }
            final int need = ownNeed(server, data, colony, item);
            if (need > 0) {
                ledger.releaseFromCounter(item, Math.min(held, need));
            }
        }
    }

    // ---- the wanted board (thee 1.66.0, #114) -------------------------------------------

    // What this colony's counter is paying for goods somebody is asking for, best first, at most
    // `most` lines. Priced as the first unit sold by a stranger, whatever is left of the budget:
    // the board says what the colony wants, and the panel beside it says whether it can pay.
    public static List<Wanted> board(MinecraftServer server, SettlementData data, Settlement colony, int most) {
        final StationLedger ledger = data.ledgerForSettlement(colony.id());
        if (!Economy.enabled() || ledger == null || !ledger.hasStation()) {
            return List.of();
        }
        final Set<Item> candidates = new LinkedHashSet<>();
        asksFor(candidates, server, colony);
        for (Settlement other : TradeNetwork.reachable(server, data, colony)) {
            if (data.hasStation(other)) {
                asksFor(candidates, server, other);
            }
        }
        final List<Wanted> out = new ArrayList<>();
        for (Item item : candidates) {
            if (isMoney(item)) {
                continue;
            }
            final PricingEngine.SaleCurve curve = PricingEngine.saleCurve(server, colony, item);
            if (curve == null) {
                continue;
            }
            final int own = ownNeed(server, data, colony, item);
            final List<double[]> remote = remoteNeeds(server, data, colony, ledger, item, 1);
            double units = own;
            for (double[] entry : remote) {
                units += entry[1];
            }
            if (units < 1.0D) {
                continue;
            }
            final Lot first = lot(curve, 1, Math.min(1, own), remote, ledger, Long.MAX_VALUE,
                    com.thee.the_e.festival.Festivals.multiplier(server, colony, server.overworld().getGameTime()));
            out.add(new Wanted(item, (int) Math.round(100.0D * (first.total() + first.mintable()) / curve.base()),
                    (int) Math.min(Integer.MAX_VALUE, Math.round(units))));
        }
        out.sort((a, b) -> a.percent() != b.percent() ? Integer.compare(b.percent(), a.percent())
                : Integer.compare(b.units(), a.units()));
        return out.size() > most ? List.copyOf(out.subList(0, most)) : out;
    }

    // The goods `colony` is asking for, by the item each request names. A request for "any
    // planks" or "food" names one of them, and that one stands for it.
    private static void asksFor(Set<Item> into, MinecraftServer server, Settlement colony) {
        for (ColonyIntegration.Want want : ColonyDemand.wants(server, colony)) {
            if (into.size() >= BOARD_CANDIDATES) {
                return;
            }
            if (want.item() != null && want.item() != Items.AIR && want.count() > 0) {
                into.add(want.item());
            }
        }
    }

    // ---- who is asking ------------------------------------------------------------------

    // How many of `item` this colony is asking for and has not got coming: its citizens'
    // requests, its players' orders and its luxuries, each less what already covers it.
    static int ownNeed(MinecraftServer server, SettlementData data, Settlement colony, Item item) {
        int wanted = 0;
        for (ColonyIntegration.Want want : ColonyDemand.wants(server, colony)) {
            if (want.wants(item)) {
                wanted += Math.max(0, want.count() - CaravanService.covered(data, colony, want));
            }
        }
        return wanted;
    }

    // ONE TICK'S MEMO of what each colony is short of and how each pair is joined, on the rule
    // ColonyDemand's own memo follows. A look at a full pack or a pass over every board asks the
    // same (colony, item) and the same (colony, colony) many times over, and neither answer can
    // change inside a tick in a way that matters here. Server thread only.
    private record Short(UUID colony, Item item) {
    }

    private record Pair(UUID from, UUID to) {
    }

    private static final Map<Short, Integer> DEFICITS = new HashMap<>();
    private static final Map<Pair, Optional<List<Settlement>>> PATHS = new HashMap<>();
    private static long memoTick = Long.MIN_VALUE;

    // For the test harness, where what a colony asks for changes inside one tick.
    public static void clearMemo() {
        DEFICITS.clear();
        PATHS.clear();
    }

    private static void freshMemo(MinecraftServer server) {
        final long now = server.overworld().getGameTime();
        if (now != memoTick) {
            DEFICITS.clear();
            PATHS.clear();
            memoTick = now;
        }
    }

    // {spurs a unit after transit, how many units} for each colony this one can reach that is
    // asking for `item` and can pay for it, best first.
    private static List<double[]> remoteNeeds(MinecraftServer server, SettlementData data, Settlement colony,
            StationLedger ledger, Item item, int most) {
        freshMemo(server);
        final double transitFee = Math.max(0.0D, MarketData.config().economy().transitFee());
        final List<double[]> out = new ArrayList<>();
        for (Settlement other : TradeNetwork.reachable(server, data, colony)) {
            if (!data.hasStation(other)) {
                continue;
            }
            final int need = DEFICITS.computeIfAbsent(new Short(other.id(), item),
                    key -> CaravanService.colonyDeficit(server, other, item));
            if (need <= 0) {
                continue;
            }
            final List<Settlement> path = PATHS.computeIfAbsent(new Pair(colony.id(), other.id()),
                    key -> Optional.ofNullable(TradeNetwork.path(server, data, colony, other))).orElse(null);
            if (path == null) {
                continue;
            }
            final PricingEngine.Quote bid = PricingEngine.quote(server, other, item, Math.min(need, most),
                    PricingEngine.Direction.SELL_TO_SETTLEMENT);
            if (bid == null || bid.isEmpty()) {
                continue;
            }
            final long goods = Math.round(bid.total());
            final long freight = MarketData.config().caravanStaging().freight(goods, TradeNetwork.pathDistance(path));
            final long fees = Math.round(goods * transitFee) * Math.max(0, path.size() - 2);
            // A colony that cannot pay for the load is not a buyer, however much it asks for.
            if (!other.canPay(goods + freight + fees)) {
                continue;
            }
            // Priced on as much as could be sold to it now; good for all it is asking for.
            final double net = (bid.total() - freight - fees) / bid.filled();
            if (net > 0.0D) {
                out.add(new double[] {net, need});
            }
        }
        out.sort((a, b) -> Double.compare(b[0], a[0]));
        // What this station already holds for sale fills the best of those first: the counter
        // does not buy a second load for an order its own shelf can cover.
        double onHand = Math.max(0, Math.min(ledger.count(item), ledger.exportTarget(item)));
        for (double[] entry : out) {
            if (onHand <= 0.0D) {
                break;
            }
            final double used = Math.min(onHand, entry[1]);
            entry[1] -= used;
            onHand -= used;
        }
        return out;
    }

    private static void remove(Container goods, Item item, int count) {
        int remaining = count;
        for (int slot = 0; slot < goods.getContainerSize() && remaining > 0; slot++) {
            final ItemStack stack = goods.getItem(slot);
            if (!stack.is(item) || !sellable(stack)) {
                continue;
            }
            final int taken = Math.min(remaining, stack.getCount());
            stack.shrink(taken);
            goods.setItem(slot, stack.isEmpty() ? ItemStack.EMPTY : stack);
            remaining -= taken;
        }
        goods.setChanged();
    }

    private static double clamp01(double value) {
        return Math.max(0.0D, Math.min(1.0D, value));
    }
}
