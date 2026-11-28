package com.thee.the_e.broker;

import org.jetbrains.annotations.Nullable;

import com.simibubi.create.content.equipment.wrench.WrenchItem;
import com.simibubi.create.content.kinetics.base.KineticBlock;
import com.simibubi.create.content.kinetics.base.RotatedPillarKineticBlock;
import com.simibubi.create.foundation.block.IBE;

import com.thee.the_e.broker.menu.BrokerMenu;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.properties.EnumProperty;

// The Mechanical Broker block: a horizontal-axis kinetic machine with a settlement counter
// inside it (MechanicalBrokerBlockEntity holds all of that).
//
// POWERED FROM THE SIDE, literally. HORIZONTAL_AXIS rather than a full DirectionalKineticBlock
// or an unrestricted AXIS: the two ends of that axis are shaft sockets and the other four
// faces are free, which is what leaves room for the filter value box (see the block entity's
// addBehaviours) and means a wall of Brokers can be driven by one shaft run behind them.
// A vertical axis is deliberately not offered — it would put the filter slot on the top and
// bottom faces of a block players will normally have at eye level in a row.
//
// Everything a player does to this block routes somewhere specific:
//   - aiming at the filter slot: intercepted by Create's own ValueSettingsInputHandler before
//     this class ever sees the click, which is why there is no filter handling here at all;
//   - holding a wrench: SKIP_DEFAULT_BLOCK_INTERACTION, so the wrench rotates the axis
//     instead of the block opening its dialogue in the player's face;
//   - anything else: the configuration dialogue.
public class MechanicalBrokerBlock extends KineticBlock implements IBE<MechanicalBrokerBlockEntity> {
    public static final EnumProperty<Direction.Axis> HORIZONTAL_AXIS =
            net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_AXIS;

    public MechanicalBrokerBlock(BlockBehaviour.Properties properties) {
        super(properties);
        registerDefaultState(defaultBlockState().setValue(HORIZONTAL_AXIS, Direction.Axis.Z));
    }

    // Asked by the block entity for the filter slot's face predicate, and by anything else
    // that needs the shaft direction without reaching for the property itself.
    public static Direction.Axis axisOf(BlockState state) {
        return state.hasProperty(HORIZONTAL_AXIS) ? state.getValue(HORIZONTAL_AXIS) : Direction.Axis.Z;
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        super.createBlockStateDefinition(builder.add(HORIZONTAL_AXIS));
    }

    // ------------------------------------------------------------------------------------
    // Kinetics.

    @Override
    public Direction.Axis getRotationAxis(BlockState state) {
        return axisOf(state);
    }

    @Override
    public boolean hasShaftTowards(LevelReader world, BlockPos pos, BlockState state, Direction face) {
        return face.getAxis() == axisOf(state);
    }

    // Adjacent shafts win, exactly as they do for any of Create's own axis blocks, so
    // extending a shaft run does the obvious thing. Failing that the axis runs left-to-right
    // across the placing player's view: the face they are looking at becomes a filter face,
    // and the sockets end up on the sides, which is where a player who asked for a block
    // "powered from the side" will go looking for them.
    @Override
    public BlockState getStateForPlacement(BlockPlaceContext context) {
        Direction.Axis preferred = RotatedPillarKineticBlock.getPreferredAxis(context);
        if (preferred == null || preferred == Direction.Axis.Y) {
            preferred = context.getHorizontalDirection().getClockWise().getAxis();
        }
        return defaultBlockState().setValue(HORIZONTAL_AXIS, preferred);
    }

    // The wrench flips the shaft axis. Overridden rather than left to IWrenchable's default,
    // which knows nothing about this block's one property.
    @Override
    public BlockState getRotatedBlockState(BlockState originalState, Direction targetedFace) {
        return originalState.setValue(HORIZONTAL_AXIS,
                axisOf(originalState) == Direction.Axis.X ? Direction.Axis.Z : Direction.Axis.X);
    }

    @Override
    protected BlockState rotate(BlockState state, Rotation rotation) {
        if (rotation == Rotation.CLOCKWISE_90 || rotation == Rotation.COUNTERCLOCKWISE_90) {
            return state.setValue(HORIZONTAL_AXIS,
                    axisOf(state) == Direction.Axis.X ? Direction.Axis.Z : Direction.Axis.X);
        }
        return state;
    }

    @Override
    protected BlockState mirror(BlockState state, Mirror mirror) {
        return state;
    }

    // ------------------------------------------------------------------------------------
    // Interaction.

    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos,
            Player player, InteractionHand hand, net.minecraft.world.phys.BlockHitResult hit) {
        // SKIP, not PASS: PASS_TO_DEFAULT_BLOCK_INTERACTION would fall straight through to
        // useWithoutItem below and open the dialogue, so a wrench could never rotate this
        // block. SKIP hands the click on to the held item's own useOn instead, which is where
        // the wrench lives.
        if (stack.getItem() instanceof WrenchItem) {
            return ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION;
        }
        return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player,
            net.minecraft.world.phys.BlockHitResult hit) {
        if (level.isClientSide) {
            return InteractionResult.SUCCESS;
        }
        if (!(player instanceof ServerPlayer serverPlayer)
                || !(level.getBlockEntity(pos) instanceof MechanicalBrokerBlockEntity broker)) {
            return InteractionResult.PASS;
        }
        openDialogue(serverPlayer, broker, pos);
        return InteractionResult.CONSUME;
    }

    // The dialogue is a real menu rather than a Create ValueSettings board, because it has
    // real slots in it — a card and a till — and a value board has nowhere to put those.
    private static void openDialogue(ServerPlayer player, MechanicalBrokerBlockEntity broker, BlockPos pos) {
        player.openMenu(new MenuProvider() {
            @Override
            public Component getDisplayName() {
                return Component.translatable("block.thee.mechanical_broker");
            }

            @Override
            public AbstractContainerMenu createMenu(int containerId, Inventory inventory, Player forPlayer) {
                return BrokerMenu.server(containerId, inventory, broker);
            }
        }, buffer -> buffer.writeBlockPos(pos));
    }

    // ------------------------------------------------------------------------------------
    // Lifecycle.

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState state, @Nullable LivingEntity placer,
            ItemStack stack) {
        super.setPlacedBy(level, pos, state, placer, stack);
        withBlockEntityDo(level, pos, broker -> broker.setPlacedBy(placer));
    }

    // Contents spill before super runs, because KineticBlock.onRemove is what tears the block
    // entity down — after it, there is nothing left to read the vault out of.
    @Override
    public void onRemove(BlockState state, Level level, BlockPos pos, BlockState newState, boolean isMoving) {
        if (!state.is(newState.getBlock())) {
            withBlockEntityDo(level, pos, broker -> broker.dropContents(level, pos));
        }
        super.onRemove(state, level, pos, newState, isMoving);
    }

    // A Broker holds an inventory and a bank card, so comparators reading "how full is it"
    // is the obvious behaviour and costs nothing.
    @Override
    protected boolean hasAnalogOutputSignal(BlockState state) {
        return true;
    }

    @Override
    protected int getAnalogOutputSignal(BlockState state, Level level, BlockPos pos) {
        if (!(level.getBlockEntity(pos) instanceof MechanicalBrokerBlockEntity broker)) {
            return 0;
        }
        int capacity = Math.max(1, broker.capacity());
        int stored = Math.min(broker.storedCount(), capacity);
        return stored <= 0 ? 0 : 1 + (stored * 14) / capacity;
    }

    @Override
    public Class<MechanicalBrokerBlockEntity> getBlockEntityClass() {
        return MechanicalBrokerBlockEntity.class;
    }

    @Override
    public BlockEntityType<? extends MechanicalBrokerBlockEntity> getBlockEntityType() {
        return MechanicalBrokers.BLOCK_ENTITY_TYPE.get();
    }

    // Never asked for by this block's own code — IBE supplies it — but Block's own
    // signature-compatible helper is what other mods reach for, so it is spelled out.
    @Nullable
    public MechanicalBrokerBlockEntity brokerAt(BlockGetter level, BlockPos pos) {
        return getBlockEntity(level, pos);
    }
}
