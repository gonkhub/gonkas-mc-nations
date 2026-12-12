package com.thee.the_e.test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.thee.the_e.caravan.Caravan;
import com.thee.the_e.caravan.CaravanJob;
import com.thee.the_e.caravan.CaravanService;
import com.thee.the_e.caravan.Counter;
import com.thee.the_e.caravan.OrderBook;
import com.thee.the_e.caravan.RoadRoute;
import com.thee.the_e.caravan.Shipment;
import com.thee.the_e.caravan.TradeNetwork;
import com.thee.the_e.caravan.TradeNetworkData;
import com.thee.the_e.colony.ColonyDemand;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.market.Economy;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.market.PricingEngine;
import com.thee.the_e.outpost.Outpost;
import com.thee.the_e.outpost.OutpostData;
import com.thee.the_e.outpost.Outposts;
import com.thee.the_e.settlement.Claims;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.stock.StationOrder;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

// THE OUTPOST (thee 1.72.0, gonkhub/gonkas-mc-nations#116), with money on.
//
// No player is needed for any of this, which is why the rules live in Outposts and OutpostData
// rather than in the event that calls them:
//   - the first outpost is free and each one after costs a step more
//   - an outpost may not stand in a colony, within the spacing of one, or within it of another
//     outpost, and may stand beyond it
//   - the claim is the chunk the block is in and two chunks every way, and no further
//   - that ground counts as claimed: fire is kept off it, and the Sculk keeps its distance
//   - an explosion breaks nothing inside it and still breaks what is outside
//   - the owner and the people they name may build there, and nobody else
//   - taking the block out of the world ends the outpost
//   - an outpost survives a save
//   - a new colony is held to the same spacing, from colonies and from outposts
//
// AND IT TRADES LIKE A COLONY, BY HAND. An outpost P beside a road colony B signed out into open
// country, and colony C beyond B (bare ledgers, as CounterScenario and TradeNetworkScenario do it;
// B's signs are synthetic chains, RoadRoute.harnessSigns):
//   - founding one makes a settlement its owner holds, with a station where the block stands
//   - it is paid no founding grant and does not use up its owner's
//   - the owner shelves plain goods for sale, and only at an outpost
//   - BEING NEAR A ROAD IS ENOUGH: a signposted road passing within range of the block joins it
//     to the colonies that can walk that road, from either end, and to no other outpost
//   - THE COLONY'S CREW COMES FOR THEM: goods B buys are fetched by B's crew, out and back, on
//     B's food; B pays no freight; the crew is home when it arrives; the outpost is paid into
//     its own bank, less the market fee
//   - a colony further off buys through B, whose crew fetches the first leg the same way
//   - it asks for nothing but what its owner orders, and an order is sold to it by the nearest
//     colony that has the goods, out of its bank
//   - goods that came for the owner are not for sale, and are collected before anything that is
//   - its counter is shut until its owner sets a budget, then buys out of its bank, and no sale
//     at it makes new money
//   - losing the block takes the settlement, the station and its place on the network with it
// What needs a body in the world - a stranger's pickaxe, a piston, a bucket, a Mechanical Broker
// doing the shelving - is not covered here. Nor is the trade scan choosing these sales by itself:
// it runs by town hall level, and the rig has no Minecolonies to give a colony one.
final class OutpostScenario {

    private static final int B_COLONY = -950_021;
    private static final int C_COLONY = -950_022;
    // A colony that exists only as an end of a sign chain.
    private static final int D_COLONY = -950_023;
    // On every name this scenario invents, so TestFixtures.cleanUp finds a settlement that a run
    // which died half way left behind.
    private static final String OWNER_NAME = TestFixtures.TAG + "Tester";

    private OutpostScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        final ServerLevel level = server.overworld();
        final OutpostData data = OutpostData.get(server);
        sweep(server, data);
        final TestFixtures.Fixture fixture = TestFixtures.settlement(server, null, "Outpost", 0, null, 0);
        if (fixture == null) {
            report.skip("settlement fixtures unavailable");
            return;
        }
        final Settlement colony = fixture.settlement();
        final var config = MarketData.config().claims();
        final int spacing = config.outpostSpacingBlocks();
        final int radius = OutpostData.radiusChunks();
        final UUID owner = UUID.randomUUID();
        final UUID friend = UUID.randomUUID();
        final UUID stranger = UUID.randomUUID();
        final var dim = level.dimension();
        // Well clear of the fixture colony and of anything a run before this one left.
        final BlockPos spawn = level.getSharedSpawnPos();
        final BlockPos first = new BlockPos(spawn.getX() + 4 * spacing, Math.min(level.getMaxBuildHeight() - 12, 200),
                spawn.getZ() + 4 * spacing);
        final List<Outpost> made = new ArrayList<>();
        final Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        try {
            // ---- the price ----
            report.equal("a player's first outpost is free", 0L, Outposts.price(server, owner));
            final Outposts.Check clear = Outposts.check(server, owner, dim, first);
            if (!report.check("open country far from everything takes one", clear.ok(), "check=" + clear)) {
                return;
            }
            final Outpost one = Outposts.found(server, owner, OWNER_NAME, dim, first);
            made.add(one);
            report.equal("the second costs one step", config.outpostPriceStep(), Outposts.price(server, owner));
            final Outpost two = Outposts.found(server, owner, OWNER_NAME, dim, first.offset(4 * spacing, 0, 0));
            made.add(two);
            report.equal("the third costs two", 2L * config.outpostPriceStep(), Outposts.price(server, owner));
            report.equal("and somebody else's first is still free", 0L, Outposts.price(server, stranger));

            // ---- spacing ----
            report.equal("another outpost inside the spacing is refused", Outposts.Refusal.NEAR_AN_OUTPOST,
                    Outposts.check(server, stranger, dim, first.offset(spacing - 12, 0, 0)).refusal());
            report.check("one beyond it is not", Outposts.check(server, stranger, dim, first.offset(0, 0, spacing + 12)).ok(),
                    "");
            // The fixture colony is a bare settlement record. Those stand in for colonies only
            // while Minecolonies is absent; with it in the rig (-Pcolonies) the rules ask the real
            // colony list, which has nothing at this spot, so the three checks that need a colony
            // there are left to the rig without it.
            final boolean standIns = !ColonyIntegration.isAvailable();
            if (!standIns) {
                report.check("NOTE: colony-spacing checks need the rig without Minecolonies", true, "");
            }
            if (standIns) {
                report.equal("an outpost in a colony is refused", Outposts.Refusal.IN_A_COLONY,
                        Outposts.check(server, stranger, dim, colony.center()).refusal());
                report.equal("and one within the spacing of its borders", Outposts.Refusal.NEAR_A_COLONY, Outposts
                        .check(server, stranger, dim, colony.center().offset(0, 0, -(48 + spacing - 12))).refusal());
            }
            report.check("and one beyond that is not",
                    Outposts.check(server, stranger, dim, colony.center().offset(0, 0, -(48 + spacing + 12))).ok(), "");
            report.check("the nearest outpost can be asked for", Outposts.within(server, dim, first.offset(30, 0, 0),
                    spacing) == data.byId(one.id()), "");

            // ---- the same rule for a new colony ----
            final int claim = MarketData.config().tiers().radiusFor(1) * 16 + 8;
            report.check("a colony may not be founded beside an outpost",
                    Outposts.refuseColony(server, dim, first.offset(claim + spacing - 12, 0, 0)) != null, "");
            if (standIns) {
                report.check("or with its borders inside the spacing of another colony's", Outposts.refuseColony(
                        server, dim, colony.center().offset(48 + claim + spacing - 12, 0, 0)) != null, "");
            }
            report.check("and may be founded beyond both", Outposts.refuseColony(server, dim,
                    colony.center().offset(48 + claim + spacing + 12, 0, 0)) == null, "said: "
                            + Outposts.refuseColony(server, dim, colony.center().offset(48 + claim + spacing + 12, 0, 0)));

            // ---- the claim ----
            final int cx = first.getX() >> 4;
            final int cz = first.getZ() >> 4;
            report.check("the claim reaches " + radius + " chunks every way",
                    data.covering(dim, cx + radius, cz - radius) != null && data.covering(dim, cx - radius, cz + radius) != null,
                    "");
            report.check("and no further", data.covering(dim, cx + radius + 1, cz) == null
                    && data.covering(dim, cx, cz - radius - 1) == null, "");
            report.check("it is claimed ground", Claims.covers(level, first) && Claims.fireproof(level, first), "");
            report.check("which the Sculk keeps a chunk away from",
                    Claims.near(level, first.offset((radius + 1) * 16, 0, 0), 16)
                            && !Claims.near(level, first.offset((radius + 3) * 16, 0, 0), 16), "");
            report.check("not in another dimension", data.covering(Level.NETHER, first) == null, "");

            // ---- who may build ----
            report.check("the owner may build there and a stranger may not",
                    one.welcomes(owner) && !one.welcomes(stranger), "");
            data.put(one.withTrusted(List.of(friend)));
            report.check("somebody the owner names may", data.byId(one.id()).welcomes(friend)
                    && !data.byId(one.id()).welcomes(stranger), "");

            // ---- an explosion ----
            final BlockPos inside = first.offset(6, 0, 0);
            final BlockPos outside = first.offset((radius + 2) * 16, 0, 0);
            for (BlockPos pos : List.of(inside, outside, first)) {
                before.put(pos, level.getBlockState(pos));
            }
            level.setBlock(inside, Blocks.GLASS.defaultBlockState(), 3);
            level.setBlock(outside, Blocks.GLASS.defaultBlockState(), 3);
            level.explode(null, inside.getX() + 1.5D, inside.getY() + 0.5D, inside.getZ() + 0.5D, 4.0F,
                    Level.ExplosionInteraction.TNT);
            level.explode(null, outside.getX() + 1.5D, outside.getY() + 0.5D, outside.getZ() + 0.5D, 4.0F,
                    Level.ExplosionInteraction.TNT);
            report.check("an explosion breaks nothing inside the claim", level.getBlockState(inside).is(Blocks.GLASS),
                    "inside=" + level.getBlockState(inside));
            report.check("and still breaks what is outside it", !level.getBlockState(outside).is(Blocks.GLASS),
                    "outside=" + level.getBlockState(outside));

            // ---- the block ----
            level.setBlock(first, Outposts.BLOCK.get().defaultBlockState(), 3);
            report.check("the outpost is where its block is", data.at(dim, first) != null, "");
            level.removeBlock(first, false);
            report.check("and taking the block out of the world ends it", data.at(dim, first) == null
                    && data.covering(dim, cx, cz) == null, "");
            report.check("its settlement with it", SettlementData.get(server).byId(one.id()) == null, "");
            report.equal("so the owner's next one costs a step less", config.outpostPriceStep(),
                    Outposts.price(server, owner));

            // ---- a save ----
            final Outpost kept = new Outpost(UUID.randomUUID(), owner, "Tester", dim, first, 42L, List.of(friend));
            final Outpost back = Outpost.CODEC.encodeStart(NbtOps.INSTANCE, kept).result()
                    .flatMap(tag -> Outpost.CODEC.parse(NbtOps.INSTANCE, tag).result()).orElse(null);
            report.equal("an outpost survives a save", kept, back);

            // ---- trade ----
            trade(server, report, two, owner);
            report.equal("and its owner holds none now", 0L, Outposts.price(server, owner));
        } finally {
            // Through lost(), as the block going would: found() made a settlement and a station
            // for each, and those have to go too.
            for (Outpost outpost : made) {
                Outposts.lost(server, outpost.dimension(), outpost.pos());
                data.remove(outpost.id());
            }
            before.forEach((pos, state) -> level.setBlock(pos, state, 3));
        }
    }

    // The trading half, on the one outpost still standing.
    private static void trade(MinecraftServer server, TheeTest.Report report, Outpost outpost, UUID owner) {
        final SettlementData settlements = SettlementData.get(server);
        final Settlement post = settlements.byId(outpost.id());
        final StationLedger shelf = settlements.ledgerForSettlement(outpost.id());
        if (!report.check("founding an outpost makes a settlement its owner holds",
                post != null && post.owner().filter(owner::equals).isPresent(), "settlement=" + post)) {
            return;
        }
        if (!report.check("with a station where its block stands and no colony behind it",
                shelf != null && shelf.isOutpost() && shelf.stations().equals(List.of(outpost.pos()))
                        && settlements.hasStation(post) && Outposts.isOutpost(server, post.id()),
                "ledger=" + (shelf == null ? "none" : shelf.describe()))) {
            return;
        }
        report.check("under a name no other outpost has", post.name().startsWith(OWNER_NAME)
                && settlements.all().stream().filter(s -> s.name().equalsIgnoreCase(post.name())).count() == 1L,
                "name=" + post.name());

        // Past the spots the spacing checks above measured from, and made only now, after them.
        final TestFixtures.Fixture bFix = TestFixtures.settlement(server, null, "OutB", -20, null, 0);
        final TestFixtures.Fixture cFix = TestFixtures.settlement(server, null, "OutC", -40, null, 0);
        if (bFix == null || cFix == null) {
            report.check("fixture colonies were created", false, "settlement fixtures unavailable");
            return;
        }
        final Settlement b = bFix.settlement();
        final Settlement c = cFix.settlement();
        final StationLedger lb = station(settlements, b, B_COLONY);
        final StationLedger lc = station(settlements, c, C_COLONY);
        empty(settlements, lb, false);
        empty(settlements, lc, false);
        Outpost second = null;
        try {
            // ---- a road ----
            final BlockPos at = outpost.pos();
            final var dim = post.dimension();
            final int range = MarketData.config().claims().outpostRoadRange();
            report.check("an outpost with no road near it is on none",
                    RoadRoute.find(server, settlements, b, post) == null
                            && TradeNetwork.path(server, settlements, post, b) == null, "");
            // B's signs run out into open country and stop: a road nobody finished, passing 40
            // blocks off the outpost's block. B and C are joined by a harness road (the rig has no
            // Minecolonies to connect two colonies), which is not a sign chain C could follow.
            final ColonyIntegration.Road spur = new ColonyIntegration.Road(dim, "test spur",
                    List.of(b.center(), at.offset(-300, 0, 40), at.offset(300, 0, 40)), B_COLONY, 0);
            RoadRoute.harnessSigns(List.of(spur));
            RoadRoute.harnessRoad(b, c);
            TradeNetwork.invalidate();
            final List<BlockPos> out = RoadRoute.find(server, settlements, b, post);
            report.check("a signposted road passing 40 blocks off joins it to the colony whose road it is",
                    out != null && out.equals(List.of(b.center(), at.offset(-300, 0, 40), at.offset(0, 0, 40), at)),
                    "route=" + out);
            final List<BlockPos> home = RoadRoute.find(server, settlements, post, b);
            report.check("and the way back is the same road", out != null && home != null
                    && home.size() == out.size() && home.get(0).equals(at)
                    && home.get(home.size() - 1).equals(b.center()), "route=" + home);
            report.check("inside the range it is on the road and outside it is not",
                    RoadRoute.outpostWalk(List.of(spur), dim, B_COLONY, at.offset(0, 0, 40 - range + 2), range) != null
                            && RoadRoute.outpostWalk(List.of(spur), dim, B_COLONY, at.offset(0, 0, 38 - range), range)
                                    == null, "range=" + range);
            report.check("a colony with no road to that one is not joined",
                    RoadRoute.find(server, settlements, c, post) == null, "");
            final ColonyIntegration.Road through = new ColonyIntegration.Road(dim, "test road", List.of(b.center(),
                    at.offset(-300, 0, 40), at.offset(300, 0, 40), c.center()), B_COLONY, C_COLONY);
            final List<BlockPos> fromB = RoadRoute.outpostWalk(List.of(through), dim, B_COLONY, at, range);
            final List<BlockPos> fromC = RoadRoute.outpostWalk(List.of(through), dim, C_COLONY, at, range);
            report.check("a finished road is walked from the end the crew lives at",
                    fromB != null && fromB.get(0).equals(b.center()) && !fromB.contains(c.center())
                            && fromC != null && fromC.get(0).equals(c.center()) && !fromC.contains(b.center()),
                    "fromB=" + fromB + " fromC=" + fromC);
            final BlockPos far = b.center().offset(0, 0, 900);
            final List<BlockPos> fromD = RoadRoute.outpostWalk(List.of(spur, new ColonyIntegration.Road(dim,
                    "test road", List.of(far, b.center()), D_COLONY, B_COLONY)), dim, D_COLONY, at, range);
            // Minecolonies has to agree the two colonies are connected, and these two are only
            // numbers: checked where it is absent and answers yes to everything.
            if (!ColonyIntegration.isAvailable()) {
                report.check("a colony joined to that road by one of its own walks both",
                        fromD != null && fromD.get(0).equals(far) && fromD.contains(b.center()), "fromD=" + fromD);
            }
            second = Outposts.found(server, owner, OWNER_NAME, dim, at.offset(200, 0, 0));
            final Settlement other = settlements.byId(second.id());
            report.check("two outposts on one road have no road between them",
                    other != null && RoadRoute.find(server, settlements, b, other) != null
                            && RoadRoute.find(server, settlements, post, other) == null
                            && RoadRoute.find(server, settlements, other, post) == null, "");
            Outposts.lost(server, second.dimension(), second.pos());

            trading(server, report, settlements, outpost, post, shelf, b, c, lc, owner);
        } finally {
            if (second != null) {
                Outposts.lost(server, second.dimension(), second.pos());
                OutpostData.get(server).remove(second.id());
            }
            RoadRoute.clearHarnessRoads();
            TradeNetwork.invalidate();
            ColonyDemand.clearTestWants();
            Counter.clearMemo();
            final java.util.Set<UUID> ours = java.util.Set.of(outpost.id(), b.id(), c.id());
            for (CaravanJob job : List.copyOf(settlements.stagingJobs())) {
                if (ours.contains(job.originId())) {
                    settlements.removeStagingJob(job);
                }
            }
            for (Caravan caravan : List.copyOf(settlements.caravans())) {
                if (ours.contains(caravan.originId()) || ours.contains(caravan.destinationId())) {
                    settlements.removeCaravan(caravan);
                }
            }
            final TradeNetworkData network = TradeNetworkData.get(server);
            for (Shipment shipment : List.copyOf(network.shipments())) {
                if (ours.contains(shipment.buyerId())) {
                    TradeNetwork.lost(server, shipment.id(), shipment.remaining(), "test cleanup");
                }
            }
            empty(settlements, lb, true);
            empty(settlements, lc, true);
            // An outpost's ledger is never handed out again, so what this run left on it would
            // sit in the save for good.
            empty(settlements, shelf, true);
        }
    }

    private static void trading(MinecraftServer server, TheeTest.Report report, SettlementData settlements,
            Outpost outpost, Settlement post, StationLedger shelf, Settlement b, Settlement c, StationLedger lc,
            UUID owner) {
        final long now = server.overworld().getGameTime();
        final TradeNetworkData network = TradeNetworkData.get(server);
        final Item bricks = Items.STONE_BRICKS;
        final Item cobble = Items.COBBLESTONE;

        // ---- the founding grant ----
        final long grant = MarketData.config().economy().foundingGrant();
        for (Settlement s : List.of(post, b, c)) {
            s.addTreasury(-s.treasury());
        }
        Economy.grantFounders(server, settlements);
        report.equal("an outpost is paid no founding grant", 0L, post.treasury());
        report.check("and does not use up its owner's", !network.isPlayerGranted(owner), "");
        b.setOwner(owner);
        Economy.grantFounders(server, settlements);
        report.equal("which a colony of theirs still gets", grant, b.treasury());
        for (Settlement s : List.of(b, c)) {
            s.addTreasury(50_000L - s.treasury());
        }

        // ---- the shelf ----
        final SimpleContainer pack = new SimpleContainer(9);
        pack.setItem(0, new ItemStack(bricks, 64));
        pack.setItem(1, new ItemStack(bricks, 36));
        final ItemStack named = new ItemStack(bricks, 10);
        named.set(DataComponents.CUSTOM_NAME, Component.literal("keepsake"));
        pack.setItem(2, named);
        report.check("a new outpost holds nothing", Outposts.empty(server, outpost), "");
        report.equal("its owner shelves 100 stone bricks", 100, Outposts.shelve(server, post, pack, bricks, 1_000));
        report.check("out of the pack, all but the stack with a name on it",
                pack.getItem(0).isEmpty() && pack.getItem(1).isEmpty() && pack.getItem(2).getCount() == 10,
                "pack=" + pack);
        report.equal("they are on the outpost's shelf", 100, settlements.stock(post).count(bricks));
        report.equal("every one of them for sale", 100, CaravanService.doorstepSurplus(server, post, bricks).amount());
        report.check("so it is not empty any more", !Outposts.empty(server, outpost), "");
        pack.setItem(0, new ItemStack(bricks, 10));
        report.check("a colony's station is nobody's to shelve at",
                Outposts.shelve(server, b, pack, bricks, 10) == 0 && pack.getItem(0).getCount() == 10, "");
        pack.setItem(0, ItemStack.EMPTY);

        // ---- on the network ----
        final List<Settlement> path = TradeNetwork.path(server, settlements, post, c);
        if (!report.check("a road puts it on the network: it reaches C through B",
                path != null && path.size() == 3 && path.get(1) == b, "path=" + names(path))) {
            return;
        }

        // ---- the colony's crew comes for them ----
        final double feeRate = MarketData.config().economy().marketFee();
        ColonyDemand.setTestWants(b.id(), List.of(want(bricks, 20)));
        Counter.clearMemo();
        final PricingEngine.Quote price = PricingEngine.quote(server, b, bricks, 20,
                PricingEngine.Direction.SELL_TO_SETTLEMENT);
        final long bBefore = b.treasury();
        final long postAtFirst = post.treasury();
        final CaravanService.Dispatch fetched = CaravanService.stageDirect(server, settlements, b, post, b, bricks,
                20, now);
        if (!report.check("the colony on its road buys 20", fetched.ok() && fetched.shipped() == 20 && price != null,
                "result=" + fetched.result())) {
            return;
        }
        final long first = Math.round(price.total());
        report.equal("for the price of the goods alone: no freight on a haul it runs itself", first,
                bBefore - b.treasury());
        report.equal("the outpost's shelf is asked for no food", 0,
                CaravanService.provisionShortfall(settlements, post.id()));
        report.check("the colony's station is", CaravanService.provisionShortfall(settlements, b.id()) > 0, "");
        settlements.stock(b).deposit(Items.BREAD, 512);
        final Caravan crew = setOut(server, settlements, post, b, now);
        if (!report.check("fed, the colony's crew sets out", crew != null,
                "jobs=" + settlements.stagingJobs().size())) {
            return;
        }
        report.check("for the outpost and home again", crew.returnLeg() && crew.route().size() >= 5
                && crew.route().get(0).equals(b.center()) && crew.route().contains(post.center())
                && crew.route().get(crew.route().size() - 1).equals(b.center()), "route=" + crew.route());
        report.check("on the colony's food", settlements.stock(b).count(Items.BREAD) < 512, "");
        report.equal("with the outpost not paid yet", postAtFirst, post.treasury());
        report.check("it comes home with the bricks", CaravanService.harnessArrive(server, crew, now), "");
        report.equal("onto the colony's shelf", 20, settlements.stock(b).count(bricks));
        final long firstPaid = post.treasury() - postAtFirst;
        report.check("and the outpost is paid into its own bank, less the market fee",
                first > 0L && firstPaid >= first - Math.round(first * feeRate) && firstPaid < first * 2L,
                "paid=" + firstPaid + " goods=" + first);
        report.check("the crew is home, and nobody sets out again",
                settlements.caravansTouching(b.id()).isEmpty() && settlements.caravansTouching(post.id()).isEmpty(),
                "caravans=" + settlements.caravans().size());

        // ---- a colony further off buys through B ----
        ColonyDemand.setTestWants(c.id(), List.of(want(bricks, 60)));
        Counter.clearMemo();
        final long postBefore = post.treasury();
        final long cBefore = c.treasury();
        final long bMid = b.treasury();
        final CaravanService.Dispatch sale = TradeNetwork.stageRouted(server, settlements, path, bricks, 60, now);
        final Shipment sold = latest(network, c, bricks);
        if (!report.check("a colony beyond that one buys 60 through it",
                sale.ok() && sale.shipped() == 60 && sold != null, "result=" + sale.result())) {
            return;
        }
        final long goods = sold.payment();
        report.equal("they come off the shelf at once", 20, settlements.stock(post).count(bricks));
        report.equal("and off what is for sale", 20, CaravanService.doorstepSurplus(server, post, bricks).amount());
        report.equal("with no freight, the first leg being fetched", 0L, sold.freight());
        report.equal("C pays the goods and B's fee", cBefore - (goods + sold.feeEach()), c.treasury());
        report.equal("and the outpost is not paid yet", postBefore, post.treasury());
        final Caravan legCrew = setOut(server, settlements, post, b, now);
        if (!report.check("B's crew fetches the first leg, out and home", legCrew != null && legCrew.returnLeg()
                && legCrew.shipmentId().isPresent(), "jobs=" + settlements.stagingJobs().size())) {
            return;
        }
        report.check("and brings it in", CaravanService.harnessArrive(server, legCrew, now), "");
        report.equal("B earns its fee for passing it on", bMid + sold.feeEach(), b.treasury());
        report.check("with no crew sent back out to the outpost", settlements.caravansTouching(post.id()).isEmpty(),
                "caravans=" + settlements.caravans().size());
        if (!carry(server, report, settlements, sold, List.of(b, c), bricks, 60, now)) {
            return;
        }
        report.equal("C's station holds them", 60, settlements.stock(c).count(bricks));
        final long marketFee = Math.round(goods * feeRate);
        final long paid = post.treasury() - postBefore;
        report.check("and the outpost is paid for those too",
                goods > 0L && paid >= goods - marketFee && paid < goods * 2L,
                "paid=" + paid + " goods=" + goods + " fee=" + marketFee);

        // ---- its owner orders ----
        lc.setQuota(cobble, 200);
        settlements.stock(c).deposit(cobble, 200);
        report.check("an outpost asks for nothing on its own", ColonyDemand.wants(server, post).isEmpty(),
                "wants=" + ColonyDemand.wants(server, post).size());
        shelf.addOrder(StationOrder.create(cobble, 48, 0L, now));
        final List<ColonyIntegration.Want> asked = ColonyDemand.wants(server, post);
        report.check("what its owner orders is what it asks for",
                asked.size() == 1 && asked.get(0).count() == 48 && asked.get(0).wants(cobble), "wants=" + asked.size());
        post.addTreasury(-post.treasury());
        OrderBook.tick(server, settlements, now);
        report.check("an order it cannot pay for waits", latest(network, post, cobble) == null
                && settlements.stock(c).count(cobble) == 200, "status=" + status(post, cobble));
        post.addTreasury(20_000L);
        final long bank = post.treasury();
        OrderBook.tick(server, settlements, now);
        final Shipment coming = latest(network, post, cobble);
        if (!report.check("with money in its bank the order is sold to it by the colony that has the goods",
                coming != null && coming.sellerId().equals(c.id()), "status=" + status(post, cobble))) {
            return;
        }
        report.equal("all 48 are on their way", 48, settlements.inboundCargo(post.id(), cobble));
        report.equal("paid for out of the outpost's bank",
                bank - (coming.payment() + coming.freight() + coming.feeEach()), post.treasury());
        OrderBook.tick(server, settlements, now);
        report.equal("and are not ordered twice", 48, settlements.inboundCargo(post.id(), cobble));
        if (!carry(server, report, settlements, coming, List.of(c, b, post), cobble, 48, now)) {
            return;
        }
        report.equal("the outpost's shelf holds them", 48, settlements.stock(post).count(cobble));
        report.check("which closes the order", shelf.orders().isEmpty(), "orders=" + shelf.orders().size());
        report.equal("goods that came for the owner are not for sale", 0,
                CaravanService.doorstepSurplus(server, post, cobble).amount());

        // ---- collecting ----
        pack.setItem(0, new ItemStack(cobble, 20));
        report.equal("the owner shelves 20 cobblestone of their own beside them", 20,
                Outposts.shelve(server, post, pack, cobble, 20));
        final SimpleContainer chest = new SimpleContainer(1);
        report.equal("and collects the delivery", 48, Outposts.collect(server, post, chest, cobble, 48));
        report.equal("into the container", 48, chest.countItem(cobble));
        report.equal("with what was shelved for sale left on the market", 20,
                CaravanService.doorstepSurplus(server, post, cobble).amount());
        report.equal("a container with room for 16 more takes 16", 16,
                Outposts.collect(server, post, chest, cobble, 1_000));
        report.equal("off what was for sale, there being nothing else", 4,
                CaravanService.doorstepSurplus(server, post, cobble).amount());
        report.check("and a full one takes nothing", Outposts.collect(server, post, chest, cobble, 1_000) == 0
                && settlements.stock(post).count(cobble) == 4, "");

        // ---- its counter ----
        final long till = post.treasury();
        report.equal("an outpost's counter is shut until its owner opens it", Counter.Result.CLOSED,
                Counter.quote(server, settlements, post, bricks, 64, now, true).result());
        shelf.setCounterBudget(1_000L);
        // Half of what is sold is on order, which at a colony would make new money for a stranger.
        shelf.addOrder(StationOrder.create(bricks, 32, 0L, now));
        pack.setItem(0, new ItemStack(bricks, 64));
        final int shelved = settlements.stock(post).count(bricks);
        final int forSale = CaravanService.doorstepSurplus(server, post, bricks).amount();
        final long[] purse = {0L};
        final Counter.Sale walkUp = Counter.sell(server, settlements, post, pack, spurs -> {
            purse[0] += spurs;
            return 0L;
        }, bricks, 64, now, true);
        if (report.check("with a budget set, a passer-by sells to it", walkUp.ok() && walkUp.moved() > 0,
                "result=" + walkUp.result())) {
            report.equal("out of the outpost's bank", till - walkUp.spurs(), post.treasury());
            report.equal("and off the day's budget", 1_000L - walkUp.spurs(),
                    Counter.budgetLeft(post, shelf, now));
            report.check("for the price alone: no sale at an outpost makes new money",
                    walkUp.minted() == 0L && purse[0] == walkUp.spurs(), "minted=" + walkUp.minted());
            report.equal("what it bought is on its shelf", shelved + walkUp.moved(),
                    settlements.stock(post).count(bricks));
            int stillOrdered = 0;
            for (StationOrder order : shelf.orders()) {
                stillOrdered += order.item() == bricks ? order.remaining() : 0;
            }
            report.check("the first of it filled the owner's order", stillOrdered < 32, "left on order=" + stillOrdered);
            report.equal("and the rest is for sale like anything shelved",
                    forSale + walkUp.moved() - (32 - stillOrdered),
                    CaravanService.doorstepSurplus(server, post, bricks).amount());
        }
        shelf.setCounterBudget(0L);
        report.equal("and a budget of nothing shuts it again", Counter.Result.CLOSED,
                Counter.quote(server, settlements, post, bricks, 64, now).result());

        // ---- the block goes ----
        report.check("an outpost with goods and money is not empty", !Outposts.empty(server, outpost), "");
        Outposts.lost(server, outpost.dimension(), outpost.pos());
        report.check("losing the block ends the outpost and its settlement",
                OutpostData.get(server).byId(outpost.id()) == null && settlements.byId(post.id()) == null, "");
        report.check("and its station", !shelf.hasStation() && settlements.ledgerForSettlement(post.id()) == null,
                "stations=" + shelf.stations());
        report.check("and its place on the network", TradeNetwork.path(server, settlements, c, post) == null
                && !TradeNetwork.reachable(server, settlements, b).contains(post),
                "reach=" + names(TradeNetwork.reachable(server, settlements, b)));
        report.check("and its claim", !Claims.covers(server.overworld(), outpost.pos()), "");
    }

    // Walks a routed sale down `route`, standing in for the caravans: each staged leg is taken
    // off the road and its goods handed to the next stop. False if a leg was never staged or the
    // buyer did not take the whole load.
    private static boolean carry(MinecraftServer server, TheeTest.Report report, SettlementData settlements,
            Shipment shipment, List<Settlement> route, Item item, int count, long now) {
        for (int i = 1; i < route.size(); i++) {
            final Settlement from = route.get(i - 1);
            final Settlement to = route.get(i);
            final CaravanJob leg = leg(settlements, from, to, shipment.id());
            if (!report.check("a caravan stages at " + plain(from) + " for " + plain(to), leg != null,
                    "jobs=" + settlements.stagingJobs().size())) {
                return false;
            }
            settlements.removeStagingJob(leg);
            final int taken = TradeNetwork.arrived(server, settlements, shipment.id(), to, item, count, now);
            if (!report.check(plain(to) + " takes all " + count, taken == count, "taken=" + taken)) {
                return false;
            }
        }
        return true;
    }

    // Runs the staging pass until a caravan carrying goods from `from` to `to` is on the road,
    // and returns it; null if none leaves. One ration is gathered a pass, as in play.
    private static Caravan setOut(MinecraftServer server, SettlementData settlements, Settlement from,
            Settlement to, long now) {
        for (int pass = 0; pass < 600; pass++) {
            CaravanService.harnessStaging(server, now);
            for (Caravan caravan : settlements.caravans()) {
                if (caravan.originId().equals(from.id()) && caravan.destinationId().equals(to.id())) {
                    return caravan;
                }
            }
        }
        return null;
    }

    // What a run that died half way left: outposts this scenario founded, and the settlements
    // that runs before 1.72.0's trading half left without their outposts.
    private static void sweep(MinecraftServer server, OutpostData data) {
        for (Outpost outpost : List.copyOf(data.all())) {
            if (outpost.ownerName().equals(OWNER_NAME) || outpost.ownerName().equals("Tester")) {
                Outposts.lost(server, outpost.dimension(), outpost.pos());
                data.remove(outpost.id());
            }
        }
        final SettlementData settlements = SettlementData.get(server);
        for (Settlement settlement : List.copyOf(settlements.all())) {
            if (settlement.name().startsWith("Tester's outpost") || settlement.name().startsWith(OWNER_NAME)) {
                final StationLedger ledger = settlements.ledgerForSettlement(settlement.id());
                if (ledger != null) {
                    empty(settlements, ledger, true);
                }
                settlements.remove(settlement.id());
            }
        }
        TradeNetwork.invalidate();
    }

    private static CaravanJob leg(SettlementData data, Settlement from, Settlement to, UUID shipment) {
        for (CaravanJob job : data.stagingJobs()) {
            if (job.originId().equals(from.id()) && job.destinationId().equals(to.id())
                    && job.shipmentId().map(shipment::equals).orElse(false)) {
                return job;
            }
        }
        return null;
    }

    private static Shipment latest(TradeNetworkData network, Settlement buyer, Item item) {
        Shipment found = null;
        for (Shipment s : network.shipments()) {
            if (s.buyerId().equals(buyer.id()) && s.item() == item) {
                found = s;
            }
        }
        return found;
    }

    private static String status(Settlement buyer, Item item) {
        final String[] status = OrderBook.status(buyer.id(), item);
        return status == null ? "none" : status[0];
    }

    private static ColonyIntegration.Want want(Item item, int count) {
        return new ColonyIntegration.Want(item, stack -> stack.is(item), count);
    }

    // A fixture's name without the harness's tag, for a check's wording.
    private static String plain(Settlement settlement) {
        final String name = settlement.name();
        return name.startsWith(TestFixtures.TAG) ? name.substring(TestFixtures.TAG.length()) : name;
    }

    private static String names(List<Settlement> list) {
        if (list == null) {
            return "none";
        }
        final StringBuilder out = new StringBuilder();
        for (Settlement s : list) {
            out.append(out.length() == 0 ? "" : " > ").append(s.name());
        }
        return out.toString();
    }

    private static StationLedger station(SettlementData data, Settlement settlement, int colony) {
        final StationLedger ledger = data.ledgerForColonyOrCreate(colony, settlement.dimension());
        ledger.addStation(settlement.center());
        ledger.bindSettlement(settlement.id());
        return ledger;
    }

    // Goods, quotas, orders and counter state out; with `unbind`, the frontages and the binding
    // too. Fixture ledgers are found again by colony id on the next run, so they are emptied going
    // in as well as coming out.
    private static void empty(SettlementData data, StationLedger ledger, boolean unbind) {
        for (var entry : Map.copyOf(ledger.goods()).entrySet()) {
            data.stockOf(ledger).withdraw(entry.getKey(), entry.getValue());
        }
        List.copyOf(ledger.quotas().keySet()).forEach(item -> ledger.setQuota(item, 0));
        List.copyOf(ledger.orders()).forEach(order -> ledger.cancelOrder(order.id()));
        ledger.setFetching(Map.of());
        ledger.setAutoExport(Map.of());
        ledger.clearCounter();
        if (unbind) {
            List.copyOf(ledger.stations()).forEach(ledger::removeStation);
            ledger.bindSettlement(null);
        }
    }
}
