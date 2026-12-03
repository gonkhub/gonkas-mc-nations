package com.gonk.atlas.content;

import com.mojang.serialization.MapCodec;

import net.minecraft.core.BlockPos;
import net.minecraft.world.Containers;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;

// The trawl net (#59): put it on any Create Aeronautics or Deep Seas vehicle where it sits in the
// water, and it fills its nine slots as the vehicle travels (TrawlNet). Right-click to empty it;
// hoppers and funnels can too.
public final class TrawlNetBlock extends BaseEntityBlock {
    public static final MapCodec<TrawlNetBlock> CODEC = simpleCodec(TrawlNetBlock::new);

    public TrawlNetBlock(Properties props) {
        super(props);
    }

    @Override
    protected MapCodec<? extends BaseEntityBlock> codec() {
        return CODEC;
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new TrawlNetBlockEntity(pos, state);
    }

    @Override
    protected RenderShape getRenderShape(BlockState state) {
        return RenderShape.MODEL;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player,
            BlockHitResult hit) {
        if (!level.isClientSide && level.getBlockEntity(pos) instanceof TrawlNetBlockEntity net) {
            player.openMenu(net);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState next, boolean moved) {
        if (!state.is(next.getBlock()) && level.getBlockEntity(pos) instanceof TrawlNetBlockEntity net) {
            Containers.dropContents(level, pos, net);
        }
        super.onRemove(state, level, pos, next, moved);
    }
}
