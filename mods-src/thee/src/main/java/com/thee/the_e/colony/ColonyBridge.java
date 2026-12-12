package com.thee.the_e.colony;

import org.jetbrains.annotations.Nullable;

import com.minecolonies.api.IMinecoloniesAPI;
import com.minecolonies.api.colony.IColony;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

// Touches real Minecolonies classes. Reached ONLY through ColonyIntegration, after its
// isAvailable() guard — never loaded, let alone executed, with Minecolonies absent. Same
// lazy-class-loading pattern as every other bridge in this mod.
//
// Every signature here was read off the shipped jar with javap before it was written, not
// guessed, the same rule XaeroBridge records for itself:
//
//   IMinecoloniesAPI.getInstance().getColonyManager()
//   IColonyManager.getColonyByPosFromWorld(Level, BlockPos)       -> IColony
//   IColonyManager.getColonyByDimension(int, ResourceKey<Level>)  -> IColony
//   IColony.getID() / getName() / getDimension()
//
// This class used to be about three times longer, walking warehouse racks through
// AbstractTileEntityWareHouse and the item-handler capability to read and move stock. All of
// that went when the caravan station got its own ledger: a station is global data, so there
// are no racks to walk and no loaded-chunk problem to work around. What is left is colony
// identity, which is all the rest of the mod actually needs from Minecolonies.
final class ColonyBridge {

    private ColonyBridge() {
    }

    @Nullable
    static ColonyIntegration.ColonyRef colonyAt(MinecraftServer server, ResourceKey<Level> dimension, BlockPos pos) {
        ServerLevel level = server.getLevel(dimension);
        if (level == null || !level.hasChunkAt(pos)) {
            return null;
        }
        IColony colony = IMinecoloniesAPI.getInstance().getColonyManager().getColonyByPosFromWorld(level, pos);
        return colony == null ? null : new ColonyIntegration.ColonyRef(colony.getID(), colony.getDimension());
    }

    // Every colony Minecolonies knows about, in every dimension.
    //
    // THE WHOLE POINT OF THE REBUILD HANGS OFF THIS. A colony is the settlement; nobody
    // creates or binds one by hand any more. That is only possible because the colony
    // manager can be ASKED what exists, rather than `thee` having to be told.
    //
    // Works with nothing loaded: the manager keeps colonies in memory independently of
    // their terrain, same as byId below.
    static java.util.List<ColonyIntegration.ColonyRef> allColonies() {
        java.util.List<ColonyIntegration.ColonyRef> out = new java.util.ArrayList<>();
        for (IColony colony : IMinecoloniesAPI.getInstance().getColonyManager().getAllColonies()) {
            if (colony != null) {
                out.add(new ColonyIntegration.ColonyRef(colony.getID(), colony.getDimension()));
            }
        }
        return out;
    }

    // The owner of a colony, or null. Used to stamp a settlement record with whoever owns
    // the colony it shadows, so ownership has exactly one source of truth.
    @Nullable
    static java.util.UUID ownerOf(ColonyIntegration.ColonyRef ref) {
        IColony colony = byId(ref);
        if (colony == null) {
            return null;
        }
        try {
            // A colony nobody owns still has an owner as far as Minecolonies is concerned: a
            // made-up one called "[abandoned]" (isUnowned). That is nobody, and has to read as
            // nobody here, or the founding grant would be paid to it.
            if (ABANDONED.equals(colony.getPermissions().getOwnerName())) {
                return null;
            }
            return colony.getPermissions().getOwner();
        } catch (Throwable ignored) {
            // Permissions shape has moved between Minecolonies versions and an owner is
            // not worth a crash; the record simply stays unowned.
            return null;
        }
    }

    // ---- colonies nobody owns (thee 1.72.0, gonkhub/gonkas-mc-nations#121) -----------------
    //
    // A STANDING COLONY is one with no mayor: it is there, it works, and anybody may take it
    // over (settlement.StandingColonies). Minecolonies already has the state. It calls it
    // abandoned: Permissions.setOwnerAbandoned() gives the colony a made-up owner named
    // "[abandoned]", and Permissions.setOwner(Player) gives it a real one again. The colony
    // ticks exactly as before either way, which is whenever a player is inside it.
    private static final String ABANDONED = "[abandoned]";

    static boolean isUnowned(ColonyIntegration.ColonyRef ref) {
        final IColony colony = byId(ref);
        return colony != null && colony.getPermissions() != null
                && ABANDONED.equals(colony.getPermissions().getOwnerName());
    }

    static boolean setUnowned(ColonyIntegration.ColonyRef ref) {
        final IColony colony = byId(ref);
        if (colony == null || colony.getPermissions() == null) {
            return false;
        }
        colony.getPermissions().setOwnerAbandoned();
        colony.markDirty();
        return true;
    }

    // Makes `player` the owner of a colony that has none. False for one that has.
    static boolean takeOver(ColonyIntegration.ColonyRef ref, net.minecraft.world.entity.player.Player player) {
        final IColony colony = byId(ref);
        if (colony == null || !isUnowned(ref)) {
            return false;
        }
        final boolean taken = colony.getPermissions().setOwner(player);
        colony.markDirty();
        return taken;
    }

    // Resolved by id rather than position, so this works for a colony whose chunks are not
    // loaded — the colony manager keeps colonies in memory independently of their terrain.
    @Nullable
    static String nameOf(ColonyIntegration.ColonyRef ref) {
        IColony colony = byId(ref);
        return colony == null ? null : colony.getName();
    }

    // How many citizens this colony currently has.
    //
    // THIS IS WHAT REPLACED BED COUNTING. `village/Housing` answered "how big is this place"
    // by walking vanilla's POI index for beds within a radius, and six callers depended on
    // it — treasury income, pricing, decay, food need, and two reports. Beds were always a
    // proxy; with vanilla villagers cut from the pack they stopped being even that, since
    // nothing lived in them.
    //
    // MINECOLONIES-INTEGRATION.md's rule applies exactly: "Housing and citizen cap ->
    // Minecolonies. thee/Housing defers entirely — colony houses gate headcount." A colony's
    // citizen count IS the population, maintained by the mod that owns housing, and asking
    // for it is a field read rather than a world scan.
    //
    //   IColony.getCitizenManager() -> ICitizenManager.getCurrentCitizenCount()
    //
    // By id, so it answers with no chunks loaded — which matters more than it did for the
    // bed count, because treasury and pricing run for every settlement on a timer whether
    // anyone is near it or not.
    // A STATIC modifier with a STATIC supplier on purpose (#104): both are MineColonies' own
    // types and save and load with the citizen through its own registry, so nothing of thee's
    // has to be registered there and a world opened without thee still reads its citizens.
    // addModifier replaces by id and clears the citizen's cached happiness.
    static void setLuxuryHappiness(ColonyIntegration.ColonyRef ref, double factor, double weight) {
        IColony colony = byId(ref);
        if (colony == null) {
            return;
        }
        for (var citizen : colony.getCitizenManager().getCitizens()) {
            citizen.getCitizenHappinessHandler().addModifier(
                    new com.minecolonies.api.entity.citizen.happiness.StaticHappinessModifier("luxuries", weight,
                            new com.minecolonies.api.entity.citizen.happiness.StaticHappinessSupplier(factor)));
            citizen.markDirty(20);
        }
    }

    static int citizenCount(ColonyIntegration.ColonyRef ref) {
        IColony colony = byId(ref);
        return colony == null ? 0 : colony.getCitizenManager().getCurrentCitizenCount();
    }

    // How hungry this colony's citizens are, 0 (all at or above `comfort` saturation) to 1
    // (every citizen at zero), or -1 when there is no colony or nobody lives in it.
    //
    // This is the famine signal, and it reads the mod that actually feeds people. Minecolonies
    // citizens eat from the colony's own restaurant and warehouse, which thee never sees, so
    // the old larder model (thee's trade ledger against a guessed daily ration) measured the
    // wrong shelf: a well-fed colony whose food sat in its warehouse read as starving.
    //
    //   IColony.getCitizenManager().getCitizens() -> ICitizen.getSaturation()
    //
    // Saturation is citizen DATA, kept in the colony record and saved with it, so this answers
    // with no chunks loaded. It only moves while the colony is loaded, which is the right
    // reading for an offline town: its people are as hungry as they were when it was left.
    //
    // Per-citizen shortfall, averaged, rather than a count of citizens under a threshold: a
    // count jumps in steps of one person, and a price built on it would jump too.
    static double hunger(ColonyIntegration.ColonyRef ref, double comfort) {
        IColony colony = byId(ref);
        if (colony == null || comfort <= 0.0D) {
            return -1.0D;
        }
        var citizens = colony.getCitizenManager().getCitizens();
        if (citizens.isEmpty()) {
            return -1.0D;
        }
        double total = 0.0D;
        for (var citizen : citizens) {
            double saturation = citizen.getSaturation();
            total += Math.max(0.0D, Math.min(1.0D, 1.0D - saturation / comfort));
        }
        return total / citizens.size();
    }

    // How developed this colony is, in the three numbers a player can see for themselves.
    //
    // ONE CALL FOR ALL THREE on purpose: they are read together, by the nation-founding gate,
    // and three separate facade methods would each re-resolve the colony by id. Returned as a
    // plain record so no Minecolonies type crosses the guard.
    //
    //   IColony.getCitizenManager().getCurrentCitizenCount()
    //   IColony.getServerBuildingManager().getBuildings()   -> Map<BlockPos, IBuilding>
    //   ICommonRegisteredStructureManager.getTownHall()     -> ITownHall (null before one is placed)
    //
    // Town hall level is the number Minecolonies itself gates everything on, so it is the one
    // a player already understands as "how far along is this colony". Zero when there is no
    // town hall, which for a colony is a contradiction — a colony cannot exist without one —
    // but the manager's getter is nullable and a null check costs less than finding out.
    static ColonyIntegration.ColonyStanding standing(ColonyIntegration.ColonyRef ref) {
        IColony colony = byId(ref);
        if (colony == null) {
            return ColonyIntegration.ColonyStanding.NONE;
        }
        int citizens = colony.getCitizenManager().getCurrentCitizenCount();
        int buildings = colony.getServerBuildingManager().getBuildings().size();
        var townHall = colony.getServerBuildingManager().getTownHall();
        int level = townHall == null ? 0 : townHall.getBuildingLevel();
        return new ColonyIntegration.ColonyStanding(true, colony.getName(), citizens, buildings, level);
    }


    // ---- empire-funded defence -------------------------------------------------------

    // Minecolonies' own cooldown on hiring mercenaries, read off spawnMercenariesInColony:
    // it compares colony.getMercenaryUseTime() against the level's game time with this
    // window and silently does nothing if the colony used mercenaries more recently.
    //
    // Duplicated here rather than discovered by calling: the spawn helper returns void, so
    // there is no way to learn afterwards whether it actually spawned anything. A nation must
    // not be charged for a squad that never arrived, and the only way to know is to check the
    // same condition first.
    private static final long MERCENARY_COOLDOWN_TICKS = 48000L;

    static boolean mercenariesReady(ColonyIntegration.ColonyRef ref) {
        IColony colony = byId(ref);
        if (colony == null || colony.getWorld() == null) {
            return false;
        }
        return colony.getWorld().getGameTime() - colony.getMercenaryUseTime() >= MERCENARY_COOLDOWN_TICKS;
    }

    // Spawns a mercenary squad that fights for this colony.
    //
    //   EntityMercenary.spawnMercenariesInColony(IColony)   // public static
    //
    // The same call Minecolonies' own "hire mercenary" button makes, so the squad size, the
    // spawn placement and the despawn behaviour are all Minecolonies' and need no decisions
    // from us. Size scales with the colony's citizen count, which is the right shape: a
    // bigger colony is a bigger thing to defend.
    //
    // Needs the colony's chunks loaded, because it adds entities to the world. That is why
    // the command that calls it is interactive and this is not on a timer.
    static boolean hireMercenaries(ColonyIntegration.ColonyRef ref) {
        IColony colony = byId(ref);
        if (colony == null || colony.getWorld() == null || !mercenariesReady(ref)) {
            return false;
        }
        com.minecolonies.core.entity.mobs.EntityMercenary.spawnMercenariesInColony(colony);
        return true;
    }

    // ---- research sharing ------------------------------------------------------------

    // Every research this colony has finished, as plain id strings.
    static java.util.List<String> completedResearch(ColonyIntegration.ColonyRef ref) {
        IColony colony = byId(ref);
        if (colony == null) {
            return java.util.List.of();
        }
        java.util.List<String> out = new java.util.ArrayList<>();
        for (net.minecraft.resources.ResourceLocation id
                : colony.getResearchManager().getResearchTree().getCompletedList()) {
            out.add(id.toString());
        }
        return out;
    }

    // Picks the one research to hand this colony next, out of what its empire already knows.
    //
    // THE CHOICE IS LOWEST DEPTH FIRST, and that is what keeps prerequisites honest without
    // modelling them: Minecolonies' tree is a forest where each research names a parent, so
    // filling from the shallow end means a research is only ever granted once its parent is
    // already local. The parent is checked explicitly as well, because a research whose
    // parent sits in a branch the empire has not touched would otherwise slip through on
    // depth alone.
    //
    // Returns null when there is nothing grantable, which is the normal steady state once an
    // empire has levelled out.
    @Nullable
    static String nextShareableResearch(ColonyIntegration.ColonyRef ref,
            java.util.Collection<String> empireKnows) {
        IColony colony = byId(ref);
        if (colony == null) {
            return null;
        }
        final com.minecolonies.api.research.ILocalResearchTree local =
                colony.getResearchManager().getResearchTree();
        final com.minecolonies.api.research.IGlobalResearchTree global =
                com.minecolonies.api.research.IGlobalResearchTree.getInstance();

        String best = null;
        int bestDepth = Integer.MAX_VALUE;
        for (String raw : empireKnows) {
            final net.minecraft.resources.ResourceLocation id =
                    net.minecraft.resources.ResourceLocation.tryParse(raw);
            if (id == null || local.hasCompletedResearch(id)) {
                continue;
            }
            final com.minecolonies.api.research.IGlobalResearch research = global.getResearch(id);
            if (research == null) {
                // In the empire's completed list but not in this world's datapack tree. A
                // datapack changed under a save; skipped rather than failed.
                continue;
            }
            final net.minecraft.resources.ResourceLocation parent = research.getParent();
            if (parent != null && !parent.getPath().isEmpty() && !local.hasCompletedResearch(parent)) {
                continue;
            }
            if (research.getDepth() < bestDepth) {
                bestDepth = research.getDepth();
                best = raw;
            }
        }
        return best;
    }

    // Grants a completed research to this colony, effects included.
    //
    // THREE STEPS, NOT ONE, and the second is the one that would have been missed.
    // LocalResearchTree.finishResearch only does bookkeeping — it moves the id out of
    // `inProgress`, into `isComplete`, and fires a quest event. It does NOT apply the
    // research's effects, which live in a separate IResearchEffectManager. Granting with
    // finishResearch alone marks a research complete while it does nothing, which is the
    // worst of both: the colony cannot research it again and gets no benefit.
    //
    //   1. local.finishResearch(id)                      // mark it complete
    //   2. effects.applyEffect(e) for e in getEffects()  // make it DO something
    //   3. researchManager.markDirty()                   // save and sync to clients
    static boolean grantResearch(ColonyIntegration.ColonyRef ref, String raw) {
        IColony colony = byId(ref);
        if (colony == null) {
            return false;
        }
        final net.minecraft.resources.ResourceLocation id =
                net.minecraft.resources.ResourceLocation.tryParse(raw);
        if (id == null) {
            return false;
        }
        final com.minecolonies.api.research.IGlobalResearch research =
                com.minecolonies.api.research.IGlobalResearchTree.getInstance().getResearch(id);
        if (research == null) {
            return false;
        }
        final com.minecolonies.api.research.IResearchManager manager = colony.getResearchManager();
        if (manager.getResearchTree().hasCompletedResearch(id)) {
            return false;
        }
        manager.getResearchTree().finishResearch(id);
        for (com.minecolonies.api.research.IResearchEffect effect : research.getEffects()) {
            manager.getResearchEffects().applyEffect(effect);
        }
        manager.markDirty();
        return true;
    }


    // ---- unmet colony requests -------------------------------------------------------

    // What this colony is asking for that NOBODY INSIDE IT CAN SUPPLY, as item -> count.
    //
    // THE SOURCE IS THE TWO RESOLVER QUEUES, NOT THE BUILDINGS, and that choice is the whole
    // correctness of this method. Walking every building's open requests would list
    // everything the colony has ever asked for, most of which its own Warehouse and crafters
    // will quietly satisfy within the hour — publishing that as market demand would advertise
    // shortages that are not shortages and have caravans haul coal to a colony that is about
    // to smelt its own.
    //
    // Minecolonies already separates the two for us:
    //
    //   IRequestManager.getPlayerResolver()          -> the colony openly asking a HUMAN
    //   IRequestManager.getRetryingRequestResolver() -> requests that FAILED and are retrying
    //   IQueuedRequestResolver.getAllAssignedRequests() -> ImmutableList<IToken<?>>
    //
    // The player queue is MINECOLONIES-INTEGRATION.md's own example of a market signal — "the
    // Builder wanting 4,000 andesite *is* the market signal". The retrying queue is a shortage
    // by another name. Between them they are the colony's real shopping list and nothing else.
    //
    // getRequestForToken THROWS on an unknown token rather than returning null, so each
    // resolution is guarded individually: reading a queue and resolving a token are two
    // separate moments and a request can complete between them.
    //
    // Only IConcreteDeliverable requests contribute. A request for "something with the food
    // tag" or a tool of a minimum level has no single item to price, and inventing one would
    // put demand on an item nobody asked for.
    // `ignoreRequestersAt`: hut positions whose own requests are NOT colony demand. The
    // caravan station raises a MinimumStack request to pull its export quota out of the
    // warehouse; counting that as demand made a quota for a good the warehouse lacked read as
    // a shortage, so caravans IMPORTED the very good the colony had set out to EXPORT (B6 in
    // AUDIT-02). The station's requests are the colony's export plan, not its need.
    static java.util.Map<net.minecraft.world.item.Item, Integer> openRequests(
            ColonyIntegration.ColonyRef ref, java.util.Set<BlockPos> ignoreRequestersAt) {
        IColony colony = byId(ref);
        if (colony == null) {
            return java.util.Map.of();
        }
        final com.minecolonies.api.colony.requestsystem.manager.IRequestManager manager =
                colony.getRequestManager();
        if (manager == null) {
            return java.util.Map.of();
        }

        final java.util.Map<net.minecraft.world.item.Item, Integer> wanted = new java.util.HashMap<>();
        final java.util.Set<BlockPos> ignore = withRestaurants(colony, ignoreRequestersAt);
        collect(manager, manager.getPlayerResolver(), wanted, ignore);
        collect(manager, manager.getRetryingRequestResolver(), wanted, ignore);
        return wanted;
    }

    // RESTAURANT MENUS ARE NOT TRADE DEMAND (#81). A restaurant keeps a MinimumStack request open
    // for every dish on its menu (RestaurantMenuModule.createRequest), whether or not the colony
    // is short of food, so the station asked the network for cooked mutton and potatoes for
    // ever. Requests raised at a restaurant hut ("cook", ModBuildings.COOK_ID) are left out the
    // way the station's own are. The kitchen's ingredient requests still count: they are a
    // crafter's shortage like any other.
    private static final String RESTAURANT_SCHEMATIC = "cook";

    private static java.util.Set<BlockPos> withRestaurants(IColony colony, java.util.Set<BlockPos> ignore) {
        try {
            java.util.Set<BlockPos> out = null;
            for (com.minecolonies.api.colony.buildings.IBuilding building
                    : colony.getServerBuildingManager().getBuildings().values()) {
                if (building != null && RESTAURANT_SCHEMATIC.equals(building.getSchematicName())) {
                    if (out == null) {
                        out = new java.util.HashSet<>(ignore);
                    }
                    out.add(building.getID().immutable());
                }
            }
            return out == null ? ignore : out;
        } catch (RuntimeException e) {
            return ignore;
        }
    }

    // True when this request was raised by a building at one of the given positions. Fails
    // open (false) on anything unexpected: miscounting demand is a pricing error, a crash in
    // the caravan scan is an outage.
    private static boolean raisedAt(com.minecolonies.api.colony.requestsystem.request.IRequest<?> request,
            java.util.Set<BlockPos> positions) {
        if (positions.isEmpty()) {
            return false;
        }
        try {
            var requester = request.getRequester();
            var location = requester == null ? null : requester.getLocation();
            return location != null && positions.contains(location.getInDimensionLocation());
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static void collect(
            com.minecolonies.api.colony.requestsystem.manager.IRequestManager manager,
            com.minecolonies.api.colony.requestsystem.resolver.IQueuedRequestResolver<?> resolver,
            java.util.Map<net.minecraft.world.item.Item, Integer> into, java.util.Set<BlockPos> ignore) {
        if (resolver == null) {
            return;
        }
        for (com.minecolonies.api.colony.requestsystem.token.IToken<?> token
                : resolver.getAllAssignedRequests()) {
            final com.minecolonies.api.colony.requestsystem.request.IRequest<?> request;
            try {
                request = manager.getRequestForToken(token);
            } catch (IllegalArgumentException e) {
                // Resolved between reading the queue and reading the request. Not an error.
                continue;
            }
            if (request == null || raisedAt(request, ignore)) {
                continue;
            }
            // A request that has already been resolved or cancelled is not a shortage, even
            // while its token still sits in the queue.
            final com.minecolonies.api.colony.requestsystem.request.RequestState state = request.getState();
            if (state == com.minecolonies.api.colony.requestsystem.request.RequestState.COMPLETED
                    || state == com.minecolonies.api.colony.requestsystem.request.RequestState.CANCELLED
                    || state == com.minecolonies.api.colony.requestsystem.request.RequestState.OVERRULED
                    || state == com.minecolonies.api.colony.requestsystem.request.RequestState.RESOLVED) {
                continue;
            }
            if (!(request.getRequest()
                    instanceof com.minecolonies.api.colony.requestsystem.requestable.IConcreteDeliverable deliverable)) {
                continue;
            }
            final int count = deliverable.getCount();
            if (count <= 0) {
                continue;
            }
            // A request may name several acceptable items (any plank, any log). Credited to
            // the FIRST only, rather than to each: crediting all of them would multiply one
            // shortage into several and have the market price a want that does not exist.
            for (net.minecraft.world.item.ItemStack stack : deliverable.getRequestedItems()) {
                if (stack != null && !stack.isEmpty()) {
                    into.merge(stack.getItem(), count, Integer::sum);
                    break;
                }
            }
        }
    }

    // The same two queues as openRequests, kept as Wants with the request's own matcher, plus
    // quest deliveries. See ColonyIntegration.Want for why the matcher matters.
    static java.util.List<ColonyIntegration.Want> openWants(ColonyIntegration.ColonyRef ref,
            java.util.Set<BlockPos> ignoreRequestersAt) {
        final IColony colony = byId(ref);
        if (colony == null) {
            return java.util.List.of();
        }
        final java.util.List<ColonyIntegration.Want> wants = new java.util.ArrayList<>();
        final com.minecolonies.api.colony.requestsystem.manager.IRequestManager manager =
                colony.getRequestManager();
        if (manager != null) {
            final java.util.Set<BlockPos> ignore = withRestaurants(colony, ignoreRequestersAt);
            collectWants(manager, manager.getPlayerResolver(), wants, ignore);
            collectWants(manager, manager.getRetryingRequestResolver(), wants, ignore);
        }
        collectQuestWants(colony, wants);
        return wants;
    }

    private static void collectWants(
            com.minecolonies.api.colony.requestsystem.manager.IRequestManager manager,
            com.minecolonies.api.colony.requestsystem.resolver.IQueuedRequestResolver<?> resolver,
            java.util.List<ColonyIntegration.Want> into, java.util.Set<BlockPos> ignore) {
        if (resolver == null) {
            return;
        }
        for (com.minecolonies.api.colony.requestsystem.token.IToken<?> token
                : resolver.getAllAssignedRequests()) {
            final com.minecolonies.api.colony.requestsystem.request.IRequest<?> request;
            try {
                request = manager.getRequestForToken(token);
            } catch (IllegalArgumentException e) {
                continue;
            }
            if (request == null || raisedAt(request, ignore)) {
                continue;
            }
            final com.minecolonies.api.colony.requestsystem.request.RequestState state = request.getState();
            if (state == com.minecolonies.api.colony.requestsystem.request.RequestState.COMPLETED
                    || state == com.minecolonies.api.colony.requestsystem.request.RequestState.CANCELLED
                    || state == com.minecolonies.api.colony.requestsystem.request.RequestState.OVERRULED
                    || state == com.minecolonies.api.colony.requestsystem.request.RequestState.RESOLVED) {
                continue;
            }
            // ANY deliverable, not only the concrete ones: Food, Burnable, Tool, tag and
            // "one of these" requests all answer matches(stack), which is all a supplier needs.
            if (!(request.getRequest()
                    instanceof com.minecolonies.api.colony.requestsystem.requestable.IDeliverable deliverable)) {
                continue;
            }
            final int count = deliverable.getCount();
            if (count <= 0) {
                continue;
            }
            // A representative item for display and Warehouse lookups: the concrete item when
            // the request names one, else the first stack it shows the player, else AIR (a
            // supplier is still matched by the predicate).
            net.minecraft.world.item.Item first = net.minecraft.world.item.Items.AIR;
            if (deliverable instanceof com.minecolonies.api.colony.requestsystem.requestable.IConcreteDeliverable concrete) {
                for (net.minecraft.world.item.ItemStack stack : concrete.getRequestedItems()) {
                    if (stack != null && !stack.isEmpty()) {
                        first = stack.getItem();
                        break;
                    }
                }
            }
            if (first == net.minecraft.world.item.Items.AIR) {
                for (net.minecraft.world.item.ItemStack stack : request.getDisplayStacks()) {
                    if (stack != null && !stack.isEmpty()) {
                        first = stack.getItem();
                        break;
                    }
                }
            }
            into.add(new ColonyIntegration.Want(first, deliverable::matches, count));
        }
    }

    // A quest objective asking the player to hand an item to a citizen. Minecolonies keeps the
    // item and quantity private on DeliveryObjectiveTemplateTemplate, so they are read by
    // reflection, and a version that renames them simply contributes no quest wants rather
    // than failing the scan.
    private static java.lang.reflect.Field questItemField;
    private static java.lang.reflect.Field questQuantityField;
    private static boolean questFieldsTried;

    private static void collectQuestWants(IColony colony, java.util.List<ColonyIntegration.Want> into) {
        try {
            final com.minecolonies.api.quests.IQuestManager quests = colony.getQuestManager();
            if (quests == null) {
                return;
            }
            for (com.minecolonies.api.quests.IQuestInstance quest : quests.getInProgressQuests()) {
                final com.minecolonies.api.quests.IQuestTemplate template =
                        com.minecolonies.api.quests.IQuestManager.GLOBAL_SERVER_QUESTS.get(quest.getId());
                if (template == null) {
                    continue;
                }
                final Object objective = template.getObjective(quest.getObjectiveIndex());
                if (!(objective instanceof com.minecolonies.core.quests.objectives.DeliveryObjectiveTemplateTemplate)) {
                    continue;
                }
                if (!questFieldsTried) {
                    questFieldsTried = true;
                    final Class<?> type = com.minecolonies.core.quests.objectives.DeliveryObjectiveTemplateTemplate.class;
                    questItemField = type.getDeclaredField("item");
                    questItemField.setAccessible(true);
                    questQuantityField = type.getDeclaredField("quantity");
                    questQuantityField.setAccessible(true);
                }
                if (questItemField == null || questQuantityField == null) {
                    return;
                }
                final net.minecraft.world.item.ItemStack wanted =
                        (net.minecraft.world.item.ItemStack) questItemField.get(objective);
                final int quantity = questQuantityField.getInt(objective);
                if (wanted == null || wanted.isEmpty() || quantity <= 0) {
                    continue;
                }
                final net.minecraft.world.item.Item item = wanted.getItem();
                into.add(new ColonyIntegration.Want(item, stack -> stack.is(item), quantity));
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            com.thee.the_e.theE.LOGGER.debug("[{}] could not read colony {} quests: {}",
                    com.thee.the_e.theE.MODID, colony.getID(), e.toString());
        }
    }

    // Sum over every Warehouse in the colony. Reads the racks' contents, so it is only
    // meaningful with the colony loaded; unloaded racks read as empty, which is right for a
    // caller deciding whether Couriers could fetch something now.
    // Everything the colony's Warehouses hold, item by item (thee 1.50.0, #32), for the station's
    // automatic export. Reads each Warehouse hut and the racks it lists as its containers through
    // the item-handler capability, each position once. Empty when the colony or the chunks are not
    // loaded, which is the honest answer for the same reason warehouseCount gives zero.
    static java.util.Map<net.minecraft.world.item.Item, Integer> warehouseContents(ColonyIntegration.ColonyRef ref) {
        final IColony colony = byId(ref);
        final java.util.Map<net.minecraft.world.item.Item, Integer> tally = new java.util.HashMap<>();
        if (colony == null || colony.getServerBuildingManager() == null || colony.getWorld() == null) {
            return tally;
        }
        final Level level = colony.getWorld();
        try {
            for (com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse warehouse
                    : colony.getServerBuildingManager().getWareHouses()) {
                // The Warehouse's own handler already spans all its racks (thee 1.52.0, #35: adding the
                // racks again counted every item two or three times, which inflated automatic export
                // amounts since 1.50.0). Racks one by one only when that handler is missing.
                final net.neoforged.neoforge.items.IItemHandler own = warehouse.getItemHandlerCap();
                if (own != null) {
                    countInto(tally, own);
                    continue;
                }
                final java.util.Set<BlockPos> seen = new java.util.HashSet<>();
                seen.add(warehouse.getPosition());
                for (BlockPos pos : warehouse.getContainers()) {
                    if (!seen.add(pos.immutable()) || !level.isLoaded(pos)) {
                        continue;
                    }
                    countInto(tally, level.getCapability(
                            net.neoforged.neoforge.capabilities.Capabilities.ItemHandler.BLOCK, pos, null));
                }
            }
        } catch (RuntimeException e) {
            return java.util.Map.of();
        }
        return tally;
    }

    private static void countInto(java.util.Map<net.minecraft.world.item.Item, Integer> tally,
            @Nullable net.neoforged.neoforge.items.IItemHandler handler) {
        if (handler == null) {
            return;
        }
        for (int slot = 0; slot < handler.getSlots(); slot++) {
            final net.minecraft.world.item.ItemStack stack = handler.getStackInSlot(slot);
            if (!stack.isEmpty()) {
                tally.merge(stack.getItem(), stack.getCount(), Integer::sum);
            }
        }
    }

    // Re-send a hut's window data to anyone looking at it (thee 1.51.1, #33): the next colony tick
    // ships the building view, modules included, when the building is dirty.
    static void markBuildingDirty(ColonyIntegration.ColonyRef ref, BlockPos pos) {
        final IColony colony = byId(ref);
        if (colony == null || colony.getServerBuildingManager() == null) {
            return;
        }
        try {
            final com.minecolonies.api.colony.buildings.IBuilding building =
                    colony.getServerBuildingManager().getBuilding(pos);
            if (building != null) {
                building.markDirty();
            }
        } catch (RuntimeException ignored) {
            // A building being removed this tick; nothing to refresh.
        }
    }

    static int warehouseCount(ColonyIntegration.ColonyRef ref, net.minecraft.world.item.Item item) {
        final IColony colony = byId(ref);
        if (colony == null || colony.getServerBuildingManager() == null) {
            return 0;
        }
        int total = 0;
        try {
            for (com.minecolonies.api.colony.buildings.workerbuildings.IWareHouse warehouse
                    : colony.getServerBuildingManager().getWareHouses()) {
                total += com.minecolonies.api.util.InventoryUtils.getCountFromBuilding(warehouse,
                        (java.util.function.Predicate<net.minecraft.world.item.ItemStack>) stack -> stack.is(item));
            }
        } catch (RuntimeException e) {
            return 0;
        }
        return total;
    }

    // ---- claimed territory -----------------------------------------------------------

    // Every claimed chunk in a dimension, as chunk -> owning colony id.
    //
    // THE WHOLE POINT: this is Minecolonies' own server-side claim map, so it is exact
    // geometry rather than an approximation from a centre and a radius — and it needs NO
    // CHUNKS LOADED. A colony's claim grows as buildings are added, so a square guessed from
    // the town hall would be wrong for every colony that has ever expanded.
    //
    //   IColonyManager.getClaimData(ResourceKey<Level>) -> Map<ChunkPos, IChunkClaimData>
    //   IChunkClaimData.getOwningColony()               -> int
    //
    // `getOwningColony` is the one that matters. A chunk can also carry STATIC claims from
    // several colonies (getStaticClaimColonies) where claims overlap, but exactly one colony
    // owns it for territory purposes, and drawing anything else would paint two empires over
    // the same ground.
    //
    // Chunks owned by colony id 0 are unclaimed — Minecolonies uses 0 as "nobody".
    static java.util.Map<net.minecraft.world.level.ChunkPos, Integer> claimedChunks(
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension) {
        final java.util.Map<net.minecraft.world.level.ChunkPos,
                com.minecolonies.api.colony.claim.IChunkClaimData> claims =
                IMinecoloniesAPI.getInstance().getColonyManager().getClaimData(dimension);
        if (claims == null || claims.isEmpty()) {
            return java.util.Map.of();
        }
        final java.util.Map<net.minecraft.world.level.ChunkPos, Integer> owned =
                new java.util.HashMap<>(claims.size());
        for (java.util.Map.Entry<net.minecraft.world.level.ChunkPos,
                com.minecolonies.api.colony.claim.IChunkClaimData> entry : claims.entrySet()) {
            final int owner = entry.getValue().getOwningColony();
            if (owner != 0) {
                owned.put(entry.getKey(), owner);
            }
        }
        return owned;
    }



    // ---- writing chunk claims: a settlement's tier IS the colony's border ------------

    // Where Minecolonies thinks this colony is. The town hall, in practice.
    //
    // THE CLAIM IS CENTRED HERE AND NOT ON THE SETTLEMENT CENTRE, deliberately. Minecolonies
    // already claimed `initialColonySize` chunks around this point when the colony was
    // founded, and every building claim grows outward from its own buildings. Centring our
    // ring somewhere else would produce a lopsided border with a bite out of one side, which
    // is harder to read than a slightly off-centre square.
    @Nullable
    static net.minecraft.core.BlockPos center(ColonyIntegration.ColonyRef ref) {
        final IColony colony = byId(ref);
        return colony == null ? null : colony.getCenter();
    }

    // Which colony owns this one chunk, or 0 for nobody.
    //
    // Needs NOTHING LOADED. Claim data hangs off the colony, keyed by chunk, and the manager
    // indexes it per dimension — the same property MapIntegration relies on to draw territory
    // for colonies nobody is standing in.
    static int owningColony(
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension,
            net.minecraft.world.level.ChunkPos pos) {
        final com.minecolonies.api.colony.claim.IChunkClaimData data =
                IMinecoloniesAPI.getInstance().getColonyManager().getClaimData(dimension, pos);
        return data == null ? 0 : data.getOwningColony();
    }

    // Does this colony hold a BUILDING claim in this chunk?
    //
    // THE GUARD THAT MAKES SHRINKING SAFE, and the reason it exists is worth stating because
    // it is not obvious from the method names. `ChunkClaimData.removeColony(id, chunk)` does
    // this:
    //
    //     colonies.remove(id);
    //     claimingBuildings.remove(id);        // <-- every building claim in this chunk, gone
    //
    // So releasing a chunk that holds one of the colony's own buildings would strip that
    // building's claim as collateral. A settlement demoted by decay must not be able to
    // un-claim the ground its own buildings stand on. Checked per chunk rather than assumed
    // from the radius, because a Minecolonies building claims chunks around ITSELF and can
    // easily reach past the tier ring.
    static boolean hasBuildingClaim(ColonyIntegration.ColonyRef ref,
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension,
            net.minecraft.world.level.ChunkPos pos) {
        final com.minecolonies.api.colony.claim.IChunkClaimData data =
                IMinecoloniesAPI.getInstance().getColonyManager().getClaimData(dimension, pos);
        if (data == null) {
            return false;
        }
        final java.util.Set<net.minecraft.core.BlockPos> claims =
                data.getAllClaimingBuildings().get(ref.id());
        return claims != null && !claims.isEmpty();
    }

    // Claim or release ONE ALREADY-LOADED CHUNK for this colony.
    //
    // THE WRITABLE DOOR, found by disassembling Minecolonies' own `/mc colony claim` command:
    //
    //     ChunkDataHelper.tryClaim(ServerLevel, BlockPos, boolean add, Colony, boolean own)
    //
    // read off the implementation — when `add`, it creates the claim entry if absent
    // (`Colony.claimNewChunk`), calls `addColony(id)`, and when `own` is also set calls
    // `setOwningColony(id)` and registers the chunk as loaded; when not `add`, it calls
    // `removeColony(id)`, which correctly hands ownership on to a remaining claimant or back
    // to 0. All public, no reflection, no access transformer.
    //
    // WHY NOT `staticClaimInRange`, which takes a radius and would be one call instead of a
    // loop: it claims the whole square with `own = true` unconditionally, so it would TAKE
    // OWNERSHIP OF A NEIGHBOUR'S CHUNKS. With `minColonyDistance = 8` and a township ring of
    // 16, one upgrade would quietly annex the colony next door. Looping ourselves is what lets
    // the caller check each chunk's existing owner first and leave other people's land alone.
    //
    // ONLY FOR A CHUNK THAT IS ALREADY LOADED. `tryClaim` resolves the chunk with
    // `level.getChunk(pos)`, which GENERATES terrain if it is not there. A township ring is
    // 33x33 = 1089 chunks; forcing that in one tick would stall the server for seconds and
    // generate terrain nobody has visited. Callers therefore only ever pass chunks the game
    // has already loaded, where this is a cache hit. See ClaimService for how the border
    // fills in.
    //
    // Takes `Colony` and not `IColony`: `ChunkDataHelper` is a core class and wants the
    // concrete server-side colony. A ColonyView (the client's copy) is not one, which is
    // correct — claims are server state.
    static boolean claimChunk(ColonyIntegration.ColonyRef ref,
            net.minecraft.server.level.ServerLevel level,
            net.minecraft.world.level.ChunkPos pos, boolean add) {
        final IColony colony = byId(ref);
        if (!(colony instanceof com.minecolonies.core.colony.Colony server)) {
            return false;
        }
        return com.minecolonies.core.util.ChunkDataHelper.tryClaim(level,
                new net.minecraft.core.BlockPos(pos.getMinBlockX(), 0, pos.getMinBlockZ()),
                add, server, add);
    }


    // ---- the Empire rank: build rights in a vassal's colony --------------------------

    // The name of the rank `thee` creates and owns inside a vassal's colony.
    //
    // A RANK OF OUR OWN RATHER THAN MINECOLONIES' "OFFICER", and this is the decision the whole
    // feature turns on. Three things fall out of it:
    //
    //   1. THE RANK IS ITS OWN RECORD. Anyone in it was put there by us, by construction, so
    //      revoking is exact — no second SavedData tracking which grants were ours, and no risk
    //      of stripping a rank the colony's owner handed out by hand.
    //   2. THE PERMISSIONS ARE OURS TO CHOOSE. Officer is whatever Minecolonies decides it is,
    //      today and after every update. This rank gets exactly the actions NATIONS.md's Seat
    //      power allows and no others.
    //   3. THE VASSAL CAN SEE IT AND UNDO IT. It appears in their own Town Hall permissions GUI,
    //      named "Empire", and they can empty or delete it. Ultimate control stays with the
    //      colony's owner, which is the thing that makes the whole arrangement acceptable
    //      rather than an intrusion.
    static final String EMPIRE_RANK = "Empire";

    // WHAT A SEAT MAY DO IN A VASSAL'S COLONY. NATIONS.md's Seat power, verbatim: *"economic +
    // build rights... it never commands it, never levies its guards."*
    private static final com.minecolonies.api.colony.permissions.Action[] SEAT_ACTIONS = {
            // Build rights: place huts and blocks, read what is there, haul materials.
            com.minecolonies.api.colony.permissions.Action.PLACE_HUTS,
            com.minecolonies.api.colony.permissions.Action.PLACE_BLOCKS,
            com.minecolonies.api.colony.permissions.Action.BREAK_BLOCKS,
            com.minecolonies.api.colony.permissions.Action.ACCESS_HUTS,
            com.minecolonies.api.colony.permissions.Action.MANAGE_HUTS,
            com.minecolonies.api.colony.permissions.Action.OPEN_CONTAINER,
            com.minecolonies.api.colony.permissions.Action.RIGHTCLICK_BLOCK,
            com.minecolonies.api.colony.permissions.Action.USE_SCAN_TOOL,
            com.minecolonies.api.colony.permissions.Action.TOSS_ITEM,
            com.minecolonies.api.colony.permissions.Action.PICKUP_ITEM,
            com.minecolonies.api.colony.permissions.Action.FILL_BUCKET,
            // So a seat hears what is happening to a holding it is responsible for.
            com.minecolonies.api.colony.permissions.Action.RECEIVE_MESSAGES,
            // So a seat can actually get there to build. The alternative is a long walk every
            // time, which would make the right theoretical.
            com.minecolonies.api.colony.permissions.Action.TELEPORT_TO_COLONY,
    };

    // DELIBERATELY WITHHELD, each for a reason written in NATIONS.md or obvious on its face:
    //
    //   RALLY_GUARDS     *"never levies its guards"* - the one power the design explicitly bars.
    //   BREAK_HUTS       placing a building is funding; removing one is undoing a player's work.
    //   EDIT_PERMISSIONS a seat must not be able to escalate itself or lock the owner out.
    //   ATTACK_CITIZEN, HURT_CITIZEN, HURT_VISITOR, THROW_POTION, EXPLODE, SHOOT_ARROW
    //                    an overlord with a grievance is still not allowed to hurt a vassal's
    //                    people. Secession is the remedy for a bad empire, not violence.

    // Puts a player in the Empire rank of this colony, creating the rank if it is absent.
    static boolean grantSeatRights(ColonyIntegration.ColonyRef ref, java.util.UUID player,
            String name) {
        final IColony colony = byId(ref);
        if (colony == null || colony.getPermissions() == null) {
            return false;
        }
        final com.minecolonies.api.colony.permissions.IPermissions permissions =
                colony.getPermissions();
        // NEVER THE OWNER. A colony owner who happens to be their own overlord (one player
        // running two nations) must not be demoted out of ownership into our rank.
        if (player.equals(permissions.getOwner())) {
            return false;
        }
        final com.minecolonies.api.colony.permissions.Rank rank = empireRank(permissions);
        if (rank == null) {
            return false;
        }
        final com.minecolonies.api.colony.permissions.Rank current = permissions.getRank(player);
        if (current != null && current.getId() == rank.getId()) {
            return false;
        }
        // NEVER OVERWRITE A RANK THE COLONY'S OWNER CHOSE.
        //
        // `Permissions.addPlayer` is `players.remove(id)` followed by `players.put(id, ...)` —
        // read off the bytecode, not assumed. It REPLACES unconditionally. So without this
        // guard, a player who happened to be both an overlord's owner and somebody the vassal
        // had deliberately made an Officer would be silently moved DOWN into Empire.
        //
        // The revoke path was always careful to touch only our own rank. This is the same
        // promise in the other direction, and it was missing: we grant only to a player the
        // owner has not placed anywhere — nobody at all, or explicitly neutral.
        if (current != null
                && current.getId() != com.minecolonies.api.colony.permissions.IPermissions.NEUTRAL_RANK_ID) {
            return false;
        }
        final boolean added = permissions.addPlayer(player, name, rank);
        if (added) {
            colony.markDirty();
        }
        return added;
    }

    // Takes a player out of the Empire rank. Does nothing if they are in some other rank, which
    // is what keeps a hand-granted Officer safe from our reconcile pass.
    static boolean revokeSeatRights(ColonyIntegration.ColonyRef ref, java.util.UUID player) {
        final IColony colony = byId(ref);
        if (colony == null || colony.getPermissions() == null) {
            return false;
        }
        final com.minecolonies.api.colony.permissions.IPermissions permissions =
                colony.getPermissions();
        final com.minecolonies.api.colony.permissions.Rank rank = existingEmpireRank(permissions);
        if (rank == null) {
            return false;
        }
        final com.minecolonies.api.colony.permissions.Rank current = permissions.getRank(player);
        if (current == null || current.getId() != rank.getId()) {
            return false;
        }
        final boolean removed = permissions.removePlayer(player);
        if (removed) {
            colony.markDirty();
        }
        return removed;
    }

    // Who is currently in the Empire rank. The authoritative list of what we have granted.
    static java.util.Set<java.util.UUID> seatRightsHolders(ColonyIntegration.ColonyRef ref) {
        final IColony colony = byId(ref);
        if (colony == null || colony.getPermissions() == null) {
            return java.util.Set.of();
        }
        final com.minecolonies.api.colony.permissions.IPermissions permissions =
                colony.getPermissions();
        final com.minecolonies.api.colony.permissions.Rank rank = existingEmpireRank(permissions);
        if (rank == null) {
            return java.util.Set.of();
        }
        final java.util.Set<java.util.UUID> out = new java.util.HashSet<>();
        for (com.minecolonies.api.colony.permissions.ColonyPlayer member
                : permissions.getPlayersByRank(rank)) {
            out.add(member.getID());
        }
        return out;
    }

    @Nullable
    private static com.minecolonies.api.colony.permissions.Rank existingEmpireRank(
            com.minecolonies.api.colony.permissions.IPermissions permissions) {
        for (com.minecolonies.api.colony.permissions.Rank rank : permissions.getRanks().values()) {
            if (EMPIRE_RANK.equals(rank.getName())) {
                return rank;
            }
        }
        return null;
    }

    // The Empire rank, created and permissioned on first use.
    //
    // PERMISSIONS ARE SET ONLY WHEN THE RANK IS CREATED, never re-applied. A colony owner who
    // narrows what the Empire rank may do — removing PLACE_BLOCKS, say — has made a decision
    // about their own colony, and a reconcile pass that quietly put it back would be `thee`
    // overruling the player it is supposed to be serving.
    @Nullable
    private static com.minecolonies.api.colony.permissions.Rank empireRank(
            com.minecolonies.api.colony.permissions.IPermissions permissions) {
        final com.minecolonies.api.colony.permissions.Rank existing =
                existingEmpireRank(permissions);
        if (existing != null) {
            return existing;
        }
        permissions.addRank(EMPIRE_RANK);
        final com.minecolonies.api.colony.permissions.Rank created =
                existingEmpireRank(permissions);
        if (created == null) {
            return null;
        }
        for (com.minecolonies.api.colony.permissions.Action action : SEAT_ACTIONS) {
            permissions.setPermission(created, action, true);
        }
        return created;
    }

    // ---- colony connections: the roads vassalage rides on ----------------------------

    // Are these two colonies joined by a Minecolonies colony CONNECTION?
    //
    // WHAT A CONNECTION IS, because it is the whole point of using it. A player places a
    // colony sign (ItemColonySign) at a gatehouse; `attemptEstablishConnection` makes a
    // PendingConnectionNode of type CONNECT_COLONY and runs a real PATHFINDING JOB between
    // the two colonies' nodes (`createSignPath`). The connection exists only if a walkable
    // route is actually found, and Minecolonies tears it down again if the road is destroyed —
    // its own message keys are `colonyconnection.broken`, `item.sign.disrupted`,
    // `item.sign.missinglink` and `item.sign.toofar`.
    //
    // So this is not a flag two players agree on. It is a road that has to exist in the
    // world, be walkable, and stay walkable. That is exactly what NATION-MODEL-SURVEY.md
    // proposed for water and land links — "rather than detect geography, let player-built
    // infrastructure declare the link… which is also better game design, because it makes the
    // connection something you BUILD" — and Minecolonies already built it.
    //
    // Indirect counts. A chain of connected colonies is one road network, and an empire
    // reaching a far member through an intermediate ally is the shape an empire should have.
    //
    // Reads two in-memory maps on the colony's own manager, so it needs nothing loaded.
    // Minecolonies' own permission check, unmodified: IPermissions.hasPermission(player,
    // Action.MANAGE_HUTS). The same action that gates renaming a building or changing its
    // settings, which is what a quota is.
    //
    // Deliberately NOT a rank comparison. Permissions are per-colony and configurable by the
    // owner, so reading the action is the only answer that respects what they set.
    static boolean canManageHuts(ColonyIntegration.ColonyRef ref,
            net.minecraft.world.entity.player.Player player) {
        final IColony colony = byId(ref);
        if (colony == null || colony.getPermissions() == null) {
            return false;
        }
        return colony.getPermissions().hasPermission(player,
                com.minecolonies.api.colony.permissions.Action.MANAGE_HUTS);
    }

    // Is this player one of the colony's own people: its owner, an officer, a friend, or anyone
    // else its owner has given a rank? Everybody a colony has never heard of is Neutral, and so is
    // not; nor is anyone it has marked Hostile.
    //
    // A RANK COMPARISON, unlike canManageHuts, and on purpose. That one asks what a player may DO,
    // which the owner configures. This asks whose side a player is on, for the counter's mint
    // (#115): new money is for goods coming in from outside, and an owner could otherwise open it
    // to a friend by leaving one permission unticked.
    static boolean isMember(ColonyIntegration.ColonyRef ref, java.util.UUID player) {
        final IColony colony = byId(ref);
        if (colony == null || colony.getPermissions() == null) {
            return true;
        }
        final com.minecolonies.api.colony.permissions.IPermissions permissions = colony.getPermissions();
        if (player.equals(permissions.getOwner())) {
            return true;
        }
        if (!permissions.getPlayers().containsKey(player)) {
            return false;
        }
        final com.minecolonies.api.colony.permissions.Rank rank = permissions.getRank(player);
        return rank != null && !rank.isHostile() && !rank.equals(permissions.getRankNeutral());
    }

    static boolean areConnected(ColonyIntegration.ColonyRef a, ColonyIntegration.ColonyRef b) {
        final IColony colony = byId(a);
        if (colony == null || a.id() == b.id()) {
            return a.id() == b.id();
        }
        final com.minecolonies.api.colony.connections.IColonyConnectionManager connections =
                colony.getConnectionManager();
        if (connections == null) {
            return false;
        }
        return connections.getDirectlyConnectedColonies().containsKey(b.id())
                || connections.getIndirectlyConnectedColonies().containsKey(b.id());
    }

    // Every signposted road, as the chain of sign positions that makes it.
    //
    // `areConnected` above answers *whether* two colonies have a road. This answers *where
    // it runs*, so the map can draw it. Same feature, and the same reason it matters: a
    // connection here is a thing somebody walked out and built, and the one place a server
    // organised around its map should show that is the map.
    //
    // READ OUT OF THE MANAGER'S OWN NBT, which is the only public door to the sign chain.
    // `IColonyConnectionManager` exposes `getDirectlyConnectedColonies()` (which gives the
    // far GATEHOUSE, not the route) and `getNode(BlockPos)` (which needs a sign position you
    // do not have yet). The node map and the gatehouse list are both private with no getter.
    // But the manager is an INBTSerializable and its serialized form carries everything:
    //
    //   "connections"  ListTag of { pos, prevpos, nextpos, targetcolony }
    //   "gatehouses"   ListTag of { pos }
    //
    // Keys read off ColonyConnectionManager.serializeNBT and ColonyConnectionNode.write in
    // the SHIPPED 1.1.1420 jar. This is a public method on a public interface - it is not
    // reflection, and XaeroBridge's refusal to reflect into private machinery still stands.
    // It does mean the keys are an internal detail that a Minecolonies update may rename,
    // so every read here is defensive and a road that will not parse is simply not drawn.
    //
    // Serialising a manager costs one small tag per sign and happens on the map redraw
    // interval (a minute), not per tick.
    static java.util.List<ColonyIntegration.Road> roads(MinecraftServer server) {
        final java.util.List<ColonyIntegration.Road> out = new java.util.ArrayList<>();
        // Both colonies at the ends of a road serialise their own half. Two halves that
        // happen to be the same chain would otherwise draw twice, at double opacity.
        final java.util.Set<java.lang.String> seen = new java.util.HashSet<>();
        for (ColonyIntegration.ColonyRef ref : allColonies()) {
            final IColony colony = byId(ref);
            if (colony == null) {
                continue;
            }
            final com.minecolonies.api.colony.connections.IColonyConnectionManager connections =
                    colony.getConnectionManager();
            if (connections == null) {
                continue;
            }
            final net.minecraft.nbt.CompoundTag tag;
            try {
                tag = connections.serializeNBT(server.registryAccess());
            } catch (RuntimeException failed) {
                continue;
            }
            if (tag == null) {
                continue;
            }
            chainsIn(tag, ref, colony.getName(), seen, out);
        }
        return out;
    }

    // Turns one manager's node list into whole chains, gatehouse to gatehouse.
    //
    // Each node knows its neighbours, so a chain is found by starting at a node whose
    // PREVIOUS neighbour is not itself a node - that is the end of the line, and its prevpos
    // is the gatehouse - then following nextpos until it runs out. The terminal nextpos is
    // the far gatehouse, so both real endpoints land in the drawn path.
    //
    // The walk is bounded by the node count. Minecolonies builds these chains itself and
    // should never produce a loop, but an unbounded follow-the-pointer walk over data owned
    // by another mod is a server hang waiting for a bug in that mod.
    private static void chainsIn(net.minecraft.nbt.CompoundTag tag,
            ColonyIntegration.ColonyRef ref, String colonyName,
            java.util.Set<java.lang.String> seen, java.util.List<ColonyIntegration.Road> out) {
        final net.minecraft.nbt.ListTag list = tag.getList("connections",
                net.minecraft.nbt.Tag.TAG_COMPOUND);
        if (list.isEmpty()) {
            return;
        }
        final java.util.Map<BlockPos, BlockPos> next = new java.util.HashMap<>();
        final java.util.Map<BlockPos, BlockPos> previous = new java.util.HashMap<>();
        final java.util.Map<BlockPos, Integer> target = new java.util.HashMap<>();
        for (int i = 0; i < list.size(); i++) {
            final net.minecraft.nbt.CompoundTag node = list.getCompound(i);
            final BlockPos pos = com.minecolonies.api.util.BlockPosUtil.readOrNull(node, "pos");
            if (pos == null) {
                continue;
            }
            next.put(pos, com.minecolonies.api.util.BlockPosUtil.readOrNull(node, "nextpos"));
            previous.put(pos, com.minecolonies.api.util.BlockPosUtil.readOrNull(node, "prevpos"));
            target.put(pos, node.getInt("targetcolony"));
        }

        for (BlockPos head : next.keySet()) {
            final BlockPos before = previous.get(head);
            if (before != null && next.containsKey(before)) {
                continue;
            }
            final java.util.List<BlockPos> path = new java.util.ArrayList<>();
            if (before != null) {
                path.add(before);
            }
            BlockPos at = head;
            for (int step = 0; at != null && step <= next.size(); step++) {
                path.add(at);
                final BlockPos after = next.get(at);
                if (after == null) {
                    break;
                }
                if (!next.containsKey(after)) {
                    path.add(after);
                    break;
                }
                at = after;
            }
            if (path.size() < 2) {
                continue;
            }
            final BlockPos first = path.get(0);
            final BlockPos last = path.get(path.size() - 1);
            final long a = Math.min(first.asLong(), last.asLong());
            final long z = Math.max(first.asLong(), last.asLong());
            if (!seen.add(ref.dimension().location() + ":" + a + ":" + z)) {
                continue;
            }
            final Integer to = target.get(head);
            final String far = to == null || to == 0 ? null
                    : nameOf(new ColonyIntegration.ColonyRef(to, ref.dimension()));
            out.add(new ColonyIntegration.Road(ref.dimension(),
                    far == null ? colonyName + " road" : colonyName + " \u2014 " + far,
                    java.util.List.copyOf(path), ref.id(), to == null ? 0 : to));
        }
    }

    // Sets Minecolonies' own diplomacy to ALLIES between these two colonies.
    //
    // THIS IS THE WRITABLE DOOR I PREVIOUSLY RECORDED AS NOT EXISTING, and the correction is
    // worth stating where somebody will find it. MINECOLONIES-INTEGRATION.md says flatly that
    // "there is no writable API, the status map is private… thee cannot write this status at
    // all without reflection". The map IS private and there is no setter shaped like one —
    // but diplomacy is event-driven, and the event trigger is public:
    //
    //   IColonyConnectionManager.triggerConnectionEvent(ConnectionEvent)
    //   ConnectionEvent(int colonyId, String name, ConnectionEventType type)
    //   ConnectionEventType.{ALLY_REQUEST, ALLY_CONFIRMED, FEUD_STARTED, NEUTRAL_SET, DISCONNECTED}
    //
    // Read off ColonyConnectionManager.triggerConnectionEvent: it records the event so the
    // other side can see it, switches on the type to pick ALLIES / HOSTILE / NEUTRAL, replaces
    // the ColonyConnection entry with one carrying the new status, and then reaches into the
    // OTHER colony's manager and does the same there. One call, symmetric, public.
    //
    // ONLY WORKS FOR COLONIES THAT ARE ALREADY CONNECTED — the method looks the target up in
    // directlyConnectedColonies / indirectlyConnectedColoniesCache and does nothing if it is
    // in neither. Which is why `areConnected` is the gate and this is the consequence.
    //
    // What it buys: ally teleport, and both colonies showing each other as allies in the Town
    // Hall's own Allies panel. Nothing in Minecolonies' entity or raid code reads diplomacy
    // status — that part of the earlier finding stands — so this is about the two colonies
    // agreeing in Minecolonies' own terms rather than about guard behaviour.
    static void confirmAlliance(ColonyIntegration.ColonyRef a, ColonyIntegration.ColonyRef b) {
        final IColony from = byId(a);
        final IColony to = byId(b);
        if (from == null || to == null || a.id() == b.id()) {
            return;
        }
        if (from.getConnectionManager() == null) {
            return;
        }
        from.getConnectionManager().triggerConnectionEvent(
                new com.minecolonies.api.colony.connections.ConnectionEvent(
                        to.getID(), to.getName(),
                        com.minecolonies.api.colony.connections.ConnectionEventType.ALLY_CONFIRMED));
    }

    // Every Stable this colony has, as the box its blueprint covers (#7).
    //
    //   IColony.getServerBuildingManager().getBuildings()  -> Map<BlockPos, IBuilding>
    //   ISchematicProvider.getSchematicName()               -> "stable" for BuildingStable
    //   ISchematicProvider.getCorners()                     -> Tuple<BlockPos, BlockPos>
    //
    // Matched on the schematic name, which is API, rather than on BuildingStable, which is
    // core. Only built Stables (level 1+) count: a placed hut with no building has no stalls.
    static java.util.List<net.minecraft.world.phys.AABB> stableAreas(ColonyIntegration.ColonyRef ref) {
        final IColony colony = byId(ref);
        if (colony == null) {
            return java.util.List.of();
        }
        final java.util.List<net.minecraft.world.phys.AABB> out = new java.util.ArrayList<>();
        for (com.minecolonies.api.colony.buildings.IBuilding building
                : colony.getServerBuildingManager().getBuildings().values()) {
            if (!"stable".equals(building.getSchematicName()) || building.getBuildingLevel() <= 0) {
                continue;
            }
            final net.minecraft.util.Tuple<BlockPos, BlockPos> corners = building.getCorners();
            if (corners == null || corners.getA() == null || corners.getB() == null) {
                continue;
            }
            out.add(net.minecraft.world.phys.AABB.encapsulatingFullBlocks(corners.getA(), corners.getB()));
        }
        return out;
    }

    @Nullable
    private static IColony byId(ColonyIntegration.ColonyRef ref) {
        return IMinecoloniesAPI.getInstance().getColonyManager()
                .getColonyByDimension(ref.id(), ref.dimension());
    }
}
