package com.gonk.omnifix.mixin;

import com.gonk.omnifix.support.BlockLog;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Lets {@code /cl rollback} and {@code restore} put items back in a rack. See {@link BlockLog}. */
@Mixin(targets = "net.cervlogger.database.Rollback", remap = false)
public abstract class CervLoggerRackRollbackMixin {
   @Inject(method = "applyContainer", at = @At("HEAD"), cancellable = true)
   private static void omnifix$rollBackHandlerSlot(MinecraftServer server, @Coerce Object row, boolean restore,
         CallbackInfoReturnable<Boolean> cir) {
      final Boolean done = BlockLog.rollBackSlot(server, row, restore);
      if (done != null) {
         cir.setReturnValue(done);
      }
   }
}
