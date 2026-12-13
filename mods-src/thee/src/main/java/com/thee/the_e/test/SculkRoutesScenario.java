package com.thee.the_e.test;

import java.util.List;

import com.thee.the_e.caravan.CaravanService;
import com.thee.the_e.caravan.RoadRoute;
import com.thee.the_e.caravan.TradeNetwork;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.sculk.SculkData;
import com.thee.the_e.sculk.SculkRoutes;
import com.thee.the_e.sculk.SculkSwitch;
import com.thee.the_e.sculk.SculkTerrain;
import com.thee.the_e.settlement.Claims;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

// THE SCULK AND WHAT PEOPLE BUILT (thee 1.68.0), with the Sculk on.
//
// Two colonies 320 blocks apart on a straight road, and a city of the Sculk woken half way:
//   - the road is open before the city wakes, and while it holds no ground
//   - once it holds the ground the road crosses, the road is cut and the trade network has no
//     link between the two
//   - with the Sculk switched off the same city cuts nothing
//   - a city grown over one of the colonies does not cut the road inside that colony's borders
//   - the road opens again when the city is gone
// A railway is a network, so there it is a question of whether any way round is left
// (thee 1.69.0), asked of a made-up network of four stops: the direct line and a loop round.
// And on claimed ground the Sculk plants nothing, where the same ground unclaimed it does.
// And when a city's Heart is destroyed the sculk on the surface of its old ground goes back
// (thee 1.71.0): grass where it was open over dirt, the veins and catalysts gone, nothing while
// the city lives, nothing on a claim, and nothing deep down where the world's own sculk is.
final class SculkRoutesScenario {

    private static final int A_COLONY = -950_021;
    private static final int B_COLONY = -950_022;

    private SculkRoutesScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        final SettlementData data = SettlementData.get(server);
        final TestFixtures.Fixture aFix = TestFixtures.settlement(server, null, "CutA", 0, null, 0);
        final TestFixtures.Fixture bFix = TestFixtures.settlement(server, null, "CutB", 20, null, 0);
        if (aFix == null || bFix == null) {
            report.skip("settlement fixtures unavailable");
            return;
        }
        final Settlement a = aFix.settlement();
        final Settlement b = bFix.settlement();
        final StationLedger la = station(data, a, A_COLONY);
        final StationLedger lb = station(data, b, B_COLONY);
        RoadRoute.harnessRoad(a, b);
        TradeNetwork.invalidate();
        final SculkData sculk = SculkData.get(server);
        final BlockPos half = new BlockPos((a.center().getX() + b.center().getX()) / 2, a.center().getY(),
                (a.center().getZ() + b.center().getZ()) / 2);
        try {
            roads(server, data, report, a, b, sculk, half);
            network(server, data, report, a, b, sculk, half);
            claims(server, report, sculk);
            recession(server, report, sculk);
        } finally {
            sculk.remove(a.dimension(), half);
            sculk.remove(a.dimension(), a.center());
            Claims.setTestCover(null);
            RoadRoute.clearHarnessRoads();
            TradeNetwork.invalidate();
            for (StationLedger ledger : List.of(la, lb)) {
                List.copyOf(ledger.stations()).forEach(ledger::removeStation);
                ledger.bindSettlement(null);
            }
        }
    }

    private static void roads(MinecraftServer server, SettlementData data, TheeTest.Report report, Settlement a,
            Settlement b, SculkData sculk, BlockPos half) {
        final var config = MarketData.config().sculk();
        final long now = server.overworld().getGameTime();
        report.check("the Sculk is on for this scenario", SculkSwitch.enabled(), "");
        report.check("and as shipped it pays no bounty", !MarketData.config().sculk().bounty(), "");
        report.check("the road is open to begin with", CaravanService.caravanRoute(server, data, a, b) != null, "");

        sculk.force(a.dimension(), half, Math.max(0L, config.massFor(1) - 1L), now);
        report.check("a city that holds no ground cuts nothing",
                CaravanService.caravanRoute(server, data, a, b) != null, "mass=" + (config.massFor(1) - 1L));

        sculk.force(a.dimension(), half, config.massFor(1), now);
        TradeNetwork.invalidate();
        report.check("a city holding the ground the road crosses cuts it",
                CaravanService.caravanRoute(server, data, a, b) == null, "radius=" + config.radiusFor(1) + " chunks");
        report.check("from either end", CaravanService.caravanRoute(server, data, b, a) == null, "");
        report.check("and the trade network has no way between the two",
                TradeNetwork.path(server, data, a, b) == null, "path=" + TradeNetwork.path(server, data, a, b));
        final List<SculkRoutes.Cut> cuts = SculkRoutes.cuts(server, data).stream()
                .filter(cut -> (cut.a() == a && cut.b() == b) || (cut.a() == b && cut.b() == a)).toList();
        report.check("and it is in what the maps are sent, with where the city is",
                com.thee.the_e.sculk.SculkMapNetwork.current(server).cuts().stream().anyMatch(cut -> cut.mode() == 0
                        && cut.cityX() == half.getX() && cut.cityZ() == half.getZ() && cut.stage() == 1), "");
        report.check("the cut is listed once, as a road, against the city that made it",
                cuts.size() == 1 && cuts.get(0).mode() == 0 && cuts.get(0).city().pos().equals(half),
                "cuts=" + cuts.size());

        SculkSwitch.with(false, () -> report.check("with the Sculk off the same city cuts nothing",
                CaravanService.caravanRoute(server, data, a, b) != null, ""));

        sculk.remove(a.dimension(), half);
        TradeNetwork.invalidate();
        report.check("nothing between them is listed as cut any more", SculkRoutes.cuts(server, data).stream()
                .noneMatch(cut -> cut.a() == a || cut.b() == a), "");
        report.check("the road opens again when the city is gone",
                CaravanService.caravanRoute(server, data, a, b) != null
                        && TradeNetwork.path(server, data, a, b) != null, "");

        // A city one chunk from A: its square lies over A and stops short of the open road
        // beyond A's borders only if stage 1 reaches less than the 48 blocks a fixture claims.
        sculk.force(a.dimension(), a.center(), config.massFor(1), now);
        final boolean reachesPastTheBorder = config.radiusFor(1) * 16 + 15 > 48;
        report.equal("a city over a colony cuts the road only where it leaves the colony's borders",
                reachesPastTheBorder, CaravanService.caravanRoute(server, data, a, b) == null);
        sculk.remove(a.dimension(), a.center());
    }

    // Four stops: A and B at the colonies, joined by the straight line through the half-way
    // point, and by a loop that goes 400 blocks north round it. And a fifth leg through a portal,
    // which no Sculk can hold.
    private static void network(MinecraftServer server, SettlementData data, TheeTest.Report report, Settlement a,
            Settlement b, SculkData sculk, BlockPos half) {
        final var config = MarketData.config().sculk();
        final long now = server.overworld().getGameTime();
        final var dim = a.dimension();
        final double ax = a.center().getX();
        final double az = a.center().getZ();
        final double bx = b.center().getX();
        final double bz = b.center().getZ();
        final double loopZ = az - 16.0D * (config.radiusFor(1) + 25);
        final java.util.function.Function<String, List<SculkRoutes.Leg<String>>> straight = at -> switch (at) {
            case "A" -> List.of(new SculkRoutes.Leg<>("B", dim, ax, az, bx, bz));
            case "B" -> List.of(new SculkRoutes.Leg<>("A", dim, bx, bz, ax, az));
            default -> List.of();
        };
        final java.util.function.Function<String, List<SculkRoutes.Leg<String>>> looped = at -> switch (at) {
            case "A" -> List.of(new SculkRoutes.Leg<>("B", dim, ax, az, bx, bz),
                    new SculkRoutes.Leg<>("N1", dim, ax, az, ax, loopZ));
            case "N1" -> List.of(new SculkRoutes.Leg<>("N2", dim, ax, loopZ, bx, loopZ));
            case "N2" -> List.of(new SculkRoutes.Leg<>("B", dim, bx, loopZ, bx, bz));
            default -> List.of();
        };
        final java.util.function.Function<String, List<SculkRoutes.Leg<String>>> portal = at -> switch (at) {
            case "A" -> List.of(new SculkRoutes.Leg<>("B", null, ax, az, bx, bz));
            default -> List.of();
        };
        report.check("a line with no Sculk on it is open",
                SculkRoutes.open(server, data, "test|clear", now, List.of("A"), "B"::equals, straight), "");
        sculk.force(dim, half, config.massFor(1), now);
        report.check("a single line the Sculk holds is cut",
                !SculkRoutes.open(server, data, "test|straight", now, List.of("A"), "B"::equals, straight), "");
        report.check("and the city in the way is named",
                half.equals(java.util.Optional.ofNullable(SculkRoutes.blocker(server, data, List.of("A"),
                        "B"::equals, straight)).map(city -> city.pos()).orElse(null)), "");
        report.check("a network that never joined its ends is not blamed on the Sculk",
                SculkRoutes.blocker(server, data, List.of("N1"), "A"::equals, looped) == null, "");
        report.check("a network with a way round it is not",
                SculkRoutes.open(server, data, "test|looped", now, List.of("A"), "B"::equals, looped),
                "loop at z=" + loopZ);
        report.check("nor is a line that goes through a portal",
                SculkRoutes.open(server, data, "test|portal", now, List.of("A"), "B"::equals, portal), "");
        sculk.remove(dim, half);
        report.check("and the single line opens when the city is gone, without waiting",
                SculkRoutes.open(server, data, "test|straight", now, List.of("A"), "B"::equals, straight), "");
    }

    private static void claims(MinecraftServer server, TheeTest.Report report, SculkData sculk) {
        final ServerLevel level = server.overworld();
        final ChunkPos spawn = new ChunkPos(level.getSharedSpawnPos());
        final ChunkPos centre = new ChunkPos(spawn.x + 8, spawn.z + 8);
        final int radius = 3;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                level.getChunk(centre.x + dx, centre.z + dz);
            }
        }
        final BlockPos city = centre.getMiddleBlockPosition(64);
        sculk.force(level.dimension(), city, MarketData.config().sculk().massFor(1), level.getGameTime());
        try {
            Claims.setTestCover(pos -> true);
            report.equal("the Sculk plants nothing on claimed ground", 0, SculkTerrain.plantNow(level, centre, radius));
            Claims.setTestCover(null);
            final int planted = SculkTerrain.plantNow(level, centre, radius);
            report.check("where the same ground unclaimed it does", planted > 0,
                    "planted=" + planted + " (0 can also mean no catalyst site or no plantable ground in these "
                            + (2 * radius + 1) * (2 * radius + 1) + " chunks, or a run that planted them already)");
        } finally {
            Claims.setTestCover(null);
            sculk.remove(level.dimension(), city);
            // Take the catalysts back out, so the next run finds the same bare ground this one did.
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    final ChunkPos chunk = new ChunkPos(centre.x + dx, centre.z + dz);
                    for (int x = chunk.getMinBlockX(); x <= chunk.getMaxBlockX(); x++) {
                        for (int z = chunk.getMinBlockZ(); z <= chunk.getMaxBlockZ(); z++) {
                            final BlockPos top = new BlockPos(x, level.getHeight(
                                    net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1, z);
                            if (level.getBlockState(top).is(net.minecraft.world.level.block.Blocks.SCULK_CATALYST)) {
                                level.removeBlock(top, false);
                            }
                        }
                    }
                }
            }
        }
    }

    private static void recession(MinecraftServer server, TheeTest.Report report, SculkData sculk) {
        final ServerLevel level = server.overworld();
        final ChunkPos spawn = new ChunkPos(level.getSharedSpawnPos());
        final ChunkPos chunk = new ChunkPos(spawn.x - 9, spawn.z - 9);
        level.getChunk(chunk.x, chunk.z);
        final int x = chunk.getMiddleBlockX();
        final int z = chunk.getMiddleBlockZ();
        // A little platform well above the ground, so what is under the sculk is known: dirt
        // with sculk on it and a vein on that, open to the sky; and one sculk block far below it.
        final int y = Math.min(level.getMaxBuildHeight() - 6,
                level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, x, z) + 30);
        final BlockPos dirt = new BlockPos(x, y, z);
        final BlockPos turned = dirt.above();
        final BlockPos vein = turned.above();
        final BlockPos catalyst = new BlockPos(x + 2, y + 1, z);
        // Twenty blocks under the real ground of its own column, where the band does not reach.
        final BlockPos deep = new BlockPos(x + 4, level.getHeight(
                net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE, x + 4, z) - 20, z);
        // Sculk the deposit rule (#118) picks out, and sculk it passes over, at the same height in
        // the same chunk, away from the row above. Found by asking the rule, so the test does not
        // depend on the world's seed.
        final List<BlockPos> picked = new java.util.ArrayList<>();
        final List<BlockPos> passed = new java.util.ArrayList<>();
        for (int dx = chunk.getMinBlockX(); dx <= chunk.getMaxBlockX(); dx++) {
            for (int dz = chunk.getMinBlockZ(); dz <= chunk.getMaxBlockZ(); dz++) {
                if (Math.abs(dz - z) <= 1 || picked.size() == 2 && passed.size() == 3) {
                    continue;
                }
                final BlockPos at = new BlockPos(dx, y + 1, dz);
                final boolean leaves = com.thee.the_e.sculk.SculkDeposits.at(level.getSeed(), at);
                if (leaves && picked.size() < 2) {
                    picked.add(at);
                } else if (!leaves && passed.size() < 3) {
                    passed.add(at);
                }
            }
        }
        final java.util.Map<BlockPos, net.minecraft.world.level.block.state.BlockState> before = new java.util.LinkedHashMap<>();
        final List<BlockPos> touched = new java.util.ArrayList<>(List.of(dirt, turned, vein, catalyst.below(), catalyst, deep));
        for (BlockPos pos : picked) {
            touched.add(pos);
            touched.add(pos.below());
        }
        for (BlockPos pos : passed) {
            touched.add(pos);
            touched.add(pos.below());
            touched.add(pos.above());
        }
        for (BlockPos pos : touched) {
            before.putIfAbsent(pos, level.getBlockState(pos));
        }
        final BlockPos city = chunk.getMiddleBlockPosition(-40);
        try {
            level.setBlock(dirt, net.minecraft.world.level.block.Blocks.DIRT.defaultBlockState(), 3);
            level.setBlock(turned, net.minecraft.world.level.block.Blocks.SCULK.defaultBlockState(), 3);
            level.setBlock(vein, net.minecraft.world.level.block.Blocks.SCULK_VEIN.defaultBlockState(), 3);
            level.setBlock(catalyst.below(), net.minecraft.world.level.block.Blocks.DIRT.defaultBlockState(), 3);
            level.setBlock(catalyst, net.minecraft.world.level.block.Blocks.SCULK_CATALYST.defaultBlockState(), 3);
            level.setBlock(deep, net.minecraft.world.level.block.Blocks.SCULK.defaultBlockState(), 3);
            for (BlockPos pos : picked) {
                level.setBlock(pos.below(), net.minecraft.world.level.block.Blocks.DIRT.defaultBlockState(), 3);
                level.setBlock(pos, net.minecraft.world.level.block.Blocks.SCULK.defaultBlockState(), 3);
            }
            for (BlockPos pos : passed) {
                level.setBlock(pos.below(), net.minecraft.world.level.block.Blocks.DIRT.defaultBlockState(), 3);
                level.setBlock(pos, net.minecraft.world.level.block.Blocks.SCULK.defaultBlockState(), 3);
            }
            // The first two open to the sky, with a vein on one; the third under a roof.
            level.setBlock(passed.get(0).above(), net.minecraft.world.level.block.Blocks.SCULK_VEIN.defaultBlockState(), 3);
            level.setBlock(passed.get(2).above(), net.minecraft.world.level.block.Blocks.STONE.defaultBlockState(), 3);

            final var node = sculk.force(level.dimension(), city, MarketData.config().sculk().massFor(1),
                    level.getGameTime());
            report.check("ground a living city holds is not abandoned",
                    !com.thee.the_e.sculk.SculkRecession.abandoned(sculk, level.dimension(), chunk), "");
            com.thee.the_e.sculk.SculkService.harnessKill(node);
            report.check("ground a dead city held is", com.thee.the_e.sculk.SculkRecession.abandoned(sculk,
                    level.dimension(), chunk), "peak=" + node.peakMass());

            Claims.setTestCover(pos -> true);
            report.equal("on a claim nothing goes back", 0, com.thee.the_e.sculk.SculkRecession.recede(level, chunk));
            Claims.setTestCover(null);
            final int changed = com.thee.the_e.sculk.SculkRecession.recede(level, chunk);
            report.check("off a claim it does", changed >= 3, "changed=" + changed);
            report.check("sculk open to the sky over dirt comes back as grass",
                    level.getBlockState(turned).is(com.thee.the_e.sculk.SculkDeposits.at(level.getSeed(), turned)
                            ? com.thee.the_e.sculk.SculkDeposits.BLOCK.get()
                            : net.minecraft.world.level.block.Blocks.GRASS_BLOCK),
                    "now=" + level.getBlockState(turned));
            report.check("the sculk the deposit rule picks comes back as a deposit", picked.size() == 2
                    && picked.stream().allMatch(pos -> level.getBlockState(pos).is(com.thee.the_e.sculk.SculkDeposits.BLOCK.get())),
                    "picked=" + picked.stream().map(level::getBlockState).toList());
            report.check("the sculk it passes over does not, and comes back as grass where open", passed.size() == 3
                    && passed.subList(0, 2).stream().allMatch(pos -> level.getBlockState(pos).is(net.minecraft.world.level.block.Blocks.GRASS_BLOCK)),
                    "passed=" + passed.stream().map(level::getBlockState).toList());
            report.check("and as dirt under a roof", passed.size() == 3
                    && level.getBlockState(passed.get(2)).is(net.minecraft.world.level.block.Blocks.DIRT),
                    "now=" + (passed.size() == 3 ? level.getBlockState(passed.get(2)) : "none"));
            if (!picked.isEmpty()) {
                final var pickaxe = new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.IRON_PICKAXE);
                final var drops = net.minecraft.world.level.block.Block.getDrops(level.getBlockState(picked.get(0)), level,
                        picked.get(0), null, null, pickaxe);
                report.check("a deposit mined with an iron pickaxe gives Sculk Crystals", !drops.isEmpty()
                        && drops.stream().allMatch(stack -> stack.is(com.thee.the_e.sculk.SculkDeposits.CRYSTAL.get())),
                        "drops=" + drops);
            }
            report.check("the vein and the catalyst are gone", level.getBlockState(vein).isAir()
                    && level.getBlockState(catalyst).isAir(), "vein=" + level.getBlockState(vein) + " catalyst="
                    + level.getBlockState(catalyst));
            report.check("sculk far below the surface is left alone",
                    level.getBlockState(deep).is(net.minecraft.world.level.block.Blocks.SCULK), "");
            report.equal("and a second pass finds nothing to do", 0,
                    com.thee.the_e.sculk.SculkRecession.recede(level, chunk));
        } finally {
            Claims.setTestCover(null);
            sculk.remove(level.dimension(), city);
            before.forEach((pos, state) -> level.setBlock(pos, state, 3));
        }
    }

    private static StationLedger station(SettlementData data, Settlement settlement, int colony) {
        final StationLedger ledger = data.ledgerForColonyOrCreate(colony, settlement.dimension());
        ledger.addStation(settlement.center());
        ledger.bindSettlement(settlement.id());
        return ledger;
    }
}
