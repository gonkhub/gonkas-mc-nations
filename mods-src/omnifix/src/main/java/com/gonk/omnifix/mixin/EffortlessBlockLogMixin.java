package com.gonk.omnifix.mixin;

import java.util.List;

import com.gonk.omnifix.support.BlockLog;
import dev.huskuraft.effortless.api.core.BlockPosition;
import dev.huskuraft.effortless.building.operation.block.BlockInteractOperation;
import dev.huskuraft.effortless.building.operation.block.BlockOperation;
import dev.huskuraft.effortless.building.operation.block.BlockStateUpdateOperation;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Effortless Building's edits, in the block log (gonkhub/gonkas-mc-nations#109). See {@link BlockLog}.
 *
 * It places with {@code setBlock} and breaks with {@code removeBlock}, posting no event for either, up
 * to 10,000 blocks at once. Every build, break, undo and redo comes down to one {@code commit} a block.
 * The interact operation uses an item on a block, which can change that block or the one it faces.
 */
@Mixin(value = {BlockStateUpdateOperation.class, BlockInteractOperation.class}, remap = false)
public abstract class EffortlessBlockLogMixin {
   @Unique
   private List<BlockLog.Before> omnifix$before = List.of();

   @Inject(
      method = {
         "commit()Ldev/huskuraft/effortless/building/operation/block/BlockStateUpdateOperationResult;",
         "commit()Ldev/huskuraft/effortless/building/operation/block/BlockInteractOperationResult;"
      },
      at = @At("HEAD"))
   private void omnifix$rememberBlock(CallbackInfoReturnable<?> cir) {
      final BlockOperation operation = (BlockOperation) (Object) this;
      final BlockLog.Before here = omnifix$look(operation, operation.getBlockPosition());
      if (here == null) {
         omnifix$before = List.of();
         return;
      }
      final BlockLog.Before facing = (Object) this instanceof BlockInteractOperation
            ? omnifix$look(operation, operation.getRelativeBlockPosition()) : null;
      omnifix$before = facing == null ? List.of(here) : List.of(here, facing);
   }

   @Inject(
      method = {
         "commit()Ldev/huskuraft/effortless/building/operation/block/BlockStateUpdateOperationResult;",
         "commit()Ldev/huskuraft/effortless/building/operation/block/BlockInteractOperationResult;"
      },
      at = @At("RETURN"))
   private void omnifix$logBlock(CallbackInfoReturnable<?> cir) {
      final List<BlockLog.Before> before = omnifix$before;
      // The operation lives on in the undo history; what it remembered need not.
      omnifix$before = List.of();
      before.forEach(BlockLog::afterBlock);
   }

   @Unique
   private static BlockLog.Before omnifix$look(BlockOperation operation, BlockPosition pos) {
      return BlockLog.beforeBlock(operation.getPlayer().reference(), operation.getWorld().reference(),
            new BlockPos(pos.x(), pos.y(), pos.z()));
   }
}
