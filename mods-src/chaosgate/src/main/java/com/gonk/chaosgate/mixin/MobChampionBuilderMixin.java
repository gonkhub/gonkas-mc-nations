package com.gonk.chaosgate.mixin;

import com.gonk.chaosgate.ChaosGate;
import com.gonk.chaosgate.ChaosGateConfig;
import mobchampions.attachments.MobChampionDataAttachment;
import mobchampions.network.MobChampion;
import mobchampions.util.MobChampionBuilder;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * MobChampions picks a rank from flat weights, so Legendary - +270% of base health as an
 * ADD_MULTIPLIED_BASE modifier on top of whatever Far From Home already wrote into the base,
 * plus 15 armor, full knockback immunity, netherite gear and a glow - is exactly as likely one
 * chunk from spawn as it is a million blocks out.
 *
 * The caller sets the rank on the entity's attachment and then calls {@code build}, so capping
 * here means also correcting the attachment; otherwise the client would render the mob with the
 * uncapped rank's name and colour. Re-entering {@code build} with the capped rank recurses
 * exactly once, since {@code capRank} is idempotent on an already-allowed rank.
 *
 * Known cosmetic edge: the caller's spawn announcement reads the rank from its own local, not
 * from the attachment, so a Legendary capped to Epic near spawn can still print the Legendary
 * line. That needs a player within {@code spawnMessageRange} (64 by default) to be seen at all.
 */
@Mixin(MobChampionBuilder.class)
public class MobChampionBuilderMixin {
   @Inject(method = "build", at = @At("HEAD"), cancellable = true, require = 1)
   private static void chaosgate$capRank(LivingEntity entity, MobChampion.Rank rank, CallbackInfo ci) {
      if (entity.level().isClientSide() || !ChaosGateConfig.capChampionRank()) {
         return;
      }

      MobChampion.Rank capped = ChaosGate.capRank(ChaosGate.blocksFromSpawn(entity), rank);
      if (capped == rank) {
         return;
      }

      MobChampionDataAttachment.getData(entity).ifPresent(data -> data.setRank(capped));
      ci.cancel();

      if (capped != MobChampion.Rank.COMMON) {
         MobChampionBuilder.build(entity, capped);
      }
   }
}
