package com.thee.the_e.colony.station;

import com.minecolonies.api.colony.buildings.registry.BuildingEntry;
import com.minecolonies.api.items.ItemBlockHut;
import com.minecolonies.apiimp.CommonMinecoloniesAPIImpl;
import com.minecolonies.core.tileentities.TileEntityColonyBuilding;

import com.thee.the_e.theE;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

// Registration for the caravan station: the hut block, its item, its block entity type and
// its Minecolonies BuildingEntry.
//
// TOUCHES MINECOLONIES TYPES — EVERY FIELD DECLARATION HERE DOES. This class must therefore
// never be loaded with Minecolonies absent, which is why nothing references it except
// ColonyIntegration.registerStationBuilding(), behind isAvailable(). That is the same
// arrangement as ColonyBridge and the deleted Villager Overhaul bridge, for one reason: a
// Minecolonies class on a static field signature fails at link time, long before any runtime
// check could run.
//
// The consequence, stated plainly: with Minecolonies absent, thee:blockhutcaravanstation does
// not exist at all, and a world that had stations would load with those blocks missing. That
// is correct rather than unfortunate — a caravan station with no colony behind it has nothing
// to be a frontage onto — and the nations pack requires Minecolonies anyway.
public final class StationBuildings {

    // blockhutcaravanstation is fixed by the shipped blueprint, which names it in its palette
    // and anchors on it. See BlockHutCaravanStation.
    public static final String BLOCK_ID = "blockhutcaravanstation";

    // The BuildingEntry's registry path, NOT the block's. AbstractBlockHut.getBlueprintName()
    // returns getBuildingEntry().getRegistryName().getPath(), so this string is also the
    // blueprint's base name:
    // blueprints/thee/gonk/infrastructure/caravanstation1.blueprint.
    //
    // It is ALSO the block entity type id and the `type` string written into that blueprint's
    // anchor tile entity, so renaming it means re-patching the blueprint. See
    // BlockHutCaravanStation.isVisible for what the anchor's tile entity data is for.
    public static final String BUILDING_ID = "caravanstation";

    // Our own DeferredRegister against MINECOLONIES' registry, under OUR namespace.
    //
    // ModBuildingsInitializer.DEFERRED_REGISTER is public, but it was created as
    // DeferredRegister.create(CommonMinecoloniesAPIImpl.BUILDINGS, "minecolonies") — so
    // registering through it would produce minecolonies:caravanstation, squatting in another
    // mod's namespace and making the id a lie about who owns the building. The registry KEY
    // is what we actually need from Minecolonies, and it is a public static final field on
    // CommonMinecoloniesAPIImpl.
    //
    // Ordering is safe: Minecolonies creates this registry in its NewRegistryEvent handler,
    // and NeoForge fires NewRegistryEvent to every mod before any RegisterEvent fires. So the
    // registry exists by the time our DeferredRegister is asked to fill it, whatever order
    // the two mods load in.
    private static final DeferredRegister<BuildingEntry> BUILDINGS =
            DeferredRegister.create(CommonMinecoloniesAPIImpl.BUILDINGS, theE.MODID);

    // The Station Hand job (thee 1.52.0, #35), registered into Minecolonies' job registry the same
    // way the station goes into its building registry.
    private static final DeferredRegister<com.minecolonies.api.colony.jobs.registry.JobEntry> JOBS =
            DeferredRegister.create(CommonMinecoloniesAPIImpl.JOBS, theE.MODID);

    public static final net.neoforged.neoforge.registries.DeferredHolder<
            com.minecolonies.api.colony.jobs.registry.JobEntry, com.minecolonies.api.colony.jobs.registry.JobEntry>
            STATION_HAND = JOBS.register("station_hand", () -> new com.minecolonies.api.colony.jobs.registry.JobEntry.Builder()
                    .setJobProducer(StationHandJob::new)
                    // Client half wrapped in a supplier, as the building view is.
                    .setJobViewProducer(() -> com.minecolonies.core.colony.jobs.views.DefaultJobView::new)
                    .setRegistryName(ResourceLocation.fromNamespaceAndPath(theE.MODID, "station_hand"))
                    .createJobEntry());

    // How many Station Hands one station hut employs. The station has a single building level, so
    // this is per hut rather than per level; a second hut doubles it.
    static final int HANDS_PER_STATION = 2;

    public static final DeferredBlock<BlockHutCaravanStation> BLOCK =
            theE.BLOCKS.register(BLOCK_ID, BlockHutCaravanStation::new);

    // ItemBlockHut, not a plain BlockItem. It is what AbstractBlockHut.registerBlockItem
    // creates for Minecolonies' own huts, and it carries the hut placement behaviour: the
    // build-tool preview on placement, and the colony permission and distance checks. A plain
    // BlockItem would place a bare anchor block with no structure and no colony.
    public static final DeferredItem<ItemBlockHut> ITEM =
            theE.ITEMS.register(BLOCK_ID, () -> new ItemBlockHut(BLOCK.get(), new Item.Properties()));

    // A block entity type of our own over Minecolonies' TileEntityColonyBuilding class.
    // BlockHutCaravanStation.newBlockEntity carries the full reasoning; the short version is
    // that Minecolonies' colonybuilding type validates against a hard-coded array of its own
    // 54 huts, and a BE whose type rejects its block never ticks.
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<TileEntityColonyBuilding>>
            STATION_TILE_ENTITY = theE.BLOCK_ENTITY_TYPES.register(BUILDING_ID,
                    // Qualified rather than a bare STATION_TILE_ENTITY: javac reads a simple
                    // name inside a field's own initializer as an illegal self-reference even
                    // when it only runs later, from inside the lambda. Same note as
                    // MechanicalBrokers.
                    () -> BlockEntityType.Builder.of(
                            (pos, state) -> new TileEntityColonyBuilding(
                                    StationBuildings.STATION_TILE_ENTITY.get(), pos, state),
                            BLOCK.get()).build(null));

    // ONE MODULE, AND STILL NO WORKER. The building has no job, no levels and no storage
    // module — the goods are not in the building, which CaravanStationBuilding explains at
    // length. What it does have is a screen, because op-only commands are not a feature a
    // player can use: StationModule gathers the ledger's figures, StationModuleView is the
    // client's copy, and StationModuleWindow is the tab.
    //
    // The module persists nothing. It is a view onto the station ledger, so there is no second
    // store to keep in step; see StationModule.
    public static final DeferredHolder<BuildingEntry, BuildingEntry> CARAVAN_STATION =
            BUILDINGS.register(BUILDING_ID, () -> new BuildingEntry.Builder()
                    .setBuildingBlock(BLOCK.get())
                    .setBuildingProducer(CaravanStationBuilding::new)
                    // A Supplier of the producer, not the producer: the view is a client
                    // object and a dedicated server must never load the class. Wrapping the
                    // lambda in a supplier is what keeps the reference lazy, which is why
                    // Minecolonies' setter takes a Supplier in the first place.
                    .setBuildingViewProducer(() -> CaravanStationBuildingView::new)
                    // The view half is wrapped in a Supplier for the same reason the building
                    // view is: StationModuleView pulls in BlockUI and our window class, and a
                    // dedicated server must never load either.
                    // The trade tabs (thee 1.51.0, #33), in the order a player reads them: what is
                    // moving, who can be reached, what we sell, what we want. The Exports tab is the
                    // 1.45.0 StationModule under its old KEY.
                    // The Station Hands (thee 1.52.0, #35): Minecolonies' own worker module gives the
                    // hut its hiring tab. Strength to carry, Athletics to walk.
                    .addBuildingModuleProducer(new BuildingEntry.ModuleProducer<>("thee_station_hand_work",
                            () -> new com.minecolonies.core.colony.buildings.modules.WorkerBuildingModule(
                                    STATION_HAND.get(), com.minecolonies.api.entity.citizen.Skill.Strength,
                                    com.minecolonies.api.entity.citizen.Skill.Athletics, false, b -> HANDS_PER_STATION),
                            () -> com.minecolonies.core.colony.buildings.moduleviews.WorkerBuildingModuleView::new))
                    .addBuildingModuleProducer(new BuildingEntry.ModuleProducer<>(
                            ShipmentsModule.KEY, ShipmentsModule::new, () -> ShipmentsModuleView::new))
                    .addBuildingModuleProducer(new BuildingEntry.ModuleProducer<>(
                            NetworkModule.KEY, NetworkModule::new, () -> NetworkModuleView::new))
                    .addBuildingModuleProducer(new BuildingEntry.ModuleProducer<>(
                            StationModule.KEY, StationModule::new, () -> StationModuleView::new))
                    .addBuildingModuleProducer(new BuildingEntry.ModuleProducer<>(
                            ImportsModule.KEY, ImportsModule::new, () -> ImportsModuleView::new))
                    // Lifetime trade figures, a tab of their own (thee 1.45.0).
                    .addBuildingModuleProducer(new BuildingEntry.ModuleProducer<>(
                            StationStatsModule.KEY, StationStatsModule::new, () -> StationStatsModuleView::new))
                    .setRegistryName(ResourceLocation.fromNamespaceAndPath(theE.MODID, BUILDING_ID))
                    .createBuildingEntry());

    private StationBuildings() {
    }

    // Called from ColonyIntegration.registerStationBuilding, which is called from theE's
    // constructor behind the Minecolonies guard. Loading this class is what creates the
    // DeferredRegister entries above; the one thing that still needs doing explicitly is
    // attaching our BuildingEntry register to the mod bus, since theE cannot do it without
    // naming a Minecolonies type.
    public static void init(final IEventBus modEventBus) {
        BUILDINGS.register(modEventBus);
        JOBS.register(modEventBus);
    }

    // Resolves and prints the registered ids. Called from commonSetup, which is after
    // RegisterEvent, so a DeferredHolder that cannot resolve here never registered at all.
    public static void logRegistration() {
        theE.LOGGER.info("[{}] caravan station registered: block={} building={} blueprint={}1.blueprint",
                theE.MODID,
                BLOCK.getId(),
                CARAVAN_STATION.get().getRegistryName(),
                // The blueprint name Minecolonies will look for, derived the same way
                // AbstractBlockHut.getBlueprintName() derives it. Printed because the
                // blueprint ships in this jar and a mismatch between the two is the one
                // failure that leaves a correctly-registered hut unbuildable.
                BLOCK.get().getBlueprintName());
    }

    // Vanilla's Functional Blocks tab, matching MechanicalBrokers. Minecolonies puts its huts
    // in a tab of its own; ours would be a tab holding one item. A hut nobody can find in
    // creative is a support question waiting to happen, and a station is also the one block
    // an operator may legitimately need to hand out.
    public static void addToCreativeTab(final BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.FUNCTIONAL_BLOCKS) {
            event.accept(ITEM);
        }
    }

    // Gives the Station Hand the Courier's voice (thee 1.52.1, #35). Minecolonies keeps its citizen
    // sounds in ModSoundEvents.CITIZEN_SOUND_EVENTS, keyed by job name and built once from its OWN
    // job list, so a job added by another mod has no entry. SoundUtils then does
    // CITIZEN_SOUND_EVENTS.get("station_hand").get(type) without a null check, and threw every time
    // a hand would speak. Live on 0.13.0, 2026-11-27: a player bumping into a Station Hand (or a
    // hand's random chatter) threw inside the player's tick, which kicked the player with
    // "Internal server error" on every rejoin while the hand stood there.
    // The hand wears the Courier model, so the Courier's sounds fit. Called from commonSetup, after
    // Minecolonies has filled the table; runs on both sides since the client keeps the same table.
    public static void registerSounds() {
        final var table = com.minecolonies.api.sounds.ModSoundEvents.CITIZEN_SOUND_EVENTS;
        final String hand = STATION_HAND.getId().getPath();
        final var courier = table.get(com.minecolonies.api.colony.jobs.ModJobs.DELIVERY_ID.getPath());
        if (courier == null) {
            theE.LOGGER.error("[{}] no Courier sounds to lend the Station Hand; hands may kick players", theE.MODID);
            return;
        }
        table.putIfAbsent(hand, courier);
        theE.LOGGER.info("[{}] Station Hand speaks with the Courier's voice", theE.MODID);
    }
}
