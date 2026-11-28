package com.gonk.omnifix.mixin;

import com.gonk.omnifix.support.InertConstruction;
import com.minecolonies.api.util.ItemStackUtils;
import com.minecolonies.core.entity.ai.workers.AbstractEntityAIStructure;

import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * The Builder (and every other structure worker) picks up and recognises inert cobblestone/stone
 * as the block the blueprint wants (issue #23; see {@link InertConstruction}).
 *
 *   pickUpMaterial                lambda$1 - the predicate for "fetch this from my hut". It is
 *                                 stored in needsCurrently and run later in the gather state, so
 *                                 patching the lambda body keeps it right wherever it runs.
 *   hasListOfResInInvOrRequest    lambda$16 / $17 / $19 - "am I holding the block for this spot",
 *                                 the slot filter, and the found-it check. Without these the
 *                                 Builder stands at the spot holding inert cobble and files a new
 *                                 cobblestone request instead of placing it.
 *
 * Its "force" branch (blocks needing two or more items at once) matches by ItemStorage equality
 * instead, and stays exact. Cobblestone and stone place from one item, so they never take it.
 * Lambda numbering is MineColonies 1.1.1420's; see the note on MinecoloniesInertBuilderResourcesMixin.
 */
@Mixin(value = AbstractEntityAIStructure.class, remap = false)
public abstract class MinecoloniesInertStructureAIMixin {
   @Redirect(
      method = "lambda$pickUpMaterial$1",
      at = @At(
         value = "INVOKE",
         target = "Lcom/minecolonies/api/util/ItemStackUtils;compareItemStacksIgnoreStackSize(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;ZZ)Z"
      ),
      require = 1
   )
   private static boolean omnifix$pickUpInert(ItemStack a, ItemStack b, boolean matchDamage, boolean matchNbt) {
      return ItemStackUtils.compareItemStacksIgnoreStackSize(a, b, matchDamage, matchNbt) || InertConstruction.twins(a, b);
   }

   @Redirect(
      method = { "lambda$hasListOfResInInvOrRequest$16", "lambda$hasListOfResInInvOrRequest$17", "lambda$hasListOfResInInvOrRequest$19" },
      at = @At(
         value = "INVOKE",
         target = "Lcom/minecolonies/api/util/ItemStackUtils;compareItemStacksIgnoreStackSize(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)Ljava/lang/Boolean;"
      ),
      require = 3
   )
   private static Boolean omnifix$holdingInert(ItemStack a, ItemStack b) {
      return ItemStackUtils.compareItemStacksIgnoreStackSize(a, b) || InertConstruction.twins(a, b);
   }
}
