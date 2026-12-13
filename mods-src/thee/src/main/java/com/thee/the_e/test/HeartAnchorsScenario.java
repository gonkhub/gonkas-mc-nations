package com.thee.the_e.test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.thee.the_e.market.MarketData;
import com.thee.the_e.sculk.SculkAnchors;
import com.thee.the_e.sculk.SculkData;
import com.thee.the_e.sculk.SculkNode;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

// THE HEART'S ANCHORS (thee 1.72.0, docs/HEART-FIGHT.md), on a made-up city high in the air
// well away from spawn. Everything placed is put back.
//   - a living Heart gets its Anchors; while any stands it is shielded
//   - every Anchor but one falling, and the last one after the window: still shielded, and the
//     early ones regrow
//   - every Anchor falling in the same moment: the shield drops
//   - when the shield's time runs out, all of them come back and it is shielded again
final class HeartAnchorsScenario {

    private HeartAnchorsScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final ServerLevel level = source.getServer().overworld();
        final SculkData sculk = SculkData.get(source.getServer());
        final BlockPos spawn = level.getSharedSpawnPos();
        final BlockPos city = new BlockPos(spawn.getX() + 640, Math.min(level.getMaxBuildHeight() - 30, 280), spawn.getZ() + 640);
        final SculkNode node = sculk.force(level.dimension(), city, MarketData.config().sculk().massFor(2), level.getGameTime());
        final List<BlockPos> spots = SculkAnchors.positions(level.getSeed(), node);
        final Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        for (BlockPos spot : spots) {
            level.getChunk(spot.getX() >> 4, spot.getZ() >> 4);
            before.put(spot, level.getBlockState(spot));
        }
        SculkAnchors.reset();
        final long window = MarketData.config().sculkTerrain().anchorWindowTicks();
        try {
            final long t = level.getGameTime();
            report.equal("a stage-2 Heart has five Anchors", 5, spots.size());
            report.equal("all are placed", spots.size(), SculkAnchors.regrow(level, node, t));
            report.check("each stands where the rule says", spots.stream().allMatch(p -> level.getBlockState(p).is(SculkAnchors.BLOCK.get())), "");
            report.check("while they stand the Heart is shielded", SculkAnchors.shielded(level, node), "");

            // All but the last fall now; the last falls just after the window closes.
            for (BlockPos spot : spots.subList(0, spots.size() - 1)) {
                level.setBlock(spot, Blocks.AIR.defaultBlockState(), 3);
            }
            SculkAnchors.fell(level, spots.get(spots.size() - 1), level.getGameTime() + window + 1);
            report.check("one falling too late leaves the shield up", SculkAnchors.shielded(level, node), "");
            report.equal("and the early ones regrow", spots.size() - 1,
                    SculkAnchors.regrow(level, node, level.getGameTime() + window + 2));

            // Now all of them at once.
            SculkAnchors.reset();
            for (BlockPos spot : spots) {
                level.setBlock(spot, Blocks.AIR.defaultBlockState(), 3);
            }
            report.check("all falling together drops the shield", !SculkAnchors.shielded(level, node), "");
            report.equal("nothing regrows while it is down", 0, SculkAnchors.regrow(level, node, level.getGameTime() + 100));
            final long after = level.getGameTime() + MarketData.config().sculkTerrain().shieldDownTicks() + 1;
            report.equal("when its time runs out they all come back", spots.size(), SculkAnchors.regrow(level, node, after));
            report.check("and the Heart is shielded again", SculkAnchors.shielded(level, node), "");
        } finally {
            sculk.remove(level.dimension(), city);
            SculkAnchors.reset();
            before.forEach((pos, state) -> level.setBlock(pos, state, 3));
        }
    }
}
