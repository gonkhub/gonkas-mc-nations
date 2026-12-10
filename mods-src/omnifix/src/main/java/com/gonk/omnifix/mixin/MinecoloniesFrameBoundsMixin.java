package com.gonk.omnifix.mixin;

import com.ldtteam.structurize.blueprints.v1.Blueprint;
import com.minecolonies.core.entity.ai.workers.AbstractEntityAIStructure;
import com.minecolonies.core.entity.ai.workers.util.BlueprintFrameIterator;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * A structure worker builds a level 1 building's frame first, walking the positions its
 * blueprint marks "hframe" / "vframe". MineColonies 1.1.1420 trusts those marks: two of its own
 * blueprints (Original style, Florist 1 and Chicken Herder 1) carry marks far outside the
 * building, the block lookup there returns null, and the worker throws while working out its
 * materials. It is paused, another builder picks the order up, and a colony's building stops
 * (issue #105).
 *
 * Frame positions outside the blueprint are dropped here. The frame is only an ordering pass;
 * the passes after it place every block, so nothing is left unbuilt. With no position left the
 * worker gets no frame iterator at all, which MineColonies already treats as "no frame".
 */
@Mixin(value = AbstractEntityAIStructure.class, remap = false)
public abstract class MinecoloniesFrameBoundsMixin {
   @Inject(method = "createFrameIteratorForBlueprint", at = @At("RETURN"), cancellable = true, require = 1)
   private void omnifix$dropStrayFrame(Blueprint blueprint, CallbackInfoReturnable<BlueprintFrameIterator> cir) {
      BlueprintFrameIterator frame = cir.getReturnValue();
      if (frame == null) {
         return;
      }
      int sizeX = blueprint.getSizeX();
      int sizeY = blueprint.getSizeY();
      int sizeZ = blueprint.getSizeZ();
      frame.frameList.removeIf(p -> p.getX() < 0 || p.getY() < 0 || p.getZ() < 0
            || p.getX() >= sizeX || p.getY() >= sizeY || p.getZ() >= sizeZ);
      if (frame.frameList.isEmpty()) {
         cir.setReturnValue(null);
      }
   }
}
