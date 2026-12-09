package com.thee.the_e.freight;

import java.util.List;
import java.util.UUID;

import com.thee.the_e.market.MarketConfig;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.test.TheeTest;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemStackHandler;

// `/theetest run freight` - the parts of rail freight that can be proven without a train.
//
// What it covers: the money never leaks when a sale is split across trains or partly lost (the
// arithmetic every load and unload goes through), moving goods in and out of an item handler of
// the kind a carriage exposes, that a player's own named copy of an item is never taken as cargo,
// the save round trip, and the config section.
//
// What it cannot cover: a real Create train stopping at a real platform. That needs track, a
// station and a scheduled train in a world, and is the in-game check this release asks for.
// Lives in this package so it can reach the package-private helpers it tests.
public final class FreightScenario {
    private FreightScenario() {
    }

    public static void run(CommandSourceStack source, TheeTest.Report report) {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();

        // ---- money is conserved across partial loads ---------------------------------
        Consignment whole = Consignment.create(a, b, Items.WHEAT, 100, 1003L, 97L, 0L);
        long paymentOnTrains = 0L;
        long freightOnTrains = 0L;
        Consignment left = whole;
        for (int load : new int[] {33, 33, 33}) {
            paymentOnTrains += left.shareOf(left.payment(), load);
            freightOnTrains += left.shareOf(left.freight(), load);
            left = left.less(load);
        }
        report.equal("one unit left after three loads of 33", 1, left.amount());
        report.equal("payment on trains + payment left = payment charged", 1003L,
                paymentOnTrains + left.payment());
        report.equal("freight on trains + freight left = freight charged", 97L,
                freightOnTrains + left.freight());
        report.equal("the last unit carries the remainder exactly", left.payment(),
                left.shareOf(left.payment(), 1));

        Waybill bill = new Waybill(UUID.randomUUID(), UUID.randomUUID(), "test", Waybill.TRAIN, a, b, Items.WHEAT, 10,
                101L, 11L, 0L, java.util.Optional.empty());
        long delivered = bill.shareOf(bill.payment(), 7);
        Waybill rest = bill.less(7);
        report.equal("delivered + refunded = held, on a waybill", 101L, delivered + rest.payment());
        report.equal("nothing is owed on an empty waybill", 0L, rest.less(3).payment());

        // ---- goods in and out of a carriage-shaped handler ------------------------------
        ItemStackHandler hold = new ItemStackHandler(9);
        List<IItemHandler> holds = List.of(hold);
        report.equal("loading stops when the carriage is full (9 slots x 64)", 576,
                FreightService.insert(holds, Items.COBBLESTONE, 1000));
        report.equal("unloading takes what is there, not what the waybill hoped for", 576,
                FreightService.extract(holds, Items.COBBLESTONE, 1000));

        ItemStackHandler mixed = new ItemStackHandler(2);
        ItemStack named = new ItemStack(Items.IRON_INGOT, 5);
        named.set(DataComponents.CUSTOM_NAME, Component.literal("Keepsake"));
        mixed.setStackInSlot(0, named);
        mixed.setStackInSlot(1, new ItemStack(Items.IRON_INGOT, 8));
        report.equal("only plain cargo is taken", 8,
                FreightService.extract(List.of(mixed), Items.IRON_INGOT, 20));
        report.equal("a player's named copy stays on the train", 5, mixed.getStackInSlot(0).getCount());

        // ---- persistence --------------------------------------------------------------
        var encoded = FreightData.consignmentsCodec().encodeStart(NbtOps.INSTANCE, List.of(whole));
        var decoded = encoded.flatMap(tag -> FreightData.consignmentsCodec().parse(NbtOps.INSTANCE, tag));
        report.equal("a consignment survives a save", List.of(whole), decoded.result().orElse(null));
        var bills = FreightData.waybillsCodec().encodeStart(NbtOps.INSTANCE, List.of(bill))
                .flatMap(tag -> FreightData.waybillsCodec().parse(NbtOps.INSTANCE, tag));
        report.equal("a waybill survives a save", List.of(bill), bills.result().orElse(null));

        // ---- carriers (thee 1.46.0) -------------------------------------------------------
        var oldSave = new net.minecraft.nbt.CompoundTag();
        oldSave.putIntArray("id", net.minecraft.core.UUIDUtil.uuidToIntArray(UUID.randomUUID()));
        oldSave.putIntArray("train", net.minecraft.core.UUIDUtil.uuidToIntArray(UUID.randomUUID()));
        oldSave.putIntArray("origin", net.minecraft.core.UUIDUtil.uuidToIntArray(a));
        oldSave.putIntArray("destination", net.minecraft.core.UUIDUtil.uuidToIntArray(b));
        oldSave.putString("item", "minecraft:wheat");
        oldSave.putInt("count", 4);
        oldSave.putLong("loaded", 0L);
        report.equal("a 1.42-1.45 waybill with no carrier reads as a train", Waybill.TRAIN,
                Waybill.CODEC.parse(NbtOps.INSTANCE, oldSave).result().map(Waybill::carrier).orElse("<unreadable>"));
        Waybill byShip = new Waybill(UUID.randomUUID(), UUID.randomUUID(), "Sea Swallow", Vessels.SHIP, a, b,
                Items.WHEAT, 6, 60L, 6L, 0L, java.util.Optional.empty());
        report.equal("a ship's waybill keeps its carrier through a partial delivery", Vessels.SHIP,
                byShip.less(2).carrier());

        // ---- vessel routes: the water and land links ------------------------------------
        long day = 24000L;
        long week = 7L * day;
        UUID c = UUID.randomUUID();
        UUID boat = UUID.randomUUID();
        VesselRoutes routes = new VesselRoutes();
        routes.recordDock(boat, "Sea Swallow", Vessels.SHIP, a, 0L);
        report.equal("one dock links nothing", "", routes.linkKind(a, b, 100L, week));
        routes.recordDock(boat, "Sea Swallow", Vessels.SHIP, b, day);
        report.equal("a vessel that has docked at both ends links them, as a ship", Vessels.SHIP,
                routes.linkKind(a, b, day, week));
        report.equal("the link works both ways", Vessels.SHIP, routes.linkKind(b, a, day, week));
        report.equal("docked at b, the boat serves a and nowhere else", java.util.Set.of(a),
                routes.destinations(boat, b, day, week));
        report.check("a vessel never serves the colony it is standing at",
                !routes.destinations(boat, a, day, week).contains(a));
        report.equal("the link lapses when the trip stops being made", "",
                routes.linkKind(a, b, week + 1L, week));
        UUID cart = UUID.randomUUID();
        routes.recordDock(cart, "Ox", Vessels.CART, a, 2L * day);
        routes.recordDock(cart, "Ox", Vessels.CART, b, 3L * day);
        report.equal("the most recent vessel on a route names its kind", Vessels.CART,
                routes.linkKind(a, b, 3L * day, week));
        routes.recordDock(cart, "Ox", Vessels.CART, b, 3L * day + 100L);
        report.equal("a re-dock within a minute is not re-recorded", 3L * day,
                (long) routes.vessels().get(cart).docks().get(b));
        routes.prune(9L * day + 1L, week);
        report.check("pruning forgets a vessel with no recent docks", !routes.vessels().containsKey(boat));
        report.check("pruning keeps a vessel still on its route", routes.vessels().containsKey(cart));
        var savedRoutes = VesselRoutes.codec().encodeStart(NbtOps.INSTANCE, routes.vessels())
                .flatMap(tag -> VesselRoutes.codec().parse(NbtOps.INSTANCE, tag));
        report.equal("vessel routes survive a save", routes.vessels(), savedRoutes.result().orElse(null));

        // Docking is measured to the hull, not the centre: a 40-block ship whose stern is 3
        // blocks from the hut is docked even though its middle is 23 away.
        var hull = new net.minecraft.world.phys.AABB(3.0D, 60.0D, 0.0D, 43.0D, 66.0D, 8.0D);
        report.check("a long hull moored alongside is in range of the hut",
                Vessels.distanceSq(hull, 0.0D, 62.0D, 4.0D) <= 24.0D * 24.0D,
                "distance^2=" + Vessels.distanceSq(hull, 0.0D, 62.0D, 4.0D));
        report.equal("a point inside the hull is at distance 0", 0.0D, Vessels.distanceSq(hull, 10.0D, 62.0D, 4.0D));

        // Without Sable the link query must answer quietly, without touching a Sable class.
        if (!Vessels.isAvailable()) {
            report.equal("no Sable: no vessel links, no error", "", Vessels.linkKind(source.getServer(), null, null));
        }

        waterRoutes(source, report, a, b);

        // ---- config -------------------------------------------------------------------
        MarketConfig.Freight config = MarketData.config().freight();
        report.check("freight is enabled in the shipped price table", config.enabled());
        report.check("trains are checked at least once a second", config.checkIntervalTicks() <= 20,
                "check_interval_ticks=" + config.checkIntervalTicks());
        report.check("a consignment waits at least a day for a train", config.waitingExpiryDays() >= 1.0D,
                "waiting_expiry_days=" + config.waitingExpiryDays());
        report.check("water routes reach further than a dock's own range",
                config.waterRouteMaxBlocks() > config.vesselDockRange(),
                "water_route_max_blocks=" + config.waterRouteMaxBlocks());
        int ticksPerProvision = MarketData.config().caravanStaging().ticksPerProvision();
        report.equal("a short voyage still needs one ration", 1, BoatTrips.rations(1L, ticksPerProvision));
        report.equal("a boat needs a ration per ticks_per_provision of travel, rounded up",
                (int) Math.ceil(BoatTrips.travelTicks(1500, config.boatTicksPerBlock()) / (double) ticksPerProvision),
                BoatTrips.rations(BoatTrips.travelTicks(1500, config.boatTicksPerBlock()), ticksPerProvision));
        long longest = BoatTrips.travelTicks(config.waterRouteMaxBlocks(), config.boatTicksPerBlock());
        report.check("the longest voyage can be provisioned before its goods expire (one ration a check)",
                (long) BoatTrips.rations(longest, ticksPerProvision) * config.checkIntervalTicks()
                        < Math.round(config.waitingExpiryDays() * 24000.0D),
                "rations=" + BoatTrips.rations(longest, ticksPerProvision));
        report.check("a survey may read at least one chunk per check", config.waterSurveyChunks() >= 1);

        // ---- currents shape a voyage (#79) ---------------------------------------------
        List<BlockPos> east = List.of(new BlockPos(0, 0, 0), new BlockPos(1000, 0, 0));
        List<BlockPos> west = List.of(new BlockPos(1000, 0, 0), new BlockPos(0, 0, 0));
        SeaCurrents.Flow eastward = (x, z) -> new double[] {2.5D, 0.0D};
        report.equal("still water changes nothing", 1.0D, SeaCurrents.ratio(east, 5.0D, (x, z) -> null));
        report.check("a boat making 5 with a current of 2.5 behind it takes two thirds of the time",
                Math.abs(SeaCurrents.ratio(east, 5.0D, eastward) - 2.0D / 3.0D) < 1.0e-6D,
                "ratio=" + SeaCurrents.ratio(east, 5.0D, eastward));
        report.check("and twice the time against it",
                Math.abs(SeaCurrents.ratio(west, 5.0D, eastward) - 2.0D) < 1.0e-6D,
                "ratio=" + SeaCurrents.ratio(west, 5.0D, eastward));
        report.equal("a current across the heading neither helps nor hinders", 1.0D,
                SeaCurrents.ratio(east, 5.0D, (x, z) -> new double[] {0.0D, 3.0D}));
        report.equal("no current holds a boat under a quarter of its speed", 4.0D,
                SeaCurrents.ratio(west, 5.0D, (x, z) -> new double[] {9.0D, 0.0D}));
        SeaCurrents.Flow band = (x, z) -> x >= 400.0D && x < 600.0D ? new double[] {2.5D, 0.0D} : null;
        report.check("a current over a fifth of the way saves a fifteenth of the time",
                Math.abs(SeaCurrents.ratio(east, 5.0D, band) - (1.0D - 0.2D / 3.0D)) < 0.01D,
                "ratio=" + SeaCurrents.ratio(east, 5.0D, band));

        // ---- the map draws the water path (#79) ----------------------------------------
        List<BlockPos> dogleg = new java.util.ArrayList<>();
        for (int i = 0; i <= 50; i++) {
            dogleg.add(new BlockPos(i * 32, 0, (i % 2) * 6));
        }
        for (int i = 1; i <= 50; i++) {
            dogleg.add(new BlockPos(1600, 0, i * 32));
        }
        List<BlockPos> drawn = com.thee.the_e.caravan.TradeMapNetwork.simplify(dogleg, 24.0D);
        report.check("a hundred waypoints round one corner draw as a handful", drawn.size() <= 4,
                "points=" + drawn.size());
        report.equal("the drawn path starts where the path does", dogleg.get(0), drawn.get(0));
        report.equal("and ends where it ends", dogleg.get(dogleg.size() - 1), drawn.get(drawn.size() - 1));
        report.check("and keeps the corner", drawn.stream().anyMatch(p -> p.getX() >= 1580 && p.getZ() <= 40),
                "points=" + drawn);

        // ---- a colony's boat is a chest boat (#79) -------------------------------------
        report.equal("a chest boat has 27 slots", 27, BoatTrips.HOLD_SLOTS);
        int[] full = BoatTrips.stow(List.of(Consignment.create(a, b, Items.POTATO, 2000, 2000L, 200L, 0L),
                Consignment.create(a, b, Items.WHEAT, 64, 64L, 6L, 0L)), BoatTrips.HOLD_SLOTS);
        report.equal("a boat takes 27 stacks of a big sale and leaves the rest", 27 * 64, full[0]);
        report.equal("and nothing more fits behind it", 0, full[1]);
        int[] shared = BoatTrips.stow(List.of(Consignment.create(a, b, Items.POTATO, 100, 100L, 10L, 0L),
                Consignment.create(a, b, Items.EGG, 40, 40L, 4L, 0L),
                Consignment.create(a, b, Items.POTATO, 28, 28L, 3L, 0L),
                Consignment.create(a, b, Items.IRON_SWORD, 30, 30L, 3L, 0L)), BoatTrips.HOLD_SLOTS);
        report.equal("small sales for one colony share a boat", 100, shared[0]);
        report.equal("eggs stack in sixteens", 40, shared[1]);
        report.equal("the same goods from a second sale top up the open stack", 28, shared[2]);
        // 100 + 28 potatoes = 2 stacks, 40 eggs = 3, leaving 22 slots for swords, one each.
        report.equal("unstackable goods take a slot each until the chest is full", 22, shared[3]);
    }

    // ---- water routes (#9) -------------------------------------------------------------
    //
    // The cache's rules without terrain, then one real survey over water built in the sky above
    // world spawn (and removed again): connected, cut, bridged, frozen.
    private static void waterRoutes(CommandSourceStack source, TheeTest.Report report, UUID a, UUID b) {
        BlockPos dockA = new BlockPos(0, 64, 0);
        BlockPos dockB = new BlockPos(300, 64, 0);
        WaterRoutes cache = new WaterRoutes();
        boolean aFirst = a.compareTo(b) <= 0;
        UUID first = aFirst ? a : b;
        UUID second = aFirst ? b : a;
        List<BlockPos> firstDocks = List.of(aFirst ? dockA : dockB);
        List<BlockPos> secondDocks = List.of(aFirst ? dockB : dockA);
        report.check("no survey, no water link", !cache.linked(a, b));
        cache.putForTest(first, firstDocks);
        cache.putForTest(second, secondDocks);
        List<BlockPos> path = List.of(firstDocks.get(0), new BlockPos(150, 0, 40), secondDocks.get(0));
        cache.putRouteForTest(new WaterRoutes.Route(first, second, true, 320, path, 0L,
                WaterRoutes.signature(firstDocks, secondDocks)));
        report.check("docks on surveyed connected water link the pair", cache.linked(a, b));
        report.check("the water link works both ways", cache.linked(b, a));
        // a's dock is dockA however the pair is ordered on disk.
        report.equal("the path runs from the asking colony's dock", dockA, cache.path(a, b).get(0));
        report.equal("and reversed from the other side", dockB, cache.path(b, a).get(0));
        report.equal("the route's length is the surveyed length", 320, cache.length(a, b));
        cache.putForTest(second, List.of(secondDocks.get(0), new BlockPos(310, 64, 5)));
        report.check("a new dock invalidates the answer until it is surveyed again", !cache.linked(a, b));
        cache.putForTest(second, List.of());
        report.check("a colony that loses its dock loses its water link", !cache.linked(a, b));
        var saved = WaterRoutes.codec().encodeStart(NbtOps.INSTANCE, List.copyOf(cache.routes().values()))
                .flatMap(tag -> WaterRoutes.codec().parse(NbtOps.INSTANCE, tag));
        report.equal("water routes survive a save", List.copyOf(cache.routes().values()),
                saved.result().orElse(null));

        double[] mid = BoatPresence.along(List.of(new BlockPos(0, 0, 0), new BlockPos(10, 0, 0),
                new BlockPos(10, 0, 10)), 0.75D);
        report.check("an NPC boat three quarters along an L-shaped path is on its second leg",
                Math.abs(mid[0] - 10.5D) < 1e-6 && Math.abs(mid[1] - 5.5D) < 1e-6,
                "at " + mid[0] + ", " + mid[1]);

        // Dock decorations (#9 follow-up): which blueprints count, and what a scan of loaded
        // chunks keeps and forgets.
        report.check("Nordic's waterfront dock is a dock",
                WaterRoutes.isDockBlueprint("nordic/infrastructure/roads/waterfront/dock1.blueprint"));
        report.check("Acacia's boardwalk pier is a dock",
                WaterRoutes.isDockBlueprint("/acacia/infrastructure/boardwalk/pier2.blueprint"));
        report.check("Cavern's main-gate dock is a dock",
                WaterRoutes.isDockBlueprint("cavern/decorations/large_deco/maingatedock"));
        report.check("a harbour crane is not a dock",
                !WaterRoutes.isDockBlueprint("ancientathens/decorations/harbor/structures/crane.blueprint"));
        report.check("a road is not a dock",
                !WaterRoutes.isDockBlueprint("nordic/infrastructure/roads/straight1.blueprint"));
        report.check("no blueprint, no dock", !WaterRoutes.isDockBlueprint(null));
        BlockPos seen = new BlockPos(5, 64, 5);
        BlockPos unseen = new BlockPos(500, 64, 500);
        BlockPos fresh = new BlockPos(7, 64, 9);
        java.util.Set<ChunkPos> scanned = java.util.Set.of(new ChunkPos(seen));
        report.equal("a dock in an unloaded chunk is remembered, one torn down in a loaded chunk is not",
                List.of(fresh, unseen).stream().sorted(java.util.Comparator.comparingLong(BlockPos::asLong)).toList(),
                WaterRoutes.mergeDecorations(List.of(seen, unseen), List.of(fresh), scanned));

        survey(source, report);
    }

    // Two 5x5 pools joined by a 30-block channel, glass all round, at y = 300 over world spawn.
    private static void survey(CommandSourceStack source, TheeTest.Report report) {
        ServerLevel level = source.getServer().overworld();
        BlockPos spawn = level.getSharedSpawnPos();
        int y = 300;
        int x0 = spawn.getX() + 16;
        int z0 = spawn.getZ() + 16;
        int x1 = x0 + 39;
        int z1 = z0 + 4;
        if (y + 2 >= level.getMaxBuildHeight()) {
            report.skip("world too low to build the survey test pools");
            return;
        }
        List<ChunkPos> forced = new java.util.ArrayList<>();
        for (int cx = (x0 - 1) >> 4; cx <= (x1 + 1) >> 4; cx++) {
            for (int cz = (z0 - 1) >> 4; cz <= (z1 + 1) >> 4; cz++) {
                if (level.setChunkForced(cx, cz, true)) {
                    forced.add(new ChunkPos(cx, cz));
                }
            }
        }
        BlockState glass = Blocks.GLASS.defaultBlockState();
        BlockState water = Blocks.WATER.defaultBlockState();
        BlockState air = Blocks.AIR.defaultBlockState();
        int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
        try {
            fill(level, x0 - 1, y - 1, z0 - 1, x1 + 1, y, z1 + 1, glass, flags);
            fill(level, x0, y, z0, x0 + 4, y, z1, water, flags);
            fill(level, x1 - 4, y, z0, x1, y, z1, water, flags);
            fill(level, x0 + 5, y, z0 + 2, x1 - 5, y, z0 + 2, water, flags);
            List<BlockPos> docksA = List.of(new BlockPos(x0 + 2, y, z0 + 2));
            List<BlockPos> docksB = List.of(new BlockPos(x1 - 2, y, z0 + 2));
            BlockPos gap = new BlockPos(x0 + 20, y, z0 + 2);

            WaterSurvey open = runSurvey(level, docksA, docksB);
            report.equal("pools joined by a channel are one body of water", WaterSurvey.Result.CONNECTED,
                    open.result());
            // Measured between the water each dock reaches, so nearer 30 (the channel) than 40.
            report.check("the surveyed route is about as long as the channel",
                    open.length() >= 25 && open.length() <= 45, "length=" + open.length());

            level.setBlock(gap, glass, flags);
            report.equal("a channel filled in at one block cuts the route", WaterSurvey.Result.DISCONNECTED,
                    runSurvey(level, docksA, docksB).result());

            level.setBlock(gap, water, flags);
            level.setBlock(gap.above(2), glass, flags);
            report.equal("a bridge deck over the channel does not cut it", WaterSurvey.Result.CONNECTED,
                    runSurvey(level, docksA, docksB).result());

            // THE LONG SURVEY (#79) over the same water: chunk by chunk, same answers.
            SeaSurvey sea = runSea(level, docksA, docksB);
            report.equal("the sea survey finds the same route", WaterSurvey.Result.CONNECTED, sea.result());
            report.check("and measures it about as long", sea.length() >= 25 && sea.length() <= 60,
                    "length=" + sea.length());
            report.check("with waypoints from one pool to the other", sea.path().size() >= 2,
                    "waypoints=" + sea.path().size());
            // Searched from both ends at once: the same answer, and the path still runs A to B.
            TwoWaySurvey both = new TwoWaySurvey(level, docksA, docksB, 4);
            for (int i = 0; i < 200 && both.step(50_000, 64) == WaterSurvey.Result.RUNNING; i++) {
                // keep stepping
            }
            report.equal("searched from both ends it is the same route", WaterSurvey.Result.CONNECTED, both.result());
            report.check("and its path still starts at the first dock", both.path().size() >= 2
                    && both.path().get(0).distManhattan(docksA.get(0).atY(0))
                            < both.path().get(0).distManhattan(docksB.get(0).atY(0)),
                    "path=" + both.path());
            // A saved chunk must read exactly as the loaded one does, deck and all.
            int compared = 0;
            boolean same = true;
            List<ChunkPos> toCompare = new java.util.ArrayList<>(forced);
            toCompare.add(new ChunkPos(spawn));
            toCompare.add(new ChunkPos(x0 >> 4, z0 >> 4));
            for (ChunkPos chunk : toCompare) {
                net.minecraft.world.level.chunk.LevelChunk live = level.getChunkSource().getChunkNow(chunk.x, chunk.z);
                if (live == null) {
                    continue;
                }
                long[] fromSave = WaterChunks.decode(level,
                        net.minecraft.world.level.chunk.storage.ChunkSerializer.write(level, live));
                same &= fromSave != null && java.util.Arrays.equals(fromSave, WaterChunks.scan(live, chunk.x, chunk.z));
                compared++;
            }
            report.check("a saved chunk reads the same as the loaded one", same && compared > 0,
                    "compared=" + compared);
            long[] twoPools = new long[4];
            for (int i = 0; i < 16; i++) {
                twoPools[(i * 16) >> 6] |= 1L << ((i * 16) & 63);
                twoPools[(i * 16 + 2) >> 6] |= 1L << ((i * 16 + 2) & 63);
            }
            report.equal("two strips of water a block apart are two pools", 2, SeaSurvey.poolCount(twoPools));

            level.setBlock(gap, glass, flags);
            report.equal("the sea survey is cut by one block too", WaterSurvey.Result.DISCONNECTED,
                    runSea(level, docksA, docksB).result());
            level.setBlock(gap, water, flags);

            level.setBlock(gap.above(2), air, flags);
            level.setBlock(gap, Blocks.ICE.defaultBlockState(), flags);
            report.equal("a frozen channel is not sailed", WaterSurvey.Result.DISCONNECTED,
                    runSurvey(level, docksA, docksB).result());
        } finally {
            fill(level, x0 - 1, y - 1, z0 - 1, x1 + 1, y + 2, z1 + 1, air, flags);
            for (ChunkPos chunk : forced) {
                level.setChunkForced(chunk.x, chunk.z, false);
            }
        }
    }

    private static SeaSurvey runSea(ServerLevel level, List<BlockPos> docksA, List<BlockPos> docksB) {
        // Reach 4: each dock claims its own pool only, so the channel between them is the test.
        SeaSurvey survey = new SeaSurvey(level, docksA, docksB, 4);
        for (int i = 0; i < 100 && survey.step(50_000, 64) == WaterSurvey.Result.RUNNING; i++) {
            // keep stepping
        }
        return survey;
    }

    private static WaterSurvey runSurvey(ServerLevel level, List<BlockPos> docksA, List<BlockPos> docksB) {
        WaterSurvey survey = new WaterSurvey(level, docksA, docksB, 4);
        for (int i = 0; i < 100 && survey.step(50_000, 16) == WaterSurvey.Result.RUNNING; i++) {
            // keep stepping
        }
        return survey;
    }

    private static void fill(ServerLevel level, int x0, int y0, int z0, int x1, int y1, int z1, BlockState state,
            int flags) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    level.setBlock(pos.set(x, y, z), state, flags);
                }
            }
        }
    }
}
