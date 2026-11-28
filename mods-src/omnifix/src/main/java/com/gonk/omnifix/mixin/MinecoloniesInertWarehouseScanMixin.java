package com.gonk.omnifix.mixin;

import com.gonk.omnifix.support.InertConstruction;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.core.colony.requestsystem.resolvers.WarehouseRequestResolver;

import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The general warehouse resolver's count, for the same Builder requests (issue #23; see
 * {@link InertConstruction} and MinecoloniesInertWarehouseCountMixin for the concrete resolver).
 * Here the count is a lambda over {@code request.getRequest().matches(stack)}, so it gets the same
 * requester-checked pass as the shared scans.
 */
@Mixin(value = WarehouseRequestResolver.class, remap = false)
public abstract class MinecoloniesInertWarehouseScanMixin {
   @Inject(method = "lambda$getWarehouseInternalCount$0", at = @At("HEAD"), cancellable = true, require = 1)
   private static void omnifix$builderCountsInert(IRequest<?> request, ItemStack stack, CallbackInfoReturnable<Boolean> cir) {
      if (InertConstruction.builderAccepts(request, stack)) {
         cir.setReturnValue(true);
      }
   }
}
