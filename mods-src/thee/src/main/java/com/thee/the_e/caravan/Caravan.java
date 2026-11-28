package com.thee.the_e.caravan;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;

// One NPC caravan in transit between two settlements (ECONOMY_DESIGN.md §6.6).
//
// Cargo leaves the origin's inventory at dispatch and exists ONLY here until it is
// unloaded at the destination. It is never in both places and never duplicated — a
// caravan is goods in transit, not a copy order.
//
// Caravans are the player-independent drain the pricing model depends on. §6.3 makes a
// frontier hub's prices depend on outflow; §1 requires every system to work with exactly
// one player online. Without a shipment mechanic that runs regardless of who is logged
// in, a frontier hub gluts on ore and its prices floor out. Player couriers stay worth it
// by being faster and better paid — caravans are the floor, not the optimum.
public class Caravan {
    public static final Codec<Caravan> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            UUIDUtil.CODEC.fieldOf("id").forGetter(Caravan::id),
            UUIDUtil.CODEC.fieldOf("origin").forGetter(Caravan::originId),
            UUIDUtil.CODEC.fieldOf("destination").forGetter(Caravan::destinationId),
            Codec.unboundedMap(BuiltInRegistries.ITEM.byNameCodec(), Codec.INT)
                    .optionalFieldOf("cargo", Map.<Item, Integer>of()).forGetter(Caravan::cargo),
            Codec.LONG.fieldOf("departedTick").forGetter(Caravan::departedTick),
            Codec.LONG.fieldOf("arrivesTick").forGetter(Caravan::arrivesTick),
            Codec.LONG.optionalFieldOf("payment", 0L).forGetter(Caravan::payment),
            UUIDUtil.CODEC.optionalFieldOf("finalDestination").forGetter(Caravan::finalDestination),
            Codec.BOOL.optionalFieldOf("mounted", false).forGetter(Caravan::mounted),
            Codec.LONG.optionalFieldOf("failsAtTick").forGetter(Caravan::failsAtTick),
            Codec.BOOL.optionalFieldOf("returnLeg", false).forGetter(Caravan::returnLeg),
            net.minecraft.core.BlockPos.CODEC.listOf().optionalFieldOf("route", java.util.List.of())
                    .forGetter(Caravan::route),
            Mount.CODEC.optionalFieldOf("mount").forGetter(Caravan::mount),
            Codec.LONG.optionalFieldOf("anchorTick").forGetter(c -> java.util.Optional.of(c.anchorTick)),
            Codec.DOUBLE.optionalFieldOf("anchorProgress", 0.0D).forGetter(c -> c.anchorProgress),
            // The SIXTEENTH field, which is RecordCodecBuilder's ceiling: anything further has to
            // go into a nested record. A leg of a routed sale (thee 1.50.0, #32): see Shipment.
            UUIDUtil.CODEC.optionalFieldOf("shipment").forGetter(Caravan::shipmentId)
    ).apply(instance, Caravan::new));

    private final UUID id;
    private final UUID originId;
    private final UUID destinationId;
    private final Map<Item, Integer> cargo = new HashMap<>();
    private final long departedTick;
    // Not final since #7: a caravan whose horse dies in view walks the rest of the way, so its
    // arrival moves. See dismount().
    private long arrivesTick;
    // Coin already taken from the buyer at dispatch, owed to the seller on arrival.
    //
    // Money travels with the goods on purpose. Deducting the buyer at dispatch — exactly
    // as the seller's goods are deducted — means a caravan can never fail at arrival for
    // lack of funds, and coin is never in two places at once.
    private final long payment;
    // Set only on the FIRST leg of a bridged relay (ECONOMY_DESIGN.md, bridging mechanic):
    // `destinationId` is the bridge settlement, and this is where the goods are really
    // headed. On arrival at the bridge the goods are never deposited into its warehouse —
    // the bridge already earned its fee at dispatch and never takes custody of goods it did
    // not buy — a fresh caravan re-departs toward this destination instead, carrying the
    // same cargo and the same origin-owed payment untouched. Empty on an ordinary caravan
    // and on the relay's own second leg, so `unload()` only ever branches once per journey.
    private final Optional<UUID> finalDestinationId;
    // Travelling with a pack animal. Decided once at dispatch from what the origin
    // actually had on the shelf (CaravanService.mountAvailable) and then frozen here,
    // so the hold of a saddle at dispatch is what matters and a later sale cannot
    // retroactively unmount a caravan already on the road. Read by the presence layer
    // to decide whether to materialise a mount under the porter, and by travelTicks.
    //
    // Since #7 the mount is a real horse (`mount` below) and this flag is only what saves
    // written before it said. mounted() answers from either.
    private boolean mounted;
    // The sign path this leg walks, origin centre to destination centre (RoadRoute). Empty on a
    // caravan saved before #7, and on a cross-dimension one, which is never drawn.
    private final java.util.List<net.minecraft.core.BlockPos> route;
    // The horse carrying this caravan, if it has one. Mutable for two reasons only: the record
    // is re-saved when the horse comes off view, and it is cleared when the horse dies.
    private java.util.Optional<Mount> mount;
    // progress() is measured from here: (anchorTick, anchorProgress) is a point the caravan is
    // known to have reached. (departedTick, 0) until the horse dies, when the remaining road
    // is re-timed at walking pace from where it fell.
    private long anchorTick;
    private double anchorProgress;
    // The tick at which this caravan is lost en route, or empty if it arrives safely.
    //
    // ROLLED ONCE, AT DISPATCH, AND PERSISTED. The alternative - rolling per tick while
    // in transit - would make the outcome depend on how many times the caravan happened
    // to be ticked, which varies with server load, restarts and whether anybody was
    // watching. Deciding it up front means a caravan's fate is identical whether a
    // player escorts it the whole way or never logs in, which is the property the
    // hybrid presence model needs: the physical entities are a VIEW of this record and
    // must never be able to change its outcome.
    private final Optional<Long> failsAtTick;
    // This caravan is the crew going home with a counter-load.
    //
    // Exists ONLY to stop the chain at two legs. An arrival looks for something worth
    // carrying back, and without this flag that return would arrive and look again,
    // and so on - a pair of settlements with complementary surpluses would trade in a
    // loop that never touches scan_interval_ticks, which is the throttle that keeps
    // trade a trickle rather than a flood. A return leg never spawns another.
    private final boolean returnLeg;
    // The routed sale this leg carries goods for, if any. Its payment is zero: the money is on
    // the Shipment, and arriving hands the goods to TradeNetwork instead of a shelf.
    private final Optional<UUID> shipmentId;

    Caravan(UUID id, UUID originId, UUID destinationId, Map<Item, Integer> cargo,
            long departedTick, long arrivesTick, long payment, Optional<UUID> finalDestinationId,
            boolean mounted, Optional<Long> failsAtTick, boolean returnLeg,
            java.util.List<net.minecraft.core.BlockPos> route, Optional<Mount> mount,
            Optional<Long> anchorTick, double anchorProgress, Optional<UUID> shipmentId) {
        this.shipmentId = shipmentId;
        this.route = java.util.List.copyOf(route);
        this.mount = mount;
        this.anchorTick = anchorTick.orElse(departedTick);
        this.anchorProgress = anchorProgress;
        this.returnLeg = returnLeg;
        this.payment = payment;
        this.finalDestinationId = finalDestinationId;
        this.mounted = mounted;
        this.failsAtTick = failsAtTick;
        this.id = id;
        this.originId = originId;
        this.destinationId = destinationId;
        this.departedTick = departedTick;
        this.arrivesTick = arrivesTick;
        cargo.forEach((item, count) -> {
            if (count > 0) {
                this.cargo.put(item, count);
            }
        });
    }

    public UUID id() {
        return id;
    }

    public UUID originId() {
        return originId;
    }

    public UUID destinationId() {
        return destinationId;
    }

    public Map<Item, Integer> cargo() {
        return java.util.Collections.unmodifiableMap(cargo);
    }

    public long departedTick() {
        return departedTick;
    }

    public long arrivesTick() {
        return arrivesTick;
    }

    public long payment() {
        return payment;
    }

    public Optional<UUID> finalDestination() {
        return finalDestinationId;
    }

    public Optional<UUID> shipmentId() {
        return shipmentId;
    }

    public boolean mounted() {
        return mounted || mount.isPresent();
    }

    public java.util.List<net.minecraft.core.BlockPos> route() {
        return route;
    }

    public Optional<Mount> mount() {
        return mount;
    }

    public void setMount(Optional<Mount> mount) {
        this.mount = mount;
    }

    // The horse is gone; the rest of the road is walked. `newArrivesTick` is computed by the
    // caller from what is left of the route at walking pace. The fate already rolled
    // (failsAtTick) is kept: it was a tick on the road, and the road is still there.
    void dismount(long gameTime, long newArrivesTick) {
        final double reached = progress(gameTime);
        this.anchorTick = gameTime;
        this.anchorProgress = reached;
        this.arrivesTick = Math.max(gameTime + 1L, newArrivesTick);
        this.mount = Optional.empty();
        this.mounted = false;
    }

    public Optional<Long> failsAtTick() {
        return failsAtTick;
    }

    public boolean returnLeg() {
        return returnLeg;
    }

    // Has this caravan already passed the tick it was doomed at? Checked BEFORE
    // hasArrived in the tick loop, so a caravan that was going to be lost cannot be
    // saved by a server that was offline past both its failure tick and its arrival.
    public boolean hasFailed(long gameTime) {
        return failsAtTick.isPresent() && gameTime >= failsAtTick.get();
    }

    // Where the caravan is right now, as a fraction of the journey: 0 at the origin,
    // 1 at the destination. The presence layer turns this into a world position.
    // Guards the degenerate equal-tick case rather than dividing by zero.
    public double progress(long gameTime) {
        long span = arrivesTick - anchorTick;
        if (span <= 0L) {
            return 1.0D;
        }
        double fraction = (gameTime - anchorTick) / (double) span;
        fraction = Math.max(0.0D, Math.min(1.0D, fraction));
        return anchorProgress + (1.0D - anchorProgress) * fraction;
    }

    public boolean hasArrived(long gameTime) {
        return gameTime >= arrivesTick;
    }

    public long ticksRemaining(long gameTime) {
        return Math.max(0L, arrivesTick - gameTime);
    }

    public int totalCargo() {
        int total = 0;
        for (int count : cargo.values()) {
            total += count;
        }
        return total;
    }

    public boolean isEmpty() {
        return cargo.isEmpty();
    }

    // Removes up to `amount` of an item from the hold, returning how much was actually
    // taken. Used when unloading into a destination that may not have room for all of it —
    // whatever will not fit stays aboard and the caravan waits rather than voiding goods.
    int unload(Item item, int amount) {
        int held = cargo.getOrDefault(item, 0);
        int taken = Math.min(held, amount);
        if (taken <= 0) {
            return 0;
        }
        int left = held - taken;
        if (left > 0) {
            cargo.put(item, left);
        } else {
            cargo.remove(item);
        }
        return taken;
    }
}
