package com.gonk.omnifix.mixin;

import java.util.List;

import com.gonk.omnifix.support.BlockLog;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import org.spongepowered.asm.mixin.Mixin;

/** Items moved in MineColonies racks and other item handler menus, in the block log. See {@link BlockLog}. */
@Mixin(AbstractContainerMenu.class)
public abstract class HandlerSlotLogMixin {
   @WrapMethod(method = "clicked")
   private void omnifix$logHandlerSlots(int slot, int button, ClickType type, Player player, Operation<Void> original) {
      if (!(player instanceof ServerPlayer serverPlayer)) {
         original.call(slot, button, type, player);
         return;
      }
      final List<BlockLog.SlotBefore> before = BlockLog.beforeSlots((AbstractContainerMenu) (Object) this, serverPlayer);
      original.call(slot, button, type, player);
      BlockLog.afterSlots(serverPlayer, before);
   }
}
