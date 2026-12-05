package com.gonk.omnifix.mixin;

import com.gonk.omnifix.OmnifixChunks;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Stops Crabber's Delight's fishing spots making the server wait for terrain to generate (issue #77).
 *
 * <h2>What happened</h2>
 *
 * Every 200 ticks {@code FishingSpotManager.trySpawnNearPlayer} picks five random spots within 32
 * blocks of each player and reads blocks around each one ({@code findWaterSurface}, then
 * {@code hasShoreClearance} 5 blocks out and the 4-block score scan). Those are ordinary
 * {@code getBlockState} calls, which load - and if need be generate - any chunk they land in while
 * the server thread waits.
 *
 * Standing still that never matters: everything within 32 blocks of a player is loaded. But a player
 * on a fast ship gets ahead of worldgen, and then one attempt can wait for several chunks to be
 * generated. In the 2026-12-04 profile (a submarine cruising into new ocean) this one method was
 * 5% of the server thread's whole minute, nearly all of it waiting.
 *
 * <h2>The fix</h2>
 *
 * Skip the attempt when any chunk it could touch - 32 blocks plus the 5-block shore check, plus one
 * for luck - is not loaded yet. The next attempt is only 200 ticks away, and a spot spawning in
 * terrain that is still being generated was never something a player was going to see. Spawn rates
 * for anyone who is not outrunning worldgen are unchanged. Compiled against Crabber's Delight 1.3.1.
 */
@Mixin(targets = "alabaster.crabbersdelight.common.fishingspot.FishingSpotManager", remap = false)
public abstract class CrabbersFishingSpotChunkWaitMixin {
   /** SPAWN_SEARCH_RADIUS + SHORE_CLEARANCE_RADIUS + 1. */
   private static final int OMNIFIX_REACH = 38;

   @Inject(method = "trySpawnNearPlayer(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/player/Player;)V",
         at = @At("HEAD"), cancellable = true, require = 0)
   private static void omnifix$skipUnloaded(ServerLevel level, Player player, CallbackInfo ci) {
      if (!OmnifixChunks.allLoaded(level, player.blockPosition(), OMNIFIX_REACH)) {
         ci.cancel();
      }
   }
}
