package com.gonk.omnifix.mixin;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.gonk.omnifix.OmnifixChunks;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Stops Tide's fishing-info scan making the server wait for terrain to generate (issue #77).
 *
 * <h2>What happened</h2>
 *
 * Every 20 ticks, for every player, {@code FishingInfoManager.scanForNearbyInformationalBlocks} reads
 * every block within 6 blocks across and 3 up and down, looking for placed blocks that feed Tide's
 * fishing info display. They are plain {@code getBlockState} calls, so a chunk that is not loaded
 * yet gets loaded - or generated - on the spot while the server thread waits.
 *
 * Normally the player's own chunks are always loaded. On a fast ship they are not: the player can be
 * carried into chunks that are still generating, and in the 2026-12-04 profile (a submarine cruising
 * into new ocean) this scan was 3% of the server thread's whole minute, almost all of it waiting.
 *
 * <h2>The fix</h2>
 *
 * When any chunk the scan would read is not loaded, keep the previous scan's result instead of
 * scanning. The next scan is a second away, and whatever blocks were nearby a moment ago are the
 * best answer there is until the chunks arrive. Compiled against Tide 2.1.1.
 */
@Mixin(targets = "com.li64.tide.data.informational.FishingInfoManager", remap = false)
public abstract class TideInfoScanChunkWaitMixin {
   /** The scan's 6-block horizontal reach, plus one. */
   private static final int OMNIFIX_REACH = 7;

   @Shadow
   @Final
   private static Map<UUID, Set<Item>> NEARBY_BLOCK_ITEMS;

   @Inject(method = "scanForNearbyInformationalBlocks(Lnet/minecraft/server/level/ServerPlayer;)Ljava/util/Set;",
         at = @At("HEAD"), cancellable = true, require = 0)
   private static void omnifix$keepLastScan(ServerPlayer player, CallbackInfoReturnable<Set<Item>> cir) {
      if (!OmnifixChunks.allLoaded(player.serverLevel(), player.blockPosition(), OMNIFIX_REACH)) {
         Set<Item> last = NEARBY_BLOCK_ITEMS.get(player.getUUID());
         cir.setReturnValue(last != null ? last : new HashSet<>());
      }
   }
}
