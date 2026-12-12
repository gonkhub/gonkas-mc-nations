package com.thee.the_e.test;

import java.util.LinkedHashMap;
import java.util.Map;

import com.thee.the_e.settlement.Claims;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

// FIRE ON CLAIMED GROUND (thee 1.67.0, gonkhub/gonkas-mc-nations#110).
//
// Three real fires, lit in the air above world spawn and ticked by hand, with a stand-in for a
// colony's borders (Claims.setTestCover) since there is no Minecolonies here:
//   - on a plank inside the claim: the fire goes out and the plank is still there
//   - on a plank outside it: the plank burns, which is what shows the first result is the claim's
//     doing and not a fire that would never have burned anything
//   - on netherrack inside the claim: the fireplace stays lit, and the plank beside it is still
//     there
// Everything it placed is put back.
final class ClaimFireScenario {

    private static final int TICKS = 600;

    private ClaimFireScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final ServerLevel level = source.getServer().overworld();
        if (!level.getGameRules().getBoolean(GameRules.RULE_DOFIRETICK)) {
            report.skip("doFireTick is off in this world, so no fire burns anything anywhere");
            return;
        }
        final BlockPos spawn = level.getSharedSpawnPos();
        // Well above the ground, so nothing of the world's own is near enough to catch.
        final int y = Math.min(level.getMaxBuildHeight() - 8,
                level.getHeight(Heightmap.Types.MOTION_BLOCKING, spawn.getX(), spawn.getZ()) + 24);
        final BlockPos inside = new BlockPos(spawn.getX(), y, spawn.getZ());
        final BlockPos outside = inside.east(12);
        final BlockPos hearth = inside.south(12);
        final BlockPos beside = hearth.east();

        final Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        for (BlockPos base : new BlockPos[] {inside, outside, hearth}) {
            for (BlockPos pos : BlockPos.betweenClosed(base.offset(-2, -1, -2), base.offset(2, 5, 2))) {
                before.put(pos.immutable(), level.getBlockState(pos));
            }
        }
        Claims.setTestCover(pos -> pos.closerThan(inside, 4.0D) || pos.closerThan(hearth, 4.0D));
        try {
            level.setBlock(inside, Blocks.OAK_PLANKS.defaultBlockState(), 3);
            level.setBlock(outside, Blocks.OAK_PLANKS.defaultBlockState(), 3);
            level.setBlock(hearth, Blocks.NETHERRACK.defaultBlockState(), 3);
            level.setBlock(beside, Blocks.OAK_PLANKS.defaultBlockState(), 3);
            light(level, inside.above());
            light(level, outside.above());
            light(level, hearth.above());

            tickFire(level, inside.above());
            report.check("a fire lit on claimed ground goes out on its first tick",
                    !level.getBlockState(inside.above()).is(Blocks.FIRE), "above=" + level.getBlockState(inside.above()));

            for (int i = 0; i < TICKS && level.getBlockState(outside).is(Blocks.OAK_PLANKS); i++) {
                // Lit again whenever it burns out or rain puts it out: the question is whether
                // the plank can burn, not whether one fire lasts.
                if (!level.getBlockState(outside.above()).is(Blocks.FIRE)) {
                    light(level, outside.above());
                }
                tickFire(level, outside.above());
            }
            report.check("outside a claim the same plank burns", !level.getBlockState(outside).is(Blocks.OAK_PLANKS),
                    "plank=" + level.getBlockState(outside));

            for (int i = 0; i < TICKS; i++) {
                light(level, inside.above());
                tickFire(level, inside.above());
                tickFire(level, hearth.above());
            }
            report.check("inside one it never does", level.getBlockState(inside).is(Blocks.OAK_PLANKS),
                    "plank=" + level.getBlockState(inside));
            report.check("a fire on netherrack inside a claim stays lit",
                    level.getBlockState(hearth.above()).is(Blocks.FIRE), "above=" + level.getBlockState(hearth.above()));
            report.check("and burns nothing beside it", level.getBlockState(beside).is(Blocks.OAK_PLANKS),
                    "plank=" + level.getBlockState(beside));
        } finally {
            Claims.setTestCover(null);
            before.forEach((pos, state) -> level.setBlock(pos, state, 3));
        }
    }

    private static void light(ServerLevel level, BlockPos pos) {
        if (!level.getBlockState(pos).is(Blocks.FIRE)) {
            level.setBlock(pos, Blocks.FIRE.defaultBlockState(), 3);
        }
    }

    private static void tickFire(ServerLevel level, BlockPos pos) {
        final BlockState state = level.getBlockState(pos);
        if (state.is(Blocks.FIRE)) {
            state.tick(level, pos, level.random);
        }
    }
}
