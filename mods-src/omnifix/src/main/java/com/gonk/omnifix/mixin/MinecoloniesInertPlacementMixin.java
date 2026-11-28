package com.gonk.omnifix.mixin;

import com.gonk.omnifix.support.InertConstruction;
import com.minecolonies.api.util.InventoryUtils;
import com.minecolonies.core.entity.ai.workers.util.BuildingStructureHandler;

import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.IItemHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Placing a cobblestone/stone block uses up inert cobblestone/stone when the Builder has no real
 * block (issue #23; see {@link InertConstruction}).
 *
 * BuildingStructureHandler.consume runs after Structurize has placed the block and removes the
 * blueprint's item with InventoryUtils.reduceBucketAwareStackInItemHandler. That removal matches
 * exactly, and when the inventory holds too few it quietly removes nothing - so without this the
 * Builder would place cobblestone for free while its inert cobble never ran down.
 *
 * Real blocks are taken first, the inert twin only for what is left. Any other item goes to the
 * original call unchanged (that is also where empty buckets come back after placing fluids).
 */
@Mixin(value = BuildingStructureHandler.class, remap = false)
public abstract class MinecoloniesInertPlacementMixin {
   @Redirect(
      method = "consume",
      at = @At(
         value = "INVOKE",
         target = "Lcom/minecolonies/api/util/InventoryUtils;reduceBucketAwareStackInItemHandler(Lnet/neoforged/neoforge/items/IItemHandler;Lnet/minecraft/world/item/ItemStack;I)V"
      ),
      require = 1
   )
   private void omnifix$consumeInert(IItemHandler inventory, ItemStack stack, int quantity) {
      if (InertConstruction.inertTwin(stack.getItem()) != null) {
         InertConstruction.reduceWithTwin(inventory, stack, quantity);
         return;
      }
      InventoryUtils.reduceBucketAwareStackInItemHandler(inventory, stack, quantity);
   }
}
