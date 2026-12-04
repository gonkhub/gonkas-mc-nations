package com.gonk.omnifix.mixin;

import java.util.Map;
import java.util.UUID;

import dev.huskuraft.effortless.api.core.Player;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Stops Effortless Building's undo history keeping logged-out players in memory (issue #28).
 *
 * <h2>What happened</h2>
 *
 * The 2026-12-04 heap dump of the empty live server (see BlueCommandsValidationLeakMixin for the
 * main holder) had a second chain to the departed player:
 *
 * <pre>
 * PlatformLoader.INSTANCES -> Effortless.structureBuilder -> undoRedoStacks[uuid]
 *   -> undoStack -> BatchOperationResult -> BlockOperation.storage -> MinecraftPlayer -> ServerPlayer
 * </pre>
 *
 * {@code EffortlessStructureBuilder} keeps one undo/redo stack per player UUID, and every operation
 * on it captures the {@code ServerPlayer} it was built with (its inventory is the operation's block
 * storage). Its {@code onPlayerLoggedOut} is an empty method, so the stack - and through it the old
 * player object, plus one more per respawn, since a respawn makes a new {@code ServerPlayer} - lives
 * until the server stops. The undo stack has no size limit either.
 *
 * <h2>The fix</h2>
 *
 * Drop the player's stack when they log out. Undo history does not survive a relog any more, which
 * is the honest version of what it did before: undoing after a relog would have refunded blocks into
 * the stale player's inventory, which no longer exists. Compiled against Effortless 3.4.0.
 */
@Mixin(targets = "dev.huskuraft.effortless.EffortlessStructureBuilder", remap = false)
public abstract class EffortlessUndoLeakMixin {
   @Shadow
   @Final
   private Map<UUID, ?> undoRedoStacks;

   @Inject(method = "onPlayerLoggedOut(Ldev/huskuraft/effortless/api/core/Player;)V", at = @At("HEAD"), require = 0)
   private void omnifix$dropHistory(Player player, CallbackInfo ci) {
      undoRedoStacks.remove(player.getId());
   }
}
