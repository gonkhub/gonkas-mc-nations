package com.gonk.omnifix.mixin;

import com.gonk.omnifix.support.InertConstruction;
import com.minecolonies.api.util.ItemStackUtils;
import com.minecolonies.core.colony.buildings.modules.BuildingResourcesModule;

import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Builder hut bookkeeping counts inert cobblestone/stone as the real block (issue #23; the whole
 * picture is on {@link InertConstruction}).
 *
 * BuildingResourcesModule is the Builder's shopping list. Two of its methods count what the hut
 * and the Builder already hold, and both do it in lambdas that compare each slot to the needed
 * block with compareItemStacksIgnoreStackSize:
 *
 *   checkOrRequestBucket       lambda$4 / lambda$5 - "do we hold enough, or open a request?"
 *                              Without this a hut full of inert cobble still files a warehouse
 *                              request for cobblestone every time the Builder looks.
 *   updateAvailableResources   lambda$0..2 - the "available" column in the hut window, from the
 *                              Builder, the hut and any external work stations.
 *
 * The lambdas, not the methods, are targeted because that is where the compare call is compiled.
 * Their names are fixed by javac for this MineColonies build (1.1.1420); a different build may
 * renumber them, and require = 1 then makes the miss show in the log rather than pass silently.
 */
@Mixin(value = BuildingResourcesModule.class, remap = false)
public abstract class MinecoloniesInertBuilderResourcesMixin {
   @Redirect(
      method = { "lambda$checkOrRequestBucket$4", "lambda$checkOrRequestBucket$5" },
      at = @At(
         value = "INVOKE",
         target = "Lcom/minecolonies/api/util/ItemStackUtils;compareItemStacksIgnoreStackSize(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)Ljava/lang/Boolean;"
      ),
      require = 2
   )
   private static Boolean omnifix$countInertForBucket(ItemStack a, ItemStack b) {
      return ItemStackUtils.compareItemStacksIgnoreStackSize(a, b) || InertConstruction.twins(a, b);
   }

   @Redirect(
      method = { "lambda$updateAvailableResources$0", "lambda$updateAvailableResources$1", "lambda$updateAvailableResources$2" },
      at = @At(
         value = "INVOKE",
         target = "Lcom/minecolonies/api/util/ItemStackUtils;compareItemStacksIgnoreStackSize(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;ZZ)Z"
      ),
      require = 3
   )
   private static boolean omnifix$countInertAvailable(ItemStack a, ItemStack b, boolean matchDamage, boolean matchNbt) {
      return ItemStackUtils.compareItemStacksIgnoreStackSize(a, b, matchDamage, matchNbt) || InertConstruction.twins(a, b);
   }
}
