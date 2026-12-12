package com.thee.the_e.outpost;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

// The outpost's block. It holds nothing: the outpost is a row in OutpostData, and this is the
// thing in the world that row stands for. Placing it is checked and paid for in
// OutpostProtection.onPlace; whatever way it leaves the world - its owner's pickaxe, an
// operator's /setblock - the row goes with it, here.
public class OutpostBlock extends Block {

    public OutpostBlock(Properties properties) {
        super(properties);
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean movedByPiston) {
        if (!state.is(newState.getBlock()) && level instanceof ServerLevel server) {
            Outposts.lost(server.getServer(), server.dimension(), pos);
        }
        super.onRemove(state, level, pos, newState, movedByPiston);
    }
}
