package com.gonk.omnifix.mixin;

import com.gonk.omnifix.support.InertConstruction;
import com.minecolonies.api.colony.requestsystem.request.IRequest;
import com.minecolonies.core.colony.requestsystem.resolvers.core.AbstractWarehouseRequestResolver;

import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Warehouses hand inert cobblestone/stone to a Builder that asked for cobblestone/stone (issue
 * #23; see {@link InertConstruction}).
 *
 * Both warehouse resolvers share these two scans, which test every stored stack with
 * {@code request.getRequest().matches(stack)}:
 *   attemptResolveRequest            lambda$0 - is there enough in the warehouse to take the job
 *   getFollowupRequestForCompletion  lambda$1 - which stacks the Courier actually carries
 *
 * The lambdas receive the request itself, which is what makes this safe: the inert twin is let
 * through only when the asking hut is a structure builder. A Crusher or Stonemason asking the
 * same warehouse for cobblestone is still answered exactly, so the colony cannot crush inert
 * cobble into gravel for the Sifter. The Courier then delivers the inert stack itself - the
 * delivery carries whatever stack this scan picked.
 */
@Mixin(value = AbstractWarehouseRequestResolver.class, remap = false)
public abstract class MinecoloniesInertWarehouseMixin {
   @Inject(
      method = { "lambda$attemptResolveRequest$0", "lambda$getFollowupRequestForCompletion$1" },
      at = @At("HEAD"),
      cancellable = true,
      require = 2
   )
   private static void omnifix$builderTakesInert(IRequest<?> request, ItemStack stack, CallbackInfoReturnable<Boolean> cir) {
      if (InertConstruction.builderAccepts(request, stack)) {
         cir.setReturnValue(true);
      }
   }
}
