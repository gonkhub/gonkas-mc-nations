package com.gonk.omnifix.mixin;

import java.util.function.Predicate;

import com.gonk.omnifix.support.InertConstruction;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.api.colony.requestsystem.requestable.IDeliverable;
import com.minecolonies.api.util.InventoryUtils;
import com.minecolonies.core.colony.buildings.workerbuildings.BuildingWareHouse;
import com.minecolonies.core.colony.requestsystem.resolvers.WarehouseConcreteRequestResolver;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Counts inert cobblestone/stone when a warehouse decides whether it can take a Builder's
 * cobblestone/stone request (issue #23; see {@link InertConstruction}).
 *
 * A Builder's Stack request is an IConcreteDeliverable, and WarehouseConcreteRequestResolver
 * counts those by exact ItemStorage, not through a lambda - so the twin is added on the way out
 * here. Without it the warehouse answers "none" before the shared scan in
 * MinecoloniesInertWarehouseMixin ever runs, and the request falls through to the player.
 * Only for a structure-builder requester, as everywhere else in this patch.
 */
@Mixin(value = WarehouseConcreteRequestResolver.class, remap = false)
public abstract class MinecoloniesInertWarehouseCountMixin {
   @Inject(method = "getWarehouseInternalCount", at = @At("RETURN"), cancellable = true, require = 1)
   private void omnifix$countInert(BuildingWareHouse wareHouse, IRequest<? extends IDeliverable> request, CallbackInfoReturnable<Integer> cir) {
      Item inert = InertConstruction.inertForBuilderRequest(request);
      if (inert == null) {
         return;
      }
      int wanted = request.getRequest().getCount();
      int have = cir.getReturnValueI();
      if (have >= wanted) {
         return;
      }
      Predicate<ItemStack> isInert = stack -> stack.is(inert);
      cir.setReturnValue(have + InventoryUtils.hasBuildingEnoughElseCount(wareHouse, isInert, wanted - have));
   }
}
