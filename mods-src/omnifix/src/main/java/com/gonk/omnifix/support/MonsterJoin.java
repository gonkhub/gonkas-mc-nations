package com.gonk.omnifix.support;

import com.bleepz.farfromhome.Config;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.monster.Monster;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;

/**
 * omnifix's own {@code EntityJoinLevelEvent} listener (1.12.0, gonkhub/gonkas-mc-nations#45),
 * registered at LOWEST priority in {@link com.gonk.omnifix.OmniFix} so that it runs after Far From
 * Home's band handler and after Thaumaturge has refreshed a monster's traits.
 *
 * <ol>
 *   <li>A champion of either mod standing on the starter continent stops being one
 *   ({@link Champions#strip}). New ones are never made there (the two roll mixins); this catches
 *   the ones that already exist, the first time each loads.</li>
 *   <li>A monster scaled under older rules is rebased ({@link FarFromHomeBands#rebase}).</li>
 * </ol>
 */
public final class MonsterJoin {
   private static final Logger LOG = LoggerFactory.getLogger("omnifix");

   private MonsterJoin() {
   }

   public static void onJoin(EntityJoinLevelEvent event) {
      if (event.getLevel().isClientSide() || !(event.getEntity() instanceof Monster monster)) {
         return;
      }
      if (Champions.lockedOut(monster) && Champions.strip(monster)) {
         LOG.info("removed champion status from {} at {} {} {} (starter continent)",
               EntityType.getKey(monster.getType()), monster.getBlockX(), monster.getBlockY(), monster.getBlockZ());
         // Thaumaturge renamed it "<trait> <name>"; give it back its level name.
         final int level = monster.getPersistentData().getInt(FarFromHomeBands.LEVEL_TAG);
         if (Config.SHOW_VISUAL_INDICATORS.get() && monster.getPersistentData().contains(FarFromHomeBands.LEVEL_TAG)) {
            FarFromHomeBands.nameWithLevel(monster, level);
         }
      }
      FarFromHomeBands.rebase(event);
   }
}
