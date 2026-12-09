package com.thee.the_e.freight;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.thee.the_e.debug.DebugLog;
import com.thee.the_e.market.MarketConfig;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.theE;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.saveddata.SavedData;
import net.neoforged.neoforge.items.ItemStackHandler;

// NPC BOATS (thee 1.47.0, #9): a colony's own boat, the water counterpart of a caravan on foot.
//
// A colony does not wait for a player to carry its goods by water (user, 2026-11-24). Goods sold
// over a water route sit at the origin's dock only while the boat is PROVISIONED - food from the
// origin's station, by the caravan rule: one ration per `caravan_staging.ticks_per_provision` of
// travel, at most one taken per freight check, food only. A player's ship that docks meanwhile
// may still take them (Vessels). Once fed, the origin sends its own boat: the consignment becomes
// a Waybill aboard carrier "boat", exactly as if a ship had loaded it, and a Trip here says when
// the boat arrives.
//
// THE BOAT IS A CHEST BOAT (thee 1.59.0, #79; user, 2026-12-09): it carries what a chest boat's
// 27 slots hold, by real stack sizes, and no more. One boat is provisioned at a time for each
// pair of colonies, for the OLDEST waiting consignment; once fed it takes that consignment and
// then whatever else is waiting for the same colony, until the chest is full. What does not fit
// waits for the next boat, which needs its own rations. A player's ship is the same rule with
// its real storage: FreightService.load puts aboard only what its holds take.
//
// RAIL FIRST. A pair that also shares a railway waits for a train and never sends a boat: a
// colony opts for the railway when it has one. On arrival the waybill is
// unloaded through FreightService.unload - the same code a docked ship uses - from a hold made
// of the waybill's own goods. So the money rule, the stats and the station screen ("aboard
// <colony> boat") are freight's own; this class only adds the clock.
//
// THE TRIP IS THE CLOCK, the boat in the water is a view (BoatPresence), the caravan model's rule.
// Travel time is the surveyed water path's length times `boat_ticks_per_block`. A boat whose
// route is lost mid-voyage (a dock torn down) still arrives: it had already set out.
//
// Kept apart from caravan/* on purpose: caravans are walking colonists on signposted roads (#7),
// and their records, presence and mounts belong to that code.
public final class BoatTrips extends SavedData {
    public static final String ID = "thee_boat_trips";
    public static final String BOAT = "boat";

    // A chest boat's inventory.
    static final int HOLD_SLOTS = 27;

    private static final long BASE_TICKS = 600L;

    public record Trip(UUID boat, UUID originId, UUID destinationId, long departed, long arrives) {
        static final Codec<Trip> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                UUIDUtil.STRING_CODEC.fieldOf("boat").forGetter(Trip::boat),
                UUIDUtil.STRING_CODEC.fieldOf("origin").forGetter(Trip::originId),
                UUIDUtil.STRING_CODEC.fieldOf("destination").forGetter(Trip::destinationId),
                Codec.LONG.fieldOf("departed").forGetter(Trip::departed),
                Codec.LONG.fieldOf("arrives").forGetter(Trip::arrives)
        ).apply(instance, Trip::new));

        public double progress(long gameTime) {
            long span = arrives - departed;
            return span <= 0L ? 1.0D : Math.max(0.0D, Math.min(1.0D, (gameTime - departed) / (double) span));
        }
    }

    private static final Codec<List<Trip>> CODEC = Trip.CODEC.listOf();

    private final Map<UUID, Trip> trips = new LinkedHashMap<>();
    // consignment id -> rations already taken for its boat. Saved: the food is gone from the
    // shelf, so a restart must not ask for it twice. Like a caravan's, rations are not returned
    // if the consignment expires or a ship takes the goods first.
    private final Map<UUID, Integer> provisioned = new LinkedHashMap<>();
    private static final Codec<Map<UUID, Integer>> PROVISIONED_CODEC =
            Codec.unboundedMap(UUIDUtil.STRING_CODEC, Codec.INT);

    public static BoatTrips get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(factory(), ID);
    }

    public static SavedData.Factory<BoatTrips> factory() {
        return new SavedData.Factory<>(BoatTrips::new, BoatTrips::load, null);
    }

    public List<Trip> trips() {
        return List.copyOf(trips.values());
    }

    // When this boat is due, or -1 when it is not one of ours under way.
    public long arrivalOf(UUID boat) {
        Trip trip = trips.get(boat);
        return trip == null ? -1L : trip.arrives();
    }

    // ---- departures ----------------------------------------------------------------------

    // Called from FreightService.expire for every waiting consignment. Provisions its boat, and
    // sends it once fed, when the pair is linked by water and not by rail. True when sent.
    static boolean maybeSend(MinecraftServer server, SettlementData data, FreightData freight,
            Consignment consignment, long gameTime) {
        if (consignment.amount() <= 0 || !Vessels.waterEnabled()) {
            return false;
        }
        Settlement origin = data.byId(consignment.originId());
        Settlement destination = data.byId(consignment.destinationId());
        if (origin == null || destination == null) {
            return false;
        }
        // One boat at a time per pair, fed for the oldest consignment still waiting. Read from
        // the live list: the caller walks a copy, and an earlier boat this check may have taken
        // some or all of this one.
        List<Consignment> queue = new ArrayList<>();
        for (Consignment waiting : freight.waiting()) {
            if (waiting.amount() > 0 && waiting.originId().equals(origin.id())
                    && waiting.destinationId().equals(destination.id())) {
                queue.add(waiting);
            }
        }
        if (queue.isEmpty() || !queue.get(0).id().equals(consignment.id())) {
            return false;
        }
        WaterRoutes routes = WaterRoutes.get(server);
        if (!routes.linked(origin.id(), destination.id()) || railLinked(server, data, origin, destination)) {
            return false;
        }
        MarketConfig.Freight config = MarketData.config().freight();
        int length = routes.length(origin.id(), destination.id());
        // With the currents or against them (SeaCurrents): the same water, a different time.
        double currents = SeaCurrents.ratio(server, routes, origin.id(), destination.id(), server.overworld(),
                config.boatTicksPerBlock());
        if (!origin.dimension().equals(net.minecraft.world.level.Level.OVERWORLD)) {
            currents = 1.0D;
        }
        long travel = travelTicks(length, config.boatTicksPerBlock() * currents);
        final double currentsFinal = currents;
        BoatTrips self = get(server);

        int required = rations(travel, MarketData.config().caravanStaging().ticksPerProvision());
        int have = self.provisioned.getOrDefault(consignment.id(), 0);
        if (have < required) {
            Item food = takeRation(data, origin, gameTime);
            if (food == null) {
                return false;
            }
            int now = have + 1;
            self.provisioned.put(consignment.id(), now);
            self.setDirty();
            data.setDirty();
            DebugLog.log(server, DebugLog.Channel.FREIGHT, () -> String.format(Locale.ROOT,
                    "%s: spent 1 x %s provisioning the boat to %s (%d/%d)", origin.name(),
                    net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(food).getPath(),
                    destination.name(), now, required));
            if (now < required) {
                return false;
            }
        }

        UUID boat = UUID.randomUUID();
        String name = origin.name() + " boat";
        int[] stowed = stow(queue, HOLD_SLOTS);
        List<String> manifest = new ArrayList<>();
        for (int i = 0; i < queue.size(); i++) {
            Consignment waiting = queue.get(i);
            int loaded = stowed[i];
            if (loaded <= 0) {
                continue;
            }
            freight.addAboard(new Waybill(UUID.randomUUID(), boat, name, BOAT, origin.id(), destination.id(),
                    waiting.item(), loaded, waiting.shareOf(waiting.payment(), loaded),
                    waiting.shareOf(waiting.freight(), loaded), gameTime, waiting.shipmentId()));
            freight.replaceWaiting(waiting, waiting.less(loaded));
            manifest.add(loaded + " x "
                    + net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(waiting.item()).getPath());
        }
        self.provisioned.remove(consignment.id());
        self.trips.put(boat, new Trip(boat, origin.id(), destination.id(), gameTime, gameTime + travel));
        self.setDirty();
        data.setDirty();
        DebugLog.log(server, DebugLog.Channel.FREIGHT, () -> String.format(Locale.ROOT,
                "%s -> %s: %s set out with %s, %d blocks of water, arriving in %s (currents x%.2f)",
                origin.name(), destination.name(), name, String.join(", ", manifest),
                length, DebugLog.ticksAsTime(travel), currentsFinal));
        return true;
    }

    // How much of each consignment, in order, a hold of `slots` takes: stacks by each item's own
    // stack size, the same item from two consignments sharing a stack. The first always loads
    // something, so a fed boat never sails empty.
    static int[] stow(List<Consignment> queue, int slots) {
        ItemStackHandler hold = new ItemStackHandler(Math.max(1, slots));
        int[] stowed = new int[queue.size()];
        for (int i = 0; i < queue.size(); i++) {
            stowed[i] = FreightService.insert(List.of(hold), queue.get(i).item(), queue.get(i).amount());
        }
        return stowed;
    }

    static long travelTicks(int length, double ticksPerBlock) {
        return BASE_TICKS + Math.round(length * Math.max(0.1D, ticksPerBlock));
    }

    // Where a boat under way is on the surveyed water path, {x, z}, for the world map; null when
    // the path is gone (the map then falls back to the straight line).
    @org.jetbrains.annotations.Nullable
    public static int[] position(MinecraftServer server, Trip trip, long gameTime) {
        List<net.minecraft.core.BlockPos> path = WaterRoutes.get(server).path(trip.originId(), trip.destinationId());
        if (path.size() < 2) {
            return null;
        }
        double[] at = BoatPresence.along(path, trip.progress(gameTime));
        return new int[] {(int) Math.floor(at[0]), (int) Math.floor(at[1])};
    }

    // Rations a voyage of `travel` ticks needs: the caravan's formula, at least one.
    static int rations(long travel, int ticksPerProvision) {
        return Math.max(1, (int) Math.ceil(travel / (double) Math.max(1, ticksPerProvision)));
    }

    // One unit of food off the origin's station shelf, or null when it has none. Food is
    // whatever caravans eat (CaravanService.isProvision) - never coin (caravan rule).
    @org.jetbrains.annotations.Nullable
    private static Item takeRation(SettlementData data, Settlement origin, long gameTime) {
        com.thee.the_e.stock.SettlementStock stock = data.stock(origin);
        for (Map.Entry<Item, Integer> entry : Map.copyOf(stock.contents()).entrySet()) {
            if (entry.getValue() <= 0 || !com.thee.the_e.caravan.CaravanService.isProvision(entry.getKey())) {
                continue;
            }
            if (stock.withdraw(entry.getKey(), 1) > 0) {
                stock.markFresh(entry.getKey(), gameTime);
                return entry.getKey();
            }
        }
        return null;
    }

    private static boolean railLinked(MinecraftServer server, SettlementData data, Settlement a, Settlement b) {
        return com.thee.the_e.rail.RailLinks.isAvailable() && com.thee.the_e.rail.RailLinks.linked(server, data, a, b,
                MarketData.config().caravans().railStationRange());
    }

    // ---- arrivals ------------------------------------------------------------------------

    static void tick(MinecraftServer server, SettlementData data, FreightData freight, long gameTime) {
        BoatTrips self = get(server);
        // Rations for consignments that are gone (shipped by a ship, expired) are not owed.
        if (!self.provisioned.isEmpty()) {
            java.util.Set<UUID> waiting = new java.util.HashSet<>();
            freight.waiting().forEach(c -> waiting.add(c.id()));
            if (self.provisioned.keySet().retainAll(waiting)) {
                self.setDirty();
            }
        }
        if (self.trips.isEmpty()) {
            return;
        }
        for (Trip trip : new ArrayList<>(self.trips.values())) {
            List<Waybill> cargo = new ArrayList<>();
            for (Waybill waybill : freight.aboard()) {
                if (waybill.trainId().equals(trip.boat())) {
                    cargo.add(waybill);
                }
            }
            if (cargo.isEmpty()) {
                // Delivered, or written off by FreightService.expire: the boat is done.
                self.trips.remove(trip.boat());
                self.setDirty();
                continue;
            }
            if (gameTime < trip.arrives()) {
                continue;
            }
            Settlement destination = data.byId(trip.destinationId());
            if (destination == null) {
                continue;
            }
            // The boat's hold is the waybills' own goods. Whatever the shelf will not take stays
            // on the waybill (FreightService.unload) and is tried again next check.
            // A chest boat's slots, or more for a boat that set out before boats had a size.
            ItemStackHandler hold = new ItemStackHandler(Math.max(HOLD_SLOTS, holdSlots(cargo)));
            for (Waybill waybill : cargo) {
                int left = waybill.count();
                while (left > 0) {
                    int n = Math.min(left, waybill.item().getDefaultMaxStackSize());
                    ItemStack rest = net.neoforged.neoforge.items.ItemHandlerHelper.insertItemStacked(hold,
                            new ItemStack(waybill.item(), n), false);
                    left -= n - rest.getCount();
                    if (!rest.isEmpty()) {
                        theE.LOGGER.warn("[{}] boat hold too small for {}", theE.MODID, waybill.id());
                        break;
                    }
                }
            }
            String name = cargo.get(0).trainName();
            FreightService.Dock dock = new FreightService.Dock(trip.boat(), name, BOAT, List.of(hold), d -> false);
            FreightService.unload(server, data, freight, dock, destination, gameTime);
        }
    }

    private static int holdSlots(List<Waybill> cargo) {
        int slots = 0;
        for (Waybill waybill : cargo) {
            int stack = Math.max(1, waybill.item().getDefaultMaxStackSize());
            slots += (waybill.count() + stack - 1) / stack;
        }
        return Math.max(1, slots);
    }

    // ---- persistence ---------------------------------------------------------------------

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        CODEC.encodeStart(NbtOps.INSTANCE, new ArrayList<>(trips.values()))
                .resultOrPartial(error -> theE.LOGGER.error("[{}] could not save boat trips: {}", theE.MODID, error))
                .ifPresent(encoded -> tag.put("trips", encoded));
        PROVISIONED_CODEC.encodeStart(NbtOps.INSTANCE, provisioned)
                .resultOrPartial(error -> theE.LOGGER.error("[{}] could not save boat rations: {}", theE.MODID, error))
                .ifPresent(encoded -> tag.put("provisioned", encoded));
        return tag;
    }

    private static BoatTrips load(CompoundTag tag, HolderLookup.Provider registries) {
        BoatTrips self = new BoatTrips();
        if (tag.contains("trips")) {
            CODEC.parse(NbtOps.INSTANCE, tag.get("trips"))
                    .resultOrPartial(error -> theE.LOGGER.error("[{}] boat trips partially unreadable: {}",
                            theE.MODID, error))
                    .ifPresent(list -> list.forEach(trip -> self.trips.put(trip.boat(), trip)));
        }
        if (tag.contains("provisioned")) {
            PROVISIONED_CODEC.parse(NbtOps.INSTANCE, tag.get("provisioned"))
                    .resultOrPartial(error -> theE.LOGGER.error("[{}] boat rations partially unreadable: {}",
                            theE.MODID, error))
                    .ifPresent(self.provisioned::putAll);
        }
        return self;
    }
}
