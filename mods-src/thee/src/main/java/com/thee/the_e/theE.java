package com.thee.the_e;

import java.util.UUID;

import org.slf4j.Logger;

import com.mojang.logging.LogUtils;

import com.thee.the_e.broker.MechanicalBrokers;
import com.thee.the_e.broker.display.BrokerDisplaySources;
import com.thee.the_e.broker.menu.BrokerMenus;
import com.thee.the_e.caravan.CaravanService;
import com.thee.the_e.faucet.FaucetInterception;
import com.thee.the_e.faucet.InertBlocks;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.market.NumismaticsIntegration;
import com.thee.the_e.market.TreasuryService;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementCommand;
import com.thee.the_e.settlement.SettlementData;

import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.AddReloadListenerEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

// The value here should match an entry in the META-INF/neoforge.mods.toml file
@Mod(theE.MODID)
public class theE {
    // Define mod id in a common place for everything to reference
    public static final String MODID = "thee";
    // Directly reference a slf4j logger
    public static final Logger LOGGER = LogUtils.getLogger();
    // Create a Deferred Register to hold Blocks which will all be registered under the "thee" namespace
    public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(MODID);
    // Create a Deferred Register to hold Items which will all be registered under the "thee" namespace
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(MODID);
    // Block entity and data-component registers. The courier package that first needed them
    // was cut in 1.41.0; the Mechanical Broker still registers into BLOCK_ENTITY_TYPES.
    public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITY_TYPES =
            DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, MODID);
    public static final DeferredRegister.DataComponents DATA_COMPONENTS =
            DeferredRegister.createDataComponents(Registries.DATA_COMPONENT_TYPE, MODID);

    // The MDK's example block, example item and example creative tab were removed
    // 2026-08-21. They were registered, translated and placed in the vanilla Building Blocks
    // tab, which meant "Example Block" and "Example Item" were visible to players browsing
    // creative on a live server. This mod's own blocks (inert cobblestone/stone, the courier
    // package) are registered by their own classes, so nothing here needs a block or item of
    // its own.

    // The constructor for the mod class is the first code that is run when your mod is loaded.
    // FML will recognize some parameter types like IEventBus or ModContainer and pass them in automatically.
    public theE(IEventBus modEventBus, ModContainer modContainer) {
        // Register the commonSetup method for modloading
        modEventBus.addListener(this::commonSetup);

        // Register the Deferred Register to the mod event bus so blocks get registered
        BLOCKS.register(modEventBus);
        // Register the Deferred Register to the mod event bus so items get registered
        ITEMS.register(modEventBus);
        // Block entity and data-component registers (see their declarations above).
        BLOCK_ENTITY_TYPES.register(modEventBus);
        DATA_COMPONENTS.register(modEventBus);

        // Register ourselves for server and other game events we are interested in.
        // Note that this is necessary if and only if we want *this* class (theE) to respond directly to events.
        // Do not add this line if there are no @SubscribeEvent-annotated functions in this class, like onServerStarting() below.
        NeoForge.EVENT_BUS.register(this);

        // Operator command surface for the settlement registry (ECONOMY_DESIGN.md §6).
        // SettlementCommand no longer registers a root of its own: NationCommand
        // attaches it as `/nation admin`, so the mod presents ONE command tree.
        NeoForge.EVENT_BUS.addListener(com.thee.the_e.colony.BlueprintCommand::register);
        // /station — the only way to read or set a colony's trade ledger until the station
        // gets a GUI. Unguarded, because the ledger names no Minecolonies type; the command
        // simply lists nothing in a pack without colonies.
        NeoForge.EVENT_BUS.addListener(com.thee.the_e.stock.StationCommand::register);
        // /nation — the politics layer's only way in. Nation, MembershipInvite and NationService
        // were a complete data layer with nothing able to create the first row.
        //
        // NOT operator-gated, unlike /settlement. Nations are something players do, so the
        // gate is whether you founded the nation you are acting for; only `dissolve` needs
        // level 2, because it frees every vassal and should not be reachable by typo.
        NeoForge.EVENT_BUS.addListener(com.thee.the_e.nation.NationCommand::register);

        // /city: the PLAYER's view of their own settlement, from inside it. One job - buying
        // a tier with their own money. `MarketConfig.Tiers.upgradeCost` has been in the
        // config since the economy was designed and nothing ever charged it; the only way up
        // a tier was the free, operator-only /settlement promote, so the pack's largest
        // money sink did not exist. A second root rather than a /settlement leaf because
        // SettlementCommand is operator-gated by design ("must not become the player
        // interface") and a Brigadier child cannot widen its parent's requirement.

        // ONE BORDER, AND `thee` SETS IT. MINECOLONIES-INTEGRATION.md's first real
        // conflict: Minecolonies claims chunks and `thee` was going to draw its own ring,
        // which is two borders on one map. The resolution recorded there is that a
        // settlement's TIER is the colony's claim radius - and it sat unbuilt because
        // nothing had found a writable door. ChunkDataHelper.tryClaim is public.
        //
        // On CHUNK LOAD rather than on a sweep, because tryClaim GENERATES a chunk that is
        // not there and a township ring is 1089 chunks. A chunk arriving here is already
        // in memory, so claiming it is free. See ClaimService for what that costs.
        NeoForge.EVENT_BUS.addListener(com.thee.the_e.settlement.ClaimService::onChunkLoad);
        // Villages Minecolonies generated asleep are noted as their chunks load, and woken as
        // colonies with no mayor once a player is near (#121).
        NeoForge.EVENT_BUS.addListener(com.thee.the_e.settlement.StandingColonies::onChunkLoad);
        // The sea survey remembers what it read from an unloaded chunk until that chunk has been
        // loaded and unloaded again (#79). One map removal per unload.
        NeoForge.EVENT_BUS.addListener(com.thee.the_e.freight.FreightService::onChunkUnload);

        // THE BLIGHT (SCULK.md). The pack's antagonist, and since 1.24.0 removed every
        // spur faucet, the only thing that mints money: spurs are the reward for beating
        // it back, paid to the empire that ran the campaign.
        //
        // Four hooks, all cheap, all listed in SculkEvents with their cost written next
        // to them. Nothing here is per-block or per-chunk: coverage is derived from a
        // short list of nodes by distance test, so a stage-4 node 30k out costs the same
        // as a dormant one while nobody is there.
        NeoForge.EVENT_BUS.register(com.thee.the_e.sculk.SculkEvents.class);
        NeoForge.EVENT_BUS.addListener(com.thee.the_e.sculk.SculkCommand::register);

        // /theetest: the scenario harness. OPERATOR ONLY - it creates and deletes colonies,
        // mints spurs and seeds sculk, none of which belongs in a player's hands.
        //
        // It exists because eight increments shipped without ever being run, and almost all of
        // them only happen late: an empire with vassals, sculk bordering a colony, an invasion,
        // a leased squad. Each scenario fast-forwards the state it needs, asserts, tears itself
        // down and reports PASS, FAIL or SKIP.
        NeoForge.EVENT_BUS.addListener(com.thee.the_e.test.TheeTest::register);

        // The caravan station: a Minecolonies hut block of our own, and the BuildingEntry
        // behind it. This is the frontage a colony needs before it can trade at all — no
        // station, no inter-colony trade (NATION-MODEL-SURVEY.md, "Caravan station").
        //
        // Guarded inside ColonyIntegration rather than here, because every static field on
        // the registration class is a Minecolonies type: naming the class from this
        // constructor would make a Minecolonies-less load a startup crash instead of a
        // missing feature. The facade is the only thing allowed to say the name.
        if (com.thee.the_e.colony.ColonyIntegration.registerStationBuilding(modEventBus)) {
            modEventBus.addListener(com.thee.the_e.colony.ColonyIntegration::addStationToCreativeTab);
        }

        // Nation territory on the web map (MAP.md). Registered here rather than on server
        // start because BlueMap's API becomes available on ITS schedule, not ours — the
        // callback may fire minutes after a world loads, or again after a BlueMap reload.
        com.thee.the_e.map.MapIntegration.register();

        // Faucet discipline: mark blocks made by unbounded lava+water generators (§7.1).
        InertBlocks.init();
        // The Heart: the one block the Sculk puts in the world, and the only thing an
        // assault can aim at. See SculkBlocks for why it is unbreakable.
        com.thee.the_e.sculk.SculkBlocks.init();
        NeoForge.EVENT_BUS.addListener(FaucetInterception::onFluidPlaceBlock);

        // Datapack-defined settlement price tables, reloadable with /reload (§6.3).
        NeoForge.EVENT_BUS.addListener((AddReloadListenerEvent event) -> {
            event.addListener(new MarketData());
        });

        // Optional Create: Numismatics integration — drives real Vendor prices (§8.2).
        NeoForge.EVENT_BUS.addListener(NumismaticsIntegration::registerCommands);

        // Settlement market menu + its client-to-server messages (§6.3).

        // The Mechanical Broker: what the deleted Trading Hall counter did, rebuilt as a
        // Create machine of this mod's own, with a buy leg, a filter and bank-card funding.
        // Its block, item and block entity ride the registers already declared above; the
        // three listeners are the things a kinetic machine needs that a plain block does not
        // -- a stress impact, an item handler capability so Create's funnels and arms can
        // feed it, and somewhere for players to find it in creative.
        // The visible half of a caravan. The entity type must be registered on every
        // side; its renderer is client-only (caravan.presence.client), and an entity
        // type without one crashes a client the moment a porter comes into view.
        com.thee.the_e.caravan.presence.CaravanPorters.ENTITY_TYPES.register(modEventBus);
        modEventBus.addListener(com.thee.the_e.caravan.presence.CaravanPorters::registerAttributes);

        MechanicalBrokers.init();
        // The outpost: a block that claims the ground round it (#116).
        com.thee.the_e.outpost.Outposts.init();
        modEventBus.addListener(com.thee.the_e.outpost.Outposts::addToCreativeTab);
        // What a dead city leaves in the ground when its sculk goes back (#118).
        com.thee.the_e.sculk.SculkDeposits.init();
        com.thee.the_e.sculk.SculkAnchors.init();
        modEventBus.addListener(com.thee.the_e.sculk.SculkDeposits::addToCreativeTab);
        // What Sculk Crystals make (#118): the Hush Draught.
        com.thee.the_e.sculk.Hush.init(modEventBus);
        com.thee.the_e.sculk.ResonantHeart.init(modEventBus);
        // Regional specialties at the brewing stand.
        com.thee.the_e.brewing.SpecialtyBrewing.init(modEventBus);
        // Drinking together at the tavern: Fellowship (#129).
        com.thee.the_e.brewing.Toasts.init(modEventBus);
        com.thee.the_e.outpost.OutpostProtection.register();
        // What reaches into either kind of claim from outside it (#110).
        com.thee.the_e.settlement.ClaimBorders.register();
        NeoForge.EVENT_BUS.addListener(com.thee.the_e.outpost.OutpostCommand::register);
        NeoForge.EVENT_BUS.addListener(com.thee.the_e.settlement.StandingColonies::register);
        NeoForge.EVENT_BUS.addListener(com.thee.the_e.mayor.Mayor::register);
        BrokerMenus.init();
        BrokerMenus.MENUS.register(modEventBus);
        modEventBus.addListener(MechanicalBrokers::registerStressValues);
        modEventBus.addListener(MechanicalBrokers::registerCapabilities);
        modEventBus.addListener(MechanicalBrokers::addToCreativeTab);
        // What a Create Display Link can read off a Broker. Registration puts the sources in
        // Create's registry (which is what names them); assignToBroker is what makes a Link
        // pointed at this block offer them at all.
        BrokerDisplaySources.init();
        BrokerDisplaySources.DISPLAY_SOURCES.register(modEventBus);
        modEventBus.addListener(BrokerDisplaySources::assignToBroker);
        // The dialogue's buy-target scroll box reports an absolute number, which vanilla's
        // menu-button channel cannot carry.
        modEventBus.addListener(com.thee.the_e.broker.menu.BrokerNetwork::register);
        // The caravan station's screen writing a quota back. Registered unconditionally, like
        // the other two: StationNetwork names no Minecolonies type, and the permission check
        // inside it goes through the guarded facade.
        modEventBus.addListener(com.thee.the_e.stock.StationNetwork::register);
        // Nation territory outlines: server -> client sync, and the founder's drawing back.
        modEventBus.addListener(com.thee.the_e.nation.TerritoryNetwork::register);
        // Trade routes and the player's own shipments on the world map (thee 1.51.0, #33).
        modEventBus.addListener(com.thee.the_e.caravan.TradeMapNetwork::register);
        // The counter: selling to the colony you are standing in, from the map or /sell (#113).
        modEventBus.addListener(com.thee.the_e.caravan.CounterNetwork::register);
        modEventBus.addListener(com.thee.the_e.mayor.MayorNetwork::register);
        // The ways the Sculk has cut, for the world map (#118). Sends nothing while it is off.
        modEventBus.addListener(com.thee.the_e.sculk.SculkMapNetwork::register);
        // Frontier camps, marked on everyone's world map with their distance (#130).
        modEventBus.addListener(com.thee.the_e.outpost.FrontierCampNetwork::register);
        // Fairs, marked on everyone's world map while a colony holds one (#133).
        modEventBus.addListener(com.thee.the_e.festival.FestivalNetwork::register);
        NeoForge.EVENT_BUS.addListener(com.thee.the_e.caravan.CounterNetwork::registerCommands);
        // The Gazette (#126): /gazette, and the headline of an unread dispatch at login.
        NeoForge.EVENT_BUS.addListener(com.thee.the_e.gazette.Gazette::register);
        NeoForge.EVENT_BUS.addListener(com.thee.the_e.gazette.Gazette::onLogin);
        NeoForge.EVENT_BUS.addListener(
                (net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent event) -> {
                    if (event.getEntity() instanceof net.minecraft.server.level.ServerPlayer player) {
                        com.thee.the_e.nation.TerritoryService.sendTo(player);
                    }
                });
        // Operator surface for the Broker: forcing a scan, and the settings that otherwise
        // only exist on a client (the value-box filter, the mode, the buy target).
        NeoForge.EVENT_BUS.addListener(com.thee.the_e.broker.BrokerCommand::register);

        // Caravan mounts (#7): stale on-view horse copies are removed on load, and nobody can
        // ride, lead or open a horse that is carrying a caravan.
        com.thee.the_e.caravan.Mounts.register();

        // NPC caravans: the player-independent goods drain that keeps frontier hub
        // prices alive with one player online (§6.6).
        NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post event) -> {
            // A town hall becoming a colony IS a settlement being founded. Nobody
            // runs a command for it; this notices. Every ten seconds, O(colonies),
            // and it skips entirely when Minecolonies is absent.
            if (event.getServer().overworld().getGameTime() % 200L == 0L) {
                com.thee.the_e.settlement.SettlementData.get(event.getServer())
                        .reconcileColonies(event.getServer());
            }
            // Wakes a generated village a player has come near, once a second (#121).
            com.thee.the_e.settlement.StandingColonies.tick(event.getServer());
            // The puppet mayor thinks, every ten seconds, in colonies a player is in (#121).
            com.thee.the_e.mayor.Mayor.tick(event.getServer());
            CaravanService.tick(event.getServer());
            // Caravan horses whose return leg reached an unloaded Stable walk in once it loads (#7).
            com.thee.the_e.caravan.Mounts.tick(event.getServer());
            // Rail freight: load and unload trains stopped at colony platforms (thee 1.42.0).
            com.thee.the_e.freight.FreightService.tick(event.getServer());
            // Trade routes and shipments to each player's world map, every five seconds (#33).
            com.thee.the_e.caravan.TradeMapNetwork.tick(event.getServer());
            // Every colony's wanted board, every half minute (#114).
            com.thee.the_e.caravan.CounterNetwork.tick(event.getServer());
            // The Gazette's dispatch, at each overworld dawn (#126).
            com.thee.the_e.gazette.Gazette.tick(event.getServer());
            // Colonies that run themselves send gifts to their neighbours, once a day at most (#131).
            com.thee.the_e.mayor.Envoys.tick(event.getServer());
            com.thee.the_e.sculk.SculkMapNetwork.tick(event.getServer());
            com.thee.the_e.outpost.FrontierCampNetwork.tick(event.getServer());
            // A colony whose Town Hall reaches a new level holds a fair for a day (#133).
            com.thee.the_e.festival.Festivals.tick(event.getServer());
            com.thee.the_e.festival.FestivalNetwork.tick(event.getServer());
            // Cosmetic sculk conversion, rate-limited per tick (SCULK.md budget).
            com.thee.the_e.sculk.SculkTerrain.tick(event.getServer());
            // Ground a dead city held goes back, a couple of chunks a tick (#118).
            com.thee.the_e.sculk.SculkRecession.tick(event.getServer());
            // A Heart's fallen Anchors regrow (#118).
            com.thee.the_e.sculk.SculkAnchors.tick(event.getServer());
            // Makes the world agree with the caravan records: spawns a porter where a
            // player can see one, removes it again when nobody can. Reads the records
            // and never writes them, so it runs AFTER the service that owns them and
            // can be deleted without changing a single arrival.
            com.thee.the_e.caravan.presence.CaravanPresence.tick(event.getServer(),
                    com.thee.the_e.settlement.SettlementData.get(event.getServer()),
                    event.getServer().overworld().getGameTime());
            // Passive settlement income, scaled by health and trade activity (§6.3).
            TreasuryService.tick(event.getServer());
            // Luxury goods: used up at dawn, and the citizens' happiness set from how many kinds
            // each colony has in stock (stock/Luxuries, #104).
            com.thee.the_e.stock.Luxuries.tick(event.getServer(),
                    com.thee.the_e.settlement.SettlementData.get(event.getServer()),
                    event.getServer().overworld().getGameTime());
            // Nation territory on the web map, re-drawn on a timer rather than on nation
            // events — a colony claim grows as buildings are added and fires no command of
            // ours (com.thee.the_e.map.MapIntegration).
            com.thee.the_e.map.MapIntegration.tick(event.getServer());
            // Nation territory shapes to every client, when they have changed. Auto outlines
            // follow colony claims, which grow without any event of ours.
            com.thee.the_e.nation.TerritoryService.tick(event.getServer());
            // Knowledge spreading through an empire: a member colony gradually gains the
            // research its empire-mates already finished. This is most of what being in an
            // empire is worth, and it had to be built the moment vassalage became
            // agreement-only — see nation/EmpireService.
            // EmpireService no longer ticks: research is LEASED by a vassal through
            // /nation lease research, not pushed down for free on a timer. See its header.
            // Notices a town hall being built or upgraded and moves the colony's border to
            // match. Cheap: a map lookup per settlement every 100 ticks, nothing in between.
            com.thee.the_e.settlement.ClaimService.tick(event.getServer());
            // Seat power made real: an overlord's players hold a build-rights rank in their
            // vassals' colonies. A reconciliation rather than an event, so a secession or a
            // settlement changing hands is handled by the same code as a new vassalage.
            com.thee.the_e.nation.SeatRights.tick(event.getServer());
        });

        // Register our mod's ModConfigSpec so that FML can create and load the config file for us
        modContainer.registerConfig(ModConfig.Type.COMMON, Config.SPEC);
    }

    private void commonSetup(FMLCommonSetupEvent event) {
        // Confirms the caravan station's block and BuildingEntry actually resolved. The
        // entry is registered into MINECOLONIES' registry through a DeferredRegister of our
        // own, which is the kind of cross-mod registration that fails quietly if anything
        // about the ordering is wrong, so it gets a line in the log on every boot.
        com.thee.the_e.colony.ColonyIntegration.logStationRegistration();

        // Nothing else to do here yet. Every subsystem registers itself from the constructor
        // above; this hook is kept because FML expects the listener to exist and it is where
        // any future cross-mod wiring would go.
    }

    // You can use SubscribeEvent and let the Event Bus discover methods to call
    // BlueMap's callback carries no server reference and arrives on its own thread, so the
    // map layer is handed the running server here and has it taken away again on stop — a
    // callback firing after shutdown must not reach into a dead server's SavedData.
    @SubscribeEvent
    public void onServerStopping(net.neoforged.neoforge.event.server.ServerStoppingEvent event) {
        com.thee.the_e.map.MapIntegration.setServer(null);
        // Colony ids and dimensions do not survive a world change; a cached ring would.
        com.thee.the_e.settlement.ClaimService.clear();
        com.thee.the_e.sculk.SculkInvasion.clear();
        com.thee.the_e.freight.FreightService.reset();
        // Road graph and on-view horses belong to this world only (#7).
        com.thee.the_e.caravan.RoadRoute.reset();
        com.thee.the_e.caravan.Mounts.reset();
        com.thee.the_e.settlement.StandingColonies.clear();
    }

    @SubscribeEvent
    public void onServerStarting(ServerStartingEvent event) {
        com.thee.the_e.map.MapIntegration.setServer(event.getServer());
        // Touch the settlement registry at startup so a load failure surfaces in the log
        // immediately rather than the first time a player interacts with a settlement.
        SettlementData data = SettlementData.get(event.getServer());
        LOGGER.info("[{}] settlement registry loaded: {} settlement(s)", MODID, data.count());
        for (Settlement settlement : data.all()) {
            LOGGER.info("[{}]   \"{}\" townhall={} owner={} stored={}/{} at {} in {}",
                    MODID,
                    settlement.name(),
                    com.thee.the_e.colony.ColonyLevel.key(event.getServer(), settlement),
                    settlement.owner().map(UUID::toString).orElse("<unowned>"),
                    data.stock(settlement).totalStored(),
                    data.stock(settlement).capacity(),
                    settlement.center().toShortString(),
                    settlement.dimension().location());
        }
    }
}
