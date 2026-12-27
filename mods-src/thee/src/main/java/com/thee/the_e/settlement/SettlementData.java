package com.thee.the_e.settlement;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Codec;

import com.thee.the_e.caravan.Caravan;
import com.thee.the_e.caravan.CaravanJob;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;

// World-wide registry of chartered settlements (ECONOMY_DESIGN.md §6.4).
//
// Backed by SavedData rather than per-chunk AttachmentTypes: settlements are sparse
// (§6.1 expects 2-4 real hubs from a small curated eligible set), so one queryable
// registry beats attaching data to every chunk. Lookups are linear scans for the same
// reason — an index would be premature at this cardinality.
public class SettlementData extends SavedData {
    public static final String ID = theE.MODID + "_settlements";

    private static final Codec<List<Settlement>> LIST_CODEC = Settlement.CODEC.listOf();
    private static final Codec<List<Caravan>> CARAVAN_CODEC = Caravan.CODEC.listOf();
    private static final Codec<List<CaravanJob>> CARAVAN_JOB_CODEC = CaravanJob.CODEC.listOf();
    private static final Codec<List<com.thee.the_e.nation.Nation>> NATION_CODEC =
            com.thee.the_e.nation.Nation.CODEC.listOf();
    private static final Codec<List<com.thee.the_e.nation.MembershipInvite>> INVITE_CODEC =
            com.thee.the_e.nation.MembershipInvite.CODEC.listOf();
    private static final Codec<List<com.thee.the_e.stock.StationLedger>> STATION_CODEC =
            com.thee.the_e.stock.StationLedger.CODEC.listOf();

    private final Map<UUID, Settlement> byId = new HashMap<>();
    // Caravans live here rather than in their own SavedData: their cargo has already left
    // a settlement's inventory, so settlements and in-transit goods must be saved and
    // loaded atomically or a crash between two writes could duplicate or destroy goods.
    private final List<Caravan> caravans = new ArrayList<>();
    // Staged jobs have ALSO already withdrawn their goods and payment (§6.6 staging
    // phase) even though they are not yet a travelling Caravan — same atomicity reasoning
    // as caravans above applies here.
    private final List<CaravanJob> stagingJobs = new ArrayList<>();
    // Nations (NATIONS.md). Here rather than in their own SavedData for the same atomicity
    // reason as caravans above: a tithe moves spurs out of a settlement's treasury and into
    // a nation's, so both ledgers must land in one file or a crash between two writes could
    // duplicate or destroy money. Membership is held on the Nation, so a settlement has no
    // nation field that could disagree with one -- "which nation holds this settlement" is a
    // linear scan, the same trade this class already makes for settlements themselves.
    private final Map<UUID, com.thee.the_e.nation.Nation> nations = new HashMap<>();
    // Membership invites awaiting an answer (nation <-> colony). Not stored on the Nation,
    // because an invite is a fact ABOUT a pair -- and the colony side has no nation yet to
    // hang it on.
    //
    // Saved under a NEW key, "membershipInvites". The old "vassalOffers" list paired two
    // nations and has no meaning in the new model, so it is not read at all: a pending
    // vassal offer on an old save simply evaporates, which costs a player one re-send.
    private final List<com.thee.the_e.nation.MembershipInvite> invites = new ArrayList<>();
    // Caravan-station ledgers, one per colony — what each colony can actually trade.
    //
    // HERE RATHER THAN IN A SAVEDDATA OF THEIR OWN, for the same atomicity reason as
    // caravans above, and it is the strongest instance of it in the file: a dispatch
    // withdraws goods from one colony's station ledger and the arrival deposits them into
    // another's, with a Caravan holding them in between. All three live in this file, so a
    // crash can never land between two writes and leave cargo both shipped and still in
    // stock, or shipped and nowhere.
    //
    // Keyed by colony, NOT by settlement, because the station is a Minecolonies building and
    // the colony is what owns it — see StationLedger. A linear scan, like everything else
    // here: the pack expects a handful of real colonies, and an index at this cardinality
    // would be a second structure to keep consistent for no measurable gain.
    private final List<com.thee.the_e.stock.StationLedger> stationLedgers = new ArrayList<>();

    public static SavedData.Factory<SettlementData> factory() {
        return new SavedData.Factory<>(SettlementData::new, SettlementData::load, null);
    }

    // Always resolved against the overworld's storage. DimensionDataStorage is per-level,
    // so resolving against the caller's level would silently fragment one registry into
    // several; settlements record their own dimension instead.
    public static SettlementData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(factory(), ID);
    }

    // The settlement id a colony owns. Derived, not allocated.
    //
    // A colony and its settlement record used to be two separate things with two ids,
    // joined by a `bind` step somebody had to remember to run. That is where the whole
    // create-then-bind-then-charter mess came from. Deriving the id from the colony means
    // the two can never disagree, there is nothing to bind, and nothing to migrate: the
    // same colony always maps to the same record, in every session, on every machine.
    public static UUID idForColony(com.thee.the_e.colony.ColonyIntegration.ColonyRef ref) {
        final String key = "thee:colony:" + ref.dimension().location() + ":" + ref.id();
        return UUID.nameUUIDFromBytes(key.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    // Makes the settlement records match the colonies that actually exist.
    //
    // A town hall becoming a colony IS a settlement being founded - that is the whole
    // model now. Nobody runs a command to create one, name one or bind one; this pass
    // notices and the record appears, carrying the economic state (treasury, trade
    // activity, contributions) that Minecolonies has nowhere to put.
    //
    // RETIRES RECORDS WITH NO COLONY, which is also how settlements made the old way by
    // hand disappear: they shadow nothing, so they go.
    //
    // Refuses to do anything when Minecolonies reports NO colonies at all. "Not loaded
    // yet" and "every colony was deleted" look identical from here, and acting on the
    // wrong one would retire every settlement on the server.
    public int reconcileColonies(MinecraftServer server) {
        if (!com.thee.the_e.colony.ColonyIntegration.isAvailable()) {
            return 0;
        }
        final var colonies = com.thee.the_e.colony.ColonyIntegration.allColonies();
        if (colonies.isEmpty()) {
            return 0;
        }

        final java.util.Set<UUID> live = new java.util.HashSet<>();
        int added = 0;
        for (var ref : colonies) {
            final UUID id = idForColony(ref);
            live.add(id);
            final String name = com.thee.the_e.colony.ColonyIntegration.nameOf(server, ref);
            final BlockPos centre = com.thee.the_e.colony.ColonyIntegration.center(ref);
            if (centre == null) {
                continue;
            }
            Settlement settlement = byId.get(id);
            if (settlement == null) {
                settlement = new Settlement(id, name == null ? ("Colony " + ref.id()) : name,
                        ref.dimension(), centre, Optional.empty(), Map.of(), Map.of(), 0L,
                        Map.of(), 0L, Optional.empty(), 0L, Settlement.Vitality.FRESH,
                        Settlement.Extras.EMPTY);
                add(settlement);
                added++;
                theE.LOGGER.info("[{}] settlement registered for colony {} in {}: {}",
                        theE.MODID, ref.id(), ref.dimension().location(), settlement.name());
            }
            // The colony is the source of truth for everything it knows about itself.
            final UUID owner = com.thee.the_e.colony.ColonyIntegration.ownerOf(ref);
            if (owner != null) {
                settlement.setOwner(owner);
            } else if (com.thee.the_e.colony.ColonyIntegration.isUnowned(ref)) {
                // A colony whose mayor is gone (#121) is nobody's on the record too, until
                // somebody volunteers.
                settlement.setOwner(null);
            }
            final com.thee.the_e.stock.StationLedger ledger =
                    ledgerForColonyOrCreate(ref.id(), ref.dimension());
            ledger.bindSettlement(id);
        }

        int retired = 0;
        for (Settlement stale : java.util.List.copyOf(byId.values())) {
            if (live.contains(stale.id())) {
                continue;
            }
            // An outpost (#116) is a record with no colony behind it BY DESIGN. It goes when its
            // block does (Outposts.lost), not here.
            if (com.thee.the_e.outpost.Outposts.isOutpost(server, stale.id())) {
                continue;
            }
            theE.LOGGER.info("[{}] settlement retired (no colony behind it): {}",
                    theE.MODID, stale.name());
            remove(stale.id());
            retired++;
        }
        if (added > 0 || retired > 0) {
            setDirty();
        }
        return added + retired;
    }

    public Settlement create(String name, ResourceKey<Level> dimension, BlockPos center) {
        // The two empty maps are the LEGACY item ledger and spoilage clock. A settlement
        // chartered now never has either — its goods live in the colony's station ledger —
        // but the parameters stay so a pre-1.8.0 save can still be read through the same
        // constructor. See Settlement.legacyInventory.
        Settlement settlement = new Settlement(UUID.randomUUID(), name, dimension, center,
                Optional.empty(), Map.of(), Map.of(), 0L, Map.of(), 0L,
                Optional.empty(), 0L, Settlement.Vitality.FRESH,
                Settlement.Extras.EMPTY);
        add(settlement);
        setDirty();
        return settlement;
    }

    private void add(Settlement settlement) {
        byId.put(settlement.id(), settlement);
        settlement.attach(this);
    }

    @Nullable
    public Settlement byId(UUID id) {
        return byId.get(id);
    }

    // First settlement whose center sits in the given chunk, or null.
    @Nullable
    public Settlement at(ResourceKey<Level> dimension, ChunkPos chunk) {
        for (Settlement settlement : byId.values()) {
            if (settlement.dimension() == dimension && settlement.chunk().equals(chunk)) {
                return settlement;
            }
        }
        return null;
    }

    // Matches on name case-insensitively; names are the handle players and commands use.
    @Nullable
    public Settlement byName(String name) {
        for (Settlement settlement : byId.values()) {
            if (settlement.name().equalsIgnoreCase(name)) {
                return settlement;
            }
        }
        return null;
    }

    public boolean remove(UUID id) {
        final Settlement gone = byId.remove(id);
        if (gone != null) {
            com.thee.the_e.market.EconomyBook.note(com.thee.the_e.market.EconomyBook.Flow.LOST, gone.treasury());
            setDirty();
            return true;
        }
        return false;
    }

    public Collection<Settlement> all() {
        return Collections.unmodifiableCollection(byId.values());
    }

    public List<Caravan> caravans() {
        return Collections.unmodifiableList(caravans);
    }

    public void addCaravan(Caravan caravan) {
        caravans.add(caravan);
        setDirty();
    }

    public void removeCaravan(Caravan caravan) {
        if (caravans.remove(caravan)) {
            setDirty();
        }
    }

    public List<CaravanJob> stagingJobs() {
        return Collections.unmodifiableList(stagingJobs);
    }

    public void addStagingJob(CaravanJob job) {
        stagingJobs.add(job);
        setDirty();
    }

    public void removeStagingJob(CaravanJob job) {
        if (stagingJobs.remove(job)) {
            setDirty();
        }
    }

    // Caravans with this settlement as origin or destination — used when reporting a
    // settlement's expected inbound and outbound traffic.
    public List<Caravan> caravansTouching(UUID settlementId) {
        List<Caravan> touching = new ArrayList<>();
        for (Caravan caravan : caravans) {
            if (caravan.originId().equals(settlementId) || caravan.destinationId().equals(settlementId)) {
                touching.add(caravan);
            }
        }
        return touching;
    }

    public int count() {
        return byId.size();
    }

    // Approximate daily export rate of an item out of a settlement, used as the outflow
    // half of §6.3's days-of-supply demand figure.
    //
    // Approximated from cargo currently in flight rather than a true history: caravans are
    // deleted on arrival, so no export log survives. A settlement with steady export
    // traffic always has goods on the road, which makes in-flight tonnage a decent proxy
    // for export demand — and, importantly, it keeps a frontier hub's price stable while a
    // shipment is being hauled out instead of sawtoothing every time one departs.
    public double outflowPerDay(UUID settlementId, net.minecraft.world.item.Item item, double windowDays) {
        if (windowDays <= 0.0D) {
            return 0.0D;
        }
        int inFlight = 0;
        for (Caravan caravan : caravans) {
            if (caravan.originId().equals(settlementId)) {
                inFlight += caravan.cargo().getOrDefault(item, 0);
            }
        }
        // A staged job's goods have already left the origin exactly like an in-transit
        // caravan's — omitting this would let a shortfall get re-ordered every scan while
        // a match sits waiting on provisions, the same bug class §6.6a fixed for caravans.
        for (CaravanJob job : stagingJobs) {
            if (job.originId().equals(settlementId) && job.item() == item) {
                inFlight += job.amount();
            }
        }
        return inFlight / windowDays;
    }

    // How much of an item is already on the road TO this settlement.
    //
    // Load-bearing for §6.6 ordering: a caravan's cargo has left the origin but has not yet
    // arrived, so the destination's stock does not reflect it for the whole journey. Without
    // counting it, a hub re-orders the same shortfall on every scan until the first load
    // lands — observed as three identical wheat shipments dispatched back to back — and a
    // settlement short of 33 wheat ends up ordering hundreds.
    // Every item inboundCargo would report a non-zero figure for. Used to net a request that
    // several items can satisfy ("any planks", food) against everything already coming, not
    // only against the one item it is being matched with (thee 1.45.0).
    public java.util.Set<net.minecraft.world.item.Item> inboundItems(UUID settlementId) {
        final java.util.Set<net.minecraft.world.item.Item> items = new java.util.HashSet<>();
        // Legs of routed sales (1.50.0, #32) are skipped here and counted once, whole, for their
        // BUYER below: a colony the goods merely pass through is not getting them.
        for (Caravan caravan : caravans) {
            if (caravan.destinationId().equals(settlementId) && caravan.shipmentId().isEmpty()) {
                items.addAll(caravan.cargo().keySet());
            }
        }
        for (CaravanJob job : stagingJobs) {
            if (job.trueDestinationId().equals(settlementId) && job.shipmentId().isEmpty()) {
                items.add(job.item());
            }
        }
        final net.minecraft.server.MinecraftServer server =
                net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
        if (server != null) {
            items.addAll(com.thee.the_e.freight.FreightData.get(server).inboundItems(settlementId));
            items.addAll(com.thee.the_e.caravan.TradeNetworkData.get(server).inboundItems(settlementId));
        }
        return items;
    }

    public int inboundCargo(UUID settlementId, net.minecraft.world.item.Item item) {
        int pending = 0;
        for (Caravan caravan : caravans) {
            if (caravan.destinationId().equals(settlementId) && caravan.shipmentId().isEmpty()) {
                pending += caravan.cargo().getOrDefault(item, 0);
            }
        }
        // Same reasoning as outflowPerDay above: a staged job already counts as committed
        // even though it has not yet become a Caravan. Resolved against the TRUE
        // destination, not a bridge — a relay-eligible job is inbound to its final target,
        // never to the settlement merely relaying it.
        for (CaravanJob job : stagingJobs) {
            if (job.trueDestinationId().equals(settlementId) && job.item() == item && job.shipmentId().isEmpty()) {
                pending += job.amount();
            }
        }
        // Rail freight waiting for a train or aboard one is on its way too (thee 1.42.0).
        final net.minecraft.server.MinecraftServer server =
                net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
        if (server != null) {
            pending += com.thee.the_e.freight.FreightData.get(server).inbound(settlementId, item);
            // Routed sales, whole, wherever their goods are right now (1.50.0, #32).
            pending += com.thee.the_e.caravan.TradeNetworkData.get(server).inbound(settlementId, item);
        }
        return pending;
    }

    // ---- nations --------------------------------------------------------------------

    public java.util.Collection<com.thee.the_e.nation.Nation> nations() {
        return java.util.Collections.unmodifiableCollection(nations.values());
    }

    @Nullable
    public com.thee.the_e.nation.Nation nation(UUID id) {
        return nations.get(id);
    }

    // Founds a nation seated at the given settlement. Returns null when that settlement is
    // already held, or the name is taken: a settlement in two nations makes every territory
    // query ambiguous and the map undrawable, so it is refused in the one place that can
    // see every nation at once.
    @Nullable
    public com.thee.the_e.nation.Nation createNation(String name, UUID seatSettlement,
            @Nullable UUID founder, long tick) {
        if (com.thee.the_e.nation.NationService.holding(nations.values(), seatSettlement) != null) {
            return null;
        }
        if (com.thee.the_e.nation.NationService.byName(nations.values(), name) != null) {
            return null;
        }
        com.thee.the_e.nation.Nation nation = com.thee.the_e.nation.NationService.found(
                UUID.randomUUID(), name, seatSettlement, founder, tick,
                com.thee.the_e.nation.NationService.colourFor(nations.size()));
        addNation(nation);
        setDirty();
        return nation;
    }

    private void addNation(com.thee.the_e.nation.Nation nation) {
        nations.put(nation.id(), nation);
        nation.attach(this);
    }

    // Dissolving a nation releases every member colony (they were only ever held by this
    // record, so removing it IS the release) and drops every invite it was party to.
    public boolean dissolveNation(UUID id) {
        com.thee.the_e.nation.Nation gone = nations.remove(id);
        if (gone == null) {
            return false;
        }
        invites.removeIf(invite -> invite.nation().equals(id));
        setDirty();
        return true;
    }

    public List<com.thee.the_e.nation.MembershipInvite> invites() {
        return java.util.Collections.unmodifiableList(invites);
    }

    @Nullable
    public com.thee.the_e.nation.MembershipInvite invite(UUID nation, UUID colony) {
        for (com.thee.the_e.nation.MembershipInvite invite : invites) {
            if (invite.nation().equals(nation) && invite.colony().equals(colony)) {
                return invite;
            }
        }
        return null;
    }

    // One live invite per (nation, colony) pair, whichever direction it runs. A re-send
    // replaces the previous one rather than stacking.
    public void putInvite(com.thee.the_e.nation.MembershipInvite invite) {
        invites.removeIf(existing -> existing.nation().equals(invite.nation())
                && existing.colony().equals(invite.colony()));
        invites.add(invite);
        setDirty();
    }

    public boolean removeInvite(UUID nation, UUID colony) {
        boolean removed = invites.removeIf(
                invite -> invite.nation().equals(nation) && invite.colony().equals(colony));
        if (removed) {
            setDirty();
        }
        return removed;
    }

    // Once a colony is in a nation every other invite naming it is moot - it could not be
    // accepted without leaving first - so they go, rather than sitting in somebody's list
    // as offers that will always be refused.
    public void dropInvitesFor(UUID colony) {
        if (invites.removeIf(invite -> invite.colony().equals(colony))) {
            setDirty();
        }
    }

    // ---- caravan station ledgers -----------------------------------------------------

    public List<com.thee.the_e.stock.StationLedger> stationLedgers() {
        return Collections.unmodifiableList(stationLedgers);
    }

    @Nullable
    public com.thee.the_e.stock.StationLedger ledgerForColony(int colonyId, ResourceKey<Level> dimension) {
        for (com.thee.the_e.stock.StationLedger ledger : stationLedgers) {
            if (ledger.isColony(colonyId, dimension)) {
                return ledger;
            }
        }
        return null;
    }

    // Creating variant, used by station registration. Separate from the read-only lookup on
    // purpose: everything except "a station just announced itself" should be able to find
    // that a colony has no ledger and say so, rather than conjure an empty one as a side
    // effect of asking. A conjuring getter would mean every caravan scan grew the save file
    // by one ledger per colony it merely considered.
    public com.thee.the_e.stock.StationLedger ledgerForColonyOrCreate(int colonyId, ResourceKey<Level> dimension) {
        com.thee.the_e.stock.StationLedger existing = ledgerForColony(colonyId, dimension);
        if (existing != null) {
            return existing;
        }
        com.thee.the_e.stock.StationLedger created =
                com.thee.the_e.stock.StationLedger.forColony(colonyId, dimension);
        addStationLedger(created);
        setDirty();
        return created;
    }

    // Resolves which colony this settlement sits in and gives it a ledger, binding the two.
    //
    // CALLED AT CHARTER, which is the moment that makes it possible: a player is standing at
    // the spot, so the chunk is loaded and `colonyAt` can answer. Everywhere else in the mod
    // the binding is read back off the ledger precisely because a position lookup needs a
    // loaded chunk and the services that ask run on timers.
    //
    // Without this a settlement could not hold anything until somebody built a caravan
    // station: the store is the colony's ledger, and a ledger was only ever created by a
    // station registering. A settlement chartered first would be seeded with nothing, show
    // 0/0 capacity, and have no prices — which is not the design. Storage is gated on having
    // a ledger; TRADE is what a station gates.
    //
    // Returns null when there is no colony here, which is a real case: `/settlement create`
    // can put a settlement anywhere. Such a settlement holds nothing until a colony claims
    // the ground, and that is honest rather than broken — MINECOLONIES-INTEGRATION.md has a
    // Settlement wrapping a colony 1:1, so a settlement with no colony is half a thing.
    @Nullable
    public com.thee.the_e.stock.StationLedger bindColony(MinecraftServer server, Settlement settlement) {
        com.thee.the_e.colony.ColonyIntegration.ColonyRef colony =
                com.thee.the_e.colony.ColonyIntegration.colonyAt(
                        server, settlement.dimension(), settlement.center());
        if (colony == null) {
            return null;
        }
        com.thee.the_e.stock.StationLedger ledger =
                ledgerForColonyOrCreate(colony.id(), colony.dimension());
        ledger.bindSettlement(settlement.id());
        return ledger;
    }

    private void addStationLedger(com.thee.the_e.stock.StationLedger ledger) {
        stationLedgers.add(ledger);
        ledger.attach(this);
    }

    @Nullable
    public com.thee.the_e.stock.StationLedger ledgerForSettlement(UUID settlementId) {
        for (com.thee.the_e.stock.StationLedger ledger : stationLedgers) {
            if (ledger.settlementId().filter(id -> id.equals(settlementId)).isPresent()) {
                return ledger;
            }
        }
        return null;
    }

    // THE ONE PLACE THAT DECIDES WHAT A CARAVAN TALKS TO.
    //
    // Every stock read and write in the caravan layer goes through here, so moving trade from
    // one store to another is this method rather than eighteen call sites. That seam is the
    // only surviving idea from the deleted StockSync, which had the same single-decision-point
    // job for a warehouse-backed store.
    //
    // Returns SettlementStock.NONE — holds nothing, accepts nothing — only when the
    // settlement's colony has no LEDGER at all.
    //
    // DELIBERATELY NOT GATED ON HAVING A STATION, and that separation is the whole reason
    // this method and hasStation() both exist. A settlement's local economy has to work
    // before anyone has built a station: pricing quotes, project draws and the stock an
    // operator places all go through here, and a settlement that could hold nothing until a
    // hut was finished would have no prices, no project progress and no way to be seeded.
    //
    // INTER-COLONY TRADE is what a station gates, and it is gated where eligibility is
    // actually decided: both caravan scans filter on hasStation(), and all four dispatch
    // methods refuse with NO_STATION. That is NATIONS.md's "no station, no frontage, no
    // trade" — a rule about shipping, not about storage.
    //
    // Capacity comes from the store rather than the ledger, so a ledger with no frontage
    // still holds whatever the settlement's tier allows. Breaking the last hut must not
    // destroy stock; it stops the colony trading, which is a different thing.
    public com.thee.the_e.stock.SettlementStock stock(Settlement settlement) {
        com.thee.the_e.stock.StationLedger ledger = ledgerForSettlement(settlement.id());
        if (ledger == null) {
            return com.thee.the_e.stock.SettlementStock.NONE;
        }
        return new com.thee.the_e.stock.SettlementStock(ledger, settlement);
    }

    // The store behind a ledger whose settlement may not be known.
    //
    // Used by the station service, which works from a colony rather than from a settlement.
    // Capacity is then the station term alone, with no tier to add — which is correct: an
    // unbound ledger belongs to a colony nobody has chartered, and a colony with no
    // settlement has no economic tier to scale by.
    public com.thee.the_e.stock.SettlementStock stockOf(com.thee.the_e.stock.StationLedger ledger) {
        Settlement bound = ledger.settlementId().map(this::byId).orElse(null);
        return new com.thee.the_e.stock.SettlementStock(ledger, bound);
    }

    // Whether this settlement's colony can trade at all. Distinct from stock(...) returning
    // nothing, and the caravan layer needs both: an eligibility pass that cannot tell "no
    // station" from "nothing in stock" produces a log line that sends an operator looking at
    // the wrong thing.
    public boolean hasStation(Settlement settlement) {
        com.thee.the_e.stock.StationLedger ledger = ledgerForSettlement(settlement.id());
        return ledger != null && ledger.hasStation();
    }

    private static SettlementData load(CompoundTag tag, HolderLookup.Provider registries) {
        SettlementData data = new SettlementData();
        ListTag list = tag.getList("settlements", Tag.TAG_COMPOUND);
        LIST_CODEC.parse(NbtOps.INSTANCE, list)
                .resultOrPartial(error -> theE.LOGGER.error("[{}] failed to load settlement data: {}", theE.MODID, error))
                .ifPresent(settlements -> settlements.forEach(data::add));

        ListTag caravanList = tag.getList("caravans", Tag.TAG_COMPOUND);
        CARAVAN_CODEC.parse(NbtOps.INSTANCE, caravanList)
                .resultOrPartial(error -> theE.LOGGER.error("[{}] failed to load caravans: {}", theE.MODID, error))
                .ifPresent(data.caravans::addAll);

        ListTag stagingJobList = tag.getList("stagingJobs", Tag.TAG_COMPOUND);
        CARAVAN_JOB_CODEC.parse(NbtOps.INSTANCE, stagingJobList)
                .resultOrPartial(error -> theE.LOGGER.error("[{}] failed to load staging jobs: {}", theE.MODID, error))
                .ifPresent(data.stagingJobs::addAll);

        ListTag nationList = tag.getList("nations", Tag.TAG_COMPOUND);
        NATION_CODEC.parse(NbtOps.INSTANCE, nationList)
                .resultOrPartial(error -> theE.LOGGER.error("[{}] failed to load nations: {}", theE.MODID, error))
                .ifPresent(loaded -> loaded.forEach(data::addNation));

        ListTag inviteList = tag.getList("membershipInvites", Tag.TAG_COMPOUND);
        INVITE_CODEC.parse(NbtOps.INSTANCE, inviteList)
                .resultOrPartial(error -> theE.LOGGER.error("[{}] failed to load membership invites: {}", theE.MODID, error))
                .ifPresent(data.invites::addAll);

        ListTag stationList = tag.getList("stationLedgers", Tag.TAG_COMPOUND);
        STATION_CODEC.parse(NbtOps.INSTANCE, stationList)
                .resultOrPartial(error -> theE.LOGGER.error("[{}] failed to load station ledgers: {}", theE.MODID, error))
                .ifPresent(loaded -> loaded.forEach(data::addStationLedger));
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        LIST_CODEC.encodeStart(NbtOps.INSTANCE, List.copyOf(byId.values()))
                .resultOrPartial(error -> theE.LOGGER.error("[{}] failed to save settlement data: {}", theE.MODID, error))
                .ifPresent(encoded -> tag.put("settlements", encoded));
        CARAVAN_CODEC.encodeStart(NbtOps.INSTANCE, List.copyOf(caravans))
                .resultOrPartial(error -> theE.LOGGER.error("[{}] failed to save caravans: {}", theE.MODID, error))
                .ifPresent(encoded -> tag.put("caravans", encoded));
        CARAVAN_JOB_CODEC.encodeStart(NbtOps.INSTANCE, List.copyOf(stagingJobs))
                .resultOrPartial(error -> theE.LOGGER.error("[{}] failed to save staging jobs: {}", theE.MODID, error))
                .ifPresent(encoded -> tag.put("stagingJobs", encoded));
        NATION_CODEC.encodeStart(NbtOps.INSTANCE, List.copyOf(nations.values()))
                .resultOrPartial(error -> theE.LOGGER.error("[{}] failed to save nations: {}", theE.MODID, error))
                .ifPresent(encoded -> tag.put("nations", encoded));
        INVITE_CODEC.encodeStart(NbtOps.INSTANCE, List.copyOf(invites))
                .resultOrPartial(error -> theE.LOGGER.error("[{}] failed to save membership invites: {}", theE.MODID, error))
                .ifPresent(encoded -> tag.put("membershipInvites", encoded));
        STATION_CODEC.encodeStart(NbtOps.INSTANCE, List.copyOf(stationLedgers))
                .resultOrPartial(error -> theE.LOGGER.error("[{}] failed to save station ledgers: {}", theE.MODID, error))
                .ifPresent(encoded -> tag.put("stationLedgers", encoded));
        return tag;
    }
}
