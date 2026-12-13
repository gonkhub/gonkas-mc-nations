package com.thee.the_e.test;

import java.util.LinkedHashMap;
import java.util.Map;

import com.thee.the_e.market.MarketData;
import com.thee.the_e.settlement.Claims;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.entity.DispenserBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;

// WHAT REACHES INTO A CLAIM FROM OUTSIDE IT (thee 1.72.0, gonkhub/gonkas-mc-nations#110).
//
// The parts of settlement/ClaimBorders that need no player and no Create machine, run for real in
// the air above world spawn with a stand-in claim (Claims.setTestCover) east of a line:
//   - the border rule: open ground into a claim crosses, a claim into itself or out does not
//   - a water source one block outside does not flow in, and does flow out the other way
//   - a dispenser outside facing in does not fire; facing open ground, or inside facing further
//     in, it does
// The bucket, Big Cannons, the schematicannon, contraptions, drills and the nuke need a player or
// a machine and are in-game checks. Everything placed is put back.
final class ClaimBordersScenario {

    private ClaimBordersScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        if (!MarketData.config().claims().borders()) {
            report.skip("claims.borders is off in prices.json");
            return;
        }
        final ServerLevel level = source.getServer().overworld();
        final BlockPos spawn = level.getSharedSpawnPos();
        final int y = Math.min(level.getMaxBuildHeight() - 8,
                level.getHeight(Heightmap.Types.MOTION_BLOCKING, spawn.getX(), spawn.getZ()) + 24);
        // The claim is everything east of `edge`, within a few blocks of it.
        final BlockPos edge = new BlockPos(spawn.getX(), y, spawn.getZ());
        final BlockPos water = edge;
        final BlockPos dispenserIn = edge.south(6);
        final BlockPos dispenserOut = edge.south(9);
        final BlockPos dispenserInside = edge.south(12).east(2);

        final Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        for (BlockPos pos : BlockPos.betweenClosed(edge.offset(-7, -1, -7), edge.offset(7, 2, 14))) {
            before.put(pos.immutable(), level.getBlockState(pos));
        }
        Claims.setTestCover(pos -> pos.getX() > edge.getX() && pos.getX() <= edge.getX() + 5
                && Math.abs(pos.getY() - y) <= 3 && pos.getZ() >= edge.getZ() - 2 && pos.getZ() <= edge.getZ() + 14);
        try {
            // ---- the rule ----
            report.check("open ground into a claim crosses its border", Claims.crosses(level, edge, edge.east()));
            report.check("a claim into itself does not", !Claims.crosses(level, edge.east(), edge.east(2)));
            report.check("a claim out onto open ground does not", !Claims.crosses(level, edge.east(), edge));

            // ---- water ----
            // Wider than the four blocks water looks for a way down, or it runs only toward the
            // nearest edge of the floor and the control below proves nothing.
            for (int dx = -6; dx <= 6; dx++) {
                for (int dz = -6; dz <= 6; dz++) {
                    level.setBlock(water.offset(dx, -1, dz), Blocks.STONE.defaultBlockState(), 3);
                    level.setBlock(water.offset(dx, 0, dz), Blocks.AIR.defaultBlockState(), 3);
                }
            }
            level.setBlock(water, Blocks.WATER.defaultBlockState(), 3);
            level.getFluidState(water).tick(level, water);
            report.check("water one block outside a claim does not flow into it",
                    level.getFluidState(water.east()).isEmpty(), "east=" + level.getBlockState(water.east()));
            report.check("and flows the other way as it always did",
                    level.getFluidState(water.west()).is(Fluids.FLOWING_WATER), "west=" + level.getBlockState(water.west()));

            // ---- dispensers ----
            report.check("a dispenser outside a claim facing into it does nothing",
                    dispense(level, dispenserIn, Direction.EAST), "target=" + level.getBlockState(dispenserIn.east()));
            report.check("one facing open ground still works",
                    !dispense(level, dispenserOut, Direction.WEST), "target=" + level.getBlockState(dispenserOut.west()));
            report.check("one inside the claim facing further in still works",
                    !dispense(level, dispenserInside, Direction.EAST),
                    "target=" + level.getBlockState(dispenserInside.east()));
        } finally {
            Claims.setTestCover(null);
            before.forEach((pos, state) -> level.setBlock(pos, state, 3));
        }
    }

    // Places a dispenser holding a water bucket, fires it once, and says whether the block in
    // front of it is still dry.
    private static boolean dispense(ServerLevel level, BlockPos at, Direction facing) {
        final BlockPos target = at.relative(facing);
        level.setBlock(target, Blocks.AIR.defaultBlockState(), 3);
        level.setBlock(at, Blocks.DISPENSER.defaultBlockState().setValue(DispenserBlock.FACING, facing), 3);
        if (level.getBlockEntity(at) instanceof DispenserBlockEntity box) {
            box.setItem(0, new ItemStack(Items.WATER_BUCKET));
        }
        level.getBlockState(at).tick(level, at, level.random);
        return level.getFluidState(target).isEmpty();
    }
}
