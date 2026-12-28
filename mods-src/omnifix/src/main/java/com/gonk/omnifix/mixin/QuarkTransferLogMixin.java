package com.gonk.omnifix.mixin;

import java.util.List;

import com.gonk.omnifix.support.BlockLog;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import org.spongepowered.asm.mixin.Mixin;

/**
 * Quark's buttons that empty or fill a whole chest, in the block log. They move the items without a
 * slot click, so nothing else records them, for a plain chest either. See {@link BlockLog}.
 */
@Mixin(targets = "org.violetmoon.quark.base.handler.InventoryTransferHandler", remap = false)
public abstract class QuarkTransferLogMixin {
   @WrapMethod(method = "transfer(Lnet/minecraft/world/entity/player/Player;ZZ)V")
   private static void omnifix$logTransfer(Player player, boolean restock, boolean smart, Operation<Void> original) {
      if (!(player instanceof ServerPlayer serverPlayer)) {
         original.call(player, restock, smart);
         return;
      }
      final AbstractContainerMenu menu = serverPlayer.containerMenu;
      final List<BlockLog.SlotBefore> handlers = BlockLog.beforeSlots(menu, serverPlayer);
      final Object own = BlockLog.beforeOwnSlots(menu, serverPlayer);
      original.call(player, restock, smart);
      BlockLog.afterSlots(serverPlayer, handlers);
      BlockLog.afterOwnSlots(serverPlayer, own);
   }
}
