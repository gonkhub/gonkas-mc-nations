package com.thee.the_e.market;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.market.MarketConfig.Defaults;
import com.thee.the_e.market.MarketConfig.ItemPrice;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;

import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Mth;
import net.minecraft.world.item.Item;

// The settlement price model (ECONOMY_DESIGN.md §6.3, §6.3a).
//
//   settlementMult = (1 + activityPriceWeight x (activityFactor - 1))
//                  x (1 + housingPriceWeight  x (housingFactor - 1))
//   mid    = base
//          x (onProjectBill ? projectMultiplier : 1)
//          x clamp( settlementMult x e^pressure, floor, ceil )
//          x staleness                 // markdown, outside the clamp
//          x famine                    // markup for FOOD only, outside the clamp
//   bid    = mid x (1 - spread/2)      // settlement pays the player
//   ask    = mid x (1 + spread/2)      // player pays the settlement
//
// SECOND PATCH (2026-07-29): "days of supply" — the stock-vs-demand `cover` term that used
// to sit where `settlementMult` is now — is GONE, on the user's explicit instruction to
// scrap it (alongside settlement "health", TreasuryService's now-removed healthFactor)
// rather than keep tuning it. What replaces it: a settlement's own busyness (activity, the
// same trade-volume figure that already drove passive income) and its population (same
// figure production/treasury already use) now nudge price directly, gently, within the same
// narrow clamp the old scarcity curve used. A project's active want is still the dominant
// signal (projectMultiplier, unchanged), and per-trade pressure still makes a big sale move
// the price and drift back over time (unchanged) — what is gone is the requirement that
// price also track an abstract stock/demand ratio nobody could see or reason about, and
// which (per CaravanService's own item-5 fix, same session) needed real care to keep from
// silently going wrong for low-volume goods. Pricing no longer needs that number at all;
// `demandPerDay` below still exists, but purely to scale how much one trade moves pressure
// (see `impactPerUnit`) — a bulk good and a rare good should still react proportionally.
//
// ---------------------------------------------------------------------------------------
// NO-ARBITRAGE IS A HARD INVARIANT, NOT A TUNING OUTCOME (added 2026-07-29, reconfirmed
// when the scarcity term above was removed in the second patch)
//
// The first version of this model was drained of its entire treasury by selling a single
// copper ingot to a settlement and buying it straight back, over and over, for +12 spurs a
// cycle. Two independent causes, both of which dwarfed the spread that was supposed to
// prevent exactly this:
//
//   1. An empty warehouse was infinitely scarce under the old `cover` term. `days = 0`
//      meant `scarcity = MAX_VALUE`, so stock 0 always paid the ceiling — and one unit
//      later it did not. The multiplier fell 2.5 -> 0.88 across a single item. Removing
//      `cover` from `mid()` entirely (this patch) does not reopen this — it deletes the
//      mechanism that caused it. `mid()` no longer depends on stock at all, only on
//      pressure and the (stock-independent) settlement multiplier above.
//   2. `impactPerUnit = tradeImpact / max(1, demand)` blew up for low-demand goods. At the
//      old baseline demand of 0.5/day that was 0.35 of log-space pressure **per unit**, so
//      one ingot moved the price by a further factor of e^-0.35 = 0.70. Still true, still
//      guarded the same way, unaffected by this patch.
//
// A spread of 0.25 buys an ask/bid ratio of only 1.29. Any per-unit price move larger than
// that is free money. So the property to preserve is:
//
//      ask(stock+1) > bid(stock)      for every item and every stock level
//
// It is defended twice over now (the stock-smoothing defence retired along with `cover` —
// there is no longer a stock=0 singularity to smooth, since nothing in `mid()` divides by a
// stock-derived quantity at all):
//
//   - A NARROW clamp (0.8..1.4) on the pressure-and-settlement-multiplier dynamic means the
//     whole range is bounded tightly, so a single unit's pressure nudge moves price only a
//     few percent, against a ~26% spread budget.
//   - `roundTripMargin` is the backstop: every bid is capped below what buying that same
//     unit back would cost at the state the sale leaves behind, and every ask is floored
//     above what selling it back would pay. That makes the invariant true *by
//     construction*, independent of every value above — including the settlement
//     multiplier, which does not vary within a single quote (activity/population are
//     settlement-level state, not per-unit), so it cannot itself introduce an adjacent-unit
//     gap the way the old per-stock `cover` term could.
//
// THE FAMINE MULTIPLIER (market.Famine) reads how hungry the colony's citizens are, from
// Minecolonies. Until 1.41.0 it was a function of thee's own food stock, and the quote
// evaluated it before and after the order so the backstop could defeat a sell-back. It no
// longer depends on stock at all, so the pre and post values are equal and it scales bid and
// ask together like the settlement multiplier; the pairing in quote() is kept but inert.
//
// The premium for goods a settlement is actively building with is an EXPLICIT multiplier
// keyed on the project bill, not something emergent from a demand ratio. Keying the premium
// directly on the bill means it is safe to be large: it cannot be arbitraged, because it
// does not depend on stock at all — trading against a settlement cannot change what its
// project needs.
//
// Bulk trades are priced marginally — each unit is priced against the pressure left by the
// previous one. Without it, one transaction of 1000 units would clear at the pre-trade
// price. It also means a bulk round trip is a sum of single-unit round trips, each of which
// loses money, so the invariant above covers bulk for free.
public final class PricingEngine {
    public enum Direction {
        // Player sells to the settlement; the settlement pays out.
        SELL_TO_SETTLEMENT,
        // Player buys from the settlement; the player pays.
        BUY_FROM_SETTLEMENT
    }

    // filled may be below requested: a sale is bounded by the settlement's remaining tier
    // capacity, a purchase by what it actually has in stock. `demandPerDay` stays purely to
    // scale trade impact (see the class header); `daysOfSupply` is gone with the pricing
    // term it used to describe.
    public record Quote(Item item, Direction direction, int requested, int filled,
            double total, double firstUnit, double lastUnit, double demandPerDay) {

        public boolean isEmpty() {
            return filled <= 0;
        }

        public double averageUnit() {
            return filled <= 0 ? 0.0D : total / filled;
        }
    }

    private PricingEngine() {
    }

    // Total daily demand for an item at a settlement: what its project burns, what
    // caravans are hauling out, WHAT ITS COLONY CANNOT SUPPLY ITSELF, plus a small baseline
    // so a good the current project simply does not use is a soft market rather than a
    // completely dead one.
    //
    // The colony term is the one MINECOLONIES-INTEGRATION.md calls "the single change that
    // makes `thee` the brain for inter-colony trade": a colony's unmet requests become real,
    // dynamically priced demand, so a Builder short of andesite raises the andesite price here
    // and somebody with andesite has a reason to haul it. It replaces what
    // MarketConfig.VillagerNeeds used to feed before the vanilla villagers were cut.
    //
    // Added rather than maxed, unlike the caravan scan's deficit. These are genuinely
    // CONCURRENT wants — a project burning stone and a Builder asking for stone both need
    // stone, and the market should read the sum — whereas the scan's deficits answer the same
    // question ("how much should arrive") from different angles and must not stack.
    public static double demandPerDay(MinecraftServer server, Settlement settlement, Item item, Defaults defaults) {
        // The simulated project's draw used to be the first term here. It is gone with the
        // project (2026-11-20); `colony` is the honest version of the same thing - what the
        // colony is actually requesting, per day, read off its own request list.
        double outflow = SettlementData.get(server).outflowPerDay(settlement.id(), item, defaults.outflowWindowDays());
        double colony = com.thee.the_e.colony.ColonyDemand.perDay(server, settlement, item);
        return outflow + colony + Math.max(0.0D, defaults.baselineDemandPerDay());
    }

    // Returns null when the item has no entry in the price table, which is how the market
    // says "this settlement does not deal in that".
    @Nullable
    public static Quote quote(MinecraftServer server, Settlement settlement, Item item, int quantity,
            Direction direction) {
        return quote(server, settlement, item, quantity, direction, true);
    }

    // The same quote with the project-bill premium optionally suppressed.
    //
    // ONE CALLER, AND A NARROW ONE: a settlement buying goods it does not need in order to
    // resell them elsewhere (CaravanService.resaleDemand). A settlement should not pay its
    // OWN project premium on goods it is only passing through.
    //
    // AND IT OTHERWISE WOULD, because the two questions "is this on my bill" and "am I short
    // of it" are answered by different figures that part company for long stretches.
    // onProjectBill() is `project.remaining(item) > 0` — true until the WHOLE BILL LINE is
    // delivered. What stops a settlement buying for itself is CaravanService.billDeficit,
    // a RATE target (a few days of consumption, `adequate x deficit_factor`), which is
    // satisfied far sooner. In between sits a wide band: the town has plenty for now, has
    // stopped buying any for itself, and its bill line is still open — so every unit it
    // bought purely to ship onward would carry the premium.
    //
    // The gap is not marginal. Measured live on TestBridge, whose crimson stem line stood at
    // 1289/1456, the same 220 units quoted at the same instant: 13.33/ea with the premium,
    // 5.33/ea without it. At 2.5x, essentially no resale would ever clear the margin test.
    //
    // SAFE FOR THE NO-ARBITRAGE INVARIANT, which is the only thing that matters about
    // touching this method. The premium is a CONSTANT factor across a quote — it does not
    // vary with stock, pressure or quantity — so it multiplies `here` and `after` identically
    // in both branches of the round-trip backstop below, exactly like `settlementMultiplier`.
    // Suppressing it therefore scales both sides of `bid < ask` by the same number and cannot
    // reorder them. (Contrast the old `cover` term, which was per-stock and could.) What it
    // does NOT do is let anyone buy cheap and sell dear at the same settlement: a merchant
    // purchase is a SELL_TO_SETTLEMENT at the un-premiumed rate, and buying it back out is a
    // BUY_FROM_SETTLEMENT that would be quoted at the premiumed rate — dearer, not cheaper.
    @Nullable
    public static Quote quote(MinecraftServer server, Settlement settlement, Item item, int quantity,
            Direction direction, boolean applyBillPremium) {
        MarketConfig config = MarketData.config();
        // Resolved through MarketData rather than read straight off the table: goods with
        // no curated price are valued from their recipes so a settlement can act as a trade
        // post for anything in the pack (§6.3c). Zero still means "not dealt in here".
        double base = MarketData.baseFor(item);
        if (base <= 0.0D || quantity <= 0) {
            return null;
        }

        Defaults defaults = config.defaults();
        double demand = demandPerDay(server, settlement, item, defaults);
        // One trade of a full day's demand moves price by roughly `tradeImpact` in log
        // space. Scaling off demand rather than a hand-set target means a bulk commodity
        // and a rare good react proportionally without per-item tuning.
        double impactPerUnit = defaults.tradeImpact() / Math.max(1.0D, demand);

        // ONE STORE. Resolved once per quote and reused for capacity, stock and the
        // spoilage clock — asking three times would let a background tick move goods between
        // the reads and produce a quote priced against a shelf that never existed.
        final com.thee.the_e.stock.SettlementStock stock =
                com.thee.the_e.settlement.SettlementData.get(server).stock(settlement);
        int filled = Math.min(quantity, direction == Direction.SELL_TO_SETTLEMENT
                ? stock.remainingCapacity()
                : stock.count(item));

        long gameTime = server.overworld().getGameTime();
        double pressure = settlement.tradePressure(item, gameTime, defaults.pressureHalfLifeTicks());
        boolean onBill = applyBillPremium && onProjectBill(server, settlement, item);

        // Settlement-level nudge (second patch): the replacement for the old stock/demand
        // "days of supply" curve. Reuses the exact activity and population figures
        // production/treasury already compute — not a duplicate calculation — so "how busy
        // is this place" and "how big is it" mean the same thing everywhere they show up.
        // Deliberately GENTLE (both weights default well under 1.0) and constant across
        // every unit in this quote, since neither factor is stock-dependent — that constancy
        // is exactly what keeps it from being able to reopen the round-trip exploit the way
        // the old per-stock `cover` term could (see class header).
        MarketConfig.Treasury treasuryCfg = config.treasury();
        double activityFactor = TreasuryService.activityFactor(settlement, treasuryCfg, gameTime);
        double housingFactor = treasuryCfg.housingFactor(TreasuryService.housing(server, settlement));
        double settlementMultiplier =
                Math.max(0.0D, 1.0D + defaults.activityPriceWeight() * (activityFactor - 1.0D))
                        * Math.max(0.0D, 1.0D + defaults.housingPriceWeight() * (housingFactor - 1.0D));

        // Spoilage (§6.3d). `now` is what the clock reads for this quote; `post` is what it
        // would read after the trade, which differs in the two cases where the trade itself
        // touches the clock — a purchase counts as outflow and refreshes it, and a sale
        // onto a shelf that was empty starts a new one. Both matter to the backstop below:
        // buying stale stock cheap and selling it back refreshed would otherwise be free
        // money, which is the same shape as the copper-ingot exploit in §6.3a.
        MarketConfig.Staleness spoil = config.staleness();
        long freshTick = stock.freshnessTick(item, gameTime);
        double staleNow = spoil.multiplierFor(gameTime - freshTick);
        // Selling onto a BARE shelf starts a new clock, so the goods that arrive are fresh.
        // Topping up a shelf that is already sitting there does not.
        double stalePostSale = stock.count(item) <= 0 ? 1.0D : staleNow;
        // A purchase winds the clock PART of the way back, in proportion to how much of the
        // shelf it took (§6.3d). The backstop is handed the state that recovery actually
        // leaves behind — computed for the WHOLE order, not per unit, because the sell-back
        // that the invariant has to defeat would happen after the entire purchase settled.
        // Using the post-order figure is the conservative choice and keeps the guarantee
        // exact: whatever the recovery rate is set to, buying and selling straight back
        // cannot come out ahead.
        double stalePostBuy = staleNow;
        if (direction == Direction.BUY_FROM_SETTLEMENT) {
            double recovery = spoil.recoveryFor(filled, stock.count(item));
            long postTick = freshTick + Math.round(Math.max(0L, gameTime - freshTick) * recovery);
            stalePostBuy = spoil.multiplierFor(gameTime - postTick);
        }

        // Famine (market.Famine): how hungry the colony's citizens are, read from
        // Minecolonies. Non-edible goods stay at 1.0 and price exactly as they did.
        //
        // The pre/post pairing below is kept, but since 1.41.0 all three values are equal:
        // the signal is citizen saturation, which no trade at this shelf moves, so there is
        // no post-trade state for it to differ in. A multiplier that is constant across the
        // trade scales bid and ask together and cannot open an arbitrage.
        double famineNow = Famine.isEdible(item) ? Famine.priceMultiplier(server, settlement) : 1.0D;
        double faminePostSale = famineNow;
        double faminePostBuy = famineNow;

        double halfSpread = defaults.spread() / 2.0D;
        double margin = Math.max(1.0D, defaults.roundTripMargin());

        double total = 0.0D;
        double firstUnit = 0.0D;
        double lastUnit = 0.0D;
        for (int unitIndex = 0; unitIndex < filled; unitIndex++) {
            // `mid()` no longer takes stock at all (second patch) — nothing left in it
            // depends on stock, only on pressure, the project-bill premium, staleness and
            // the settlement multiplier above, none of which a single unit's stock level
            // touches.
            double here = mid(base, defaults, pressure, onBill, staleNow, settlementMultiplier, famineNow);
            double unit;
            if (direction == Direction.SELL_TO_SETTLEMENT) {
                // Never pay more for a unit than it would cost to buy that same unit back
                // one instant later. `after` is priced at exactly the state this sale
                // leaves behind, so the round trip cannot come out ahead however the curve
                // above is tuned. This is the backstop described in the header.
                double after = mid(base, defaults, pressure - impactPerUnit,
                        onBill, stalePostSale, settlementMultiplier, faminePostSale);
                unit = Math.min(here * (1.0D - halfSpread), after * (1.0D + halfSpread) / margin);
            } else {
                double after = mid(base, defaults, pressure + impactPerUnit,
                        onBill, stalePostBuy, settlementMultiplier, faminePostBuy);
                unit = Math.max(here * (1.0D + halfSpread), after * (1.0D - halfSpread) * margin);
            }
            if (unitIndex == 0) {
                firstUnit = unit;
            }
            lastUnit = unit;
            total += unit;

            if (direction == Direction.SELL_TO_SETTLEMENT) {
                pressure -= impactPerUnit;
            } else {
                pressure += impactPerUnit;
            }
        }

        return new Quote(item, direction, quantity, filled, total, firstUnit, lastUnit, demand);
    }

    // ---- a sale, unit by unit (thee 1.65.0, #113) ---------------------------------------

    // What this settlement would pay for goods sold to it now, one unit at a time: the figures
    // quote() works out for SELL_TO_SETTLEMENT, kept apart so a caller can price each unit by a
    // rule of its own (caravan.Counter pays some units at ANOTHER colony's price) and still be
    // held to the round-trip backstop.
    //
    //   bid(unit, premium)  quote()'s price for that unit, with or without this settlement's own
    //                       request premium.
    //   ceiling(unit)       the most that unit may be paid whatever the rule: what buying it
    //                       straight back would cost at the state the sale leaves, over
    //                       round_trip_margin. bid() is never above it. ANYTHING A CALLER PAYS
    //                       FROM ANOTHER SOURCE MUST BE CAPPED TO IT, or selling here and buying
    //                       back here makes money - the copper-ingot exploit in the header.
    //
    // Units count from zero and each is priced at the pressure the ones before it left, as
    // quote() prices them; execute() then banks the same pressure for the whole sale.
    public record SaleCurve(double base, Defaults defaults, double pressure, double impactPerUnit, boolean onBill,
            double staleNow, double stalePostSale, double settlementMultiplier, double famine) {

        public double bid(int unit, boolean premium) {
            final double at = pressure - impactPerUnit * unit;
            final boolean bill = premium && onBill;
            final double halfSpread = defaults.spread() / 2.0D;
            final double here = mid(base, defaults, at, bill, staleNow, settlementMultiplier, famine);
            final double after = mid(base, defaults, at - impactPerUnit, bill, stalePostSale,
                    settlementMultiplier, famine);
            return Math.min(here * (1.0D - halfSpread),
                    after * (1.0D + halfSpread) / Math.max(1.0D, defaults.roundTripMargin()));
        }

        public double ceiling(int unit) {
            final double after = mid(base, defaults, pressure - impactPerUnit * (unit + 1), onBill, stalePostSale,
                    settlementMultiplier, famine);
            return after * (1.0D + defaults.spread() / 2.0D) / Math.max(1.0D, defaults.roundTripMargin());
        }
    }

    // Null when the item has no price, which is how quote() says "not dealt in here" too.
    @Nullable
    public static SaleCurve saleCurve(MinecraftServer server, Settlement settlement, Item item) {
        final MarketConfig config = MarketData.config();
        final double base = MarketData.baseFor(item);
        if (base <= 0.0D) {
            return null;
        }
        final Defaults defaults = config.defaults();
        final double demand = demandPerDay(server, settlement, item, defaults);
        final double impactPerUnit = defaults.tradeImpact() / Math.max(1.0D, demand);
        final com.thee.the_e.stock.SettlementStock stock = SettlementData.get(server).stock(settlement);
        final long gameTime = server.overworld().getGameTime();
        final double pressure = settlement.tradePressure(item, gameTime, defaults.pressureHalfLifeTicks());
        final MarketConfig.Treasury treasuryCfg = config.treasury();
        final double activityFactor = TreasuryService.activityFactor(settlement, treasuryCfg, gameTime);
        final double housingFactor = treasuryCfg.housingFactor(TreasuryService.housing(server, settlement));
        final double settlementMultiplier =
                Math.max(0.0D, 1.0D + defaults.activityPriceWeight() * (activityFactor - 1.0D))
                        * Math.max(0.0D, 1.0D + defaults.housingPriceWeight() * (housingFactor - 1.0D));
        final double staleNow = config.staleness().multiplierFor(gameTime - stock.freshnessTick(item, gameTime));
        // Goods landing on a bare shelf start a new clock, as in quote().
        final double stalePostSale = stock.count(item) <= 0 ? 1.0D : staleNow;
        final double famine = Famine.isEdible(item) ? Famine.priceMultiplier(server, settlement) : 1.0D;
        return new SaleCurve(base, defaults, pressure, impactPerUnit, onProjectBill(server, settlement, item),
                staleNow, stalePostSale, settlementMultiplier, famine);
    }

    // Quotes, then commits: moves the goods and banks the resulting price pressure.
    // Currency is intentionally not moved here — the coin side belongs to the settlement
    // trade menu (§8.2), which pays in Numismatics coins.
    @Nullable
    public static Quote execute(MinecraftServer server, Settlement settlement, Item item, int quantity,
            Direction direction) {
        Quote quote = quote(server, settlement, item, quantity, direction);
        if (quote == null || quote.isEmpty()) {
            return quote;
        }

        Defaults defaults = MarketData.config().defaults();
        double impact = defaults.tradeImpact() * quote.filled() / Math.max(1.0D, quote.demandPerDay());
        long gameTime = server.overworld().getGameTime();
        final com.thee.the_e.stock.SettlementStock stock =
                com.thee.the_e.settlement.SettlementData.get(server).stock(settlement);

        if (direction == Direction.SELL_TO_SETTLEMENT) {
            // Order matters: markFreshIfEmpty asks whether the shelf was bare, so it has to
            // run before the deposit that fills it. Goods arriving onto an empty shelf start
            // their own spoilage clock; topping up stock that is already sitting there does
            // not, which is what stops a player refreshing dead stock by adding to it.
            stock.markFreshIfEmpty(item, gameTime);
            stock.deposit(item, quote.filled());
            settlement.applyTradePressure(item, -impact, gameTime, defaults.pressureHalfLifeTicks());
        } else {
            // Recovery is computed BEFORE the withdrawal, because it is a share of the
            // shelf as it stood when the buyer walked up to it.
            double recovery = MarketData.config().staleness()
                    .recoveryFor(quote.filled(), stock.count(item));
            stock.withdraw(item, quote.filled());
            // A purchase winds the spoilage clock partly back rather than resetting it.
            //
            // Both extremes are wrong, and each was tried. A FULL reset let a player buy
            // spoiled stock cheap and sell it straight back at the revived price, so the
            // backstop had to hold the ask up and stale goods never actually became cheap
            // to buy — bid collapsed to 0.7 while ask sat at 7.2. NO reset let a player
            // park a stale pile as a permanent discount shelf, buying it down only as fast
            // as it decayed. Proportional recovery gives the behaviour that was actually
            // wanted: clearing a market revives it, nibbling at it barely moves the price.
            stock.recoverFreshness(item, recovery, gameTime);
            settlement.applyTradePressure(item, impact, gameTime, defaults.pressureHalfLifeTicks());
        }
        return quote;
    }

    // Is the COLONY actually asking for this item?
    //
    // This replaced `onProjectBill` when the simulated build project was deleted
    // (2026-11-20). The question is the same one and the answer is now a real one: a
    // Minecolonies colony keeps an open request list — its Builders' materials, its workers'
    // tools, its kitchens' food — and `ColonyDemand` reads it. A settlement whose colony is
    // mid-build pays a premium for exactly what the build needs, and that is no longer a
    // number `thee` invented; it is what the colony is standing there waiting for.
    //
    // STILL SAFE TO BE LARGE, for the same reason the bill version was: selling a settlement
    // 500 coal does not reduce what its colony has REQUESTED. A request is closed by being
    // delivered to the colony's own warehouse by its own Couriers, not by a trade at the
    // market. So this factor cannot be moved by trading against it.
    public static boolean onProjectBill(MinecraftServer server, Settlement settlement, Item item) {
        return com.thee.the_e.colony.ColonyDemand.outstanding(server, settlement, item) > 0;
    }

    // Stock-independent per-unit BUY (ask) price — the same math as quote()'s first unit,
    // but never clamped by what the settlement actually holds.
    //
    // NOTHING CALLS THIS TODAY, and that is deliberate rather than an oversight. Both of its
    // callers were cut: the Township production-slot "expedite" purchase (2026-08-22) and
    // patron orders (2026-08-23). It is kept because the question it answers is the awkward
    // one to reconstruct — "what would this settlement charge for one, stock aside" — and
    // any future feature that prices goods a settlement does NOT have yet needs exactly it:
    // quote() would return an empty fill for precisely the item being asked about.
    //
    // Do not wire it back into anything as a tidy-up. Returns 0 for an item with no
    // price-table entry, the same "not dealt in here" convention quote() uses.
    public static double unitBuyPrice(MinecraftServer server, Settlement settlement, Item item) {
        double base = MarketData.baseFor(item);
        if (base <= 0.0D) {
            return 0.0D;
        }
        MarketConfig config = MarketData.config();
        Defaults defaults = config.defaults();
        double demand = demandPerDay(server, settlement, item, defaults);
        double impactPerUnit = defaults.tradeImpact() / Math.max(1.0D, demand);
        long gameTime = server.overworld().getGameTime();
        double pressure = settlement.tradePressure(item, gameTime, defaults.pressureHalfLifeTicks());
        boolean onBill = onProjectBill(server, settlement, item);
        MarketConfig.Treasury treasuryCfg = config.treasury();
        double activityFactor = TreasuryService.activityFactor(settlement, treasuryCfg, gameTime);
        double housingFactor = treasuryCfg.housingFactor(TreasuryService.housing(server, settlement));
        double settlementMultiplier =
                Math.max(0.0D, 1.0D + defaults.activityPriceWeight() * (activityFactor - 1.0D))
                        * Math.max(0.0D, 1.0D + defaults.housingPriceWeight() * (housingFactor - 1.0D));
        MarketConfig.Staleness spoil = config.staleness();
        final com.thee.the_e.stock.SettlementStock stock =
                com.thee.the_e.settlement.SettlementData.get(server).stock(settlement);
        long freshTick = stock.freshnessTick(item, gameTime);
        double staleNow = spoil.multiplierFor(gameTime - freshTick);
        double halfSpread = defaults.spread() / 2.0D;
        double margin = Math.max(1.0D, defaults.roundTripMargin());
        // Famine applies here too: bread ordered from a starving colony costs what bread costs
        // there.
        double famine = Famine.isEdible(item) ? Famine.priceMultiplier(server, settlement) : 1.0D;
        double here = mid(base, defaults, pressure, onBill, staleNow, settlementMultiplier, famine);
        double after = mid(base, defaults, pressure + impactPerUnit, onBill, staleNow,
                settlementMultiplier, famine);
        return Math.max(here * (1.0D + halfSpread), after * (1.0D - halfSpread) * margin);
    }

    // The mid price: what the good is worth here, before the spread is applied to either
    // side. Both bid and ask are derived from this same number, which is what makes the
    // spread an actual spread rather than two independently drifting curves.
    //
    // No `stock` parameter (second patch) — nothing here depends on it any more. The old
    // stock-vs-demand `cover`/`scarcity` term is gone; `settlementMultiplier` (activity x
    // population, computed once per quote in the caller) has taken its place inside the
    // same clamp.
    private static double mid(double base, Defaults defaults, double pressure, boolean onBill,
            double staleMultiplier, double settlementMultiplier, double famineMultiplier) {
        double dynamic = Mth.clamp(Math.exp(pressure) * settlementMultiplier,
                defaults.floorMultiplier(), defaults.ceilingMultiplier());
        double demandPremium = onBill ? Math.max(1.0D, defaults.projectMultiplier()) : 1.0D;
        // Spoilage sits OUTSIDE the clamp on purpose. It is not a supply signal competing
        // for room inside the band — it is a markdown on the whole valuation, and it has to
        // be able to take a good well below the floor a merely over-supplied one bottoms
        // out at.
        //
        // The famine multiplier is outside it for the mirror-image reason: it is a markUP on
        // the whole valuation, and a settlement with nothing to eat has to be able to price
        // food far above the ceiling a merely under-supplied one tops out at. That is the
        // difference between "this village would like more bread" and "this village is
        // starving", and the 1.4 ceiling cannot express the second at all.
        return base * demandPremium * dynamic * Mth.clamp(staleMultiplier, 0.0D, 1.0D)
                * Math.max(1.0D, famineMultiplier);
    }
}
