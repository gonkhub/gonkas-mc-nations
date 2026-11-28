package com.gonk.omnifix.mixin;

import com.tiviacz.travelersbackpack.config.TravelersBackpackConfig;
import com.tiviacz.travelersbackpack.handlers.NeoForgeClientEventHandler;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Stops Traveler's Backpack from crashing the client on the way out of a world.
 *
 * {@code NeoForgeClientEventHandler.screenTickEvent} is a {@code ScreenEvent.KeyPressed.Pre}
 * listener whose first act, after a null check on the player, is to read
 * {@code SERVER.backpackSettings.allowOpeningFromSlot}. That is a server-spec value, and NeoForge
 * unloads server configs as part of tearing the connection down.
 *
 * Save and Quit runs {@code PauseScreen.onDisconnect -> Minecraft.disconnect}, which keeps ticking
 * the client while the level goes away. A key event delivered in that window reaches the listener
 * after the config is gone, {@code ModConfigSpec$ConfigValue.get} fails its {@code checkState}, and
 * the last thing the player sees on a clean exit is a crash dialog. Nothing is lost, but the
 * session ends on a crash report either way.
 *
 * The handler exists to open a backpack from an inventory slot, which is meaningless once the
 * server config is gone, so skipping it when the spec is unloaded costs nothing.
 */
@Mixin(NeoForgeClientEventHandler.class)
public abstract class TravelersBackpackScreenKeyMixin {
   @Inject(method = "screenTickEvent", at = @At("HEAD"), cancellable = true, require = 1)
   private static void omnifix$skipWhenServerConfigUnloaded(ScreenEvent.KeyPressed.Pre event,
         CallbackInfo ci) {
      if (!TravelersBackpackConfig.serverSpec.isLoaded()) {
         ci.cancel();
      }
   }
}
