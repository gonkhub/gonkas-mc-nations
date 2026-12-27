package com.gonk.omnifix.mixin;

import java.util.Map;
import java.util.function.BiFunction;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * The Chronicle credits a world first to whoever was recorded first (gonkhub/gonkas-mc-nations#147).
 *
 * Timeline decides a world first twice. When an advancement is earned, {@code isWorldFirst} asks
 * whether anyone has it on record, and chat announces it: that is right. The Hall of Fame and the
 * server timeline then work it out again by merging every record of an advancement down to the one
 * with the lowest day index. The day index is the overworld's day time over 24000, and that can go
 * backwards ({@code /time set}, a restored level.dat). From then on anybody who earns an old
 * advancement has a "lower" day than the real first, and takes the credit.
 *
 * Records are only ever appended, so the first one met in the list is the first one made. Both
 * merges keep it. The one exception is Timeline's own retroactive import, which appends old
 * advancements at the end: an import cannot displace a first that is already on record.
 *
 * {@code require = 0}: a Timeline update that moves these costs the fix, not the boot.
 */
@Mixin(targets = "org.z2six.rpgtimeline.chronicle.server.ChronicleService", remap = false)
public abstract class TimelineWorldFirstMixin {
   @Redirect(
      method = {"findWorldFirsts", "buildServerTimeline"},
      at = @At(value = "INVOKE",
         target = "Ljava/util/Map;merge(Ljava/lang/Object;Ljava/lang/Object;Ljava/util/function/BiFunction;)Ljava/lang/Object;"),
      require = 0)
   private static Object omnifix$firstRecorded(Map<Object, Object> firsts, Object id, Object event,
         BiFunction<Object, Object, Object> lowestDay) {
      firsts.putIfAbsent(id, event);
      return firsts.get(id);
   }
}
