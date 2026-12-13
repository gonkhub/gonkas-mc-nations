package com.thee.the_e.colony;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.neoforged.fml.ModList;

// Guarded facade for Minecolonies, replacing what the deleted village facade did for vanilla
// villages.
//
// Same pattern as every other optional integration in this mod (NumismaticsIntegration,
// XaeroIntegration, the deleted Villager Overhaul bridge): NOTHING outside this package may
// reference a Minecolonies type, and ColonyBridge — the class that actually touches them —
// is only ever reached through here, after isAvailable() has passed. Class loading is lazy
// enough that ColonyBridge is never loaded when Minecolonies is absent.
//
// Minecolonies is compileOnly in build.gradle (nationsMods), never a runtime dependency of
// our jar, for exactly this reason.
//
// SCOPE, deliberately narrow: this resolves colony IDENTITY and nothing else. It used to
// also hand out a StockSource backed by the colony warehouse; the caravan station's own
// global ledger replaced that, so `thee` no longer reads or writes warehouse contents at
// all. Goods get into a station through Minecolonies' request and courier system, which is
// Minecolonies' business and not ours to reach into.
public final class ColonyIntegration {
    private static final String MODID = "minecolonies";

    private ColonyIntegration() {
    }

    public static boolean isAvailable() {
        return ModList.get() != null && ModList.get().isLoaded(MODID);
    }

    // The colony whose claim covers this position, or null — no colony there, the chunk is
    // not loaded, or Minecolonies is absent.
    //
    // Returns an opaque handle rather than an IColony so callers outside this package never
    // hold a Minecolonies type, which is the rule that keeps the guard meaningful: a
    // Minecolonies class on a field signature in common code fails at link time, long before
    // any isAvailable() check could run.
    @Nullable
    public static ColonyRef colonyAt(MinecraftServer server, ResourceKey<Level> dimension, BlockPos pos) {
        if (!isAvailable()) {
            return null;
        }
        return ColonyBridge.colonyAt(server, dimension, pos);
    }

    // May this player change a colony's buildings? Minecolonies' MANAGE_HUTS permission,
    // asked through the same opaque handle as everything else here.
    //
    // WHAT IT IS FOR: the caravan station's screen writes a quota to the station ledger, and a
    // ledger is global save data reachable by position. Without this a client could post a
    // quota for any colony on the server. The station command answers the same question with
    // an op level; a player standing in their own colony should not need one, and a player
    // standing in somebody else's should not get one.
    //
    // Defaults to FALSE with Minecolonies absent, which is the safe direction: no colony means
    // no station, so nothing legitimate is being refused.
    public static boolean canManageHuts(@Nullable ColonyRef ref, net.minecraft.world.entity.player.Player player) {
        if (!isAvailable() || ref == null || player == null) {
            return false;
        }
        return ColonyBridge.canManageHuts(ref, player);
    }

    // Is this player one of the colony's own people (owner, officer, friend, any rank it gave
    // them)? TRUE when it cannot be told - no Minecolonies, no colony - because the one caller
    // creates money for strangers (the counter's mint, #115), and not knowing must never do that.
    public static boolean isMember(@Nullable ColonyRef ref, java.util.UUID player) {
        if (!isAvailable() || ref == null || player == null) {
            return true;
        }
        return ColonyBridge.isMember(ref, player);
    }

    // Registers the caravan station: the hut block, its item, its block entity type and its
    // Minecolonies BuildingEntry. Called unconditionally from theE's constructor; the guard
    // is here rather than there so theE never names a Minecolonies type.
    //
    // THE GUARD IS THE WHOLE POINT OF THIS METHOD. station.StationBuildings declares
    // Minecolonies types on every one of its static fields, so merely loading it with
    // Minecolonies absent is a NoClassDefFoundError during mod construction — a crash on
    // startup, not a disabled feature. Keeping the only reference to it inside an
    // isAvailable() branch means the JVM never resolves the class in that case.
    //
    // Returns whether registration happened, so the caller can decide whether to wire the
    // listeners that only make sense if it did.
    public static boolean registerStationBuilding(net.neoforged.bus.api.IEventBus modEventBus) {
        if (!isAvailable()) {
            return false;
        }
        com.thee.the_e.colony.station.StationBuildings.init(modEventBus);
        return true;
    }

    // Logs what the caravan station actually registered as, at common setup.
    //
    // Same reasoning as theE's startup settlement-registry log: a registration failure should
    // announce itself in the log on boot rather than the first time somebody tries to place
    // the block. It is also the only cheap way to confirm the BuildingEntry resolved at all —
    // a DeferredRegister against ANOTHER mod's registry is the kind of thing that fails
    // silently if the registry was not created in time, and this line is what distinguishes
    // "registered" from "the class never loaded".
    public static void logStationRegistration() {
        if (!isAvailable()) {
            theE.LOGGER.info("[{}] Minecolonies absent: no caravan station registered", theE.MODID);
            return;
        }
        com.thee.the_e.colony.station.StationBuildings.logRegistration();
        com.thee.the_e.colony.station.StationBuildings.registerSounds();
    }

    // Puts the station hut item in a creative tab. Separate from registerStationBuilding
    // because it is an event listener rather than a one-off, and because a method reference
    // to StationBuildings would load the class at the point theE's constructor is compiled
    // into bytecode — the guard has to sit between the two.
    public static void addStationToCreativeTab(
            net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent event) {
        if (!isAvailable()) {
            return;
        }
        com.thee.the_e.colony.station.StationBuildings.addToCreativeTab(event);
    }

    // The colony's display name, or null if it has gone. Only for logs and labels.
    @Nullable
    public static String nameOf(MinecraftServer server, @Nullable ColonyRef colony) {
        if (!isAvailable() || colony == null) {
            return null;
        }
        return ColonyBridge.nameOf(colony);
    }

    // How many citizens the colony has, or 0 when there is no colony or Minecolonies is
    // absent. See ColonyBridge.citizenCount for why this replaced bed counting.
    //
    // Zero rather than an Optional, and that is deliberate: every caller multiplies by it or
    // floors it against a configured minimum, so "no colony" and "an empty colony" want the
    // same arithmetic. A settlement with no colony behind it genuinely has no population.
    // Sets every citizen's "luxuries" happiness modifier (stock/Luxuries, #104). `factor` 1.0
    // is content; `weight` 0 leaves the modifier in place counting for nothing.
    public static void setLuxuryHappiness(@Nullable ColonyRef colony, double factor, double weight) {
        if (isAvailable() && colony != null) {
            ColonyBridge.setLuxuryHappiness(colony, factor, weight);
        }
    }

    public static int citizenCount(@Nullable ColonyRef colony) {
        if (!isAvailable() || colony == null) {
            return 0;
        }
        return ColonyBridge.citizenCount(colony);
    }

    // How hungry the colony's citizens are, 0..1, or 0 when there is no colony, nobody lives
    // there, or Minecolonies is absent. See ColonyBridge.hunger. Zero rather than "unknown"
    // because the only caller turns it into a price multiplier, and no data must mean no
    // famine premium.
    public static double hunger(@Nullable ColonyRef colony, double comfortSaturation) {
        if (!isAvailable() || colony == null) {
            return 0.0D;
        }
        return Math.max(0.0D, ColonyBridge.hunger(colony, comfortSaturation));
    }

    // How developed a colony is: citizens, buildings and town hall level, plus its name.
    //
    // `exists` distinguishes "this colony is empty" from "there is no colony", which the
    // nation-founding gate has to be able to tell apart: a colony that has gone is not a
    // colony that has not grown, and reporting the second for the first would have a player
    // trying to grow something that is not there.
    public record ColonyStanding(boolean exists, String name, int citizens, int buildings,
            int townHallLevel) {
        public static final ColonyStanding NONE = new ColonyStanding(false, "", 0, 0, 0);
    }

    public static ColonyStanding standing(@Nullable ColonyRef colony) {
        if (!isAvailable() || colony == null) {
            return ColonyStanding.NONE;
        }
        return ColonyBridge.standing(colony);
    }


    // ---- empire benefits -------------------------------------------------------------

    // Whether this colony could take a mercenary squad right now. False when Minecolonies is
    // absent, the colony has gone, or it hired within Minecolonies' own two-day cooldown.
    //
    // Exposed separately from hireMercenaries so a caller can refuse BEFORE taking payment:
    // the spawn helper returns void, so there is no way to find out afterwards whether a
    // squad actually arrived.
    public static boolean mercenariesReady(@Nullable ColonyRef colony) {
        if (!isAvailable() || colony == null) {
            return false;
        }
        return ColonyBridge.mercenariesReady(colony);
    }

    public static boolean hireMercenaries(@Nullable ColonyRef colony) {
        if (!isAvailable() || colony == null) {
            return false;
        }
        return ColonyBridge.hireMercenaries(colony);
    }

    // Research ids this colony has completed, as plain strings. Strings rather than
    // ResourceLocations so the nation layer never holds a registry type it would then have to
    // validate — it only ever moves these between colonies and compares them.
    public static java.util.List<String> completedResearch(@Nullable ColonyRef colony) {
        if (!isAvailable() || colony == null) {
            return java.util.List.of();
        }
        return ColonyBridge.completedResearch(colony);
    }

    // The next research worth handing this colony out of what its empire knows, or null.
    @Nullable
    public static String nextShareableResearch(@Nullable ColonyRef colony,
            java.util.Collection<String> empireKnows) {
        if (!isAvailable() || colony == null || empireKnows.isEmpty()) {
            return null;
        }
        return ColonyBridge.nextShareableResearch(colony, empireKnows);
    }

    // Grants a research, effects included. See ColonyBridge.grantResearch for why that is
    // three calls rather than one.
    public static boolean grantResearch(@Nullable ColonyRef colony, String researchId) {
        if (!isAvailable() || colony == null) {
            return false;
        }
        return ColonyBridge.grantResearch(colony, researchId);
    }


    // What this colony is asking for that nobody inside it can supply, as item -> count.
    //
    // MINECOLONIES-INTEGRATION.md calls publishing these "the single change that makes `thee`
    // the brain for inter-colony trade rather than a parallel shop": a nation's needs become
    // visible and profitable to somebody else without either player filing paperwork.
    //
    // Empty when Minecolonies is absent or the colony has gone. See ColonyBridge.openRequests
    // for why this reads the resolver queues rather than the buildings.
    // `ignoreRequestersAt` is the colony's caravan-station hut positions: their quota requests
    // are the export plan, not a shortage (see ColonyBridge.openRequests).
    public static java.util.Map<net.minecraft.world.item.Item, Integer> openRequests(
            @Nullable ColonyRef colony, java.util.Set<net.minecraft.core.BlockPos> ignoreRequestersAt) {
        if (!isAvailable() || colony == null) {
            return java.util.Map.of();
        }
        return ColonyBridge.openRequests(colony, ignoreRequestersAt);
    }

    // One thing the colony is waiting on that nobody inside it can supply (thee 1.45.0).
    //
    // `item` is a representative item, for display and for asking a Warehouse; `matches` is
    // the request's own test, which is what a supplier is checked against. They differ for
    // every request that is not for one exact item: a citizen asking for food, a furnace
    // asking for fuel, a Builder asking for "any planks". Crediting such a request to its
    // first listed item only (what openRequests does, for pricing) meant a colony starving
    // for food could only ever be sent the one food Minecolonies happened to list first.
    public record Want(net.minecraft.world.item.Item item,
            java.util.function.Predicate<net.minecraft.world.item.ItemStack> matches, int count) {
        public boolean wants(net.minecraft.world.item.Item candidate) {
            try {
                return matches.test(new net.minecraft.world.item.ItemStack(candidate));
            } catch (RuntimeException e) {
                // Another mod's requestable throwing on an odd stack must not take the caravan
                // scan down with it. An item it cannot judge is an item it does not want.
                return false;
            }
        }
    }

    // EVERYTHING the colony is waiting on, as Wants: every open request in the player and
    // retrying queues whatever its kind (construction, upgrades, a crafter's ingredients,
    // food, fuel, tools), plus the item a citizen's quest is currently asking for.
    //
    // Research is NOT here and cannot be: Minecolonies takes a research's cost out of the
    // player's own inventory at the moment they start it, so there is never a colony-side
    // want to read.
    public static java.util.List<Want> openWants(@Nullable ColonyRef colony,
            java.util.Set<BlockPos> ignoreRequestersAt) {
        if (!isAvailable() || colony == null) {
            return java.util.List.of();
        }
        return ColonyBridge.openWants(colony, ignoreRequestersAt);
    }

    // How many of an item the colony's Warehouses hold right now. Zero when the colony is not
    // loaded, which is also the honest answer: an unloaded Warehouse has no Couriers to carry
    // anything out of it.
    public static java.util.Map<net.minecraft.world.item.Item, Integer> warehouseContents(@Nullable ColonyRef colony) {
        if (!isAvailable() || colony == null) {
            return java.util.Map.of();
        }
        return ColonyBridge.warehouseContents(colony);
    }

    public static void markBuildingDirty(@Nullable ColonyRef colony, BlockPos pos) {
        if (isAvailable() && colony != null) {
            ColonyBridge.markBuildingDirty(colony, pos);
        }
    }

    public static int warehouseCount(@Nullable ColonyRef colony, net.minecraft.world.item.Item item) {
        if (!isAvailable() || colony == null) {
            return 0;
        }
        return ColonyBridge.warehouseCount(colony, item);
    }

    // Every claimed chunk in a dimension, as chunk -> owning colony id. Empty when
    // Minecolonies is absent.
    //
    // Exact claim geometry from Minecolonies' own data, with nothing loaded — see
    // ColonyBridge.claimedChunks for why that matters rather than guessing a square from a
    // town hall.
    public static java.util.Map<net.minecraft.world.level.ChunkPos, Integer> claimedChunks(
            ResourceKey<Level> dimension) {
        if (!isAvailable()) {
            return java.util.Map.of();
        }
        return ColonyBridge.claimedChunks(dimension);
    }


    // Whether these two colonies are joined by a Minecolonies colony connection — a real
    // signposted, pathfinding-verified road, not a flag. See ColonyBridge.areConnected.
    //
    // TRUE when Minecolonies is absent, and that default is deliberate: this gates vassalage,
    // and a pack without Minecolonies has no roads to build, so refusing every vassalage
    // would make the politics layer unusable rather than safe. The gate is a Minecolonies
    // feature, so it only bites where Minecolonies exists.
    public static boolean areConnected(@Nullable ColonyRef a, @Nullable ColonyRef b) {
        if (!isAvailable()) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        return ColonyBridge.areConnected(a, b);
    }

    // One signposted road: the chain of sign positions between two colonies' gatehouses.
    //
    // `fromColony` owns the chain (its gatehouse is path[0]) and `toColony` is the colony at
    // the far gatehouse, or 0 when Minecolonies did not record one. Caravans route over these
    // two ids (caravan/RoadRoute, #7); the map only reads the label and the path.
    public record Road(net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension,
            String label, java.util.List<net.minecraft.core.BlockPos> path, int fromColony, int toColony) {
    }

    // Every road on the server, for the map. Empty without Minecolonies, which owns the
    // whole notion of a connection - see ColonyBridge.roads for how the chain is read.
    public static java.util.List<Road> roads(net.minecraft.server.MinecraftServer server) {
        if (!isAvailable() || server == null) {
            return java.util.List.of();
        }
        return ColonyBridge.roads(server);
    }

    // The ground each of this colony's Stables covers, as block-aligned boxes (#7). Caravans
    // take their mounts from horses standing inside one. Empty without Minecolonies, or for a
    // colony that has no Stable built.
    public static java.util.List<net.minecraft.world.phys.AABB> stableAreas(@Nullable ColonyRef ref) {
        if (!isAvailable() || ref == null) {
            return java.util.List.of();
        }
        return ColonyBridge.stableAreas(ref);
    }

    // Marks two connected colonies as allies in Minecolonies' own diplomacy, so its ally
    // features work inside an empire. No-op when they are not connected — see
    // ColonyBridge.confirmAlliance, which also records the correction to this project's
    // earlier claim that diplomacy could not be written at all.
    public static void confirmAlliance(@Nullable ColonyRef a, @Nullable ColonyRef b) {
        if (!isAvailable() || a == null || b == null) {
            return;
        }
        ColonyBridge.confirmAlliance(a, b);
    }


    // ---- chunk claims ----------------------------------------------------------------

    // Where Minecolonies thinks this colony is — the town hall. Null without Minecolonies.
    @Nullable
    public static net.minecraft.core.BlockPos center(@Nullable ColonyRef ref) {
        if (!isAvailable() || ref == null) {
            return null;
        }
        return ColonyBridge.center(ref);
    }

    // Which colony owns this chunk; 0 for nobody, and 0 without Minecolonies — where there
    // are no colonies, no chunk is owned by one.
    public static int owningColony(
            @Nullable net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension,
            @Nullable net.minecraft.world.level.ChunkPos pos) {
        if (!isAvailable() || dimension == null || pos == null) {
            return 0;
        }
        return ColonyBridge.owningColony(dimension, pos);
    }

    // Whether this colony has a building claim in this chunk — the guard that stops a
    // shrinking border from stripping a building's own claim. See ColonyBridge.
    public static boolean hasBuildingClaim(@Nullable ColonyRef ref,
            @Nullable net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension,
            @Nullable net.minecraft.world.level.ChunkPos pos) {
        if (!isAvailable() || ref == null || dimension == null || pos == null) {
            return false;
        }
        return ColonyBridge.hasBuildingClaim(ref, dimension, pos);
    }

    // Claim or release one ALREADY-LOADED chunk. False when nothing happened.
    public static boolean claimChunk(@Nullable ColonyRef ref,
            @Nullable net.minecraft.server.level.ServerLevel level,
            @Nullable net.minecraft.world.level.ChunkPos pos, boolean add) {
        if (!isAvailable() || ref == null || level == null || pos == null) {
            return false;
        }
        return ColonyBridge.claimChunk(ref, level, pos, add);
    }


    // ---- the Empire rank -------------------------------------------------------------

    // Gives a player build rights in this colony, through a rank named "Empire" that `thee`
    // creates and owns. See ColonyBridge for what the rank may and may not do, and why it is a
    // rank of our own rather than Minecolonies' Officer.
    public static boolean grantSeatRights(@Nullable ColonyRef ref, @Nullable java.util.UUID player,
            @Nullable String name) {
        if (!isAvailable() || ref == null || player == null) {
            return false;
        }
        return ColonyBridge.grantSeatRights(ref, player, name == null ? "?" : name);
    }

    // Takes those rights away again. A no-op for a player in any other rank, which is what
    // keeps a hand-granted Officer safe.
    public static boolean revokeSeatRights(@Nullable ColonyRef ref,
            @Nullable java.util.UUID player) {
        if (!isAvailable() || ref == null || player == null) {
            return false;
        }
        return ColonyBridge.revokeSeatRights(ref, player);
    }

    public static java.util.Set<java.util.UUID> seatRightsHolders(@Nullable ColonyRef ref) {
        if (!isAvailable() || ref == null) {
            return java.util.Set.of();
        }
        return ColonyBridge.seatRightsHolders(ref);
    }

    // Structurize is a separate mod from Minecolonies (it is Minecolonies' build engine, but
    // a distinct id), so the blueprint path gets its own guard rather than riding on
    // isAvailable(). A pack could in principle carry one without the other.
    public static boolean isStructurizeAvailable() {
        return ModList.get() != null && ModList.get().isLoaded("structurize");
    }

    // Converts a Create/vanilla structure .nbt into a Structurize .blueprint.
    //
    // `anchor` becomes the blueprint's primary block offset. For a Minecolonies hut that must
    // be the hut block's position, since that is how Minecolonies finds the building origin.
    //
    // Returns a human-readable outcome string; `ok` says whether a file was written.
    public static ImportOutcome importSchematic(MinecraftServer server, java.nio.file.Path source,
            java.nio.file.Path target, @Nullable BlockPos anchor, String blueprintName) {
        if (!isStructurizeAvailable()) {
            return new ImportOutcome(false, "Structurize is not loaded");
        }
        SchematicImport.Result result = SchematicImport.convert(server, source, target, anchor, blueprintName);
        return new ImportOutcome(result.ok(), result.message());
    }

    public record ImportOutcome(boolean ok, String message) {
    }

    // An opaque colony identity.
    //
    // Resolving a colony needs a loaded chunk, but the REF does not — it is an int and a
    // dimension key, so it is safe to persist and to hold while nothing is loaded. That is
    // what lets a station ledger be keyed by colony and still work offline.
    // Every colony that exists, or an empty list when Minecolonies is absent.
    //
    // Empty rather than null on purpose: callers reconcile settlements against this, and
    // a null would make "Minecolonies is not installed" look like "every colony was
    // deleted", which would retire every settlement record on the server.
    public static java.util.List<ColonyRef> allColonies() {
        if (!isAvailable()) {
            return java.util.List.of();
        }
        return ColonyBridge.allColonies();
    }

    @Nullable
    public static java.util.UUID ownerOf(@Nullable ColonyRef ref) {
        if (ref == null || !isAvailable()) {
            return null;
        }
        return ColonyBridge.ownerOf(ref);
    }

    // Colonies nobody owns (#121): see ColonyBridge. All false without Minecolonies.
    public static boolean isUnowned(@Nullable ColonyRef ref) {
        return ref != null && isAvailable() && ColonyBridge.isUnowned(ref);
    }

    public static boolean setUnowned(@Nullable ColonyRef ref) {
        return ref != null && isAvailable() && ColonyBridge.setUnowned(ref);
    }

    public static boolean takeOver(@Nullable ColonyRef ref, net.minecraft.world.entity.player.Player player) {
        return ref != null && isAvailable() && ColonyBridge.takeOver(ref, player);
    }

    // ---- waking a generated village (#121): see VillageBridge ------------------------------

    // What a hut that Minecolonies generated asleep is, once looked at properly.
    public enum Dormant {
        // Not a sleeping hut: no hut there, or one that is already some colony's building.
        NO,
        TOWN_HALL,
        HUT
    }

    // The huts in a chunk that carry Minecolonies' "deactivated" tag. Empty without Minecolonies.
    public static java.util.List<BlockPos> taggedHuts(net.minecraft.world.level.chunk.LevelChunk chunk) {
        return isAvailable() ? VillageBridge.taggedHuts(chunk) : java.util.List.of();
    }

    public static Dormant dormant(net.minecraft.server.level.ServerLevel level, BlockPos pos) {
        return isAvailable() ? VillageBridge.dormant(level, pos) : Dormant.NO;
    }

    // Makes the sleeping town hall at `pos` a colony with no mayor. Null when it would not.
    @Nullable
    public static ColonyRef wakeVillage(net.minecraft.server.level.ServerLevel level, BlockPos pos, String name,
            net.minecraft.server.level.ServerPlayer standIn) {
        return isAvailable() ? VillageBridge.wake(level, pos, name, standIn) : null;
    }

    // The colony with no mayor that a sleeping hut at `pos` belongs to, or null.
    @Nullable
    public static ColonyRef standingColonyFor(net.minecraft.server.level.ServerLevel level, BlockPos pos, int reach) {
        return isAvailable() ? VillageBridge.standingColonyFor(level, pos, reach) : null;
    }

    public static boolean joinHut(net.minecraft.server.level.ServerLevel level, BlockPos pos, @Nullable ColonyRef ref) {
        return ref != null && isAvailable() && VillageBridge.join(level, pos, ref);
    }

    // The level a hut was generated at, by its schematic name; 0 when it names none.
    public static int hutSchematicLevel(net.minecraft.server.level.ServerLevel level, BlockPos pos) {
        return isAvailable() ? VillageBridge.schematicLevel(level, pos) : 0;
    }

    // The level of the colony's building at `pos`; -1 when it has no building there.
    public static int buildingLevelAt(@Nullable ColonyRef ref, BlockPos pos) {
        return ref != null && isAvailable() ? VillageBridge.buildingLevelAt(ref, pos) : -1;
    }

    public record ColonyRef(int id, ResourceKey<Level> dimension) {
    }

    // ---- the puppet mayor (#121); see colony/MayorBridge -----------------------------------

    // Is a real player in this colony now? False without Minecolonies.
    public static boolean mayorPresent(@Nullable ColonyRef ref) {
        return ref != null && isAvailable() && MayorBridge.present(ref);
    }

    // What the mayor reads before it decides, or null (no colony, no town hall).
    @Nullable
    public static com.thee.the_e.mayor.MayorPlan.Census mayorCensus(@Nullable ColonyRef ref) {
        return ref == null || !isAvailable() ? null : MayorBridge.census(ref);
    }

    // The build or upgrade under way in the colony, described, or null.
    @Nullable
    public static String mayorProject(@Nullable ColonyRef ref) {
        return ref == null || !isAvailable() ? null : MayorBridge.project(ref);
    }

    // Asks for the building at `pos` to go up a level. True when a work order for it exists.
    public static boolean mayorRequestUpgrade(@Nullable ColonyRef ref, BlockPos pos) {
        return ref != null && isAvailable() && MayorBridge.requestUpgrade(ref, pos);
    }

    // The hut's footprint in each of four rotations, or null when no style has its blueprint.
    @Nullable
    public static java.util.List<com.thee.the_e.mayor.MayorSites.Footprint> mayorFootprints(@Nullable ColonyRef ref,
            String type) {
        return ref == null || !isAvailable() ? null : MayorBridge.footprints(ref, type);
    }

    // Is the hut item for `type` in the Town Hall? If not, asks for one there (once). True when
    // it is there now.
    public static boolean mayorHutItemReady(@Nullable ColonyRef ref, String type) {
        return ref != null && isAvailable() && MayorBridge.hutItem(ref, type) == MayorBridge.HutItem.HAVE;
    }

    // Places a new hut and asks for it to be built. Null when done, else why not.
    @Nullable
    public static String mayorPlace(@Nullable ColonyRef ref, String type, BlockPos hut, int rotation) {
        return ref == null || !isAvailable() ? "no colony" : MayorBridge.place(ref, type, hut, rotation);
    }

    // Teaches the crafter at `pos` to make `output` from its crafting recipe, as a player's teach
    // does. TAUGHT, KNOWN (it can already) or CANNOT (no recipe, the hut will not take it, full).
    public static String mayorTeach(@Nullable ColonyRef ref, BlockPos pos, net.minecraft.world.item.Item output) {
        return ref == null || !isAvailable() ? "CANNOT" : MayorBridge.teach(ref, pos, output).name();
    }

    // Does the crafter at `pos` hold a recipe for `output` now?
    public static boolean mayorKnows(@Nullable ColonyRef ref, BlockPos pos, net.minecraft.world.item.Item output) {
        return ref != null && isAvailable() && MayorBridge.knows(ref, pos, output);
    }

    // Starts, or gathers the cost of, the research that unlocks the first of `types` research
    // keeps locked. What it did, or null.
    @Nullable
    public static String mayorResearch(@Nullable ColonyRef ref, java.util.List<String> types) {
        return ref == null || !isAvailable() ? null : MayorBridge.research(ref, types);
    }

    // RIG ONLY, the ones below: see MayorBridge.
    public static boolean setLevelForTest(ColonyRef ref, BlockPos pos, int level) {
        return isAvailable() && MayorBridge.setLevelForTest(ref, pos, level);
    }

    public static boolean stockForTest(ColonyRef ref, BlockPos pos, net.minecraft.world.item.ItemStack stack) {
        return isAvailable() && MayorBridge.stockForTest(ref, pos, stack);
    }

    @Nullable
    public static String researchingForTest(ColonyRef ref) {
        return isAvailable() ? MayorBridge.researchingForTest(ref) : null;
    }

    public static boolean askedForTest(ColonyRef ref, BlockPos pos, net.minecraft.world.item.Item item) {
        return isAvailable() && MayorBridge.askedForTest(ref, pos, item);
    }

    @Nullable
    public static String blueprintPathForTest(ColonyRef ref, String type) {
        return isAvailable() ? MayorBridge.blueprintPathForTest(ref, type) : null;
    }

    @Nullable
    public static String buildingPathForTest(ColonyRef ref, BlockPos pos) {
        return isAvailable() ? MayorBridge.buildingPathForTest(ref, pos) : null;
    }

    public static boolean stockTownHallForTest(ColonyRef ref, net.minecraft.world.item.ItemStack stack) {
        return isAvailable() && MayorBridge.stockTownHallForTest(ref, stack);
    }

    @Nullable
    public static net.minecraft.world.item.Item hutItemForTest(String type) {
        return isAvailable() ? MayorBridge.hutItemForTest(type) : null;
    }

    // RIG ONLY: a work order with no checks, standing in for an owner's (see MayorBridge).
    public static boolean addWorkOrderForTest(@Nullable ColonyRef ref, BlockPos pos) {
        return ref != null && isAvailable() && MayorBridge.addWorkOrderForTest(ref, pos);
    }
}
