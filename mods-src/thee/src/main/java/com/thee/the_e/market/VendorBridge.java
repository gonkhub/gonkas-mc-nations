package com.thee.the_e.market;

import java.util.Arrays;
import java.util.Comparator;

import org.jetbrains.annotations.Nullable;

import dev.ithundxr.createnumismatics.content.backend.Coin;
import dev.ithundxr.createnumismatics.content.vendor.VendorBlockEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;

// Adapter between our pricing model (§6.3) and Create: Numismatics Vendor blocks (§8.2).
//
// ECONOMY_DESIGN.md originally assumed Vendor pricing had no programmatic surface and
// budgeted a whole custom shop block + menu as the workaround. That turned out to be
// wrong: VendorBlockEntity exposes public getSellingItem/getPrice/setPrice/getTotalPrice,
// so we drive the real block instead of reimplementing one.
//
// IMPORTANT: these are public methods on a block entity, not a published API. Numismatics
// can change them in any release without it being a breaking change on their side. The
// Numismatics version is pinned in gradle.properties for exactly this reason - re-verify
// these signatures whenever it is bumped.
//
// This class must only be touched when the "numismatics" mod is actually loaded; every
// caller goes through NumismaticsIntegration, which does that check.
public final class VendorBridge {
    // Largest denomination first, so greedy decomposition uses the fewest coins.
    private static final Coin[] BY_VALUE_DESC = Arrays.stream(Coin.values())
            .sorted(Comparator.comparingInt((Coin coin) -> coin.value).reversed())
            .toArray(Coin[]::new);

    private VendorBridge() {
    }

    @Nullable
    public static VendorBlockEntity vendorAt(BlockGetter level, BlockPos pos) {
        return level.getBlockEntity(pos) instanceof VendorBlockEntity vendor ? vendor : null;
    }

    // What this Vendor is configured to sell. Backed by `sellingContainer` slot 0 — a
    // filter slot separate from the Vendor's stock `Inventory`, which is why /item replace
    // on the block's container slots does NOT set it.
    public static ItemStack sellingItem(VendorBlockEntity vendor) {
        return vendor.getSellingItem();
    }

    // Sets the filter. Normally a player does this in the Vendor UI; we need it for
    // headless setup and testing. sellingContainer is a public field on the block entity.
    public static void setSellingItem(VendorBlockEntity vendor, ItemStack stack) {
        vendor.sellingContainer.setItem(0, stack);
        vendor.sellingContainer.setChanged();
        vendor.setChanged();
    }

    // Total asking price in spurs, the base denomination.
    public static int totalPriceInSpurs(VendorBlockEntity vendor) {
        return vendor.getTotalPrice();
    }

    // Writes a spur-denominated price onto the Vendor, decomposed greedily into coins.
    // Returns the total the Vendor actually reports afterwards, which is what callers
    // should trust - the block may clamp individual denominations.
    //
    // NOTE: VendorBlockEntity.setPrice() does NOT mark the block entity dirty. Verified
    // the hard way — a price set without the setChanged() below reads back correctly from
    // the live block entity and even shows up in `/data get block`, then silently reverts
    // to zero after a server restart, because the chunk was never flagged for save.
    public static int setPriceInSpurs(VendorBlockEntity vendor, int spurs) {
        for (Coin coin : BY_VALUE_DESC) {
            vendor.setPrice(coin, 0);
        }
        int remaining = Math.max(0, spurs);
        for (Coin coin : BY_VALUE_DESC) {
            if (remaining < coin.value) {
                continue;
            }
            vendor.setPrice(coin, remaining / coin.value);
            remaining %= coin.value;
        }
        vendor.setChanged();
        return vendor.getTotalPrice();
    }

    // Per-denomination breakdown, for diagnostics and for confirming a clamp happened.
    public static String describePrice(VendorBlockEntity vendor) {
        StringBuilder builder = new StringBuilder();
        for (Coin coin : BY_VALUE_DESC) {
            int count = vendor.getPrice(coin);
            if (count > 0) {
                if (builder.length() > 0) {
                    builder.append(" + ");
                }
                builder.append(count).append("x ").append(coin.getName()).append("(").append(coin.value).append(")");
            }
        }
        return builder.length() == 0 ? "free" : builder.toString();
    }
}
