package com.thee.the_e.caravan;

import java.util.ArrayList;
import java.util.List;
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

// THE COUNTER (thee 1.65.0, gonkhub/gonkas-mc-nations#113): any player sells goods to the colony
// they are standing in and is paid on the spot.
//
//   - PAID FROM THE COLONY'S OWN BANK. Nothing is created here, so there is no item that can be
//     farmed into spurs without end: a colony can only pay out what it has earned.
//   - THE GOODS LAND AS STATION STOCK. They are for sale to the network at once and never reach
//     the Warehouse unless the colony itself asks for them (StationLedger.counterHeld).
//   - ONE BUDGET. The owner sets spurs a day (StationLedger.counterBudget); zero closes it.
//   - THE PRICE COMES FROM THE NETWORK, less transit, less the colony's margin - worked out unit
//     by unit in quote() below.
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
// NO MINECOLONIES AND NO NUMISMATICS TYPES. Who may sell, and where, is CounterNetwork's
// question; the coins are paid through `pay`, so a scenario can run all of this with neither mod.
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

    // `filled` of `requested` would be bought for `total` spurs; `wanted` of them are priced as
    // goods somebody is asking for, and `forColony` of those are for this colony itself.
    public record Quote(Result result, Item item, int requested, int filled, long total, int wanted, int forColony) {
        public boolean ok() {
            return result == Result.OK;
        }

        static Quote refused(Result why, Item item, int requested) {
            return new Quote(why, item, requested, 0, 0L, 0, 0);
        }
    }

    public record Sale(Result result, int moved, long spurs, int wanted) {
        public boolean ok() {
            return result == Result.OK;
        }
    }

    private static final long TICKS_PER_DAY = 24_000L;

    private Counter() {
    }

    public static long day(long gameTime) {
        return gameTime / TICKS_PER_DAY;
    }

    // Spurs a day this colony's counter may spend: the owner's figure, or the pack's default
    // until they set one.
    public static long budget(StationLedger ledger) {
        return ledger.counterBudget() >= 0L ? ledger.counterBudget()
                : Math.max(0L, MarketData.config().economy().counterBudget());
    }

    // What the counter can still pay out today: the rest of the budget, or the bank if smaller.
    public static long budgetLeft(Settlement colony, StationLedger ledger, long gameTime) {
        return Math.max(0L, Math.min(budget(ledger) - ledger.counterSpent(day(gameTime)), colony.treasury()));
    }

    // A stack the counter will take: plain goods. Anything carrying its own data - damage, an
    // enchantment, a name, contents - would go on the ledger as a bare count and come off it as a
    // new item, which is a free repair for a worn tool and the loss of everything in a full box.
    public static boolean sellable(ItemStack stack) {
        return !stack.isEmpty() && stack.isComponentsPatchEmpty()
                && !(NumismaticsIntegration.isAvailable() && CoinPurse.isCoin(stack.getItem()));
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

    public static Quote quote(MinecraftServer server, SettlementData data, Settlement colony, Item item, int count,
            long gameTime) {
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
        if (NumismaticsIntegration.isAvailable() && CoinPurse.isCoin(item)) {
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

        final MarketConfig.Economy config = MarketData.config().economy();
        final double margin = ledger.counterMargin() >= 0 ? ledger.counterMargin() / 100.0D
                : clamp01(config.counterMargin());
        final double unwantedMargin = Math.max(margin, clamp01(config.counterMarginUnwanted()));

        final int own = Math.min(units, ownNeed(server, data, colony, item));
        final List<double[]> remote = units > own
                ? remoteNeeds(server, data, colony, ledger, item, units - own) : List.of();

        double total = 0.0D;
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
            price = Math.max(0.0D, Math.min(price, curve.ceiling(unit)));
            // FLOOR, as MarketTransaction pays: rounding never favours the seller.
            if (Math.floor(total + price) > left) {
                break;
            }
            total += price;
            filled++;
            if (asked) {
                wanted++;
            }
        }
        if (filled <= 0) {
            return Quote.refused(Result.BUDGET_SPENT, item, count);
        }
        final long payout = (long) Math.floor(total);
        if (payout <= 0L) {
            return Quote.refused(Result.WORTHLESS, item, count);
        }
        return new Quote(Result.OK, item, count, filled, payout, wanted, Math.min(own, filled));
    }

    // Sells up to `count` plain `item` out of `goods` to `colony`. `pay` is handed the spurs and
    // pays the seller; the colony is charged all of it whatever `pay` does with it.
    public static Sale sell(MinecraftServer server, SettlementData data, Settlement colony, Container goods,
            LongUnaryOperator pay, Item item, int count, long gameTime) {
        final int have = sellableCount(goods, item);
        if (have <= 0) {
            return new Sale(Result.NO_GOODS, 0, 0L, 0);
        }
        final Quote quote = quote(server, data, colony, item, Math.min(count, have), gameTime);
        if (!quote.ok()) {
            return new Sale(quote.result(), 0, 0L, 0);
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
        pay.applyAsLong(payout);
        return new Sale(Result.OK, moving, payout, quote.wanted());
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

    // {spurs a unit after transit, how many units} for each colony this one can reach that is
    // asking for `item` and can pay for it, best first.
    private static List<double[]> remoteNeeds(MinecraftServer server, SettlementData data, Settlement colony,
            StationLedger ledger, Item item, int most) {
        final double transitFee = Math.max(0.0D, MarketData.config().economy().transitFee());
        final List<double[]> out = new ArrayList<>();
        for (Settlement other : TradeNetwork.reachable(server, data, colony)) {
            if (!data.hasStation(other)) {
                continue;
            }
            final int need = CaravanService.colonyDeficit(server, other, item);
            if (need <= 0) {
                continue;
            }
            final List<Settlement> path = TradeNetwork.path(server, data, colony, other);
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
            final double net = (double) (goods - freight - fees) / bid.filled();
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
