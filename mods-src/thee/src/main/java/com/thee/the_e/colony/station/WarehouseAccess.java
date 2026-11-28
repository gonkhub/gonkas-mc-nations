package com.thee.the_e.colony.station;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

import javax.annotation.Nullable;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse;

import net.minecraft.core.BlockPos;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;

// A Station Hand's way into the colony's Warehouse (thee 1.52.0, gonkhub/gonkas-mc-nations#35).
//
// The user's ruling, 2026-11-27: "a courier should never deliver or pickup goods from the caravan
// station"; the Station Hand carries between the Warehouse and the station both ways. So the hand
// needs what a Courier has: take goods out of the Warehouse's racks, put goods into them. This reads
// and writes the racks through the item-handler capability, the same way ColonyBridge counts them,
// which keeps the Warehouse's own rack bookkeeping (TileEntityRack.onContentsChanged) in step.
//
// Real items only: what comes out goes into the hand's own inventory, and what goes in comes out of
// it. Nothing here touches thee's ledger.
final class WarehouseAccess {

    private WarehouseAccess() {
    }

    // The Warehouse nearest `near`, or null when the colony has none.
    @Nullable
    static IWareHouse nearest(IColony colony, BlockPos near) {
        IWareHouse best = null;
        double bestDistance = Double.MAX_VALUE;
        for (IWareHouse warehouse : colony.getServerBuildingManager().getWareHouses()) {
            final double d = warehouse.getPosition().distSqr(near);
            if (d < bestDistance) {
                bestDistance = d;
                best = warehouse;
            }
        }
        return best;
    }

    // The Warehouse's storage. Its own item handler when it has one, ALONE: Minecolonies builds that
    // handler over every rack the Warehouse lists, so adding the racks again counted each item two or
    // three times (two neighbouring racks also merge into one double rack, each showing both). Found
    // in game, 2026-11-27: 192 granite read as 576. Only with the hut unloaded does this fall back to
    // the racks one by one.
    static List<IItemHandler> handlers(IWareHouse warehouse, Level level) {
        final IItemHandler own = warehouse.getItemHandlerCap();
        if (own != null) {
            return List.of(own);
        }
        final List<IItemHandler> out = new ArrayList<>();
        final Set<BlockPos> seen = new HashSet<>();
        seen.add(warehouse.getPosition());
        for (BlockPos pos : warehouse.getContainers()) {
            if (!seen.add(pos.immutable()) || !level.isLoaded(pos)) {
                continue;
            }
            final IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK, pos, null);
            if (handler != null) {
                out.add(handler);
            }
        }
        return out;
    }

    // How much of what `matches` the Warehouse holds.
    static int count(IWareHouse warehouse, Level level, Predicate<ItemStack> matches) {
        int total = 0;
        for (IItemHandler handler : handlers(warehouse, level)) {
            for (int slot = 0; slot < handler.getSlots(); slot++) {
                final ItemStack stack = handler.getStackInSlot(slot);
                if (!stack.isEmpty() && matches.test(stack)) {
                    total += stack.getCount();
                }
            }
        }
        return total;
    }

    // Takes up to `limit` of what `matches` out of the Warehouse and into `into`, never more than
    // `into` can hold. Returns how many moved.
    static int take(IWareHouse warehouse, Level level, Predicate<ItemStack> matches, int limit, IItemHandler into) {
        int moved = 0;
        for (IItemHandler handler : handlers(warehouse, level)) {
            for (int slot = 0; slot < handler.getSlots() && moved < limit; slot++) {
                final ItemStack there = handler.getStackInSlot(slot);
                if (there.isEmpty() || !matches.test(there)) {
                    continue;
                }
                // Simulate both sides first, then move exactly what both agree on.
                final ItemStack offered = handler.extractItem(slot, Math.min(limit - moved, there.getCount()), true);
                if (offered.isEmpty()) {
                    continue;
                }
                final ItemStack wontFit = ItemHandlerHelper.insertItemStacked(into, offered, true);
                final int fits = offered.getCount() - wontFit.getCount();
                if (fits <= 0) {
                    return moved;
                }
                final ItemStack taken = handler.extractItem(slot, fits, false);
                final ItemStack back = ItemHandlerHelper.insertItemStacked(into, taken, false);
                if (!back.isEmpty()) {
                    // Should not happen after the simulation; put it back where it came from.
                    handler.insertItem(slot, back, false);
                }
                moved += taken.getCount() - back.getCount();
            }
        }
        return moved;
    }

    // Puts `stack` into the Warehouse's racks. Returns what did not fit (empty when all of it did).
    static ItemStack put(IWareHouse warehouse, Level level, ItemStack stack) {
        ItemStack left = stack.copy();
        for (IItemHandler handler : handlers(warehouse, level)) {
            if (left.isEmpty()) {
                break;
            }
            left = ItemHandlerHelper.insertItemStacked(handler, left, false);
        }
        return left;
    }
}
