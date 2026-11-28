package com.gonk.omnifix.support;

import com.gonk.omnifix.OmniFixConfig;
import com.simibubi.create.infrastructure.config.AllConfigs;

/**
 * The windmill altitude curve, kept out of the mixin so the arithmetic is plain Java that can be
 * read (and tested) without Mixin in the way. See {@code WindmillAltitudeBonusMixin} for where it
 * plugs into Create and {@link OmniFixConfig} for the numbers.
 */
public final class WindmillAltitude {
   private WindmillAltitude() {
   }

   /** Multiplier for a bearing at {@code y}: 1.0 up to startY, straight line to max at fullY. */
   public static double multiplier(int y) {
      if (!OmniFixConfig.SPEC.isLoaded() || !OmniFixConfig.WINDMILL_ALTITUDE_ENABLED.get()) {
         return 1.0;
      }
      final int start = OmniFixConfig.WINDMILL_BONUS_START_Y.get();
      final int full = OmniFixConfig.WINDMILL_BONUS_FULL_Y.get();
      final double max = OmniFixConfig.WINDMILL_MAX_MULTIPLIER.get();
      if (y <= start) {
         return 1.0;
      }
      // fullY <= startY is a misconfiguration; treat it as a step to the full bonus above startY
      // rather than dividing by zero or going negative.
      if (y >= full || full <= start) {
         return max;
      }
      return 1.0 + (max - 1.0) * (y - start) / (double) (full - start);
   }

   /**
    * Applies the multiplier to Create's own speed, keeping its sign (the bearing's direction) and
    * rounding to whole RPM, capped at Create's maxRotationSpeed.
    */
   public static float scale(float speed, int y) {
      final double m = multiplier(y);
      if (m == 1.0) {
         return speed;
      }
      final int cap = AllConfigs.server().kinetics.maxRotationSpeed.get();
      final long rpm = Math.min(Math.round(Math.abs(speed) * m), cap);
      return Math.copySign((float) rpm, speed);
   }
}
