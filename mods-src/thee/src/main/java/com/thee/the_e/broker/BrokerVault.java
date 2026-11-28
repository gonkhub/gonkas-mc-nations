package com.thee.the_e.broker;

import java.util.function.Predicate;

import com.thee.the_e.market.CoinPurse;
import com.thee.the_e.market.NumismaticsIntegration;

import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

// The Mechanical Broker's storage: one good, and the money it is traded for.
//
// A REAL SLOTTED CONTAINER, deliberately, even though nothing shows these slots to a
// player. The whole settlement money path — MarketTransaction, CoinPurse, PricingEngine's
// callers — has been written against net.minecraft.world.Container since the day it was
// built, precisely so the counterparty could be something other than a player. A bulk
// "2048 iron ingots" integer would have been tidier to render and would have meant
// reimplementing every one of those against a second, parallel storage model, on the money
// path, for a cosmetic gain. Slots cost nothing here because they are never drawn.
//
// TWO SECTIONS, ONE CONTAINER. Slots [0, GOODS_SLOTS) hold the filtered good; the rest hold
// Numismatics coin. They have to share a Container because MarketTransaction takes exactly
// one `purse` and moves both goods and coins through it. Keeping them apart inside that one
// container is what canPlaceItem is for — and it only works because CoinPurse.deposit and
// MarketTransaction.giveItem were taught to respect canPlaceItem when this block was built.
// That change is a no-op for every previous caller (Container.canPlaceItem defaults to true,
// and a player inventory or a chest accepts anything), and without it a payout would
// scatter coins through the goods slots and a purchase would land goods in the till.
//
// ONE GOOD AT A TIME is the invariant the filter enforces: see acceptsGood. A vault holding
// two item types could not report "1,240 / 2,048 Iron Ingot" honestly, and the sell leg
// would have to pick one of them to offer.
public class BrokerVault extends SimpleContainer {
    // 32 slots of 64 is 2,048 units of an ordinary stackable good — a bit over three
    // stacks per settlement tier's worth of typical bill demand, which is enough buffer
    // that a Broker fed by one belt is never the bottleneck, and small enough that it is
    // not a warehouse in its own right.
    public static final int GOODS_SLOTS = 32;
    // Eight, which is one slot row less the card slot beside it, so the dialogue can draw
    // the till and the card the Broker banks it into on the same line. Coins consolidate to
    // the largest denomination on every payout (CoinPurse.depositConsolidated), so this holds
    // far more spurs than eight slots sounds like.
    public static final int COIN_SLOTS = 8;
    public static final int SIZE = GOODS_SLOTS + COIN_SLOTS;

    // What the vault is allowed to hold, asked fresh every time rather than cached: the
    // filter can change between two inserts, and a stale copy would accept the wrong good.
    private final Predicate<ItemStack> goodsFilter;

    public BrokerVault(Predicate<ItemStack> goodsFilter) {
        super(SIZE);
        this.goodsFilter = goodsFilter;
    }

    public static boolean isGoodsSlot(int slot) {
        return slot >= 0 && slot < GOODS_SLOTS;
    }

    public static boolean isCoinSlot(int slot) {
        return slot >= GOODS_SLOTS && slot < SIZE;
    }

    // Currency is never goods (ECONOMY_DESIGN.md §6.3f, CoinPurse.isCoin). A Broker filtered
    // to a coin would have a settlement buying money with money at a derived rate that has no
    // reason to equal its face value, minting or burning spurs on every scan — the exact
    // failure the deleted hall counter guarded against with its own goods filter.
    //
    // Guarded, because CoinPurse loads Numismatics classes. Without Numismatics there is no
    // coin to mistake a good for, and no trade for the Broker to run either.
    public static boolean isCurrency(ItemStack stack) {
        return NumismaticsIntegration.isAvailable() && CoinPurse.isCoin(stack);
    }

    @Override
    public boolean canPlaceItem(int slot, ItemStack stack) {
        if (stack.isEmpty()) {
            return true;
        }
        if (isCoinSlot(slot)) {
            return isCurrency(stack);
        }
        return !isCurrency(stack) && goodsFilter.test(stack);
    }

    // The single good this vault holds, or AIR when it is empty. Derived rather than stored:
    // a cached copy would have to be repaired every time a hopper, an arm, a trade or a
    // player's shift-click emptied the last slot, and one missed path leaves the block
    // claiming to hold something it does not.
    public Item storedGood() {
        for (int slot = 0; slot < GOODS_SLOTS; slot++) {
            ItemStack stack = getItem(slot);
            if (!stack.isEmpty()) {
                return stack.getItem();
            }
        }
        return net.minecraft.world.item.Items.AIR;
    }

    public int storedCount() {
        int total = 0;
        for (int slot = 0; slot < GOODS_SLOTS; slot++) {
            total += getItem(slot).getCount();
        }
        return total;
    }

    public int countOf(Item item) {
        int total = 0;
        for (int slot = 0; slot < GOODS_SLOTS; slot++) {
            ItemStack stack = getItem(slot);
            if (stack.is(item)) {
                total += stack.getCount();
            }
        }
        return total;
    }

    public boolean goodsEmpty() {
        return storedGood() == net.minecraft.world.item.Items.AIR;
    }

    // Capacity in units of the good currently held, which is NOT a constant: gear stacks to
    // one, so a Broker filtered to a diamond pickaxe holds 32 of them and not 2,048. Asked
    // of the filter's own prototype when the vault is empty, so the dialogue can show a
    // sensible ceiling before the first shipment arrives.
    //
    // With nothing to ask about at all, answers the ordinary-stackable ceiling rather than
    // one-per-slot. It is the nominal figure a player configuring an empty Broker is shown,
    // and it is what the buy target is clamped against — answering 32 there would silently
    // pin a brand-new Broker's target to 32 the first time anything touched it, and it would
    // stay pinned after a filter was set.
    public int capacityFor(Item item) {
        if (item == net.minecraft.world.item.Items.AIR) {
            return GOODS_SLOTS * 64;
        }
        return GOODS_SLOTS * Math.max(1, new ItemStack(item).getMaxStackSize());
    }

    // Coins the Broker is holding, in spurs. Zero without Numismatics.
    public long coinValue() {
        return NumismaticsIntegration.isAvailable() ? CoinPurse.totalSpurs(this) : 0L;
    }
}
