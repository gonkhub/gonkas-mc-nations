package com.thee.the_e.stock;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;

// What a colony can trade, and the frontages it trades through.
//
// THE ONE PROPERTY EVERYTHING ELSE FOLLOWS FROM: this is global SavedData keyed by colony,
// not state on a block. It therefore answers with no chunks loaded, which is what keeps the
// promise NATIONS.md makes to intermittent players — "your market keeps being served by
// empire caravans while you are offline". The two previous attempts at this (CachedStock, a
// read-cache; StockSync, a refresh pass) existed only because stock was going to be read out
// of a Minecolonies warehouse, which is blocks and can simply be unreachable. Both are
// deleted. Nothing here can be unreachable.
//
// NO MINECOLONIES TYPES. Deliberate, and it is what lets SettlementData and CaravanService
// hold and use these without a guard. A colony is identified by the int id and dimension key
// that ColonyIntegration.ColonyRef already exposes as plain Minecraft types — resolving a
// colony needs Minecolonies, but naming one does not.
//
// SEVERAL STATIONS, ONE LEDGER. `stations` is a list of hut positions; the goods are not in
// any of them. That is what makes breaking a station block safe: there is nothing in the
// block to lose, and re-placing one restores access to the same stock. A sprawling colony can
// put a rail depot on one side and a dock on the other and still have exactly one answer to
// "what is this colony exporting".
//
// THE EMPTY-STATIONS CASE IS NOT THE SAME AS NO LEDGER. A ledger with zero stations keeps its
// goods and refuses to trade (see SettlementData.stock). Deleting the stock when the last hut
// is broken would make a misplaced pickaxe swing destroy a colony's whole export stockpile.
public final class StationLedger {

    public static final Codec<StationLedger> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.INT.fieldOf("colonyId").forGetter(StationLedger::colonyId),
            Level.RESOURCE_KEY_CODEC.fieldOf("dimension").forGetter(StationLedger::dimension),
            Codec.unboundedMap(BuiltInRegistries.ITEM.byNameCodec(), Codec.INT)
                    .optionalFieldOf("goods", Map.<Item, Integer>of()).forGetter(StationLedger::goods),
            // What the station asks the colony's Couriers to keep it stocked with. Separate
            // from `goods` because a quota is an INTENTION and stock is a FACT: a quota for
            // an item the colony currently holds none of is the whole point of the top-up,
            // so the two maps necessarily have different key sets.
            Codec.unboundedMap(BuiltInRegistries.ITEM.byNameCodec(), Codec.INT)
                    .optionalFieldOf("quotas", Map.<Item, Integer>of()).forGetter(StationLedger::quotas),
            BlockPos.CODEC.listOf().optionalFieldOf("stations", List.of()).forGetter(StationLedger::stations),
            // THE SPOILAGE CLOCK, moved here from Settlement when the settlement's own item
            // ledger was collapsed into this one. It is a property of goods sitting on a
            // shelf, so it had to follow the shelf: PricingEngine reads it on both legs of
            // every quote, and a clock measuring a store the goods are no longer in would
            // have quietly broken the round-trip backstop rather than erroring.
            Codec.unboundedMap(BuiltInRegistries.ITEM.byNameCodec(), Codec.LONG)
                    .optionalFieldOf("freshness", Map.<Item, Long>of()).forGetter(StationLedger::freshness),
            // The Settlement bound to this colony, recorded WHEN A STATION REGISTERS rather
            // than resolved on demand.
            //
            // This is the load-bearing trick for offline trade. Going the other way —
            // settlement center -> colonyAt(server, dim, pos) -> colony id — needs the
            // settlement's chunk loaded, so an offline colony would resolve to no ledger and
            // a caravan would read it as holding nothing. A station is only ever placed or
            // built with its own chunk loaded, which is a moment when the colony IS
            // resolvable, so the binding is captured then and read back forever after with
            // nothing loaded.
            //
            // The alternative was a colony id on Settlement itself, which would have to ride
            // inside Extras — Settlement's CODEC group is at RecordCodecBuilder's sixteen
            // field ceiling — and would touch every Settlement construction site.
            UUIDUtil.CODEC.optionalFieldOf("settlement").forGetter(StationLedger::settlementId),
            // Lifetime trade figures for the Trade Stats tab (thee 1.45.0). Optional, so every
            // save from before it loads with a blank record.
            StationStats.CODEC.optionalFieldOf("stats").forGetter(ledger -> Optional.of(ledger.stats)),
            // What the station offers for export on its own (thee 1.50.0, #32): bulk goods the
            // colony's Warehouse holds above a reserve. PERSISTED, unlike `fetching`: it is
            // computed while the colony is loaded, and a dormant colony must go on selling the
            // buffer it was holding for export rather than see it all as goods for the
            // Warehouse the moment the colony unloads.
            Codec.unboundedMap(BuiltInRegistries.ITEM.byNameCodec(), Codec.INT)
                    .optionalFieldOf("auto", Map.<Item, Integer>of()).forGetter(StationLedger::autoExports),
            // Items the player has said never to export automatically (thee 1.51.0, #33).
            BuiltInRegistries.ITEM.byNameCodec().listOf().optionalFieldOf("never", List.of())
                    .forGetter(ledger -> List.copyOf(ledger.neverExport)),
            // Orders the player placed from the Imports tab (thee 1.51.0, #33).
            StationOrder.CODEC.listOf().optionalFieldOf("orders", List.of()).forGetter(StationLedger::orders),
            // Station Hands (thee 1.52.0, #35): train cargo set down on the platform and not yet
            // carried in, and how much of each outgoing item the hands have already carried out.
            PlatformParcel.CODEC.listOf().optionalFieldOf("platformIn", List.of()).forGetter(StationLedger::platformIn),
            Codec.unboundedMap(BuiltInRegistries.ITEM.byNameCodec(), Codec.INT)
                    .optionalFieldOf("platformOut", Map.<Item, Integer>of()).forGetter(StationLedger::platformOut),
            // The counter (thee 1.65.0, #113): what the owner set, what it has spent today, and
            // the goods bought over it that the station is holding for sale.
            CounterState.CODEC.optionalFieldOf("counter").forGetter(StationLedger::counterState)
    ).apply(instance, StationLedger::new));

    // The counter's saved state. `budget` -1 is "the pack's default", `margin` -1 is automatic.
    public record CounterState(long budget, int margin, long day, long spent, Map<Item, Integer> held) {
        static final Codec<CounterState> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.LONG.optionalFieldOf("budget", -1L).forGetter(CounterState::budget),
                Codec.INT.optionalFieldOf("margin", -1).forGetter(CounterState::margin),
                Codec.LONG.optionalFieldOf("day", 0L).forGetter(CounterState::day),
                Codec.LONG.optionalFieldOf("spent", 0L).forGetter(CounterState::spent),
                Codec.unboundedMap(BuiltInRegistries.ITEM.byNameCodec(), Codec.INT)
                        .optionalFieldOf("held", Map.<Item, Integer>of()).forGetter(CounterState::held)
        ).apply(instance, CounterState::new));
    }

    private final int colonyId;
    private final ResourceKey<Level> dimension;
    private final Map<Item, Integer> goods = new HashMap<>();
    private final Map<Item, Integer> quotas = new HashMap<>();
    private final List<BlockPos> stations = new ArrayList<>();
    private final Map<Item, Long> freshness = new HashMap<>();
    private Optional<UUID> settlementId;
    private final StationStats stats;
    private Map<Item, Integer> autoExport = Map.of();
    private final java.util.Set<Item> neverExport = new java.util.HashSet<>();
    private final List<StationOrder> orders = new ArrayList<>();
    private final List<PlatformParcel> platformIn = new ArrayList<>();
    private final Map<Item, Integer> platformOut = new HashMap<>();
    private long counterBudget = -1L;
    private int counterMargin = -1;
    private long counterDay;
    private long counterSpent;
    private final Map<Item, Integer> counterHeld = new HashMap<>();

    // Set by whoever owns this ledger's storage, so a mutation can mark the save dirty
    // without this class knowing what SavedData is. Same `attach` arrangement Settlement and
    // Nation already use.
    @Nullable
    private net.minecraft.world.level.saveddata.SavedData parent;

    public StationLedger(int colonyId, ResourceKey<Level> dimension, Map<Item, Integer> goods,
            Map<Item, Integer> quotas, List<BlockPos> stations, Map<Item, Long> freshness,
            Optional<UUID> settlementId) {
        this(colonyId, dimension, goods, quotas, stations, freshness, settlementId, Optional.empty());
    }

    public StationLedger(int colonyId, ResourceKey<Level> dimension, Map<Item, Integer> goods,
            Map<Item, Integer> quotas, List<BlockPos> stations, Map<Item, Long> freshness,
            Optional<UUID> settlementId, Optional<StationStats> stats) {
        this(colonyId, dimension, goods, quotas, stations, freshness, settlementId, stats, Map.of());
    }

    public StationLedger(int colonyId, ResourceKey<Level> dimension, Map<Item, Integer> goods,
            Map<Item, Integer> quotas, List<BlockPos> stations, Map<Item, Long> freshness,
            Optional<UUID> settlementId, Optional<StationStats> stats, Map<Item, Integer> autoExport) {
        this(colonyId, dimension, goods, quotas, stations, freshness, settlementId, stats, autoExport, List.of(),
                List.of());
    }

    public StationLedger(int colonyId, ResourceKey<Level> dimension, Map<Item, Integer> goods,
            Map<Item, Integer> quotas, List<BlockPos> stations, Map<Item, Long> freshness,
            Optional<UUID> settlementId, Optional<StationStats> stats, Map<Item, Integer> autoExport,
            List<Item> never, List<StationOrder> orders) {
        this(colonyId, dimension, goods, quotas, stations, freshness, settlementId, stats, autoExport, never, orders,
                List.of(), Map.of());
    }

    public StationLedger(int colonyId, ResourceKey<Level> dimension, Map<Item, Integer> goods,
            Map<Item, Integer> quotas, List<BlockPos> stations, Map<Item, Long> freshness,
            Optional<UUID> settlementId, Optional<StationStats> stats, Map<Item, Integer> autoExport,
            List<Item> never, List<StationOrder> orders, List<PlatformParcel> platformIn,
            Map<Item, Integer> platformOut) {
        this(colonyId, dimension, goods, quotas, stations, freshness, settlementId, stats, autoExport, never, orders,
                platformIn, platformOut, Optional.empty());
    }

    public StationLedger(int colonyId, ResourceKey<Level> dimension, Map<Item, Integer> goods,
            Map<Item, Integer> quotas, List<BlockPos> stations, Map<Item, Long> freshness,
            Optional<UUID> settlementId, Optional<StationStats> stats, Map<Item, Integer> autoExport,
            List<Item> never, List<StationOrder> orders, List<PlatformParcel> platformIn,
            Map<Item, Integer> platformOut, Optional<CounterState> counter) {
        counter.ifPresent(saved -> {
            this.counterBudget = saved.budget();
            this.counterMargin = saved.margin();
            this.counterDay = saved.day();
            this.counterSpent = saved.spent();
            saved.held().forEach((item, count) -> {
                if (count > 0) {
                    this.counterHeld.put(item, count);
                }
            });
        });
        for (PlatformParcel parcel : platformIn) {
            if (parcel.count() > 0) {
                this.platformIn.add(parcel);
            }
        }
        platformOut.forEach((item, count) -> {
            if (count > 0) {
                this.platformOut.put(item, count);
            }
        });
        this.neverExport.addAll(never);
        for (StationOrder order : orders) {
            if (order.remaining() > 0) {
                this.orders.add(order);
            }
        }
        this.autoExport = Map.copyOf(autoExport);
        this.stats = stats.orElseGet(StationStats::new);
        this.colonyId = colonyId;
        this.dimension = dimension;
        // Zero and negative counts are dropped on the way in rather than tolerated. A stored
        // zero is indistinguishable from absence to every reader, so keeping it only grows
        // the save file and the iteration cost; a negative would make count() lie about a
        // debt nothing can collect.
        goods.forEach((item, count) -> {
            if (count > 0) {
                this.goods.put(item, count);
            }
        });
        quotas.forEach((item, target) -> {
            if (target > 0) {
                this.quotas.put(item, target);
            }
        });
        this.stations.addAll(stations);
        this.freshness.putAll(freshness);
        this.settlementId = settlementId;
    }

    // AN OUTPOST'S LEDGER (thee 1.72.0, #116). An outpost trades like a colony and has no colony,
    // so its ledger is keyed by a made-up colony id from this number DOWN (OutpostData hands them
    // out). Minecolonies only ever issues positive ids and the test harness uses a band far above
    // this one, so the range itself says what the ledger is, with nothing to save or migrate.
    public static final int OUTPOST_IDS_FROM = -2_000_000;

    // No colony behind this ledger: no citizens to feed or please, no Warehouse, no Station Hands.
    // Everything on it was put there by its owner or bought for them.
    public boolean isOutpost() {
        return colonyId <= OUTPOST_IDS_FROM;
    }

    public static StationLedger forColony(int colonyId, ResourceKey<Level> dimension) {
        return new StationLedger(colonyId, dimension, Map.of(), Map.of(), List.of(), Map.of(),
                Optional.empty());
    }

    public void attach(net.minecraft.world.level.saveddata.SavedData parent) {
        this.parent = parent;
    }

    private void markDirty() {
        if (parent != null) {
            parent.setDirty();
        }
    }

    public int colonyId() {
        return colonyId;
    }

    public ResourceKey<Level> dimension() {
        return dimension;
    }

    public boolean isColony(int id, ResourceKey<Level> dim) {
        return colonyId == id && dimension == dim;
    }

    public Map<Item, Integer> goods() {
        return Collections.unmodifiableMap(goods);
    }

    public Map<Item, Integer> quotas() {
        return Collections.unmodifiableMap(quotas);
    }

    public List<BlockPos> stations() {
        return Collections.unmodifiableList(stations);
    }

    public Optional<UUID> settlementId() {
        return settlementId;
    }

    public StationStats stats() {
        return stats;
    }

    // StationStats mutates the record in place and calls this, so the save is marked dirty
    // without StationStats knowing what owns it.
    void statsChanged() {
        markDirty();
    }

    public void bindSettlement(@Nullable UUID settlement) {
        this.settlementId = Optional.ofNullable(settlement);
        markDirty();
    }

    // ---- frontages -------------------------------------------------------------------

    // Whether this colony has anywhere to trade THROUGH. Not whether it has goods.
    public boolean hasStation() {
        return !stations.isEmpty();
    }

    // Registering an already-known position is a no-op rather than an append.
    //
    // Load-bearing, not tidiness: a hut can be re-registered by several paths that are all
    // legitimate — placement, the Builder finishing it, a colony reload replaying its
    // buildings — and a duplicate entry would multiply capacity() by however many times the
    // same block happened to announce itself.
    public boolean addStation(BlockPos pos) {
        BlockPos immutable = pos.immutable();
        if (stations.contains(immutable)) {
            return false;
        }
        stations.add(immutable);
        markDirty();
        return true;
    }

    public boolean removeStation(BlockPos pos) {
        if (stations.remove(pos.immutable())) {
            markDirty();
            return true;
        }
        return false;
    }

    // ---- quotas ----------------------------------------------------------------------

    public int quota(Item item) {
        return quotas.getOrDefault(item, 0);
    }

    // A target of zero or less removes the quota rather than storing it, so "stop asking for
    // this" and "never asked for this" are the same state. Two ways to spell the same thing
    // is how a top-up pass ends up raising a request for nothing.
    public void setQuota(Item item, int target) {
        // Every edit asks for a work pass on the next colony tick, whatever it changed. A
        // player who has just typed "keep 256 wheat" into the manifest should see the station
        // ask its Couriers within seconds, not after whatever is left of a thirty-second
        // window -- that wait reads exactly like the station being broken.
        workRequested = true;
        if (target <= 0) {
            if (quotas.remove(item) != null) {
                markDirty();
            }
            return;
        }
        quotas.put(item, target);
        markDirty();
    }

    // NOT PERSISTED, on purpose. It only shortens a wait that a restart ends anyway: a
    // freshly loaded station runs its first pass at once (StationService.tick), so a request
    // lost with the server costs nothing.
    private boolean workRequested;

    // Reads and clears the flag in one go, so two stations in the same colony cannot both
    // answer one edit with a pass each.
    public boolean takeWorkRequest() {
        final boolean requested = workRequested;
        workRequested = false;
        return requested;
    }

    // ---- fetched for sister colonies (thee 1.45.0) --------------------------------------

    // What this station is gathering from its OWN colony's Warehouse to pass, free, to other
    // colonies of the same nation (caravan.ImperialSupply). It is held on top of the minimum
    // stock: the top-up asks Couriers for quota + fetching, the sweep takes up to that, and the
    // hand-off only returns what is above it.
    //
    // NOT PERSISTED and REPLACED WHOLESALE every supply pass, never added to: it is a fresh
    // reading of what the sisters still need, so a restart or a need that went away can only
    // ever shrink it, and anything gathered past it simply goes back to the Warehouse.
    private Map<Item, Integer> fetching = Map.of();

    public int fetching(Item item) {
        return fetching.getOrDefault(item, 0);
    }

    public Map<Item, Integer> fetchingAll() {
        return fetching;
    }

    public void setFetching(Map<Item, Integer> next) {
        if (!next.equals(fetching)) {
            // A new errand should reach the Couriers on the next colony tick, not after the
            // rest of a thirty-second wait, for the same reason a quota edit does.
            if (!fetching.keySet().containsAll(next.keySet())) {
                workRequested = true;
            }
            fetching = Map.copyOf(next);
        }
    }

    // ---- automatic export (thee 1.50.0, #32) ------------------------------------------

    public int autoExport(Item item) {
        return autoExport.getOrDefault(item, 0);
    }

    public Map<Item, Integer> autoExports() {
        return autoExport;
    }

    // Replaced wholesale by StationService each time it re-reads the Warehouse.
    public void setAutoExport(Map<Item, Integer> next) {
        if (!next.equals(autoExport)) {
            if (!autoExport.keySet().containsAll(next.keySet())) {
                workRequested = true;
            }
            autoExport = Map.copyOf(next);
            markDirty();
        }
    }

    // What this station holds for sale: the player's quota where one is set, which always wins,
    // otherwise the automatic amount, unless the player said never (1.51.0, #33).
    //
    // Whatever was bought over the counter (#113) is for sale on top of either: it was bought to
    // be sold on, and "never export" is about what leaves the Warehouse on its own.
    public int exportTarget(Item item) {
        final int held = counterHeld(item);
        final int set = quota(item);
        if (set > 0) {
            return set + held;
        }
        if (neverExport.contains(item)) {
            return held;
        }
        // A luxury (#104): everything above what the colony keeps for its own citizens. An
        // outpost has none, and sells a luxury like anything else it has shelved.
        if (Luxuries.is(item) && !isOutpost()) {
            return Math.max(0, count(item) - Luxuries.KEEP);
        }
        return autoExport(item) + held;
    }

    // ---- the counter (thee 1.65.0, #113) ----------------------------------------------
    //
    // GOODS BOUGHT OVER THE COUNTER STAY AT THE STATION. `counterHeld` is how many of each item
    // the station holds because a player sold them here. They count as for sale (exportTarget) and
    // as kept (keep), so the network can buy them and the Station Hands do not carry them to the
    // Warehouse. They go in only when the colony itself asks for them (caravan.Counter releases
    // them). They are the LAST of an item to leave: debit() only trims the figure down to what is
    // left, so stock held under a quota sells first and is fetched up again as it always was.

    // Spurs a day this colony spends at its counter; -1 until the owner sets one, meaning the
    // pack's default (MarketConfig.Economy.counterBudget).
    public long counterBudget() {
        return counterBudget;
    }

    public void setCounterBudget(long spurs) {
        final long next = Math.max(-1L, Math.min(spurs, 1_000_000_000L));
        if (next != counterBudget) {
            counterBudget = next;
            markDirty();
        }
    }

    // The margin in percent the owner set, or -1 for automatic.
    public int counterMargin() {
        return counterMargin;
    }

    public void setCounterMargin(int percent) {
        final int next = Math.max(-1, Math.min(percent, 95));
        if (next != counterMargin) {
            counterMargin = next;
            markDirty();
        }
    }

    public long counterSpent(long day) {
        return day == counterDay ? counterSpent : 0L;
    }

    public void counterSpend(long day, long spurs) {
        if (day != counterDay) {
            counterDay = day;
            counterSpent = 0L;
        }
        counterSpent += Math.max(0L, spurs);
        markDirty();
    }

    public int counterHeld(Item item) {
        return Math.min(counterHeld.getOrDefault(item, 0), count(item));
    }

    public Map<Item, Integer> counterHeldAll() {
        return Collections.unmodifiableMap(counterHeld);
    }

    // Call AFTER the goods are on the ledger: the figure never stands above the count.
    public void holdAtCounter(Item item, int amount) {
        if (amount > 0) {
            counterHeld.put(item, Math.min(count(item), counterHeld.getOrDefault(item, 0) + amount));
            markDirty();
        }
    }

    // Lets up to `amount` go on to the colony; returns how many were let go.
    public int releaseFromCounter(Item item, int amount) {
        final int released = Math.min(Math.max(0, amount), counterHeld(item));
        if (released > 0) {
            trimCounter(item, counterHeld(item) - released);
            markDirty();
        }
        return released;
    }

    // Back to a counter nobody has touched. For the test harness, whose fixture ledgers outlive
    // the run that made them.
    public void clearCounter() {
        counterBudget = -1L;
        counterMargin = -1;
        counterDay = 0L;
        counterSpent = 0L;
        counterHeld.clear();
        markDirty();
    }

    private void trimCounter(Item item, int most) {
        if (counterHeld.getOrDefault(item, 0) > most) {
            if (most > 0) {
                counterHeld.put(item, most);
            } else {
                counterHeld.remove(item);
            }
        }
    }

    private Optional<CounterState> counterState() {
        if (counterBudget < 0L && counterMargin < 0 && counterSpent <= 0L && counterHeld.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new CounterState(counterBudget, counterMargin, counterDay, counterSpent, Map.copyOf(counterHeld)));
    }

    // ---- never export (thee 1.51.0, #33) ----------------------------------------------

    public boolean neverExports(Item item) {
        return neverExport.contains(item);
    }

    public java.util.Set<Item> neverExports() {
        return java.util.Collections.unmodifiableSet(neverExport);
    }

    public void setNeverExport(Item item, boolean never) {
        if (never ? neverExport.add(item) : neverExport.remove(item)) {
            workRequested = true;
            markDirty();
        }
    }

    // ---- the platform (thee 1.52.0, #35) ---------------------------------------------
    //
    // Mutated only through caravan/StationPlatform, which is what keeps "on the platform" and "in
    // the station" from ever both holding the same goods.

    public List<PlatformParcel> platformIn() {
        return Collections.unmodifiableList(platformIn);
    }

    public Map<Item, Integer> platformOut() {
        return Collections.unmodifiableMap(platformOut);
    }

    public void addToPlatform(PlatformParcel parcel) {
        if (parcel.count() <= 0) {
            return;
        }
        for (int i = 0; i < platformIn.size(); i++) {
            final PlatformParcel there = platformIn.get(i);
            if (there.item() == parcel.item() && there.shipment().equals(parcel.shipment())) {
                platformIn.set(i, new PlatformParcel(there.item(), there.count() + parcel.count(), there.shipment()));
                markDirty();
                return;
            }
        }
        platformIn.add(parcel);
        markDirty();
    }

    // Takes up to `count` of the matching parcel off the platform; returns how many were there.
    public int takeFromPlatform(PlatformParcel which, int count) {
        for (int i = 0; i < platformIn.size(); i++) {
            final PlatformParcel there = platformIn.get(i);
            if (there.item() == which.item() && there.shipment().equals(which.shipment())) {
                final int taken = Math.min(count, there.count());
                if (taken >= there.count()) {
                    platformIn.remove(i);
                } else {
                    platformIn.set(i, there.less(taken));
                }
                markDirty();
                return taken;
            }
        }
        return 0;
    }

    public int stagedOut(Item item) {
        return platformOut.getOrDefault(item, 0);
    }

    public void setStagedOut(Item item, int count) {
        if (count <= 0) {
            if (platformOut.remove(item) != null) {
                markDirty();
            }
            return;
        }
        platformOut.put(item, count);
        markDirty();
    }

    public void clearStagedOut() {
        if (!platformOut.isEmpty()) {
            platformOut.clear();
            markDirty();
        }
    }

    // Until when this station counts as having Station Hands at work. Set by StationService each
    // time the hut ticks with hands assigned, so it lapses on its own a minute after the colony
    // unloads or the last hand is fired. NOT PERSISTED: after a restart trains unload instantly
    // until the station has ticked once, which is the safe side.
    private long handsActiveUntil = Long.MIN_VALUE;

    public boolean handsActive(long gameTime) {
        return gameTime < handsActiveUntil;
    }

    public void markHandsActive(long until) {
        handsActiveUntil = until;
    }

    // ---- player orders (thee 1.51.0, #33) ---------------------------------------------

    public List<StationOrder> orders() {
        return Collections.unmodifiableList(orders);
    }

    // Both ask for a work pass, which is also what re-sends the station's tabs to anyone looking,
    // so the order list updates within a colony tick rather than at the next 30-second pass.
    public void addOrder(StationOrder order) {
        orders.add(order);
        workRequested = true;
        markDirty();
    }

    public boolean cancelOrder(UUID id) {
        if (orders.removeIf(order -> order.id().equals(id))) {
            workRequested = true;
            markDirty();
            return true;
        }
        return false;
    }

    // Goods of `item` reached this colony: count them off its orders, oldest first.
    public void delivered(Item item, int count) {
        int left = count;
        for (int i = 0; i < orders.size() && left > 0; i++) {
            final StationOrder order = orders.get(i);
            if (order.item() != item) {
                continue;
            }
            final int take = Math.min(left, order.remaining());
            orders.set(i, order.less(take));
            left -= take;
        }
        if (orders.removeIf(order -> order.remaining() <= 0) || left < count) {
            markDirty();
        }
    }

    // How much of an item this station keeps in its ledger: what it holds for export plus what it
    // is fetching for sisters. Everything above this is handed back to the colony.
    public int keep(Item item) {
        // Luxuries are used at the station (#104): none of them goes on to the Warehouse.
        if (Luxuries.is(item) && !isOutpost()) {
            return Math.max(count(item), fetching(item));
        }
        return exportTarget(item) + fetching(item);
    }

    // ---- StockSource -----------------------------------------------------------------

    public int count(Item item) {
        return goods.getOrDefault(item, 0);
    }

    public int totalStored() {
        int total = 0;
        for (int count : goods.values()) {
            total += count;
        }
        return total;
    }

    // Adds `amount`, UNCLAMPED, and returns it.
    //
    // Deliberately not called deposit() and deliberately not bounded: capacity is a
    // settlement property and lives on SettlementStock, which is the only caller. A second
    // clamp here, against a capacity computed differently, is exactly how two stores start
    // disagreeing about what fits — so this one trusts its caller and the caller is the one
    // place that knows.
    int credit(Item item, int amount) {
        if (amount <= 0) {
            return 0;
        }
        goods.merge(item, amount, Integer::sum);
        markDirty();
        return amount;
    }

    // Removes up to `amount`, returns how many were actually taken.
    int debit(Item item, int amount) {
        if (amount <= 0) {
            return 0;
        }
        int removed = Math.min(amount, count(item));
        if (removed > 0) {
            int left = count(item) - removed;
            if (left > 0) {
                goods.put(item, left);
            } else {
                goods.remove(item);
            }
            trimCounter(item, left);
            markDirty();
        }
        return removed;
    }

    public String describe() {
        return "colony " + colonyId + " station";
    }

    // ---- the spoilage clock ----------------------------------------------------------
    //
    // Moved here wholesale from Settlement with the goods. Unchanged arithmetic: the exploits
    // the partial-recovery rule exists to defeat are documented on recoverFreshness and were
    // found in play, so this was a move and not a rewrite.

    public Map<Item, Long> freshness() {
        return Collections.unmodifiableMap(freshness);
    }

    public long freshnessTick(Item item, long fallback) {
        return freshness.getOrDefault(item, fallback);
    }

    public void markFresh(Item item, long gameTime) {
        freshness.put(item, gameTime);
        markDirty();
    }

    // Winds the clock PART of the way back to now, by however much of the shelf left.
    //
    // Partial rather than a full reset, and that is the whole point. A full reset let a
    // player buy spoiled stock cheap and immediately sell it back at the revived price; no
    // reset at all let them keep a stale pile sitting there as a permanent discount shelf,
    // topping it up only as fast as they drained it. Moving the clock in proportion to what
    // actually left means clearing a market genuinely revives it while nibbling at it barely
    // moves the price — and the amount it moves is bounded, which is what lets PricingEngine's
    // round-trip backstop stay out of the way.
    public void recoverFreshness(Item item, double fraction, long gameTime) {
        Long tick = freshness.get(item);
        if (tick == null || fraction <= 0.0D) {
            return;
        }
        long elapsed = gameTime - tick;
        if (elapsed <= 0L) {
            return;
        }
        long advanced = tick + Math.round(elapsed * Math.min(1.0D, fraction));
        if (advanced > tick) {
            freshness.put(item, advanced);
            markDirty();
        }
    }

    // Debug only (`/settlement age`): winds every clock back so time-dependent behaviour can
    // be observed without running the ticks.
    //
    // Seeds a clock for anything in stock that has none, rather than only shifting entries
    // that already exist. Without that the command silently does nothing for stock that
    // arrived by a path which never started a clock, which made spoilage look broken when it
    // was the test setup that was.
    public void ageFreshness(long ticks, long gameTime) {
        for (Item item : goods.keySet()) {
            freshness.putIfAbsent(item, gameTime);
        }
        freshness.replaceAll((item, tick) -> tick - ticks);
        markDirty();
    }
}
