package com.gonk.omnifix.support;

import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;

import com.gonk.omnifix.OmniFixConfig;

import net.minecraft.core.Holder;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.levelgen.structure.StructureSet;

/**
 * "Is this chunk too near the middle of the world for this arena?"
 * (gonkhub/gonkas-mc-nations#117; see {@code CataclysmArenaDistanceMixin}).
 *
 * A placement does not know which structure set it belongs to, so the set is found the first time
 * a placement is asked about: it is the one in this dimension's list whose placement IS that
 * object. The answer is kept by identity. A dimension holds a few dozen placements and each is
 * asked about every chunk that generates, on worldgen threads, so the table is synchronised and
 * the lookup is done once.
 *
 * Distance is from x=0, z=0 of the placement's own dimension, in blocks - the same measure
 * Cataclysm's own (unused) {@code min_distance_from_world_origin} takes, and the reason the Nether
 * arenas are listed at an eighth of the Overworld's line.
 */
public final class ArenaDistance {
   /** Placement -> its line squared, in blocks; 0 for a placement nothing is asked of. */
   private static final Map<Object, Long> LINES = Collections.synchronizedMap(new IdentityHashMap<>());
   private static volatile Map<String, Long> table;

   private ArenaDistance() {
   }

   public static boolean tooClose(Object placement, ChunkGeneratorStructureState state, int chunkX, int chunkZ) {
      if (!OmniFixConfig.ARENA_DISTANCE_ENABLED.get()) {
         return false;
      }
      Long line = LINES.get(placement);
      if (line == null) {
         line = lineFor(placement, state);
         LINES.put(placement, line);
      }
      if (line <= 0L) {
         return false;
      }
      final long x = chunkX * 16L;
      final long z = chunkZ * 16L;
      return x * x + z * z < line;
   }

   private static long lineFor(Object placement, ChunkGeneratorStructureState state) {
      for (Holder<StructureSet> set : state.possibleStructureSets()) {
         if (set.value().placement() == placement) {
            return set.unwrapKey().map(key -> table().getOrDefault(key.location().toString(), 0L)).orElse(0L);
         }
      }
      return 0L;
   }

   private static Map<String, Long> table() {
      Map<String, Long> parsed = table;
      if (parsed == null) {
         parsed = new HashMap<>();
         for (String entry : OmniFixConfig.ARENA_MIN_DISTANCE.get()) {
            final int at = entry.indexOf('=');
            if (at <= 0) {
               continue;
            }
            try {
               final long blocks = Long.parseLong(entry.substring(at + 1).trim());
               parsed.put(entry.substring(0, at).trim(), blocks * blocks);
            } catch (NumberFormatException e) {
               // The config's own validator refuses anything that is not a whole number.
            }
         }
         table = parsed;
      }
      return parsed;
   }
}
