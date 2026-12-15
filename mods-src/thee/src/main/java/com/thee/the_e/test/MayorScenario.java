package com.thee.the_e.test;

import java.util.Map;
import java.util.UUID;

import com.mojang.authlib.GameProfile;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.mayor.Mayor;
import com.thee.the_e.mayor.MayorPlan;
import com.thee.the_e.mayor.MayorSites;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.settlement.StandingColonies;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

// THE PUPPET MAYOR IN A REAL COLONY (#121). A generated village, woken with no mayor (as
// StandingVillageScenario does), then:
//   - nobody owns it, so the mayor runs it, and nobody can switch that off
//   - it reads the village: every hut, its town hall, its citizens
//   - nobody real is in it, so the server's pass leaves it alone
//   - asked anyway, it thinks; with nobody at work in the builder's hut it waits
//   - a project under way (the owner's own) means it starts nothing
//   - a volunteer takes it over: the puppet goes off and the volunteer is the mayor (Q10)
//   - only the owner may switch it back on, or set its budget
//   - switched on, it runs; and nobody else can volunteer for it (Q10)
// Needs real Minecolonies (the rig's -Pcolonies). Development runs only: a village cannot be put back.
//
// NOT COVERED: a staffed builder's upgrade being carried out (citizens need a player nearby to
// tick), and the real presence test (the rig has no players).
final class MayorScenario {

    // Away from StandingVillageScenario's sites, so each has a village of its own.
    private static final int[][] SITES = {{2400, 0}, {0, 2400}, {-2400, 0}, {0, -2400}, {2400, 2400}, {-2400, -2400}};

    private MayorScenario() {
    }

    // A NEW HUT (slices 5, 5b and 6): its blueprint, a site, the refusals, and placing it.
    private static void sites(MinecraftServer server, ServerLevel level, ColonyIntegration.ColonyRef ref,
            MayorPlan.Census census, TheeTest.Report report) {
        final String type = "minecolonies:lumberjack";
        final BlockPos villageBuilder = census.huts().stream().filter(h -> MayorPlan.BUILDER.equals(h.type()))
                .map(MayorPlan.Hut::pos).findFirst().orElseThrow();
        final String ours = ColonyIntegration.blueprintPathForTest(ref, MayorPlan.BUILDER);
        final String theirs = ColonyIntegration.buildingPathForTest(ref, villageBuilder);
        report.check("the mayor names a blueprint as a village hut stores it", ours != null && ours.equals(theirs),
                "mayor=" + ours + " village=" + theirs);
        report.check("the caravan station's blueprint is found too",
                ColonyIntegration.blueprintPathForTest(ref, MayorPlan.STATION) != null,
                "" + ColonyIntegration.blueprintPathForTest(ref, MayorPlan.STATION));

        final java.util.List<MayorSites.Footprint> prints = ColonyIntegration.mayorFootprints(ref, type);
        if (!report.check("a hut's footprint in four rotations", prints != null && prints.size() == 4
                && prints.get(0).sizeX() > 0, "prints=" + prints)) {
            return;
        }
        // The rig's builder has nobody in it; a staffed one stands in for the site search.
        final java.util.List<MayorPlan.Hut> staffed = new java.util.ArrayList<>();
        for (MayorPlan.Hut hut : census.huts()) {
            staffed.add(MayorPlan.BUILDER.equals(hut.type())
                    ? new MayorPlan.Hut(hut.type(), hut.pos(), hut.level(), hut.max(), true) : hut);
        }
        final MayorPlan.Census working = new MayorPlan.Census(staffed, census.citizens(), census.housing(), null,
                census.unlockedTo(), census.townHall(), census.occupied());
        final MayorSites.Land land = Mayor.land(server, ref);
        final MayorSites.Site site = MayorSites.find(level, working, prints, land, false);
        if (!report.check("a site in the village's own land", site != null, "")) {
            return;
        }
        report.check("clear of every building", census.occupied().stream().noneMatch(box -> box.intersects(site.box())), "");
        report.check("inside the colony's claim", land.ours(site.hut().getX() >> 4, site.hut().getZ() >> 4), "");
        final MayorSites.Footprint print = prints.get(site.rotation());

        // A player's block on that ground: the same site is refused.
        final BlockPos top = level.getHeightmapPos(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                site.hut()).below();
        final var before = level.getBlockState(top);
        level.setBlockAndUpdate(top, net.minecraft.world.level.block.Blocks.COBBLESTONE.defaultBlockState());
        report.check("a player's block on the ground: refused", MayorSites.test(level, site.hut().getX(),
                site.hut().getZ(), print, java.util.List.of(), land, false) == null, "");
        level.setBlockAndUpdate(top, before);

        // A pond for the fisherman's rod is not a harbour (4.4).
        final BlockPos pond = top.offset(0, 0, 0);
        final int already = MayorSites.openWater(level, pond, MayorSites.OPEN_WATER_REACH);
        final java.util.Map<BlockPos, net.minecraft.world.level.block.state.BlockState> dug = new java.util.HashMap<>();
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dy = 0; dy >= -1; dy--) {
                    final BlockPos at = pond.offset(dx, dy, dz);
                    dug.put(at, level.getBlockState(at));
                    level.setBlock(at, net.minecraft.world.level.block.Blocks.WATER.defaultBlockState(), 2);
                }
            }
        }
        try {
            report.check("a dug pond is one the fisherman can fish", MayorSites.pondNear(level, pond), "");
            final int added = MayorSites.openWater(level, pond, MayorSites.OPEN_WATER_REACH) - already;
            report.check("but it is not open water", added < MayorSites.OPEN_WATER_MIN, "added=" + added);
            // Whether the fisherman is sited then depends on the water the village already has.
            final java.util.List<MayorSites.Footprint> fisher = ColonyIntegration.mayorFootprints(ref, MayorPlan.FISHERMAN);
            final MayorSites.Site shore = fisher == null ? null : MayorSites.find(level, working, fisher, land, true);
            if (already < MayorSites.OPEN_WATER_MIN) {
                report.check("so no fisherman's hut is sited by it", fisher != null && shore == null, "");
            } else {
                report.check("the village is by open water: the fisherman's hut faces it", shore != null
                        && MayorSites.openWater(level, shore.hut(), MayorSites.OPEN_WATER_REACH) >= MayorSites.OPEN_WATER_MIN,
                        "already=" + already + " site=" + (shore == null ? null : shore.hut().toShortString()));
            }
        } finally {
            dug.forEach((at, state) -> level.setBlock(at, state, 2));
        }

        // Placing it: its item in the Town Hall, then the hut goes down and the colony takes it.
        final net.minecraft.world.item.Item item = ColonyIntegration.hutItemForTest(type);
        report.check("no hut item in the Town Hall: asked for, not placed", !ColonyIntegration.mayorHutItemReady(ref, type), "");
        report.check("one put there, as a courier would",
                item != null && ColonyIntegration.stockTownHallForTest(ref, new net.minecraft.world.item.ItemStack(item)), "");
        report.check("then it is ready", ColonyIntegration.mayorHutItemReady(ref, type), "");
        final String refused = ColonyIntegration.mayorPlace(ref, type, site.hut(), site.rotation());
        report.check("the hut is placed", refused == null, "refused=" + refused);
        report.equal("the colony has it, at level 0", 0, ColonyIntegration.buildingLevelAt(ref, site.hut()));
        report.check("and its item was used", !ColonyIntegration.mayorHutItemReady(ref, type), "");
        final MayorPlan.Census after = ColonyIntegration.mayorCensus(ref);
        report.check("the next think would ask for it to be built", after != null && MayorPlan.next(after, key -> false)
                instanceof MayorPlan.Waiting, after == null ? "" : MayorPlan.next(after, key -> false).describe());

        // TEACHING (slice 8): a Blacksmith and a Sawmill, placed the same way, are taught as a
        // player teaches. Minecolonies' Blacksmith does not know iron tools of its own, nor its
        // Sawmill wooden ones.
        final BlockPos smith = placeFor(server, level, ref, working, "minecolonies:blacksmith");
        final BlockPos mill = placeFor(server, level, ref, working, "minecolonies:sawmill");
        if (!report.check("a blacksmith and a sawmill placed for teaching", smith != null && mill != null,
                "smith=" + smith + " mill=" + mill)) {
            return;
        }
        final net.minecraft.world.item.Item pick = net.minecraft.world.item.Items.IRON_PICKAXE;
        report.check("the blacksmith does not know iron pickaxes of its own", !ColonyIntegration.mayorKnows(ref, smith, pick), "");
        report.equal("it is taught them", "TAUGHT", ColonyIntegration.mayorTeach(ref, smith, pick));
        report.check("and then knows them", ColonyIntegration.mayorKnows(ref, smith, pick), "");
        report.equal("taught again: it knows already", "KNOWN", ColonyIntegration.mayorTeach(ref, smith, pick));
        report.equal("iron armour too", "TAUGHT",
                ColonyIntegration.mayorTeach(ref, smith, net.minecraft.world.item.Items.IRON_CHESTPLATE));
        report.equal("the sawmill is taught wooden pickaxes", "TAUGHT",
                ColonyIntegration.mayorTeach(ref, mill, net.minecraft.world.item.Items.WOODEN_PICKAXE));
        report.equal("but not iron ones: not its trade", "CANNOT", ColonyIntegration.mayorTeach(ref, mill, pick));

        // RESEARCH (slice 9): a University (its level set by hand: the rig has no builders). The
        // first locked hut on the list with a research it can start is the Hospital (stamina, one
        // carrot). The cost is asked for at the University; with it there, the research begins.
        final BlockPos school = placeFor(server, level, ref, working, "minecolonies:university");
        if (!report.check("a university placed", school != null, "footprints="
                + ColonyIntegration.mayorFootprints(ref, "minecolonies:university"))
                || !report.check("and raised to level 1", ColonyIntegration.setLevelForTest(ref, school, 1), "")) {
            return;
        }
        final String first = ColonyIntegration.mayorResearch(ref, MayorPlan.types());
        report.check("short of the cost, it asks for it at the University", first != null && first.startsWith("asked")
                && ColonyIntegration.askedForTest(ref, school, net.minecraft.world.item.Items.CARROT), "did=" + first);
        report.check("and starts nothing yet", ColonyIntegration.researchingForTest(ref) == null, "");
        report.check("the carrot delivered, as a courier would", ColonyIntegration.stockForTest(ref, school,
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.CARROT)), "");
        final String second = ColonyIntegration.mayorResearch(ref, MayorPlan.types());
        report.equal("then the research begins, paid from the University", "minecolonies:civilian/stamina",
                ColonyIntegration.researchingForTest(ref));
        report.check("one at a time", ColonyIntegration.mayorResearch(ref, MayorPlan.types()) == null, "did=" + second);
    }

    // Places a new `type` hut for the test, as the mayor would, and returns where. Null if it could not.
    @org.jetbrains.annotations.Nullable
    private static BlockPos placeFor(MinecraftServer server, ServerLevel level, ColonyIntegration.ColonyRef ref,
            MayorPlan.Census working, String type) {
        final MayorPlan.Census now = ColonyIntegration.mayorCensus(ref);
        final java.util.List<MayorSites.Footprint> prints = ColonyIntegration.mayorFootprints(ref, type);
        final net.minecraft.world.item.Item item = ColonyIntegration.hutItemForTest(type);
        if (now == null || prints == null || item == null) {
            return null;
        }
        final MayorPlan.Census census = new MayorPlan.Census(working.huts(), 0, 0, null, java.util.Map.of(),
                now.townHall(), now.occupied());
        final MayorSites.Site site = MayorSites.find(level, census, prints, Mayor.land(server, ref), false);
        if (site == null || !ColonyIntegration.stockTownHallForTest(ref, new net.minecraft.world.item.ItemStack(item))) {
            return null;
        }
        return ColonyIntegration.mayorPlace(ref, type, site.hut(), site.rotation()) == null ? site.hut() : null;
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        if (!ColonyIntegration.isAvailable()) {
            report.skip("Minecolonies is not loaded (run the rig with -Pcolonies)");
            return;
        }
        if (net.neoforged.fml.loading.FMLEnvironment.production) {
            report.skip("places a whole village, which cannot be put back; development runs only");
            return;
        }
        final ServerLevel level = server.overworld();
        final Map<BlockPos, ColonyIntegration.Dormant> village = StandingVillageScenario.place(source, level, SITES);
        if (village == null) {
            report.skip("no village could be placed");
            return;
        }
        final SettlementData data = SettlementData.get(server);
        ColonyIntegration.ColonyRef ref = null;
        try {
            StandingColonies.pass(server, (l, p) -> true);
            final BlockPos hall = village.entrySet().stream()
                    .filter(entry -> entry.getValue() == ColonyIntegration.Dormant.TOWN_HALL)
                    .map(Map.Entry::getKey).findFirst().orElseThrow();
            ref = ColonyIntegration.colonyAt(server, level.dimension(), hall);
            if (!report.check("the village woke as a colony", ref != null, "")) {
                return;
            }
            TestFixtures.rememberColony(level, ref.id());
            final Settlement record = data.byId(SettlementData.idForColony(ref));
            if (!report.check("it is on our books", record != null, "")) {
                return;
            }

            report.check("nobody owns it, so the mayor runs it", Mayor.runs(ref, record), "");
            final ServerPlayer stranger = net.neoforged.neoforge.common.util.FakePlayerFactory.get(level,
                    new GameProfile(UUID.randomUUID(), "theetest_stranger"));
            report.equal("and nobody can switch it off", Mayor.Change.NO_OWNER,
                    Mayor.setPuppet(server, stranger, ref, false));

            final MayorPlan.Census census = ColonyIntegration.mayorCensus(ref);
            if (!report.check("it reads the village", census != null, "")) {
                return;
            }
            report.equal("every hut", village.size(), census.huts().size());
            report.equal("its town hall", hall, census.townHall());
            report.check("and the builder's hut", census.huts().stream().anyMatch(h -> MayorPlan.BUILDER.equals(h.type())),
                    "types=" + census.huts().stream().map(MayorPlan.Hut::type).toList());

            sites(server, level, ref, census, report);

            report.check("nobody real is in it", !ColonyIntegration.mayorPresent(ref), "");
            final MayorPlan.Step first = Mayor.think(server, ref, record);
            report.check("asked anyway, it thinks: with nobody in the builder's hut it waits",
                    first instanceof MayorPlan.Waiting || first instanceof MayorPlan.Busy, first.describe());

            // Asked for as a player's click asks, Minecolonies refuses: no builder is at work (the
            // village has no citizens yet), the same refusal a player would get.
            final BlockPos builder = census.huts().stream().filter(h -> MayorPlan.BUILDER.equals(h.type()))
                    .map(MayorPlan.Hut::pos).findFirst().orElseThrow();
            report.check("with no builder at work, Minecolonies refuses the upgrade, as for a player",
                    !ColonyIntegration.mayorRequestUpgrade(ref, builder), "");
            // A project under way, as an owner's own would be.
            report.check("a project under way", ColonyIntegration.addWorkOrderForTest(ref, builder),
                    "project=" + ColonyIntegration.mayorProject(ref));
            report.equal("and the mayor starts nothing", MayorPlan.Busy.class, Mayor.think(server, ref, record).getClass());

            final ServerPlayer mayor = net.neoforged.neoforge.common.util.FakePlayerFactory.get(level,
                    new GameProfile(UUID.randomUUID(), "theetest_mayor"));
            record.mayor().setEnabled(true);
            report.equal("a volunteer takes it over", StandingColonies.Result.OK,
                    StandingColonies.volunteer(server, mayor, ref));
            report.check("the puppet goes off; the volunteer is the mayor", !Mayor.runs(ref, record)
                    && !record.mayor().enabled(), "");
            report.equal("a stranger cannot switch it on", Mayor.Change.NOT_THE_OWNER,
                    Mayor.setPuppet(server, stranger, ref, true));
            report.equal("nor set its budget", Mayor.Change.NOT_THE_OWNER, Mayor.setBudget(server, stranger, ref, 10L));
            report.equal("the owner can", Mayor.Change.OK, Mayor.setPuppet(server, mayor, ref, true));
            report.equal("and set the budget", Mayor.Change.OK, Mayor.setBudget(server, mayor, ref, 900L));
            report.check("switched on, it runs, within that budget", Mayor.runs(ref, record)
                    && Mayor.budget(record) == 900L, "budget=" + Mayor.budget(record));
            // What the Mayor page in the Town Hall window is sent (slice 10; the page itself is client-only).
            final com.thee.the_e.mayor.MayorNetwork.Status page = com.thee.the_e.mayor.MayorNetwork.status(server, mayor,
                    hall, "");
            report.check("the Mayor page shows the owner it is on, at 900 a day, and theirs to change", page.on()
                    && page.mine() && !page.unowned() && page.budget() == 900L, page.toString());
            report.check("a stranger sees it, but not as theirs", !com.thee.the_e.mayor.MayorNetwork.status(server,
                    stranger, hall, "").mine(), "");
            // #134: and its temperament, the one rolled from its id, on a line of its own.
            final com.thee.the_e.mayor.MayorNetwork.Mood mood = com.thee.the_e.mayor.MayorNetwork.mood(server, mayor, hall);
            report.check("the Mayor page is told the colony's temperament", mood != null && mood.line().equals(
                    "Temperament: " + com.thee.the_e.mayor.Temperament.roll(record.id()).describe()),
                    String.valueOf(mood));
            // The owner chooses it instead (the user's ruling, 2026-12-15); a stranger cannot.
            final com.thee.the_e.mayor.Temperament rolledOne = Mayor.temperament(record);
            final com.thee.the_e.mayor.Temperament other = rolledOne.next();
            report.equal("a stranger cannot choose its temperament", Mayor.Change.NOT_THE_OWNER,
                    Mayor.setTemperament(server, stranger, ref, other));
            report.equal("the owner can", Mayor.Change.OK, Mayor.setTemperament(server, mayor, ref, other));
            final com.thee.the_e.mayor.MayorNetwork.Mood chosenMood = com.thee.the_e.mayor.MayorNetwork.mood(server,
                    mayor, hall);
            report.check("and the Mayor page shows the one chosen", Mayor.temperament(record) == other
                    && chosenMood != null && chosenMood.line().equals("Temperament: " + other.describe()),
                    String.valueOf(chosenMood));
            Mayor.setTemperament(server, mayor, ref, rolledOne);
            // The daily budget (slice 7): what the network charges it as a buyer, owner's orders aside.
            report.check("within its budget it may buy", !com.thee.the_e.mayor.MayorBudget.refuses(server, data, record, 900L), "");
            report.check("past it, not", com.thee.the_e.mayor.MayorBudget.refuses(server, data, record, 901L), "");
            com.thee.the_e.mayor.MayorBudget.charged(server, data, record, 600L);
            report.check("what it spent today counts", com.thee.the_e.mayor.MayorBudget.refuses(server, data, record, 301L)
                    && !com.thee.the_e.mayor.MayorBudget.refuses(server, data, record, 300L), "spent="
                    + record.mayor().spentOn(com.thee.the_e.mayor.MayorBudget.day(server)));
            report.check("the owner's own orders are never held to it (Q5)", !com.thee.the_e.mayor.MayorBudget.ownerOrders(
                    () -> com.thee.the_e.mayor.MayorBudget.refuses(server, data, record, 5000L)), "");
            // Selling (Q7): a puppet colony keeps two stacks, and sells its fisherman's catch too.
            report.check("a puppet colony keeps less back, and sells fish",
                    com.thee.the_e.colony.station.StationService.autoReserve(true) == 128
                            && com.thee.the_e.colony.station.StationService.autoReserve(false) == 256
                            && com.thee.the_e.colony.station.StationService.autoExportable(net.minecraft.world.item.Items.COD, true)
                            && !com.thee.the_e.colony.station.StationService.autoExportable(net.minecraft.world.item.Items.COD, false)
                            && com.thee.the_e.colony.station.StationService.autoExportable(net.minecraft.world.item.Items.COBBLESTONE, false),
                    "");
            // #134: the temperament shades it.
            report.check("a trader keeps one stack back, other mayors two, a player's colony four",
                    com.thee.the_e.colony.station.StationService.autoReserve(true, com.thee.the_e.mayor.Temperament.TRADER) == 64
                            && com.thee.the_e.colony.station.StationService.autoReserve(true, com.thee.the_e.mayor.Temperament.BUILDER) == 128
                            && com.thee.the_e.colony.station.StationService.autoReserve(false, null) == 256, "");
            report.check("a fisher sells its catch first, a farmer its crops, a scholar neither",
                    com.thee.the_e.colony.station.StationService.favoured(net.minecraft.world.item.Items.COD, com.thee.the_e.mayor.Temperament.FISHER)
                            && !com.thee.the_e.colony.station.StationService.favoured(net.minecraft.world.item.Items.COD, com.thee.the_e.mayor.Temperament.FARMER)
                            && com.thee.the_e.colony.station.StationService.favoured(net.minecraft.world.item.Items.WHEAT, com.thee.the_e.mayor.Temperament.FARMER)
                            && !com.thee.the_e.colony.station.StationService.favoured(net.minecraft.world.item.Items.WHEAT, com.thee.the_e.mayor.Temperament.SCHOLAR),
                    "");
            Mayor.setPuppet(server, mayor, ref, false);
            report.check("switched off, nothing is capped", !com.thee.the_e.mayor.MayorBudget.refuses(server, data, record, 5000L), "");
            Mayor.setPuppet(server, mayor, ref, true);
            report.equal("a puppeted colony is still its owner's: nobody else can volunteer",
                    StandingColonies.Result.HAS_A_MAYOR, StandingColonies.volunteer(server, stranger, ref));
        } finally {
            if (ref != null) {
                data.remove(SettlementData.idForColony(ref));
            }
            StandingColonies.clear();
        }
    }
}
