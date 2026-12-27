package com.gonk.omnifix.mixin;

import com.gonk.omnifix.OmniFixConfig;
import com.gonk.omnifix.support.TickRateGuard;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.commands.TickCommand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * {@code /tick rate} refuses a rate above {@code tickRate.max} in omnifix-common.toml
 * (gonkhub/gonkas-mc-nations#143). See {@link TickRateGuard} for what an unreachable rate does.
 */
@Mixin(TickCommand.class)
public abstract class TickRateCapMixin {
   @Inject(method = "setTickingRate", at = @At("HEAD"), cancellable = true)
   private static void omnifix$cap(CommandSourceStack source, float rate, CallbackInfoReturnable<Integer> cir) {
      if (TickRateGuard.refuses(source.getServer(), rate)) {
         source.sendFailure(Component.literal("The highest tick rate here is " + OmniFixConfig.TICK_RATE_MAX.get()
               + ". To pass time faster, use /tick sprint <time>, for example /tick sprint 1d."));
         cir.setReturnValue(0);
      }
   }
}
