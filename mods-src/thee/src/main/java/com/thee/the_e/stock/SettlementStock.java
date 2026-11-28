package com.thee.the_e.stock;

import java.util.Map;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.settlement.Settlement;

import net.minecraft.world.item.Item;

// WHAT A SETTLEMENT HOLDS. The single seam every stock read and write in the mod goes
// through, and the only thing outside `colony/station` that touches a StationLedger.
//
// WHY THIS EXISTS RATHER THAN THE LEDGER IMPLEMENTING StockSource DIRECTLY: capacity is a
// property of the SETTLEMENT, not of the colony. `SettlementTier.inventoryCapacity` is what a
// tier is FOR — the survey is explicit that tier is an economic scale, "warehouse capacity and
// trade listings" — while the ledger is keyed by colony and a colony need not have a
// settlement bound to it at all. Putting capacity on the ledger meant either duplicating the
// tier onto it (two sources for one number) or dropping tier-scaled capacity entirely.
//
// So the ledger became a plain count store and capacity lives here, where both halves are in
// scope at once:
//
//     capacity = settlement tier capacity  +  stations x CAPACITY_PER_STATION
//
// Both terms earn their place. The tier term is the existing economic ladder, so upgrading
// still means holding more. The station term makes a SECOND station hut worth building for a
// reason other than geography, and it is the only capacity a ledger with no settlement bound
// has.
//
// THE FRESHNESS CLOCK CAME ALONG WITH THE STOCK, and that was not optional. Spoilage is a
// property of goods sitting on a shelf, so when the shelf moved from `Settlement.inventory`
// to the station ledger the clock had to move with it. PricingEngine's round-trip backstop —
// the thing that stops buying stale stock cheap and selling it straight back at the revived
// price — reads this clock on both legs of every quote. Leaving the clock on the settlement
// while the goods lived elsewhere would have had it measuring a shelf nothing was on.
public final class SettlementStock implements StockSource {

    // How many items ONE station hut adds to what a colony can hold for trade.
    //
    // Was on StationLedger, where it was the whole capacity. It is now a bonus on top of the
    // settlement's tier capacity, which is why the number did not need retuning: a tier-one
    // settlement with one station holds its tier's 8,192 plus this, rather than this alone.
    public static final int CAPACITY_PER_STATION = 4096;

    // "Nothing holds anything here." Replaces StockSource.NONE.
    //
    // Holds nothing, accepts nothing, and so can neither send nor receive — which is how
    // "this settlement has no store" is expressed as an object rather than as a null check at
    // every one of the forty-odd call sites. A null there would be forty chances to forget
    // one, and the symptom of forgetting would be a crash in a background tick with no player
    // present.
    //
    // A caller that needs to TELL a storeless settlement from an empty one asks
    // SettlementData.hasStation(). This object deliberately cannot be distinguished from a
    // ledger holding nothing, because to the mechanics of a trade it is not different.
    public static final SettlementStock NONE = new SettlementStock(null, null);

    @Nullable
    private final StationLedger ledger;
    @Nullable
    private final Settlement settlement;

    public SettlementStock(@Nullable StationLedger ledger, @Nullable Settlement settlement) {
        this.ledger = ledger;
        this.settlement = settlement;
    }

    public boolean exists() {
        return ledger != null;
    }

    // ---- StockSource -----------------------------------------------------------------

    @Override
    public int count(Item item) {
        return ledger == null ? 0 : ledger.count(item);
    }

    @Override
    public Map<Item, Integer> contents() {
        return ledger == null ? Map.of() : ledger.goods();
    }

    @Override
    public int deposit(Item item, int amount) {
        if (ledger == null || amount <= 0) {
            return 0;
        }
        // Clamped HERE rather than in the ledger, because this is the only place that knows
        // the capacity. The ledger's own credit() is unclamped on purpose: a second clamp
        // using a different capacity is how two stores start disagreeing about what fits.
        int accepted = Math.min(amount, remainingCapacity());
        return accepted <= 0 ? 0 : ledger.credit(item, accepted);
    }

    @Override
    public int withdraw(Item item, int amount) {
        return ledger == null ? 0 : ledger.debit(item, amount);
    }

    @Override
    public int remainingCapacity() {
        return Math.max(0, capacity() - totalStored());
    }

    @Override
    public String describe() {
        if (settlement != null) {
            return settlement.name();
        }
        return ledger == null ? "<no store>" : ledger.describe();
    }

    // ---- capacity --------------------------------------------------------------------

    public int totalStored() {
        return ledger == null ? 0 : ledger.totalStored();
    }

    // What a settlement can hold: a flat base, plus a slab per caravan station.
    //
    // THE BASE USED TO BE THE TIER'S CAPACITY, 8192 at outpost up to 131072 at township. Tier
    // is gone (2026-11-20), and this deliberately did NOT move to the town hall level with
    // everything else: capacity is about SHEDS, and the shed in this pack is the caravan
    // station. A colony that wants to hold more builds another station, which is a real
    // building placed in the world by a real Builder — the same answer the rest of this
    // layer gives to "how do I get more".
    //
    // 8192 is the old outpost figure, kept as the base so a settlement with one station holds
    // what a small one always did rather than suddenly dropping to a station's worth.
    private static final int BASE_CAPACITY = 8192;

    public int capacity() {
        if (ledger == null) {
            return 0;
        }
        return BASE_CAPACITY + ledger.stations().size() * CAPACITY_PER_STATION;
    }

    // ---- the freshness clock ---------------------------------------------------------

    // When this good was last wanted by someone. Absent means "no record" — treated as fresh
    // as of `fallback` rather than as infinitely stale, so a store with no clock yet does not
    // have its whole contents devalued the first time it is priced.
    public long freshnessTick(Item item, long fallback) {
        return ledger == null ? fallback : ledger.freshnessTick(item, fallback);
    }

    // Something left: a player bought it, or a caravan hauled it away.
    public void markFresh(Item item, long gameTime) {
        if (ledger != null) {
            ledger.markFresh(item, gameTime);
        }
    }

    // A good arriving onto an empty shelf starts its own clock. Restocking something already
    // sitting there does not — which is what stops a player refreshing dead stock by adding
    // to it.
    public void markFreshIfEmpty(Item item, long gameTime) {
        if (ledger != null && ledger.count(item) <= 0) {
            ledger.markFresh(item, gameTime);
        }
    }

    // Someone bought some: wind the spoilage clock PART of the way back to now, by however
    // much of the shelf they took. The reasoning for partial rather than a full reset is on
    // StationLedger.recoverFreshness, where the arithmetic is.
    public void recoverFreshness(Item item, double fraction, long gameTime) {
        if (ledger != null) {
            ledger.recoverFreshness(item, fraction, gameTime);
        }
    }

    // Debug only (`/settlement age`): winds every clock back so time-dependent behaviour can
    // be observed without running the ticks.
    public void ageFreshness(long ticks, long gameTime) {
        if (ledger != null) {
            ledger.ageFreshness(ticks, gameTime);
        }
    }
}
