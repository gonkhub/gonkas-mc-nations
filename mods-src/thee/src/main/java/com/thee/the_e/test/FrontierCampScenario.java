package com.thee.the_e.test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.thee.the_e.caravan.RoadRoute;
import com.thee.the_e.caravan.TradeNetwork;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.gazette.Gazette;
import com.thee.the_e.gazette.GazetteData;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.outpost.FrontierCampNetwork;
import com.thee.the_e.outpost.Outpost;
import com.thee.the_e.outpost.OutpostData;
import com.thee.the_e.outpost.Outposts;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;

// FRONTIER CAMPS (thee 1.73.0, gonkhub/gonkas-mc-nations#130).
//
// On outposts founded far apart in the overworld, past the first frontier line and inside it:
//   - a camp does not raise the price of its owner's next outpost; a near outpost still does,
//     and a camp placed after a near one costs what any outpost would
//   - a camp is on a road from frontier_camp_road_range away, a near outpost from
//     outpost_road_range: a road 150 blocks off joins the camp and not the near one
//   - the same spot in the nether is no camp
//   - everybody's map is sent the camp, with its distance, and not the near outpost
//   - the Gazette's line for a new camp says how far out it went up
// The map drawing and a real colony's crew walking the longer road are not covered: the rig has
// no client and no Minecolonies. The road is checked through RoadRoute.outpostWalk, with the
// range RoadRoute.outpostRoad itself asks Outposts.roadRange for.
final class FrontierCampScenario {

    private static final String OWNER_NAME = TestFixtures.TAG + "Camper";
    private static final int B_COLONY = -950_031;

    private FrontierCampScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        final OutpostData data = OutpostData.get(server);
        sweep(server, data);
        final var config = MarketData.config().claims();
        final int line = config.frontierCampDistance();
        if (line <= 0) {
            report.skip("frontier camps are switched off (claims.frontier_camp_distance <= 0)");
            return;
        }
        final int spacing = config.outpostSpacingBlocks();
        final long step = config.outpostPriceStep();
        final UUID owner = UUID.randomUUID();
        final var dim = Level.OVERWORLD;
        final BlockPos farA = new BlockPos(line + 1_000, 120, 1_000);
        final BlockPos farB = farA.offset(0, 0, 4 * spacing);
        final BlockPos near = new BlockPos(line / 3, 120, line / 3);
        final BlockPos nearToo = near.offset(4 * spacing, 0, 0);
        final List<Outpost> made = new ArrayList<>();
        final GazetteData world = GazetteData.get(server);
        // The day keeps only so many foundings, and the rig's day may be full of earlier runs':
        // cleared for this run and put back after it.
        final List<GazetteData.Founding> alreadyToday = List.copyOf(world.today().founded());
        world.today().founded().clear();
        try {
            report.check("a spot past the line is a camp and one inside it is not",
                    Outposts.camp(dim, farA) && !Outposts.camp(dim, near), "line=" + line);
            report.check("measured from x=0, z=0: the line itself is a camp, a block short of it is not",
                    Outposts.camp(dim, new BlockPos(line, 64, 0)) && !Outposts.camp(dim, new BlockPos(line - 1, 64, 0)),
                    "");
            report.check("the same spot in the nether is no camp", !Outposts.camp(Level.NETHER, farA), "");

            // ---- the price ----
            report.equal("the first outpost is free", 0L, Outposts.price(server, owner));
            final Outpost campA = Outposts.found(server, owner, OWNER_NAME, dim, farA);
            made.add(campA);
            report.equal("a camp does not raise the price of the next one", 0L, Outposts.price(server, owner));
            final Outpost campB = Outposts.found(server, owner, OWNER_NAME, dim, farB);
            made.add(campB);
            report.equal("so a second camp costs what the first did, and the next still nothing", 0L,
                    Outposts.price(server, owner));
            final Outpost nearOne = Outposts.found(server, owner, OWNER_NAME, dim, near);
            made.add(nearOne);
            report.equal("a near outpost still raises it a step", step, Outposts.price(server, owner));
            final Outpost nearTwo = Outposts.found(server, owner, OWNER_NAME, dim, nearToo);
            made.add(nearTwo);
            report.equal("and two near ones two steps, whatever camps are held", 2L * step,
                    Outposts.price(server, owner));
            Outposts.lost(server, campA.dimension(), campA.pos());
            report.equal("taking a camp down changes nothing", 2L * step, Outposts.price(server, owner));

            // ---- the road ----
            final int campRange = Outposts.roadRange(dim, farB);
            final int nearRange = Outposts.roadRange(dim, near);
            report.equal("a camp reaches a road from frontier_camp_road_range",
                    Math.max(config.outpostRoadRange(), config.frontierCampRoadRange()), campRange);
            report.equal("a near outpost from outpost_road_range", config.outpostRoadRange(), nearRange);
            final ColonyIntegration.Road pastCamp = new ColonyIntegration.Road(dim, "test camp road",
                    List.of(farB.offset(-2_000, 0, 150), farB.offset(-300, 0, 150), farB.offset(300, 0, 150)),
                    B_COLONY, 0);
            final ColonyIntegration.Road pastNear = new ColonyIntegration.Road(dim, "test near road",
                    List.of(near.offset(-2_000, 0, 150), near.offset(-300, 0, 150), near.offset(300, 0, 150)),
                    B_COLONY, 0);
            report.check("a road 150 blocks off joins the camp",
                    RoadRoute.outpostWalk(List.of(pastCamp), dim, B_COLONY, farB, campRange) != null,
                    "range=" + campRange);
            report.check("and the same road 150 blocks off a near outpost does not",
                    RoadRoute.outpostWalk(List.of(pastNear), dim, B_COLONY, near, nearRange) == null,
                    "range=" + nearRange);

            // ---- the map ----
            final List<FrontierCampNetwork.Camp> camps = FrontierCampNetwork.current(server).camps();
            final Settlement campSettlement = SettlementData.get(server).byId(campB.id());
            final FrontierCampNetwork.Camp shown = camps.stream()
                    .filter(c -> c.x() == farB.getX() && c.z() == farB.getZ()).findFirst().orElse(null);
            report.check("everybody's map is sent the camp, under its trade-map name",
                    shown != null && campSettlement != null && shown.name().equals(campSettlement.name())
                            && shown.dimension().equals(dim.location().toString()),
                    "camps=" + camps);
            final int out = Outposts.distanceOut(farB);
            report.equal("labelled with how far out it is",
                    "Frontier camp — " + String.format(java.util.Locale.ROOT, "%,d", out / 100 * 100)
                            + " blocks out",
                    shown == null ? "" : shown.label());
            report.check("and not the near outpost, nor the camp that was taken down",
                    camps.stream().noneMatch(c -> (c.x() == near.getX() && c.z() == near.getZ())
                            || (c.x() == farA.getX() && c.z() == farA.getZ())), "camps=" + camps);

            // ---- the Gazette ----
            if (Gazette.enabled()) {
                final GazetteData.Founding founding = world.today().founded().stream()
                        .filter(f -> campSettlement != null && f.name().equals(campSettlement.name()))
                        .findFirst().orElse(null);
                report.check("founding a camp tells the Gazette how far out it went up",
                        founding != null && founding.outpost() && founding.camp() == out, "founding=" + founding);
                final Settlement nearSettlement = SettlementData.get(server).byId(nearOne.id());
                report.check("and a near outpost goes in as an outpost and nothing more",
                        world.today().founded().stream().anyMatch(f -> nearSettlement != null
                                && f.name().equals(nearSettlement.name()) && f.outpost() && f.camp() == 0), "");
            } else {
                report.check("NOTE: the Gazette is switched off; its hook is not checked", true, "");
            }
            final GazetteData paper = new GazetteData();
            paper.dawn(0L);
            paper.founded("Gonk's outpost", true, 34_250);
            paper.founded("Gonk's outpost 2", true, 0);
            final GazetteData.Day issue = paper.dawn(1L);
            final List<String> lines = issue == null ? List.of()
                    : Gazette.dispatch(issue).stream().map(Component::getString).toList();
            report.check("the dispatch says: A frontier camp went up 34,200 blocks out",
                    lines.stream().anyMatch(l -> l.contains("A frontier camp went up 34,200 blocks out: Gonk's outpost.")),
                    "lines=" + lines);
            report.check("and a near outpost still went up in the wilds",
                    lines.stream().anyMatch(l -> l.contains("Gonk's outpost 2 went up in the wilds.")), "lines=" + lines);
            report.check("the headline names the camp's distance", issue != null
                    && Gazette.headline(issue).getString().contains("a frontier camp went up 34,200 blocks out"),
                    issue == null ? "" : Gazette.headline(issue).getString());
            final GazetteData loaded = GazetteData.load(
                    paper.save(new net.minecraft.nbt.CompoundTag(), server.registryAccess()), server.registryAccess());
            final GazetteData.Founding kept = loaded.latest() == null || loaded.latest().founded().isEmpty() ? null
                    : loaded.latest().founded().get(0);
            report.check("and a camp's distance survives a save", kept != null && kept.camp() == 34_250,
                    "kept=" + kept);
        } finally {
            for (Outpost outpost : made) {
                Outposts.lost(server, outpost.dimension(), outpost.pos());
                data.remove(outpost.id());
            }
            // What found() told the world's Gazette, so the rig's next dawn does not print it.
            world.today().founded().clear();
            world.today().founded().addAll(alreadyToday);
            world.setDirty();
            TradeNetwork.invalidate();
        }
    }

    private static void sweep(MinecraftServer server, OutpostData data) {
        for (Outpost outpost : List.copyOf(data.all())) {
            if (outpost.ownerName().equals(OWNER_NAME)) {
                Outposts.lost(server, outpost.dimension(), outpost.pos());
                data.remove(outpost.id());
            }
        }
        final SettlementData settlements = SettlementData.get(server);
        for (Settlement settlement : List.copyOf(settlements.all())) {
            if (settlement.name().startsWith(OWNER_NAME)) {
                settlements.remove(settlement.id());
            }
        }
    }
}
