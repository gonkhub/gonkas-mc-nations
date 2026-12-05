package com.gonk.omnifix.mixin;

import java.util.Map;

import dev.ryanhcode.sable.api.physics.PhysicsPipeline;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.system.ticket.PhysicsChunkTicket;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Stops a moving ship freezing the whole server while the terrain ahead of it generates (issue #77).
 *
 * <h2>What happened</h2>
 *
 * A 60-second spark profile of a submarine cruising into new ocean (2026-12-04) had a normal tick of
 * ~13 ms but two ticks of 2.0 and 2.3 seconds, which is the "choppy" movement. 15% of the whole minute
 * was the server thread parked inside {@code ServerChunkCache.getChunk}, called from Sable's
 * {@code PhysicsChunkTicketManager.addTicket}.
 *
 * Every tick, {@code PhysicsChunkTicketManager.update} takes each sub-level's bounding box, stretches
 * it up to 20 blocks along its velocity (MAX_PREDICTION_DISTANCE), and for every chunk in that box:
 *
 * <ul>
 * <li>if the chunk is not loaded and nobody is aboard, the ship is frozen in place ("moved to
 * unloaded") until it is;</li>
 * <li>if somebody IS aboard, Sable adds a chunk ticket so the chunk starts loading - and then goes
 * straight on to {@code addTicket} for every section of the box, which calls
 * {@code level.getChunk(x, z)}. That is the blocking, generate-if-needed version, so the server
 * stops until worldgen has finished every chunk of the look-ahead.</li>
 * </ul>
 *
 * So the 20 blocks of look-ahead that were meant to give the chunk a head start are instead what
 * forces it to finish on the spot.
 *
 * <h2>The fix</h2>
 *
 * Skip {@code addTicket} for a section whose chunk is not loaded yet, unless one of the dimension's
 * sub-levels is actually overlapping it right now. The chunk ticket Sable already placed keeps it
 * loading in the background, and {@code update} runs again next tick, so the section is added to the
 * physics world the first tick its chunk is ready - usually before the ship gets there.
 *
 * If the ship does reach a chunk that is still generating, its own bounding box overlaps it and
 * Sable's original blocking load runs as before: a ship never sails into terrain the physics world
 * does not have. The difference is that the wait now only happens when the ship has truly outrun
 * worldgen, instead of every time a new chunk enters the look-ahead.
 *
 * Sections that already have a ticket are left alone without looking at the chunk, so the common
 * case costs one map lookup. Compiled against Sable 2.0.6; {@code update} ignores the returned
 * ticket (it pops it in one loop and stores it unused in the other), so returning null is safe.
 */
@Mixin(targets = "dev.ryanhcode.sable.sublevel.system.ticket.PhysicsChunkTicketManager", remap = false)
public abstract class SablePhysicsChunkWaitMixin {
   /** Blocks of slack around a sub-level's box: rotation and this tick's movement. */
   private static final double OMNIFIX_MARGIN = 2.0;

   @Shadow
   @Final
   private Map<SectionPos, PhysicsChunkTicket> physicsChunks;

   @Inject(method = "addTicket(Lnet/minecraft/world/level/Level;Ldev/ryanhcode/sable/api/physics/PhysicsPipeline;Lnet/minecraft/core/SectionPos;IIIIJ)Ldev/ryanhcode/sable/sublevel/system/ticket/PhysicsChunkTicket;",
         at = @At("HEAD"), cancellable = true, require = 0)
   private void omnifix$dontWaitForLookAhead(Level level, PhysicsPipeline pipeline, SectionPos section,
         int x, int y, int z, int index, long gameTime, CallbackInfoReturnable<PhysicsChunkTicket> cir) {
      if (physicsChunks.containsKey(section) || !(level instanceof ServerLevel server)) {
         return;
      }
      if (server.getChunkSource().getChunkNow(x, z) != null) {
         return;
      }
      if (!omnifix$occupied(server, x, z)) {
         cir.setReturnValue(null);
      }
   }

   /** True if any live sub-level's box (plus the margin) reaches into chunk column (x, z). */
   private static boolean omnifix$occupied(ServerLevel level, int chunkX, int chunkZ) {
      ServerSubLevelContainer container = SubLevelContainer.getContainer(level);
      if (container == null) {
         return true;
      }
      double minX = chunkX * 16.0, maxX = minX + 16.0;
      double minZ = chunkZ * 16.0, maxZ = minZ + 16.0;
      for (ServerSubLevel sub : container.getAllSubLevels()) {
         if (sub.isRemoved()) {
            continue;
         }
         BoundingBox3dc box = sub.boundingBox();
         if (box.maxX() + OMNIFIX_MARGIN > minX && box.minX() - OMNIFIX_MARGIN < maxX
               && box.maxZ() + OMNIFIX_MARGIN > minZ && box.minZ() - OMNIFIX_MARGIN < maxZ) {
            return true;
         }
      }
      return false;
   }
}
