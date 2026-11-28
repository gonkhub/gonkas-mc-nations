package com.thee.the_e.test;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import com.thee.the_e.caravan.Caravan;
import com.thee.the_e.caravan.CaravanService;
import com.thee.the_e.caravan.presence.CaravanPorter;
import com.thee.the_e.caravan.presence.CaravanPorters;
import com.thee.the_e.caravan.presence.CaravanPresence;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

// `caravan-walls`: a porter walks a land route past walls and corners and never gets its
// face stuck in one (1.47.0).
//
// WHAT IT BUILDS. A stone course in the air above spawn, high enough that the heightmap is
// the course and nothing natural is in the way, with two routes:
//
//   A -> B, along +X. Settlement centres are block positions, so this route's Z is a whole
//   number: exactly a column edge, the shape that suffocated porters in play. Beside it: a
//   wall on the low side, an inside corner (a wall that turns away from the road), a low
//   ceiling the porter has to climb, and a wall on the high side that it never touches.
//
//   A -> C, diagonal. Crosses a column edge every block. Every column the porter's box
//   grazes but does not centre on gets a pillar, so every corner on the way is a hazard.
//
// WHAT IT CHECKS, pass by pass across each whole journey, at the real presence interval:
//
//   - CONTROL FIRST. With the 1.46.0 placement (centre column's height, unmoved x/z), how
//     many passes would have had the porter's eyes in a wall? This must be NONZERO, or the
//     course is not reproducing the bug and every check after it proves nothing.
//   - The real place() path stands the porter, then the porter is ticked for the whole
//     interval through the vanilla LivingEntity tick, which is where IN_WALL damage is
//     dealt. Health must not move and isInWall must never be true.
//   - Speed: travelTicks is exactly the old time / 2.5, and the porter's measured pace
//     agrees.
//
// NO RECORD IS FILED. The caravan used here is never added to SettlementData, so no arrival,
// ledger or payment path runs. This scenario is about the porter's body. caravan-transit
// covers the record, freight and imperial-supply cover the money.
final class CaravanWallsScenario {

    private static final int COURSE_HEIGHT_BELOW_TOP = 40;

    private CaravanWallsScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) throws Exception {
        final MinecraftServer server = source.getServer();
        final ServerLevel level = server.overworld();
        final SettlementData data = SettlementData.get(server);

        final BlockPos spawn = level.getSharedSpawnPos();
        final int x0 = spawn.getX();
        final int z0 = spawn.getZ();
        final int y0 = level.getMaxBuildHeight() - COURSE_HEIGHT_BELOW_TOP;

        final Settlement a = data.create(TestFixtures.TAG + "walls_a", level.dimension(),
                new BlockPos(x0, y0 + 1, z0));
        final Settlement b = data.create(TestFixtures.TAG + "walls_b", level.dimension(),
                new BlockPos(x0 + 48, y0 + 1, z0));
        final Settlement c = data.create(TestFixtures.TAG + "walls_c", level.dimension(),
                new BlockPos(x0 + 40, y0 + 1, z0 + 30));
        if (a == null || b == null || c == null) {
            report.skip("could not create three settlements");
            return;
        }

        // ---- speed ------------------------------------------------------------------
        final int distance = CaravanService.distanceBetween(a, b);
        final long now = CaravanService.travelTicks(a, b);
        final long before = 2400L + 20L * distance;
        report.equal("travelTicks is the new formula, 960 + 8/block", 960L + 8L * distance, now);
        report.check("exactly 2.5x faster than 1.46.0", before * 2L == now * 5L,
                "distance=" + distance + " before=" + before + " now=" + now);
        report.check("a mounted caravan is still faster than one on foot",
                CaravanService.mountedTicks(distance, 9.0D) < now, "");

        // ---- the course ---------------------------------------------------------------
        final List<BlockPos> walls = new ArrayList<>();
        // Low side of A -> B (z0 - 1): the column the porter's face used to sit in.
        for (int dx = 8; dx <= 18; dx++) {
            walls.add(new BlockPos(x0 + dx, 0, z0 - 1));
        }
        // An inside corner: along the road, then turning away from it.
        for (int dx = 28; dx <= 36; dx++) {
            walls.add(new BlockPos(x0 + dx, 0, z0 - 1));
        }
        for (int dz = 2; dz <= 4; dz++) {
            walls.add(new BlockPos(x0 + 36, 0, z0 - dz));
        }
        // High side (z0 + 1): the porter's box never reaches it. A wall it cannot touch must
        // not make anything worse.
        for (int dx = 40; dx <= 45; dx++) {
            walls.add(new BlockPos(x0 + dx, 0, z0 + 1));
        }
        // A low ceiling across the road, one block above the porter's feet.
        final List<BlockPos> ceiling = new ArrayList<>();
        for (int dx = 22; dx <= 25; dx++) {
            ceiling.add(new BlockPos(x0 + dx, y0 + 2, z0 - 1));
            ceiling.add(new BlockPos(x0 + dx, y0 + 2, z0));
        }
        // The diagonal: pillar every column the box grazes but does not centre on.
        final double half = CaravanPorters.PORTER.get().getDimensions().width() / 2.0D;
        // A column the line passes THROUGH is never pillared, or the route becomes a raised
        // wall the porter simply stands on top of and the course tests nothing (this
        // scenario's own first draft did exactly that, and its control check caught it).
        final Set<Long> diagonalCentres = new LinkedHashSet<>();
        final Set<Long> diagonalGrazed = new LinkedHashSet<>();
        for (int step = 0; step <= 4000; step++) {
            final double t = step / 4000.0D;
            final double x = x0 + 40 * t;
            final double z = z0 + 30 * t;
            diagonalCentres.add(BlockPos.asLong(Mth.floor(x), 0, Mth.floor(z)));
            for (int gx = Mth.floor(x - half); gx <= Mth.floor(x + half); gx++) {
                for (int gz = Mth.floor(z - half); gz <= Mth.floor(z + half); gz++) {
                    if (Math.abs(gx - x0) > 4 && Math.abs(gx - (x0 + 40)) > 4) {
                        diagonalGrazed.add(BlockPos.asLong(gx, 0, gz));
                    }
                }
            }
        }
        final Set<Long> diagonalPillars = new LinkedHashSet<>(diagonalGrazed);
        diagonalPillars.removeAll(diagonalCentres);
        for (long packed : diagonalPillars) {
            walls.add(BlockPos.of(packed));
        }

        // Floor under both routes, three blocks either side.
        for (int dx = -2; dx <= 50; dx++) {
            for (int dz = -5; dz <= 4; dz++) {
                put(level, new BlockPos(x0 + dx, y0, z0 + dz), Blocks.STONE.defaultBlockState());
            }
        }
        for (int step = 0; step <= 400; step++) {
            final double t = step / 400.0D;
            final int cx = Mth.floor(x0 + 40 * t);
            final int cz = Mth.floor(z0 + 30 * t);
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    put(level, new BlockPos(cx + dx, y0, cz + dz), Blocks.STONE.defaultBlockState());
                }
            }
        }
        for (BlockPos column : walls) {
            for (int dy = 1; dy <= 3; dy++) {
                put(level, new BlockPos(column.getX(), y0 + dy, column.getZ()),
                        Blocks.STONE_BRICKS.defaultBlockState());
            }
        }
        for (BlockPos pos : ceiling) {
            put(level, pos, Blocks.STONE_BRICKS.defaultBlockState());
        }

        walk(server, level, data, report, "straight", a, b, y0);
        walk(server, level, data, report, "diagonal", a, c, y0);
    }

    private static void walk(MinecraftServer server, ServerLevel level, SettlementData data,
            TheeTest.Report report, String label, Settlement from, Settlement to, int y0) {
        final long travel = CaravanService.travelTicks(from, to);
        final Caravan caravan = CaravanService.harnessCaravan(from.id(), to.id(),
                Map.of(Items.WHEAT, 16), 0L, travel, 0L, false, Optional.empty(), false);
        final int interval = Math.max(1,
                com.thee.the_e.market.MarketData.config().caravanTravel().presenceIntervalTicks());

        // The 1.46.0 placement, as a control. A probe that is never added to the world.
        final CaravanPorter probe = CaravanPorters.PORTER.get().create(level);
        int oldWallHits = 0;
        int passes = 0;
        int inWall = 0;
        int unplaced = 0;
        float worstHealth = Float.MAX_VALUE;
        float maxHealth = 0.0F;
        double firstX = Double.NaN;
        double lastX = Double.NaN;
        double firstZ = Double.NaN;
        double lastZ = Double.NaN;
        long firstTick = 0L;
        long lastTick = 0L;
        String firstFailure = "";

        try {
            for (long tick = 0L; tick <= travel; tick += interval) {
                passes++;
                final double p = caravan.progress(tick);
                final double rx = from.center().getX() + (to.center().getX() - from.center().getX()) * p;
                final double rz = from.center().getZ() + (to.center().getZ() - from.center().getZ()) * p;
                if (probe != null) {
                    final double oldY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                            Mth.floor(rx), Mth.floor(rz));
                    probe.setPos(rx, oldY, rz);
                    if (probe.isInWall()) {
                        oldWallHits++;
                    }
                }

                final Entity entity = CaravanPresence.placeForTest(server, data, caravan, tick);
                if (!(entity instanceof LivingEntity porter)) {
                    unplaced++;
                    continue;
                }
                maxHealth = porter.getMaxHealth();
                if (Double.isNaN(firstX)) {
                    firstX = porter.getX();
                    firstZ = porter.getZ();
                    firstTick = tick;
                }
                lastX = porter.getX();
                lastZ = porter.getZ();
                lastTick = tick;
                // A whole interval of real entity ticks, exactly as the level would run them
                // between two passes: gravity, collision, and baseTick's IN_WALL damage.
                for (int i = 0; i < interval; i++) {
                    if (porter.isInWall() && firstFailure.isEmpty()) {
                        firstFailure = String.format("tick %d at %.2f %.2f %.2f", tick,
                                porter.getX(), porter.getY(), porter.getZ());
                    }
                    if (porter.isInWall()) {
                        inWall++;
                    }
                    porter.tick();
                }
                worstHealth = Math.min(worstHealth, porter.getHealth());
            }
        } finally {
            CaravanPresence.removeForTest(server, caravan.id());
        }

        // The figures behind the checks, which the report only prints on a failure.
        com.thee.the_e.theE.LOGGER.info("[{}] caravan-walls {}: {} passes, 1.46.0 placement in a wall on {},"
                + " now in a wall on {} ticks, unplaced {}, health {}/{}, moved {} blocks in {} ticks",
                com.thee.the_e.theE.MODID, label, passes, oldWallHits, inWall, unplaced, worstHealth, maxHealth,
                String.format("%.2f", Math.hypot(lastX - firstX, lastZ - firstZ)), lastTick - firstTick);
        report.check(label + ": CONTROL, the 1.46.0 placement put the porter's face in a wall here",
                oldWallHits > 0, oldWallHits + " of " + passes + " passes (must be > 0 or the course proves nothing)");
        report.equal(label + ": the porter was stood somewhere on every pass", 0, unplaced);
        report.equal(label + ": no entity tick ever found it in a wall", 0, inWall);
        report.check(label + ": it took no damage over the whole journey", worstHealth == maxHealth,
                "worst=" + worstHealth + " max=" + maxHealth + (firstFailure.isEmpty() ? "" : " first in-wall " + firstFailure));
        report.equal(label + ": max health is 40", 40.0F, maxHealth);
        if (lastTick > firstTick) {
            final double moved = Math.hypot(lastX - firstX, lastZ - firstZ);
            final double perSecond = moved / ((lastTick - firstTick) / 20.0D);
            final double distance = CaravanService.distanceBetween(from, to);
            final double expected = distance / (travel / 20.0D);
            report.check(label + ": measured pace matches the record's clock",
                    Math.abs(perSecond - expected) < 0.05D,
                    String.format("%.3f blocks/s measured, %.3f expected (1.46.0 would be %.3f)",
                            perSecond, expected, distance / ((2400.0D + 20.0D * (int) distance) / 20.0D)));
        }
    }

    private static void put(ServerLevel level, BlockPos pos, BlockState state) {
        TestFixtures.rememberBlock(level, pos);
        level.setBlock(pos, state, 2);
    }
}
