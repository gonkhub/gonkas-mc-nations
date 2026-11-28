package com.gonk.omnifix.mixin;

import com.gonk.omnifix.support.Champions;

import mobchampions.event.MobChampionEventHandler;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Mob Champions does not roll on the starter continent, nor for a monster Thaumaturge already made
 * its champion (gonkhub/gonkas-mc-nations#45; see {@link Champions}).
 *
 * {@code addRandomChampion} is Mob Champions' one roll, reached from two places: the RETURN of
 * {@code Mob.finalizeSpawn} (natural spawns, before the monster joins the level) and the RETURN of
 * {@code PersistentEntitySectionManager.addEntity} (after {@code EntityJoinLevelEvent}, so after
 * Thaumaturge has rolled). Skipping it leaves the rank unset, which the mod treats as an ordinary
 * monster. {@link ThaumChampionRollMixin} covers Thaumaturge's side.
 *
 * 1.13.0 (#50): a NEW monster near an idle player usually loses the roll (see
 * {@link Champions#idleSuppressed}). Cancelling would not do here: the rank would stay unset, and
 * the second call site (the monster joining the level a moment later) would roll it again. So it
 * is made an ordinary monster the way Mob Champions makes blacklisted spawns one,
 * {@code addNormalMob}, which records the rank as COMMON and so ends the mod's rolling for it.
 * Only monsters still unrolled and not yet in a level count as new: the join-time call also runs
 * for every monster loaded from disk, and a saved champion must never be demoted by it.
 */
@Mixin(value = MobChampionEventHandler.class, remap = false)
public abstract class MobChampionsRollMixin {
   @Inject(method = "addRandomChampion", at = @At("HEAD"), cancellable = true, require = 1)
   private static void omnifix$gate(LivingEntity entity, CallbackInfo ci) {
      if (Champions.lockedOut(entity) || (Champions.noDoubleChampions() && Champions.isThaumChampion(entity))) {
         ci.cancel();
      } else if (!entity.isAddedToLevel() && Champions.mobChampionsUnrolled(entity) && Champions.idleSuppressed(entity)) {
         MobChampionEventHandler.addNormalMob(entity);
         ci.cancel();
      }
   }
}
