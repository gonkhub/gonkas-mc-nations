package com.gonk.omnifix;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

/**
 * Shared check for the "don't make the server wait for worldgen" fixes (issue #77).
 */
public final class OmnifixChunks {
   private OmnifixChunks() {
   }

   /**
    * True if every chunk within {@code reach} blocks of {@code centre} (horizontally) is fully
    * loaded. Never loads anything itself: {@code getChunkNow} only looks in the cache.
    */
   public static boolean allLoaded(ServerLevel level, BlockPos centre, int reach) {
      int minX = (centre.getX() - reach) >> 4, maxX = (centre.getX() + reach) >> 4;
      int minZ = (centre.getZ() - reach) >> 4, maxZ = (centre.getZ() + reach) >> 4;
      for (int x = minX; x <= maxX; x++) {
         for (int z = minZ; z <= maxZ; z++) {
            if (level.getChunkSource().getChunkNow(x, z) == null) {
               return false;
            }
         }
      }
      return true;
   }
}
