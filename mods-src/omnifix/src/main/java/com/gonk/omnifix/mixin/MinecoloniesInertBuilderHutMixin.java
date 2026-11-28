package com.gonk.omnifix.mixin;

import com.gonk.omnifix.support.InertConstruction;
import com.minecolonies.api.util.ItemStackUtils;
import com.minecolonies.core.colony.buildings.AbstractBuildingStructureBuilder;

import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * A Builder's hut keeps inert cobblestone/stone it needs instead of handing it back to the
 * warehouse, and the Builder keeps it in its pockets (issue #23; see {@link InertConstruction}).
 *
 *   getRequiredItemsAndAmount           lambda$0 - what the hut keeps. Anything not on this list is
 *                                       fair game for a Courier's pickup, so without the patch
 *                                       delivered inert cobble rides straight back out.
 *   buildingRequiresCertainAmountOfItem what the Builder keeps when it empties its inventory into
 *                                       the hut. Keyed by descriptionId string, so the inert stack
 *                                       is looked up as the real block (same count) instead.
 *   hasResourceInBucket                 the same string-key lookup, used when deciding whether a
 *                                       missing block is in the current stage at all.
 */
@Mixin(value = AbstractBuildingStructureBuilder.class, remap = false)
public abstract class MinecoloniesInertBuilderHutMixin {
   @Redirect(
      method = "lambda$getRequiredItemsAndAmount$0",
      at = @At(
         value = "INVOKE",
         target = "Lcom/minecolonies/api/util/ItemStackUtils;compareItemStacksIgnoreStackSize(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)Ljava/lang/Boolean;"
      ),
      require = 1
   )
   private static Boolean omnifix$keepInert(ItemStack a, ItemStack b) {
      return ItemStackUtils.compareItemStacksIgnoreStackSize(a, b) || InertConstruction.twins(a, b);
   }

   @ModifyVariable(method = { "buildingRequiresCertainAmountOfItem", "hasResourceInBucket" }, at = @At("HEAD"), argsOnly = true, ordinal = 0, require = 2)
   private ItemStack omnifix$inertAsReal(ItemStack stack) {
      return InertConstruction.asReal(stack);
   }
}
