package com.gonkhub.track_planner.layer;

import com.gonkhub.track_planner.TrackPlanner;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;

import java.util.List;

/**
 * The track-laying car's block. Put it on a train, with chests or vaults of track and tools on the same
 * car; as the train runs along one of its owner's blueprints it builds the stretch ahead. It does nothing
 * standing in the world. On Loconautics physics trains it also brakes the train before the line runs out.
 * It only works while it has a redstone signal (POWERED; the side lights up).
 */
public class TrackLayerBlock extends Block implements EntityBlock {
    public static final BooleanProperty POWERED = BlockStateProperties.POWERED;

    public TrackLayerBlock(Properties p) {
        super(p);
        registerDefaultState(defaultBlockState().setValue(POWERED, false));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> b) { b.add(POWERED); }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext ctx) {
        return defaultBlockState().setValue(POWERED, ctx.getLevel().hasNeighborSignal(ctx.getClickedPos()));
    }

    @Override
    protected void neighborChanged(BlockState state, Level level, BlockPos pos, Block from, BlockPos fromPos, boolean moving) {
        boolean on = level.hasNeighborSignal(pos);
        if (on != state.getValue(POWERED)) level.setBlock(pos, state.setValue(POWERED, on), Block.UPDATE_CLIENTS);
    }

    @Override
    public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new TrackLayerBlockEntity(TrackPlanner.TRACK_LAYER_BE.get(), pos, state);
    }

    @Override
    public void appendHoverText(ItemStack stack, Item.TooltipContext ctx, List<Component> lines, TooltipFlag flag) {
        lines.add(Component.literal("Put it on a train with track in the train's chests").withStyle(ChatFormatting.GRAY));
        lines.add(Component.literal("Lays your blueprint's track as the train reaches it; drills on the train clear the way").withStyle(ChatFormatting.DARK_GRAY));
        lines.add(Component.literal("Only works with a redstone signal").withStyle(ChatFormatting.GOLD));
    }
}
