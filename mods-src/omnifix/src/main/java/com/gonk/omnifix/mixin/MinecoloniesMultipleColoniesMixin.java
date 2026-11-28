package com.gonk.omnifix.mixin;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import com.minecolonies.core.network.messages.server.CreateColonyMessage;
import com.minecolonies.core.network.messages.server.GetColonyInfoMessage;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Lets a player found a second (third, ...) colony without being told to abandon the first.
 *
 * MineColonies 1.1.1420 allows one owned colony per player, and enforces it in two server-side
 * message handlers, each of which asks {@code IColonyManager.getIColonyByOwner(level, player)}:
 *
 *   GetColonyInfoMessage.onExecute   - sent when a player right-clicks an unclaimed Town Hall.
 *                                      If the player owns a colony it answers with
 *                                      OpenDeleteAbandonColonyMessage, the "You are already
 *                                      administering a settlement at ... abandon or delete it"
 *                                      window, instead of the founding covenant.
 *   CreateColonyMessage.onExecute    - sent when the player confirms founding. If the player
 *                                      owns a colony it refuses with "create.failed".
 *
 * The server config key {@code allowinfinitecolonies} does NOT lift either check. Its own comment
 * says what it really does: "Should players be allowed to abandon their colony to create a new one
 * easily?" - it only makes the abandon route available. The nations pack has it set to true and
 * the prompt still appears. Verified by decompiling both handlers, 2026-11-22.
 *
 * The fix answers "no owned colony" to exactly those two calls and nowhere else. Every other
 * caller of getIColonyByOwner (the /colony teleport, whoami, the "place a Town Hall first" hint
 * when a hut is placed outside any colony) still sees the player's first colony, which is the
 * right answer for each of them. Everything the founding path then does was checked to be safe
 * with an owner who already has a colony: ColonyManager.createColony only creates the save-data
 * entry, sets the owner on the NEW colony's permissions and claims its chunks. The distance
 * checks (spawn distance, minColonyDistance from other colonies) still run before it, untouched.
 *
 * The player's first colony is unaffected: nothing is abandoned, deleted, or re-owned.
 */
@Mixin(value = { GetColonyInfoMessage.class, CreateColonyMessage.class }, remap = false)
public abstract class MinecoloniesMultipleColoniesMixin {
   @Redirect(
      method = "onExecute",
      at = @At(
         value = "INVOKE",
         target = "Lcom/minecolonies/api/colony/IColonyManager;getIColonyByOwner(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/player/Player;)Lcom/minecolonies/api/colony/IColony;"
      ),
      require = 1
   )
   private IColony omnifix$ignoreOwnedColony(IColonyManager manager, Level level, Player player) {
      return null;
   }
}
