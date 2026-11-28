package com.gonk.omnifix.mixin;

import com.gonk.omnifix.support.Champions;
import com.leclowndu93150.thaumaturge.content.entity.champion.ChampionEvents;

import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Thaumaturge's champion roll is lost on the starter continent, and by a monster Mob Champions
 * already ranked (gonkhub/gonkas-mc-nations#45; see {@link Champions}).
 *
 * {@code ChampionEvents.onEntityJoin} asks {@code winsRoll} and, either way, marks the monster as
 * rolled ({@code thaumaturge:champion_rolled}), so a monster that loses here is never rolled again
 * - not even if it later walks off the starter continent.
 *
 * Order: for a natural spawn Mob Champions rolls first, at the RETURN of {@code Mob.finalizeSpawn},
 * which runs before the monster is added to the level; Thaumaturge rolls after, in
 * {@code EntityJoinLevelEvent}. So "already a Mob Champion" can be checked here. The other order
 * is {@link MobChampionsRollMixin}.
 *
 * 1.13.0 (#50): also lost, usually, next to an idle player ({@link Champions#idleSuppressed}).
 * winsRoll is only asked once per monster, so this is a single draw.
 */
@Mixin(value = ChampionEvents.class, remap = false)
public abstract class ThaumChampionRollMixin {
   @Inject(method = "winsRoll", at = @At("HEAD"), cancellable = true, require = 1)
   private static void omnifix$gate(Level level, Monster monster, CallbackInfoReturnable<Boolean> cir) {
      if (Champions.lockedOut(monster) || (Champions.noDoubleChampions() && Champions.isMobChampion(monster))
            || Champions.idleSuppressed(monster)) {
         cir.setReturnValue(false);
      }
   }
}
