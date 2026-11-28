package com.gonk.omnifix.support;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Holds the replacement lookup used by the Apokinetics pylon patches in
 * {@link com.gonk.omnifix.mixin}. Mixin classes are merged into their target, so keeping the one
 * implementation the four call sites share in an ordinary class avoids duplicating it into four
 * different mods' classes.
 */
public final class ApokineticsChunkGuard {

   private ApokineticsChunkGuard() {}

   /**
    * {@link Level#getBlockEntity(BlockPos)} with the chunk load taken out: returns {@code null}
    * rather than pulling an unloaded chunk in, so it is safe to call while block entities tick.
    *
    * <p>The behaviour is identical whenever the chunk is already loaded. When it is not, vanilla
    * would load it and then hand back a block entity freshly rebuilt from NBT, which is never the
    * stale object the caller was holding, so every Apokinetics caller discards it anyway. The
    * chunk load was pure side effect.
    *
    * <p>The thread check vanilla does against {@code Level.thread} is not repeated here because
    * the private field is not reachable and it is redundant: {@code ServerChunkCache.getChunkNow}
    * already returns {@code null} off the main thread, and vanilla skips the check client-side.
    */
   public static BlockEntity loadedOnly(Level level, BlockPos pos) {
      if (level == null || pos == null || level.isOutsideBuildHeight(pos)) {
         return null;
      }

      LevelChunk chunk = level.getChunkSource().getChunkNow(
            SectionPos.blockToSectionCoord(pos.getX()),
            SectionPos.blockToSectionCoord(pos.getZ()));
      if (chunk == null) {
         return null;
      }

      return chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.IMMEDIATE);
   }
}
