package com.gonk.omnifix.mixin;

import mobchampions.config.ConfigHandler;
import mobchampions.event.MobChampionEventHandler;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Stops Mob Champions from crashing the server while a brand new world generates its spawn area.
 *
 * Mob Champions hooks {@code Mob.finalizeSpawn} and calls {@code addRandomChampion}, which rolls
 * {@code RANDOM.nextInt(ConfigHandler.Common.getTotalWeight())}. That total is a static int filled
 * in by {@code ConfigHandler.commonInit()}, and the ONLY caller of commonInit is the mod's
 * {@code ServerStartingEvent} listener. So until that event fires the total is 0, and
 * {@code Random.nextInt(0)} throws "bound must be positive".
 *
 * On a dedicated server the spawn area is generated during {@code loadLevel}, BEFORE
 * ServerStartingEvent. Any structure placed there that spawns its own mobs - a pillager outpost
 * is the one that hit us - finalizes those mobs into an uninitialised Mob Champions and takes the
 * server down with "Feature placement". Observed 2026-11-22 on the first boot of the nations pack's
 * fresh Continents/Cascades world. An existing world never shows it, because its spawn area was
 * already generated the first time it booted, which is why it went unnoticed.
 *
 * The same static init also fills the spawn-type blacklist, so before the event that check is
 * empty too, and the mob only reaches nextInt because the blacklist (which in this pack includes
 * STRUCTURE) has not been read yet. Skipping champion assignment while the weight table is empty
 * is therefore exactly what the configured blacklist would have done for these mobs, and it costs
 * nothing once the server has started: the total is never 0 after commonInit with the shipped
 * weights.
 *
 * Calling commonInit ourselves was considered and rejected: this runs on parallel worldgen worker
 * threads, and commonInit mutates shared static collections with no locking.
 */
@Mixin(value = MobChampionEventHandler.class, remap = false)
public abstract class MobChampionsEarlySpawnMixin {
   @Inject(method = "addRandomChampion", at = @At("HEAD"), cancellable = true, require = 1)
   private static void omnifix$skipBeforeConfigInit(LivingEntity entity, CallbackInfo ci) {
      if (ConfigHandler.Common.getTotalWeight() <= 0) {
         ci.cancel();
      }
   }
}
