package com.thee.the_e.colony.station;

import java.util.Map;
import java.util.function.Predicate;

import com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse;
import com.minecolonies.core.entity.ai.workers.AbstractEntityAIBasic;

import com.thee.the_e.caravan.CaravanService;
import com.thee.the_e.caravan.StationPlatform;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.PlatformParcel;
import com.thee.the_e.stock.SettlementStock;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.IItemHandler;

// WHAT A STATION HAND DOES (thee 1.52.0, gonkhub/gonkas-mc-nations#35).
//
// EVERYTHING THAT MOVES AT THE CARAVAN STATION. The user's ruling, 2026-11-27: "the station hand
// should take over all duties relating to the caravan station ... a courier should never deliver or
// pickup goods from the caravan station". So the hand works three places - the Warehouse, the
// station, the train platform - and Couriers none of them (StationService no longer asks them).
//
// One trip at a time, a stack a trip, in this order of what matters most:
//   0. anything still in its own pockets (an interrupted trip) goes back into the station
//   1. IN from the platform: train cargo set down there, carried into the station
//   2. TO the Warehouse: imports the station is holding above what it keeps for export, which is
//      where a Builder's ordered stone has to end up
//   3. food FROM the Warehouse for caravans packing at the station (they cannot leave without it)
//   4. OUT to the platform: goods waiting for the next train
//   5. exports FROM the Warehouse: what the station is short of its export amounts and errands
//   otherwise it waits at the station.
//
// TWO KINDS OF CARRYING, deliberately different:
//   - platform trips move the RECORD only when the trip ends (StationPlatform); what the hand
//     holds is drawn, not owned. Goods on the platform are thee's, and a trip cut short leaves them
//     exactly where they were.
//   - Warehouse trips move REAL ITEMS through the hand's own inventory, because the Warehouse is
//     real racks. Out of the ledger into the pockets at the station, out of the pockets into the
//     racks at the Warehouse, and the other way round. A trip cut short leaves the goods in the
//     pockets, and duty 0 brings them back.
//
// Written the way Create: Colony Logistics writes its Packer Agent: tick() is the whole state
// machine and movement goes straight to the navigator. Minecolonies only calls a worker AI's tick
// in working hours, so sleep, meals and raids stay its business.
public class StationHandAI extends AbstractEntityAIBasic<StationHandJob, CaravanStationBuilding> {

    private enum State {
        IDLE,
        TO_PICKUP,
        TO_DROP
    }

    private enum Duty {
        RETURN_POCKETS,
        PLATFORM_IN,
        TO_WAREHOUSE,
        FOOD_FROM_WAREHOUSE,
        PLATFORM_OUT,
        EXPORT_FROM_WAREHOUSE
    }

    // Arrival is measured flat with a height allowance: a Create station sits on raised track, and
    // the first in-game test (2026-11-27) had the hand right at the platform, five blocks below it.
    private static final double REACH = 4.0D;
    private static final int HEIGHT = 8;
    private static final int TRIP_TIMEOUT_TICKS = 2_400;
    private static final int IDLE_RECHECK_TICKS = 40;

    private State state = State.IDLE;
    private Duty duty;
    private PlatformParcel parcel;
    private Item item;
    private int count;
    private BlockPos from;
    private BlockPos to;
    private int tripTicks;
    private int cooldown;
    private BlockPos lastTarget;

    public StationHandAI(final StationHandJob job) {
        super(job);
    }

    @Override
    public Class<CaravanStationBuilding> getExpectedBuildingClass() {
        return CaravanStationBuilding.class;
    }

    @Override
    public void tick() {
        if (building == null || world == null || world.getServer() == null) {
            return;
        }
        final MinecraftServer server = world.getServer();
        final SettlementData data = SettlementData.get(server);
        final StationLedger ledger = data.ledgerForColony(building.getColony().getID(),
                building.getColony().getDimension());
        final Settlement here = ledger == null ? null : ledger.settlementId().map(data::byId).orElse(null);
        if (here == null) {
            return;
        }
        final BlockPos hut = building.getPosition();
        final long now = world.getGameTime();

        switch (state) {
            case IDLE -> {
                if (cooldown-- > 0) {
                    return;
                }
                cooldown = IDLE_RECHECK_TICKS;
                if (!plan(server, data, ledger, here, hut)) {
                    hold(ItemStack.EMPTY);
                    walk(hut);
                }
            }
            case TO_PICKUP -> {
                if (timedOut()) {
                    return;
                }
                walk(from);
                if (isAt(from)) {
                    if (!pickUp(server, data, ledger, here)) {
                        finish();
                        return;
                    }
                    state = State.TO_DROP;
                    tripTicks = 0;
                }
            }
            case TO_DROP -> {
                if (timedOut()) {
                    return;
                }
                walk(to);
                if (isAt(to)) {
                    drop(server, data, here, now);
                    job.incrementActionsDone();
                    finish();
                    cooldown = 10;
                }
            }
        }
    }

    // ---- choosing the next trip ---------------------------------------------------------

    private boolean plan(MinecraftServer server, SettlementData data, StationLedger ledger, Settlement here,
            BlockPos hut) {
        final BlockPos platform = com.thee.the_e.freight.FreightService.nearestPlatform(server, data, here, hut);
        final IWareHouse warehouse = WarehouseAccess.nearest(building.getColony(), hut);
        final BlockPos depot = warehouse == null ? null : warehouse.getPosition();

        // 0. Pockets first.
        final ItemStack pocket = firstInPockets();
        if (!pocket.isEmpty()) {
            return start(Duty.RETURN_POCKETS, pocket.getItem(), pocket.getCount(), hut, hut);
        }
        // 1. Train cargo on the platform.
        if (platform != null && !ledger.platformIn().isEmpty()) {
            parcel = ledger.platformIn().get(0);
            return start(Duty.PLATFORM_IN, parcel.item(), Math.min(StationPlatform.CARRY, parcel.count()), platform,
                    hut);
        }
        final int hungry = CaravanService.provisionShortfall(data, here.id());
        // 2. Imports to the Warehouse.
        if (depot != null) {
            final Map<Item, Integer> surplus = StationService.forWarehouse(ledger, hungry);
            if (!surplus.isEmpty()) {
                final Map.Entry<Item, Integer> next = surplus.entrySet().iterator().next();
                return start(Duty.TO_WAREHOUSE, next.getKey(), Math.min(stack(next.getKey()), next.getValue()), hut,
                        depot);
            }
        }
        // 3. Food for caravans packing here.
        if (depot != null) {
            final int needFood = hungry - StationService.foodHeld(ledger);
            if (needFood > 0 && WarehouseAccess.count(warehouse, world, FOOD) > 0) {
                return start(Duty.FOOD_FROM_WAREHOUSE, null, Math.min(64, needFood), depot, hut);
            }
        }
        // 4. Goods out to the platform for the next train.
        if (platform != null) {
            final Map<Item, Integer> out = StationPlatform.toCarryOut(server, data, here);
            if (!out.isEmpty()) {
                final Map.Entry<Item, Integer> next = out.entrySet().iterator().next();
                return start(Duty.PLATFORM_OUT, next.getKey(), Math.min(StationPlatform.CARRY, next.getValue()), hut,
                        platform);
            }
        }
        // 5. Export goods the station is short of, from the Warehouse.
        if (depot != null) {
            for (Map.Entry<Item, Integer> want : StationService.fromWarehouse(ledger).entrySet()) {
                final Item wanted = want.getKey();
                if (WarehouseAccess.count(warehouse, world, s -> s.is(wanted)) > 0) {
                    return start(Duty.EXPORT_FROM_WAREHOUSE, wanted, Math.min(stack(wanted), want.getValue()), depot,
                            hut);
                }
            }
        }
        return false;
    }

    private static final Predicate<ItemStack> FOOD = stack -> CaravanService.isProvision(stack.getItem());

    private boolean start(Duty next, Item what, int howMany, BlockPos pickUpAt, BlockPos dropAt) {
        if (howMany <= 0) {
            return false;
        }
        duty = next;
        item = what;
        count = howMany;
        from = pickUpAt;
        to = dropAt;
        state = State.TO_PICKUP;
        tripTicks = 0;
        return true;
    }

    // ---- the two ends of a trip -----------------------------------------------------------

    // At the pick-up point. False when there turned out to be nothing to carry.
    private boolean pickUp(MinecraftServer server, SettlementData data, StationLedger ledger, Settlement here) {
        final SettlementStock stock = data.stock(here);
        final IItemHandler pockets = getInventory();
        switch (duty) {
            case RETURN_POCKETS -> {
                // Already carrying; nothing to pick up.
            }
            case PLATFORM_IN, PLATFORM_OUT -> {
                // The record moves at the drop; the hand only shows what it carries.
                hold(new ItemStack(item, Math.max(1, Math.min(count, stack(item)))));
                return true;
            }
            case TO_WAREHOUSE -> {
                // Out of the ledger, into the pockets.
                final int taken = stock.withdraw(item, count);
                if (taken <= 0) {
                    return false;
                }
                final ItemStack left = net.neoforged.neoforge.items.ItemHandlerHelper.insertItemStacked(pockets,
                        new ItemStack(item, taken), false);
                if (!left.isEmpty()) {
                    stock.deposit(item, left.getCount());
                }
            }
            case FOOD_FROM_WAREHOUSE, EXPORT_FROM_WAREHOUSE -> {
                final IWareHouse warehouse = WarehouseAccess.nearest(building.getColony(), building.getPosition());
                if (warehouse == null) {
                    return false;
                }
                final Item wanted = item;
                final Predicate<ItemStack> matches = duty == Duty.FOOD_FROM_WAREHOUSE ? FOOD : s -> s.is(wanted);
                if (WarehouseAccess.take(warehouse, world, matches, count, pockets) <= 0) {
                    return false;
                }
            }
        }
        final ItemStack shown = firstInPockets();
        hold(shown.isEmpty() ? ItemStack.EMPTY : shown.copyWithCount(Math.min(shown.getCount(), stack(shown.getItem()))));
        return true;
    }

    // At the drop point: the trip's goods change hands.
    private void drop(MinecraftServer server, SettlementData data, Settlement here, long now) {
        switch (duty) {
            case PLATFORM_IN -> StationPlatform.carryIn(server, data, here, parcel, count, now);
            case PLATFORM_OUT -> {
                // Never more than is still waiting: another hand may have carried some.
                final int still = StationPlatform.toCarryOut(server, data, here).getOrDefault(item, 0);
                if (still > 0) {
                    StationPlatform.carriedOut(data, here, item, Math.min(count, still));
                }
            }
            case TO_WAREHOUSE -> {
                final IWareHouse warehouse = WarehouseAccess.nearest(building.getColony(), building.getPosition());
                if (warehouse != null) {
                    emptyPocketsInto(stackIn -> WarehouseAccess.put(warehouse, world, stackIn));
                }
                // Whatever the racks would not take stays in the pockets; duty 0 brings it back.
            }
            case RETURN_POCKETS, FOOD_FROM_WAREHOUSE, EXPORT_FROM_WAREHOUSE -> {
                final SettlementStock stock = data.stock(here);
                emptyPocketsInto(stackIn -> {
                    final int accepted = stock.deposit(stackIn.getItem(), stackIn.getCount());
                    if (accepted > 0) {
                        stock.markFresh(stackIn.getItem(), now);
                    }
                    return stackIn.copyWithCount(stackIn.getCount() - accepted);
                });
            }
        }
    }

    // Offers every stack in the pockets to `sink`, which returns what it did not take.
    private void emptyPocketsInto(java.util.function.UnaryOperator<ItemStack> sink) {
        final IItemHandler pockets = getInventory();
        for (int slot = 0; slot < pockets.getSlots(); slot++) {
            final ItemStack there = pockets.getStackInSlot(slot);
            if (there.isEmpty()) {
                continue;
            }
            final ItemStack offered = pockets.extractItem(slot, there.getCount(), true);
            final ItemStack refused = sink.apply(offered.copy());
            final int taken = offered.getCount() - refused.getCount();
            if (taken > 0) {
                pockets.extractItem(slot, taken, false);
            }
        }
    }

    private ItemStack firstInPockets() {
        final IItemHandler pockets = getInventory();
        for (int slot = 0; slot < pockets.getSlots(); slot++) {
            final ItemStack there = pockets.getStackInSlot(slot);
            if (!there.isEmpty()) {
                return there;
            }
        }
        return ItemStack.EMPTY;
    }

    private static int stack(Item item) {
        return Math.max(1, item.getDefaultMaxStackSize());
    }

    // ---- moving ---------------------------------------------------------------------------

    private boolean timedOut() {
        if (++tripTicks <= TRIP_TIMEOUT_TICKS) {
            return false;
        }
        finish();
        return true;
    }

    private void finish() {
        hold(ItemStack.EMPTY);
        state = State.IDLE;
        duty = null;
        parcel = null;
        item = null;
        count = 0;
        lastTarget = null;
    }

    private void walk(BlockPos target) {
        if (target == null || worker == null) {
            return;
        }
        if (target.equals(lastTarget) && !worker.getNavigation().isDone()) {
            return;
        }
        lastTarget = target;
        worker.getNavigation().moveTo(target.getX() + 0.5D, target.getY(), target.getZ() + 0.5D, 1.0D);
    }

    private boolean isAt(BlockPos target) {
        if (worker == null || target == null) {
            return false;
        }
        final BlockPos at = worker.blockPosition();
        final double dx = at.getX() - target.getX();
        final double dz = at.getZ() - target.getZ();
        return dx * dx + dz * dz <= REACH * REACH && Math.abs(at.getY() - target.getY()) <= HEIGHT;
    }

    private void hold(ItemStack stack) {
        if (worker != null) {
            worker.setItemInHand(InteractionHand.MAIN_HAND, stack);
        }
    }
}
