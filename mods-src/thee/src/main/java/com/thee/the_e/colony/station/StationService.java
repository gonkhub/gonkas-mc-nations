package com.thee.the_e.colony.station;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.google.common.reflect.TypeToken;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.api.colony.requestsystem.requestable.Food;
import com.minecolonies.api.colony.requestsystem.requestable.MinimumStack;
import com.minecolonies.api.colony.requestsystem.requestable.Stack;
import com.minecolonies.api.util.ItemStackUtils;

import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.items.IItemHandler;

// Everything the caravan station DOES, as opposed to what it is registered as.
//
// TOUCHES MINECOLONIES TYPES — only ever reached from CaravanStationBuilding, which is only
// ever instantiated by a BuildingEntry that only exists when Minecolonies is loaded. The
// ledger it writes to (stock.StationLedger) deliberately names no Minecolonies type, so the
// guard stops here and the rest of the mod can read a colony's tradeable stock freely.
//
// What it does each pass:
//
//   register / deregister   when a station hut appears or goes
//   sweepAll                everything in the hut -> the ledger
//   cancelCourierRequests   leaves no request open for a Courier
//
// THE DIVISION OF LABOUR, since thee 1.52.0 (#35): the colony's STATION HANDS do every bit of
// carrying at the station - Warehouse to station and back, station to the train platform and back
// (StationHandAI). Couriers never deliver to or collect from it; the user's ruling, 2026-11-27.
// Up to 1.51.x this class raised Minecolonies requests (export top-ups, caravan food) and handed
// imports back into the hut for Couriers to collect; all of that is gone. A colony that hires no
// Station Hand therefore moves nothing between its Warehouse and its station: the station still
// trades what a player puts in the hut by hand, and imports wait in the station's ledger.

// WHAT HAPPENS WHILE THE COLONY IS DORMANT, because this is the first question anyone asks of
// a trade system and the answer is a ruling rather than an implementation detail.
//
// All of it needs the colony awake: tick() is driven by onColonyTick, the sweep needs
// getItemHandlerCap(), null with the hut's chunk unloaded, and the hands are citizens. Minecolonies
// keeps a colony loaded only while an owner or officer is online near it plus `loadtime` minutes
// (5 on this pack, and not across a restart), so an away player's colony has no citizens and no
// Station Hands and nothing can reach its station.
//
// The caravan layer, by contrast, is entirely offline: CaravanService.tick runs on the SERVER
// tick over SettlementData, so dispatch, travel, robbery, failure and arrival all happen with
// nothing loaded and nobody online.
//
// SO A DORMANT COLONY SHIPS ITS BUFFER AND THEN STOPS. The quota is that buffer. Asked whether
// an unloaded colony should instead keep producing — accruing at the rate the station was last
// seen shipping — the user said no (2026-11-22): the goods have to come from colonists or from a
// player's farm, and both of those need to be loaded. Shipping goods nobody made is spawning
// them from nothing, which is not a trade system.
//
// This is therefore NOT a gap to be closed by a future increment. A bigger buffer is a bigger
// quota and another station hut; that is the whole lever, and it is in the player's hands.
public final class StationService {

    // Not every colony tick. onColonyTick already fires on Minecolonies' own building cadence
    // (tens of seconds, not every tick), so this is a second gate only to keep the request
    // and sweep work off whatever that cadence turns out to be in a future version.
    //
    // 600 ticks (30s) matches the interval the deleted StockSync used, for the same reason it
    // was slack there: nothing goes wrong if a quota is topped up a few seconds late. A
    // caravan plans against the ledger and commits against the ledger, so there is no window
    // in which a stale figure can be acted on.
    private static final int WORK_INTERVAL_TICKS = 600;

    // AUTOMATIC EXPORT (thee 1.50.0, gonkhub/gonkas-mc-nations#32). A colony sitting on granite
    // because granite is its local stone should sell it without anyone setting a quota. Every
    // AUTO_INTERVAL_TICKS the station reads its colony's Warehouses, and for each item in the
    // `thee:auto_export` tag (stone, wood, ore, crops) holds for sale what is there above
    // AUTO_RESERVE, up to AUTO_PER_ITEM. A quota the player sets replaces the automatic amount
    // (StationLedger.exportTarget). Never automatic: anything the colony itself has an open
    // request for, or it would sell its Builder's cobblestone and then import it back.
    //
    // All automatic exports together take at most AUTO_CAPACITY_SHARE of the station's room, so
    // imports and the player's own quotas always have space.
    private static final int AUTO_INTERVAL_TICKS = 6_000;
    private static final int AUTO_RESERVE = 256;
    private static final int AUTO_PER_ITEM = 1_024;
    private static final double AUTO_CAPACITY_SHARE = 0.5D;
    private static final net.minecraft.tags.TagKey<Item> AUTO_EXPORT = net.minecraft.tags.TagKey.create(
            net.minecraft.core.registries.Registries.ITEM,
            net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(theE.MODID, "auto_export"));

    // A COLONY THE PUPPET MAYOR RUNS (#121, ruled Q7: "yes" to export quotas so an unclaimed colony
    // earns) sells harder: it keeps two stacks of each rather than AUTO_RESERVE, and its
    // fisherman's catch (`thee:mayor_export`) is on offer too. Its bank is fed only by what it sells.
    private static final int MAYOR_RESERVE = 128;
    private static final net.minecraft.tags.TagKey<Item> MAYOR_EXPORT = net.minecraft.tags.TagKey.create(
            net.minecraft.core.registries.Registries.ITEM,
            net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(theE.MODID, "mayor_export"));

    // What a station keeps back of an item before it offers the rest.
    public static int autoReserve(boolean mayor) {
        return mayor ? MAYOR_RESERVE : AUTO_RESERVE;
    }

    // Is `item` offered for export on its own?
    public static boolean autoExportable(Item item, boolean mayor) {
        return item.builtInRegistryHolder().is(AUTO_EXPORT) || (mayor && item.builtInRegistryHolder().is(MAYOR_EXPORT));
    }

    // THE MAYOR'S TEMPERAMENT (#134) shades what it sells. A trader keeps only one stack back; a
    // fisher puts its catch first and a farmer its crops when the station's room is shared out.
    // Builders and scholars sell as any mayor does.
    private static final int TRADER_RESERVE = 64;

    public static int autoReserve(boolean mayor, @org.jetbrains.annotations.Nullable com.thee.the_e.mayor.Temperament temperament) {
        return mayor && temperament == com.thee.the_e.mayor.Temperament.TRADER ? TRADER_RESERVE : autoReserve(mayor);
    }

    // Does this temperament offer `item` before anything else?
    public static boolean favoured(Item item, @org.jetbrains.annotations.Nullable com.thee.the_e.mayor.Temperament temperament) {
        if (temperament == com.thee.the_e.mayor.Temperament.FISHER) {
            return item.builtInRegistryHolder().is(MAYOR_EXPORT);
        }
        if (temperament == com.thee.the_e.mayor.Temperament.FARMER) {
            return item.builtInRegistryHolder().is(net.neoforged.neoforge.common.Tags.Items.CROPS);
        }
        return false;
    }

    private StationService() {
    }

    // ---- registration ----------------------------------------------------------------

    // A station hut has appeared: make sure its colony has a ledger and that this hut counts
    // as a frontage.
    //
    // Called on placement AND on every colony tick. Idempotent on purpose — StationLedger
    // .addStation refuses a duplicate position — because the paths by which a hut can become
    // known are several and all legitimate: a player places it, the Builder finishes it, a
    // colony reloads and replays its buildings, or a save predates this code entirely. A
    // registration that only happened on placement would silently miss every station in a
    // world that existed before the feature.
    static void register(IBuilding building) {
        final IColony colony = building.getColony();
        final Level level = colony.getWorld();
        if (level == null || level.getServer() == null) {
            return;
        }
        final MinecraftServer server = level.getServer();
        final SettlementData data = SettlementData.get(server);
        final StationLedger ledger =
                data.ledgerForColonyOrCreate(colony.getID(), colony.getDimension());

        if (ledger.addStation(building.getPosition())) {
            theE.LOGGER.info("[{}] caravan station registered for colony {} at {} ({} frontage(s))",
                    theE.MODID, colony.getID(), building.getPosition().toShortString(),
                    ledger.stations().size());
        }
        bindSettlement(server, colony, ledger, data);
    }

    // A station hut has gone: drop it as a frontage, KEEP THE GOODS.
    //
    // This is the destroy-safety requirement, and it costs nothing precisely because the
    // goods were never in the block. Losing the last station suspends trade — SettlementData
    // .hasStation is false for a ledger with no frontage, which both caravan scans filter
    // on — and re-placing a hut
    // restores access to the same stock. Deleting the stock here would mean a misplaced
    // pickaxe swing wipes a colony's export stockpile, which is the failure the whole
    // "ledger is not in the block" design exists to prevent.
    static void deregister(IBuilding building) {
        final IColony colony = building.getColony();
        final Level level = colony.getWorld();
        if (level == null || level.getServer() == null) {
            return;
        }
        final SettlementData data = SettlementData.get(level.getServer());
        final StationLedger ledger = data.ledgerForColony(colony.getID(), colony.getDimension());
        if (ledger == null) {
            return;
        }
        if (ledger.removeStation(building.getPosition())) {
            theE.LOGGER.info("[{}] caravan station removed for colony {} at {} ({} frontage(s) left, "
                            + "{} item(s) kept)",
                    theE.MODID, colony.getID(), building.getPosition().toShortString(),
                    ledger.stations().size(), ledger.totalStored());
        }
    }

    // Records which Settlement this colony is, ONCE, while the colony is resolvable.
    //
    // THIS IS WHAT MAKES OFFLINE TRADE WORK, and the direction matters. Going the other way —
    // settlement center -> ColonyIntegration.colonyAt -> colony id — needs the settlement's
    // chunk loaded, because resolving a colony from a position reads the world. A caravan
    // scan runs with nothing loaded, so that lookup would return no colony, which the caller
    // could only read as "this colony holds nothing": a colony that goes quiet would silently
    // stop trading instead of trading in the background, which is the exact promise
    // NATIONS.md makes to intermittent players.
    //
    // A station hut, by contrast, is only ever placed or ticked with its own chunk loaded. So
    // the binding is captured here and read back by settlement id forever after, with nothing
    // loaded and no Minecolonies call at all.
    //
    // Re-bound on every tick rather than only when empty, so a settlement chartered AFTER its
    // colony's station was built still gets picked up. Cheap: a linear scan over a handful of
    // settlements, and the write is skipped when nothing changed.
    private static void bindSettlement(MinecraftServer server, IColony colony, StationLedger ledger,
            SettlementData data) {
        final Level level = colony.getWorld();
        if (level == null) {
            return;
        }
        for (Settlement settlement : data.all()) {
            if (settlement.dimension() != colony.getDimension()) {
                continue;
            }
            if (!colony.isCoordInColony(level, settlement.center())) {
                continue;
            }
            if (ledger.settlementId().filter(id -> id.equals(settlement.id())).isEmpty()) {
                ledger.bindSettlement(settlement.id());
                theE.LOGGER.info("[{}] colony {} station ledger bound to settlement \"{}\"",
                        theE.MODID, colony.getID(), settlement.name());
            }
            return;
        }
        // No settlement covers this colony. The ledger keeps whatever binding it had rather
        // than being cleared: a colony whose claim shrinks away from its settlement's centre
        // for a tick should not lose its trade identity, and the only thing an unbound ledger
        // can do is be unreachable.
    }

    // ---- per-tick work ---------------------------------------------------------------

    static void tick(CaravanStationBuilding building) {
        final IColony colony = building.getColony();
        final Level level = colony.getWorld();
        if (level == null || level.getServer() == null) {
            return;
        }
        // THE GATE IS ELAPSED TIME SINCE THIS HUT'S LAST PASS, NOT `gameTime % 600 == 0`.
        //
        // The modulo gate is what kept the station from ever working (fixed thee 1.43.0).
        // This method is not called every tick: Minecolonies reaches building.onColonyTick
        // from Colony.worldTickSlow, a TickingTransition that fires every 20/60/100 ticks at
        // a phase set by a global offset counter (TickingTransition.tickOffsetVariant, 0-49)
        // and by when the colony happened to load -- read off the 1.1.1420 bytecode. A
        // callback on that cadence lands on a multiple of 600 only if its phase happens to
        // line up, roughly one colony load in a hundred. Every other load, sweep, top-up and
        // hand-off never ran: quotas were saved, nothing was ever requested, and goods put in
        // the hut sat there.
        //
        // The other services in this mod can gate on modulo because they run off the SERVER
        // tick, which visits every gameTime. A callback that skips ticks cannot.
        //
        // The timestamp is a plain field on the building and is not serialized. Losing it on
        // a reload means one early pass, which is harmless; the work itself is idempotent.
        final long now = level.getGameTime();
        final StationLedger existing =
                SettlementData.get(level.getServer()).ledgerForColony(colony.getID(), colony.getDimension());
        final boolean poked = existing != null && existing.takeWorkRequest();
        if (!poked && building.lastWorkTick != Long.MIN_VALUE
                && now - building.lastWorkTick < WORK_INTERVAL_TICKS) {
            return;
        }
        building.lastWorkTick = now;
        // A hut that has been placed but not yet built is not a station yet. Level 0 means
        // the Builder has not finished it, and sweeping its inventory at that point risks
        // taking materials that are there for construction rather than for trade.
        if (building.getBuildingLevel() <= 0) {
            return;
        }

        register(building);

        final SettlementData data = SettlementData.get(level.getServer());
        final StationLedger ledger = data.ledgerForColony(colony.getID(), colony.getDimension());
        if (ledger == null) {
            return;
        }
        // The STORE, not the raw ledger: capacity is a settlement property and lives on
        // SettlementStock, which is the only thing that knows both the ledger and the tier.
        final com.thee.the_e.stock.SettlementStock stock = data.stockOf(ledger);
        migrateLegacyStock(data, ledger, stock);
        // Food the caravans staged here still lack (#22), read once for all three passes.
        final int hungry = ledger.settlementId()
                .map(id -> com.thee.the_e.caravan.CaravanService.provisionShortfall(data, id)).orElse(0);
        // Station Hands at work (thee 1.52.0, #35): while any are hired here, train cargo goes onto
        // the platform for them. Renewed every pass, so it lapses a minute after the colony unloads
        // or the last hand is let go, and StationPlatform lands whatever was left.
        if (building.getAllAssignedCitizen().stream().anyMatch(c -> c.getJob() instanceof StationHandJob)) {
            ledger.markHandsActive(now + 1_200L);
        }
        refreshAutoExport(building, data, ledger, stock, now);
        // Counter stock the colony itself has come to need goes on to the Warehouse (#113).
        ledger.settlementId().map(data::byId).ifPresent(settlement ->
                com.thee.the_e.caravan.Counter.releaseForColony(level.getServer(), data, settlement, ledger));
        // STATION HANDS DO ALL THE CARRYING (thee 1.52.0, #35). The user's ruling, 2026-11-27: "a
        // courier should never deliver or pickup goods from the caravan station". So the station no
        // longer asks Couriers for anything (topUp, fetchProvisions and handOff are retired),
        // cancels whatever it asked them for before this version, and takes everything put in the
        // hut into its ledger so a Courier never finds goods there to collect. Between the Warehouse
        // and the station, both ways, is StationHandAI's work now.
        sweepAll(building, ledger, stock);
        cancelCourierRequests(building);

        // The station's screen reads the ledger, which this pass has just moved goods in and
        // out of. Marking the building dirty is what makes Minecolonies re-send the module to
        // anyone with the window open, so the figures they are looking at are this pass's.
        // Once per work interval, not once per colony tick: a GUI that refreshes every tick
        // over data that changes every thirty seconds is twenty-nine wasted packets.
        building.markDirty();
    }

    private static void refreshAutoExport(CaravanStationBuilding building, SettlementData data,
            StationLedger ledger, com.thee.the_e.stock.SettlementStock stock, long now) {
        if (building.lastAutoExportTick != Long.MIN_VALUE && now - building.lastAutoExportTick < AUTO_INTERVAL_TICKS) {
            return;
        }
        building.lastAutoExportTick = now;
        final MinecraftServer server = building.getColony().getWorld().getServer();
        final Map<Item, Integer> held = com.thee.the_e.colony.ColonyIntegration.warehouseContents(
                new com.thee.the_e.colony.ColonyIntegration.ColonyRef(ledger.colonyId(), ledger.dimension()));
        if (held.isEmpty()) {
            // Not loaded far enough to read, or nothing there: keep the last reading rather than
            // dropping every automatic export the moment one rack is out of range.
            return;
        }
        final Settlement settlement = ledger.settlementId().map(data::byId).orElse(null);
        final List<com.thee.the_e.colony.ColonyIntegration.Want> wants = settlement == null || server == null
                ? List.of() : com.thee.the_e.colony.ColonyDemand.wants(server, settlement);
        final boolean mayor = settlement != null && com.thee.the_e.mayor.Mayor.runs(
                new com.thee.the_e.colony.ColonyIntegration.ColonyRef(ledger.colonyId(), ledger.dimension()), settlement);
        final com.thee.the_e.mayor.Temperament temperament = mayor
                ? com.thee.the_e.mayor.Mayor.temperament(settlement) : null;
        final int reserve = autoReserve(mayor, temperament);

        // Biggest surplus first, so when the station's share of room runs out it is the goods the
        // colony has most of that are on offer. A mayor's favoured goods (#134) go ahead of that.
        final List<Map.Entry<Item, Integer>> candidates = new ArrayList<>();
        for (Map.Entry<Item, Integer> entry : held.entrySet()) {
            final Item item = entry.getKey();
            if (entry.getValue() <= reserve || !autoExportable(item, mayor)) {
                continue;
            }
            boolean wanted = false;
            for (com.thee.the_e.colony.ColonyIntegration.Want want : wants) {
                if (want.wants(item)) {
                    wanted = true;
                    break;
                }
            }
            if (!wanted) {
                candidates.add(Map.entry(item, entry.getValue() - reserve));
            }
        }
        candidates.sort(java.util.Comparator.<Map.Entry<Item, Integer>, Boolean>comparing(
                entry -> !favoured(entry.getKey(), temperament))
                .thenComparing(Map.Entry.<Item, Integer>comparingByValue().reversed()));
        int room = (int) Math.floor(stock.capacity() * AUTO_CAPACITY_SHARE);
        final Map<Item, Integer> next = new java.util.HashMap<>();
        for (Map.Entry<Item, Integer> entry : candidates) {
            if (room <= 0) {
                break;
            }
            // What the ledger already holds of it counts toward the target, so a station that
            // has fetched its export up does not ask for the same amount again on top.
            // Less what was bought over the counter (#113), which is for sale on top of this.
            final int target = Math.min(Math.min(AUTO_PER_ITEM, entry.getValue() + ledger.count(entry.getKey())
                    - ledger.counterHeld(entry.getKey())), room);
            next.put(entry.getKey(), target);
            room -= target;
        }
        ledger.setAutoExport(next);
    }

    // Hands a pre-1.8.0 settlement's own item ledger to the station ledger, once.
    //
    // THE ONE-STORE COLLAPSE NEEDED A WAY BACK FOR GOODS THAT ALREADY EXISTED. Before thee
    // 1.8.0 a Settlement carried its own stock and its own spoilage clock; that store is now
    // the colony's station ledger. Deleting the old field would have silently destroyed
    // whatever a live world had on its shelves, and a removal that loses player goods is not
    // a cleanup.
    //
    // Runs here rather than at load because THIS is the first moment the destination exists.
    // A settlement is loaded long before any colony is resolvable, so there is nowhere to put
    // the goods at load time; a station binding is the moment the colony, the settlement and
    // the ledger are all in hand at once.
    //
    // Ordering is the same rule the sweep follows and is not interchangeable: deposit first,
    // check what was accepted, and only then clear the source. Clearing first and finding the
    // destination full would destroy the difference.
    private static void migrateLegacyStock(SettlementData data, StationLedger ledger,
            com.thee.the_e.stock.SettlementStock stock) {
        final Settlement settlement = ledger.settlementId().map(data::byId).orElse(null);
        if (settlement == null || !settlement.hasLegacyStock()) {
            return;
        }

        // The clock first, so goods do not land and immediately read as infinitely stale
        // while the quote that prices them is being computed on some other thread's tick.
        settlement.legacyFreshness().forEach(ledger::markFresh);

        int moved = 0;
        int lost = 0;
        for (Map.Entry<Item, Integer> entry : settlement.legacyInventory().entrySet()) {
            final int accepted = stock.deposit(entry.getKey(), entry.getValue());
            moved += accepted;
            lost += entry.getValue() - accepted;
        }

        settlement.clearLegacyStock();
        if (lost > 0) {
            // Said loudly, because it means goods really are gone. The new capacity is the
            // settlement's tier capacity plus a station bonus, so a settlement that was at
            // its old tier cap with only one station can genuinely have less room than it had
            // — and an operator who sees this can raise the tier or build a second station.
            theE.LOGGER.warn("[{}] \"{}\" migrated {} item(s) to its station ledger and could not "
                            + "fit {} more ({}/{} used). Build another station.",
                    theE.MODID, settlement.name(), moved, lost, stock.totalStored(), stock.capacity());
        } else if (moved > 0) {
            theE.LOGGER.info("[{}] \"{}\" migrated {} item(s) from its old settlement ledger to {}",
                    theE.MODID, settlement.name(), moved, ledger.describe());
        }
    }

    // Everything in the hut goes into the ledger (thee 1.52.0, #35): a player stocking it by hand,
    // or goods a version before 1.52.0 handed back for Couriers. What is not for export, the hands
    // then carry on to the Warehouse. Bounded only by the ledger's room; what does not fit waits.
    private static void sweepAll(IBuilding building, StationLedger ledger, com.thee.the_e.stock.SettlementStock stock) {
        final IItemHandler handler = building.getItemHandlerCap();
        if (handler == null) {
            return;
        }
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            final ItemStack inSlot = handler.getStackInSlot(slot);
            if (ItemStackUtils.isEmpty(inSlot)) {
                continue;
            }
            final ItemStack offered = handler.extractItem(slot, inSlot.getCount(), true);
            if (ItemStackUtils.isEmpty(offered)) {
                continue;
            }
            final int accepted = stock.deposit(offered.getItem(), offered.getCount());
            if (accepted <= 0) {
                continue;
            }
            final ItemStack taken = handler.extractItem(slot, accepted, false);
            if (taken.getCount() < accepted) {
                stock.withdraw(offered.getItem(), accepted - taken.getCount());
            }
        }
    }

    // Cancels the Courier requests a station before 1.52.0 raised (export top-ups and food), so
    // none is left open for a Courier to answer. Cheap when there are none, which is every pass
    // after the first.
    private static void cancelCourierRequests(IBuilding building) {
        final var manager = building.getColony().getRequestManager();
        final List<com.minecolonies.api.colony.requestsystem.token.IToken<?>> tokens = new ArrayList<>();
        for (IRequest<? extends Stack> open : building.getOpenRequestsOfType(-1, TypeToken.of(Stack.class))) {
            tokens.add(open.getId());
        }
        for (IRequest<? extends Food> open : building.getOpenRequestsOfType(-1, TypeToken.of(Food.class))) {
            tokens.add(open.getId());
        }
        for (var token : tokens) {
            try {
                manager.updateRequestState(token,
                        com.minecolonies.api.colony.requestsystem.request.RequestState.CANCELLED);
            } catch (IllegalArgumentException ignored) {
                // Already resolved or gone this tick.
            }
        }
    }

    // ---- what the Station Hands carry (thee 1.52.0, #35) --------------------------------

    // What the station holds that should go to the Warehouse: everything above what it keeps for
    // export and errands, less the food caravans packing here still need. The same sum the retired
    // handOff made for Couriers. Item -> count.
    static Map<Item, Integer> forWarehouse(StationLedger ledger, int hungry) {
        final Map<Item, Integer> out = new java.util.LinkedHashMap<>();
        int foodKept = Math.max(0, hungry - foodWithinQuota(ledger));
        for (Map.Entry<Item, Integer> entry : ledger.goods().entrySet()) {
            final Item item = entry.getKey();
            int excess = entry.getValue() - ledger.keep(item);
            if (excess > 0 && foodKept > 0 && com.thee.the_e.caravan.CaravanService.isProvision(item)) {
                final int held = Math.min(excess, foodKept);
                excess -= held;
                foodKept -= held;
            }
            if (excess > 0) {
                out.put(item, excess);
            }
        }
        return out;
    }

    // What the station is short of its export amounts and errands, to fetch from the Warehouse - the
    // retired topUp's sum. Item -> count.
    static Map<Item, Integer> fromWarehouse(StationLedger ledger) {
        final java.util.Set<Item> items = new java.util.LinkedHashSet<>(ledger.quotas().keySet());
        items.addAll(ledger.autoExports().keySet());
        items.addAll(ledger.fetchingAll().keySet());
        final Map<Item, Integer> out = new java.util.LinkedHashMap<>();
        for (Item item : items) {
            final int short_ = ledger.keep(item) - ledger.count(item);
            if (short_ > 0) {
                out.put(item, short_);
            }
        }
        return out;
    }

    // All the food on the ledger: a caravan draws any edible (CaravanService.gatherProvisions).
    static int foodHeld(StationLedger ledger) {
        int food = 0;
        for (Map.Entry<Item, Integer> entry : ledger.goods().entrySet()) {
            if (com.thee.the_e.caravan.CaravanService.isProvision(entry.getKey())) {
                food += entry.getValue();
            }
        }
        return food;
    }

    // The food the ledger keeps anyway, under its own quotas.
    private static int foodWithinQuota(StationLedger ledger) {
        int food = 0;
        for (Map.Entry<Item, Integer> entry : ledger.goods().entrySet()) {
            if (com.thee.the_e.caravan.CaravanService.isProvision(entry.getKey())) {
                food += Math.min(entry.getValue(), ledger.keep(entry.getKey()));
            }
        }
        return food;
    }

    // NeoForge's IItemHandler has no whole-handler insert, only per-slot, so this walks the
    // slots and returns what would not fit. Simulation and the real thing share the code
    // precisely so the two cannot disagree about which slots accept what.
    private static ItemStack insert(IItemHandler handler, ItemStack stack, boolean simulate) {
        ItemStack remaining = stack;
        for (int slot = 0; slot < handler.getSlots() && !ItemStackUtils.isEmpty(remaining); slot++) {
            remaining = handler.insertItem(slot, remaining, simulate);
        }
        return remaining;
    }

    // Exposed so the station hut can be found from a position without the caller holding a
    // Minecolonies type — used by the /station command to say which colony a hut belongs to.
    static BlockPos positionOf(IBuilding building) {
        return building.getPosition();
    }
}
