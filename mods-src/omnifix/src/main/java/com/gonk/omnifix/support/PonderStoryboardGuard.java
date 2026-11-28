package com.gonk.omnifix.support;

import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import net.createmod.ponder.api.scene.PonderStoryBoard;
import net.createmod.ponder.api.scene.SceneBuilder;
import net.createmod.ponder.api.scene.SceneBuildingUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Holds the state for {@link com.gonk.omnifix.mixin.PonderStoryboardGuardMixin}. Mixin classes are
 * merged into their target, so keeping the logger and the seen-set in an ordinary class avoids
 * relying on static initialiser merging.
 */
public final class PonderStoryboardGuard {
   private static final Logger LOGGER = LoggerFactory.getLogger("omnifix");

   /** Storyboards already reported, so a failing scene logs once instead of on every hover. */
   private static final Set<String> REPORTED = Collections.newSetFromMap(new ConcurrentHashMap<>());

   private PonderStoryboardGuard() {}

   public static void program(PonderStoryBoard board, SceneBuilder builder, SceneBuildingUtil util) {
      try {
         board.program(builder, util);
      } catch (Throwable t) {
         String id = board.getClass().getName();
         if (REPORTED.add(id)) {
            LOGGER.error("Ponder storyboard {} threw while building its scene. Showing the scene "
                  + "truncated instead of crashing the client. This is a bug in the mod that owns "
                  + "that storyboard, usually an addon compiled against a different version of its "
                  + "host mod.", id, t);
         }
      }
   }
}
