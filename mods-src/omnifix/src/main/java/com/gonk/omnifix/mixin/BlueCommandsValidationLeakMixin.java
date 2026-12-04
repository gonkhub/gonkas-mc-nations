package com.gonk.omnifix.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Stops BlueMap's command library from keeping a logged-out player in memory (issue #28).
 *
 * <h2>What happened</h2>
 *
 * The Nations server kept one {@code ServerPlayer} per departed player for the rest of its uptime
 * (AllTheLeaks: "ServerPlayer 1" with nobody online). A spark heap dump on 2026-12-04, taken with the
 * server empty after a single player's session, had exactly one real {@code ServerPlayer}, and every
 * path keeping it alive ran through the same field:
 *
 * <pre>
 * dispatcher root -> "bluemap" LiteralCommandNode -> bluecommands CommandCommand
 *   -> bluecommands Command.lastValidationContext -> ForgeCommandSource
 *   -> CommandSourceStack.entity -> ServerPlayer
 * </pre>
 *
 * BlueCommands caches "may this source use this command?" for one second in
 * {@code Command.isValid}: it stores the source in {@code lastValidationContext} and reuses the answer
 * if the same source asks again within the second. It never clears the field afterwards. The last
 * player to run or tab-complete any {@code /bluemap} command therefore stays reachable from the
 * server's command tree - with their inventory, advancements and connection objects - until someone
 * else touches that same command node, which on a quiet server can be days.
 *
 * <h2>The fix</h2>
 *
 * Drop the cached source when {@code isValid} returns. The only thing lost is the one-second cache,
 * which saves a handful of permission checks while a player tab-completes {@code /bluemap}; the check
 * itself ({@code checkValid}) is cheap. Targeted by name so omnifix still loads without BlueMap.
 *
 * {@code require = 0}: a BlueMap update that renames these would cost the fix, not the server's boot.
 * Mixin logs a warning when it skips, so check the boot log after a BlueMap bump.
 */
@Mixin(targets = "de.bluecolored.bluecommands.Command", remap = false)
public abstract class BlueCommandsValidationLeakMixin {
   @Shadow
   private Object lastValidationContext;

   @Shadow
   private long lastValidationTime;

   @Inject(method = "isValid(Ljava/lang/Object;)Z", at = @At("RETURN"), require = 0)
   private void omnifix$forgetSource(Object context, CallbackInfoReturnable<Boolean> cir) {
      lastValidationContext = null;
      lastValidationTime = 0L;
   }
}
