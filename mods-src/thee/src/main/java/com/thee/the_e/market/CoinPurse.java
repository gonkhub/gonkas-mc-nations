package com.thee.the_e.market;

import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;

import dev.ithundxr.createnumismatics.content.backend.Coin;

import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

// Numismatics coin handling for settlement trade (ECONOMY_DESIGN.md §4C, §6.3).
//
// Written against Container rather than Player.getInventory() on purpose. A player's
// inventory *is* a Container, so this works for real trades — but it also means the whole
// money path can be exercised headlessly against a chest over RCON, instead of only being
// testable with a client session open. Given how much of this project's real bugs have
// only shown up at runtime, that tradeoff is worth the tiny bit of indirection.
//
// Must only be touched when Numismatics is loaded; callers go through
// NumismaticsIntegration.
public final class CoinPurse {
    // Largest denomination first, so greedy decomposition uses the fewest coins.
    private static final Coin[] BY_VALUE_DESC = Arrays.stream(Coin.values())
            .sorted(Comparator.comparingInt((Coin coin) -> coin.value).reversed())
            .toArray(Coin[]::new);

    // Item -> Coin, built lazily: Coin.asStack() resolves a registered item, so it cannot
    // safely run during class initialisation.
    private static volatile Map<Item, Coin> byItem;

    private CoinPurse() {
    }

    private static Map<Item, Coin> byItem() {
        Map<Item, Coin> local = byItem;
        if (local == null) {
            local = new HashMap<>();
            for (Coin coin : Coin.values()) {
                local.put(coin.asStack().getItem(), coin);
            }
            byItem = local;
        }
        return local;
    }

    public static boolean isCoin(ItemStack stack) {
        return !stack.isEmpty() && byItem().containsKey(stack.getItem());
    }

    // Whether this item IS money. Authoritative regardless of item ids, because the map is
    // built from Numismatics' own `Coin` enum rather than from a hand-written list.
    //
    // Load-bearing for §6.3f: currency must never be tradeable goods. Coins are ordinary
    // items, so §6.3c recipe-derived pricing happily gave them a price, and a settlement
    // would then buy money with money — at a derived rate that has no reason to equal the
    // coin's face value, which mints or burns spurs on every single trade.
    public static boolean isCoin(Item item) {
        return item != null && byItem().containsKey(item);
    }

    // Total value of every coin in the container, in spurs.
    public static long totalSpurs(Container container) {
        Map<Item, Coin> coins = byItem();
        long total = 0L;
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            Coin coin = stack.isEmpty() ? null : coins.get(stack.getItem());
            if (coin != null) {
                total += (long) coin.value * stack.getCount();
            }
        }
        return total;
    }

    public static boolean canAfford(Container container, long spurs) {
        return spurs <= 0L || totalSpurs(container) >= spurs;
    }

    // Takes `spurs` worth of coins out of the container, making change as needed.
    //
    // Implemented as "remove every coin, put the remainder back": paying 10 spurs from a
    // single Sun has no exact-coin solution, so any approach has to break the big coin and
    // return change anyway. Sweeping and re-inserting handles that in one step and cannot
    // get stuck part-way through, which a greedy per-coin removal can. It does consolidate
    // the payer's loose change as a side effect — that is what a till does.
    public static boolean withdraw(Container container, long spurs) {
        if (spurs <= 0L) {
            return true;
        }
        long available = totalSpurs(container);
        if (available < spurs) {
            return false;
        }

        Map<Item, Coin> coins = byItem();
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            if (!stack.isEmpty() && coins.containsKey(stack.getItem())) {
                container.setItem(slot, ItemStack.EMPTY);
            }
        }

        long change = available - spurs;
        if (change > 0L) {
            deposit(container, change);
        }
        container.setChanged();
        return true;
    }

    // Adds `spurs` worth of coins, largest denomination first. Returns the value that
    // would not fit, so callers can refuse a payout rather than silently voiding it.
    public static long deposit(Container container, long spurs) {
        long remaining = Math.max(0L, spurs);
        for (Coin coin : BY_VALUE_DESC) {
            if (remaining < coin.value) {
                continue;
            }
            long wanted = remaining / coin.value;
            while (wanted > 0L) {
                ItemStack proto = coin.asStack();
                int batch = (int) Math.min(wanted, proto.getMaxStackSize());
                int placed = place(container, coin, batch);
                if (placed <= 0) {
                    container.setChanged();
                    return remaining;
                }
                wanted -= placed;
                remaining -= (long) placed * coin.value;
            }
        }
        container.setChanged();
        return remaining;
    }

    // Adds `spurs` the same way deposit() does, but ALSO re-consolidates every coin already
    // in the container — reported live: repeated small sales left the player holding growing
    // stacks of loose spurs/bevels/cogs that never combined into higher denominations, because
    // plain deposit() only ever minimises the amount being ADDED, never the total. withdraw()
    // already avoids this (it sweeps everything out and redeposits the change), which is
    // exactly why buying tidies a purse but selling never did. Same trick here: sweep,
    // recompute the true total, redeposit it whole. Use this for anything that PAYS a player;
    // plain deposit() stays correct for filling a non-player coin store (a Vendor's own till)
    // where there is no "player's loose change" to worry about.
    public static long depositConsolidated(Container container, long spurs) {
        long total = totalSpurs(container) + Math.max(0L, spurs);
        for (int slot = 0; slot < container.getContainerSize(); slot++) {
            ItemStack stack = container.getItem(slot);
            if (!stack.isEmpty() && byItem().containsKey(stack.getItem())) {
                container.setItem(slot, ItemStack.EMPTY);
            }
        }
        return deposit(container, total);
    }

    // On-demand version of the same consolidation, for a player who just wants their existing
    // change tidied without a transaction happening — the "mechanism to convert coins between
    // denominations" the user asked for directly, exposed via /coins consolidate.
    public static long consolidate(Container container) {
        return depositConsolidated(container, 0L);
    }

    // Merges into an existing stack of the same coin where possible, otherwise takes an
    // empty slot. Returns how many were actually placed.
    //
    // The empty-slot pass asks canPlaceItem first. That is a no-op for every container this
    // was written for — Container.canPlaceItem defaults to true, and a player inventory, a
    // chest both take anything anywhere — and it is what keeps a payout
    // out of the goods section of a container that HAS one. The Mechanical Broker's vault
    // (broker/BrokerVault) is one container with a goods half and a coin till, and without
    // this a single sale would spray its payout through the goods slots, breaking the
    // one-good invariant the block's whole storage model rests on. The merge pass above
    // needs no such guard: a slot already holding that coin is by definition a slot the
    // container accepted that coin into.
    private static int place(Container container, Coin coin, int count) {
        ItemStack proto = coin.asStack();
        int placed = 0;
        for (int slot = 0; slot < container.getContainerSize() && placed < count; slot++) {
            ItemStack stack = container.getItem(slot);
            if (!stack.isEmpty() && ItemStack.isSameItemSameComponents(stack, proto)
                    && stack.getCount() < stack.getMaxStackSize()) {
                int room = Math.min(count - placed, stack.getMaxStackSize() - stack.getCount());
                stack.grow(room);
                container.setItem(slot, stack);
                placed += room;
            }
        }
        for (int slot = 0; slot < container.getContainerSize() && placed < count; slot++) {
            if (!container.canPlaceItem(slot, proto)) {
                continue;
            }
            if (container.getItem(slot).isEmpty()) {
                int room = Math.min(count - placed, proto.getMaxStackSize());
                container.setItem(slot, coin.asStack(room));
                placed += room;
            }
        }
        return placed;
    }

    // Human-readable breakdown of a spur value, for command feedback and tooltips.
    public static String describe(long spurs) {
        if (spurs <= 0L) {
            return "nothing";
        }
        StringBuilder out = new StringBuilder();
        long remaining = spurs;
        for (Coin coin : BY_VALUE_DESC) {
            long count = remaining / coin.value;
            if (count > 0L) {
                if (out.length() > 0) {
                    out.append(" + ");
                }
                out.append(count).append("x ").append(coin.getName());
                remaining -= count * coin.value;
            }
        }
        return out.toString();
    }
}
