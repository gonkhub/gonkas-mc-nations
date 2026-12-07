package com.thee.the_e.settlement;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.neoforge.event.level.ChunkEvent;

// A settlement's tier IS its colony's border.
//
// WHAT THIS RESOLVES. `MINECOLONIES-INTEGRATION.md` lists four real conflicts between the two
// mods; this is the first of them. Minecolonies claims chunks (`initialColonySize = 4`,
// `maxColonySize = 20`); `thee` was going to project influence outward by tier. Running both
// means two borders on one map. The resolution recorded there:
//
//   *"There is one border, and `thee` sets it. The colony's claim radius becomes a function of
//   SettlementTier — `thee` writes the colony's size rather than drawing its own ring. One
//   territory system, one line on the map, tier still controls expansion."*
//
// It has sat under "not started" ever since, because nothing had found a writable door. There
// is one: `ChunkDataHelper.tryClaim` is public. See `ColonyBridge.claimChunk`.
//
// WHY THIS MATTERS BEYOND TIDINESS. Until now a tier bought inventory capacity, trade listings
// and caravan reach — all of them numbers in a menu. This is the first thing a tier buys that
// you can SEE: the border moves, `mapcolonies` draws it in-game, and `MapIntegration` fills it
// on the web map in the empire's colour. The money sink `/city upgrade` charges for now has a
// visible product.
//
// ---------------------------------------------------------------------------------------
//
// THE ONE HARD CONSTRAINT, AND THE DESIGN THAT FOLLOWS FROM IT.
//
// `tryClaim` resolves its chunk with `level.getChunk(pos)`, which **generates terrain** when
// the chunk is not there. A township ring is 33x33 = 1089 chunks. Claiming one eagerly would
// stall the server for seconds and generate terrain nobody has visited — and this project has
// already deleted two subsystems (CachedStock, StockSync) built around exactly the mistake of
// needing chunks loaded.
//
// So the border is written **only into chunks the game has already loaded**, from two places:
//
//   1. `onChunkLoad` — as a chunk loads, it is claimed if it falls inside some settlement's
//      ring. The chunk is in hand, so this is a cache hit and costs nothing. This is also how
//      Minecolonies itself maintains chunk state (`ChunkDataHelper.loadChunk`).
//   2. `reconcile` — a sweep of the colony's currently loaded chunks, run when a tier changes,
//      so paying for an upgrade does something visible immediately rather than next time
//      somebody walks that way.
//
// THE COST, STATED PLAINLY: a new ring does not appear all at once. It fills in as the world is
// loaded around the colony, and a far corner of a township's ring stays unclaimed until
// somebody goes there. In practice the chunks near a colony are loaded whenever anyone is home,
// and claims PERSIST once written, so a border accumulates to its full shape over normal play
// and never needs re-doing. A sweep that forced the whole square would be correct on paper and
// a server-killer in fact.
public final class ClaimService {

    private ClaimService() {
    }

    // Chunks claimed per reconcile pass, per settlement.
    //
    // A bound rather than a budget: the pass only ever looks at chunks that are ALREADY
    // loaded, so there is no generation to pay for, but a colony keeping several hundred
    // chunks loaded should not turn one upgrade into one long tick either.
    private static final int SWEEP_LIMIT = 256;

    // One settlement's ring, flattened to the four numbers the hook actually needs.
    private record Ring(ColonyIntegration.ColonyRef colony, ResourceKey<Level> dimension,
            int centreX, int centreZ, int radius) {
    }

    // THE HOOK RUNS ON EVERY CHUNK LOAD, which during a teleport or fresh worldgen means
    // thousands in a burst. Resolving each settlement's ledger, colony and town-hall position
    // per chunk would turn that burst into thousands of map lookups for an answer that cannot
    // change meanwhile.
    //
    // So the rings are snapshotted and reused for a few seconds. Same per-tick memoisation
    // this codebase already uses for colony demand, just with a coarser window: a ring only
    // changes when a town hall is built or upgraded, which is not a per-tick event.
    private static final long RING_CACHE_TICKS = 100L;
    private static List<Ring> cachedRings = List.of();
    private static long cachedAt = Long.MIN_VALUE;

    // The radius each colony had when the rings were last built, so a CHANGE can be noticed.
    //
    // THIS IS THE RECONCILE TRIGGER, and it is here because there is nowhere better. When the
    // border followed a `thee` tier, a tier change was a `thee` write and could call
    // `reconcile` on the spot. The border now follows the TOWN HALL's level, which is
    // Minecolonies' write: a player hands blueprints to a Builder, the Builder finishes, and
    // nothing in `thee` is told.
    //
    // The alternatives were a Minecolonies building-upgrade event — which would be a second
    // guarded hook into another mod's internals for a once-an-hour fact — or a timer of its
    // own, which is this timer with extra steps. Comparing the radius a colony has against
    // the radius it had costs one map lookup per settlement per 100 ticks and catches
    // everything: a town hall built, upgraded, destroyed, or a settlement newly bound to a
    // colony.
    private static final java.util.Map<Integer, Integer> lastRadius = new HashMap<>();

    private static List<Ring> rings(MinecraftServer server, SettlementData data) {
        final long now = server.overworld().getGameTime();
        if (now - cachedAt < RING_CACHE_TICKS && now >= cachedAt) {
            return cachedRings;
        }
        final List<Ring> rings = new ArrayList<>();
        for (Settlement settlement : data.all()) {
            final ColonyIntegration.ColonyRef ref = colonyOf(data, settlement);
            if (ref == null) {
                continue;
            }
            final int radius = radiusFor(ref);
            if (radius < 0) {
                continue;
            }
            final BlockPos centre = ColonyIntegration.center(ref);
            if (centre == null) {
                continue;
            }
            rings.add(new Ring(ref, settlement.dimension(),
                    centre.getX() >> 4, centre.getZ() >> 4, radius));
        }
        cachedRings = rings;
        cachedAt = now;

        // Reconcile whatever changed since the last snapshot. Done AFTER the cache is
        // published, so a reconcile that reads rings cannot re-enter this method.
        for (Ring ring : rings) {
            final Integer previous = lastRadius.put(ring.colony().id(), ring.radius());
            if (previous != null && previous == ring.radius()) {
                continue;
            }
            // First sight of a colony counts as a change, which is what makes a border appear
            // on the first pass after a world loads rather than only after the next upgrade.
            final Settlement settlement = settlementFor(data, ring.colony());
            if (settlement != null) {
                reconcile(server, settlement);
            }
        }
        return rings;
    }

    // The settlement bound to this colony, if any. Reverse of `colonyOf`; a linear scan,
    // which is correct for a handful of settlements and is only reached when a radius changed.
    @org.jetbrains.annotations.Nullable
    private static Settlement settlementFor(SettlementData data, ColonyIntegration.ColonyRef ref) {
        for (Settlement settlement : data.all()) {
            final ColonyIntegration.ColonyRef bound = colonyOf(data, settlement);
            if (bound != null && bound.id() == ref.id()) {
                return settlement;
            }
        }
        return null;
    }

    // Dropped on server stop, so a new world does not inherit the last one's rings — the
    // colony ids would be meaningless and the dimensions might not exist.
    public static void clear() {
        cachedRings = List.of();
        cachedAt = Long.MIN_VALUE;
        lastRadius.clear();
    }

    // Refreshes the ring snapshot, which is also what notices a town hall level change and
    // reconciles the border. Driven from the server tick as well as from chunk loads, so a
    // colony that upgrades its town hall while nobody is loading new chunks still gets its
    // border moved — the chunk-load path alone would wait for somebody to walk somewhere.
    //
    // Costs one map lookup per settlement per RING_CACHE_TICKS; the call is a no-op in
    // between, because `rings` returns the cached list untouched.
    public static void tick(final MinecraftServer server) {
        if (!ColonyIntegration.isAvailable()) {
            return;
        }
        final SettlementData data = SettlementData.get(server);
        if (!data.all().isEmpty()) {
            rings(server, data);
        }
    }

    // ---- the chunk-load hook ---------------------------------------------------------

    public static void onChunkLoad(final ChunkEvent.Load event) {
        // Server only, and only a real LevelChunk — a proto-chunk is still being generated
        // and has no business being claimed.
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        final ChunkAccess chunk = event.getChunk();
        if (!(chunk instanceof LevelChunk)) {
            return;
        }
        if (!ColonyIntegration.isAvailable()) {
            return;
        }
        final MinecraftServer server = level.getServer();
        // Sable loads force-loaded ship plots while a level is still being constructed, before the
        // overworld (where the settlement data lives) exists. Nothing to claim for yet (#86).
        if (server.overworld() == null) {
            return;
        }
        final SettlementData data = SettlementData.get(server);
        if (data.all().isEmpty()) {
            return;
        }
        claimIfInRange(rings(server, data), level, chunk.getPos());
    }

    // Claims this one chunk for whichever settlement's ring covers it.
    //
    // NEAREST RING WINS when two overlap, and an ALREADY-OWNED CHUNK IS NEVER TAKEN. Those two
    // rules together are the border: with `minColonyDistance = 8` and a township ring of 16,
    // rings certainly overlap, and the alternative — letting the bigger or the later settlement
    // win — would mean upgrading a tier quietly annexes a neighbour's land. First come, first
    // served is also the only rule that cannot produce a border that flickers between owners on
    // every chunk load.
    private static void claimIfInRange(List<Ring> rings, ServerLevel level, ChunkPos pos) {
        if (rings.isEmpty()) {
            return;
        }
        final ResourceKey<Level> dimension = level.dimension();

        ColonyIntegration.ColonyRef best = null;
        long bestDistance = Long.MAX_VALUE;
        for (Ring ring : rings) {
            if (ring.dimension() != dimension) {
                continue;
            }
            final int dx = Math.abs(pos.x - ring.centreX());
            final int dz = Math.abs(pos.z - ring.centreZ());
            // A SQUARE RING, not a circle, because Minecolonies' own claim is a square and a
            // circle inscribed in it would leave the corners to whoever asked next.
            if (dx > ring.radius() || dz > ring.radius()) {
                continue;
            }
            final long distance = (long) dx * dx + (long) dz * dz;
            if (distance < bestDistance) {
                bestDistance = distance;
                best = ring.colony();
            }
        }

        if (best == null) {
            return;
        }
        // Read LAST, not first: this is the only lookup in the hook that touches the claim
        // map, and the overwhelming majority of chunk loads fall outside every ring and never
        // need it.
        final int owner = ColonyIntegration.owningColony(dimension, pos);
        // Already ours: nothing to write. Somebody else's: leave it, whoever that is — another
        // colony's claim is their border, not a gap in ours.
        if (owner == best.id() || owner != 0) {
            return;
        }
        // SCULK-HELD GROUND CANNOT BE CLAIMED. SCULK.md: *"A chunk at stage >= 2 cannot be
        // claimed."* This is the pressure half of the Sculk meeting the territory half of
        // `thee`: a node that reaches stage 2 stops an empire growing in its direction until
        // somebody goes and puts it down.
        //
        // It does NOT un-claim ground the sculk reaches afterwards — *"that would punish
        // absence, which the pack refuses to do."* Only new claims are refused.
        if (!com.thee.the_e.sculk.SculkService.claimable(level.getServer(), dimension, pos)) {
            return;
        }
        ColonyIntegration.claimChunk(best, level, pos, true);
    }

    // ---- reconcile, on a tier change -------------------------------------------------

    // Brings a settlement's border into line with its tier, over the chunks that are loaded.
    //
    // Called when a tier CHANGES in either direction — bought through `/city upgrade`, granted
    // by `/settlement promote`, or lost to decay. Not on a timer: the chunk-load hook already
    // handles the case of new ground becoming available, and a timer would re-walk every
    // colony's loaded chunks forever to find nothing.
    public static void reconcile(final MinecraftServer server, final Settlement settlement) {
        if (!ColonyIntegration.isAvailable()) {
            return;
        }
        final SettlementData data = SettlementData.get(server);
        final ColonyIntegration.ColonyRef ref = colonyOf(data, settlement);
        if (ref == null) {
            return;
        }
        final int radius = radiusFor(ref);
        if (radius < 0) {
            return;
        }
        final ServerLevel level = server.getLevel(settlement.dimension());
        final BlockPos centre = ColonyIntegration.center(ref);
        if (level == null || centre == null) {
            return;
        }
        final int centreX = centre.getX() >> 4;
        final int centreZ = centre.getZ() >> 4;

        int claimed = 0;
        int released = 0;

        // GROW: walk the ring, but only touch chunks the server already has in memory.
        // `getChunkSource().hasChunk` is the question "is this loaded", which is exactly the
        // condition under which `tryClaim` is free.
        for (int x = centreX - radius; x <= centreX + radius && claimed < SWEEP_LIMIT; x++) {
            for (int z = centreZ - radius; z <= centreZ + radius && claimed < SWEEP_LIMIT; z++) {
                if (!level.getChunkSource().hasChunk(x, z)) {
                    continue;
                }
                final ChunkPos pos = new ChunkPos(x, z);
                if (ColonyIntegration.owningColony(settlement.dimension(), pos) != 0) {
                    continue;
                }
                // Same sculk gate as the chunk-load path. A border bought with a town hall
                // still stops at stage-2 sculk.
                if (!com.thee.the_e.sculk.SculkService.claimable(
                        server, settlement.dimension(), pos)) {
                    continue;
                }
                if (ColonyIntegration.claimChunk(ref, level, pos, true)) {
                    claimed++;
                }
            }
        }

        // SHRINK: a demotion has to give ground back, or tiers would ratchet upward forever
        // and a player could buy a township, let it decay and keep the land. Only chunks this
        // colony OWNS and holds NO BUILDING in are released — see ColonyBridge.hasBuildingClaim
        // for why that guard is not optional.
        for (ChunkPos pos : ownedBeyond(settlement, ref, centreX, centreZ, radius)) {
            if (ColonyIntegration.hasBuildingClaim(ref, settlement.dimension(), pos)) {
                continue;
            }
            if (!level.getChunkSource().hasChunk(pos.x, pos.z)) {
                continue;
            }
            if (ColonyIntegration.claimChunk(ref, level, pos, false)) {
                released++;
            }
        }

        if (claimed > 0 || released > 0) {
            theE.LOGGER.info("[{}] {}: town hall {} -> border radius {} chunks - claimed {}, released {}",
                    theE.MODID, settlement.name(), townHallLevel(ref), radius, claimed, released);
        }
    }

    // This colony's owned chunks that now sit outside the ring.
    //
    // Read off the dimension's whole claim map rather than tracked by us. That map is the only
    // authority on what is claimed — Minecolonies writes it too, from building claims and from
    // its own admin commands — and a parallel record on the settlement would disagree with it
    // the first time anybody used `/mc colony claim`.
    private static List<ChunkPos> ownedBeyond(Settlement settlement,
            ColonyIntegration.ColonyRef ref, int centreX, int centreZ, int radius) {
        final List<ChunkPos> beyond = new ArrayList<>();
        for (var entry : ColonyIntegration.claimedChunks(settlement.dimension()).entrySet()) {
            if (entry.getValue() != ref.id()) {
                continue;
            }
            final ChunkPos pos = entry.getKey();
            if (Math.abs(pos.x - centreX) > radius || Math.abs(pos.z - centreZ) > radius) {
                beyond.add(pos);
            }
        }
        return beyond;
    }

    // ---- helpers ---------------------------------------------------------------------

    // THE BORDER FOLLOWS THE TOWN HALL, not a `thee` tier (changed 2026-11-20, the user's
    // call). Minecolonies' own Town Hall has five levels and already grows a colony's claim
    // slightly as it rises (`BuildingTownHall.getClaimRadius`: 1 chunk at level 1, about 4 at
    // level 5, plus 1-2 per other building). `thee` keeps that shape and makes the numbers
    // mean something at a national scale - 4 chunks at level 1 out to 16 at level 5.
    //
    // WHY THIS IS BETTER THAN THE TIER IT REPLACES: a tier was a number bought with coins, so
    // a rich player could own the biggest border on the map without building anything. A town
    // hall level is blueprints, hauled materials and a Builder's time - it is EARNED, which is
    // the principle the rest of this pack runs on. It also means there is no `thee` upgrade
    // command at all: you upgrade your settlement in Minecolonies' own Town Hall GUI, the way
    // you upgrade everything else.
    // How far a colony's borders reach from its centre, in blocks, for the trade map (#88). A small
    // default when the colony cannot be read.
    public static int radiusBlocks(int colonyId, ResourceKey<Level> dimension) {
        int chunks = -1;
        if (ColonyIntegration.isAvailable()) {
            try {
                chunks = radiusFor(new ColonyIntegration.ColonyRef(colonyId, dimension));
            } catch (RuntimeException | LinkageError e) {
                chunks = -1;
            }
        }
        return chunks < 0 ? 48 : chunks * 16 + 8;
    }

    private static int radiusFor(ColonyIntegration.ColonyRef ref) {
        return MarketData.config().tiers().radiusFor(townHallLevel(ref));
    }

    // 0 when there is no colony, or its town hall has not been built yet.
    private static int townHallLevel(ColonyIntegration.ColonyRef ref) {
        final ColonyIntegration.ColonyStanding standing = ColonyIntegration.standing(ref);
        return standing.exists() ? standing.townHallLevel() : 0;
    }

    // The colony a settlement is bound to, through the station ledger — the same binding the
    // caravan layer and the map layer already read. A settlement with no colony has no border
    // to set, which is correct rather than a gap: `thee` draws no ring of its own.
    private static ColonyIntegration.ColonyRef colonyOf(SettlementData data, Settlement settlement) {
        final StationLedger ledger = data.ledgerForSettlement(settlement.id());
        if (ledger == null) {
            return null;
        }
        return new ColonyIntegration.ColonyRef(ledger.colonyId(), ledger.dimension());
    }
}
