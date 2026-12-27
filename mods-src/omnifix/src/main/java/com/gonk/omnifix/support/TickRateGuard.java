package com.gonk.omnifix.support;

import com.gonk.omnifix.OmniFixConfig;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerTickRateManager;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Keeps /tick from taking a dedicated server down (gonkhub/gonkas-mc-nations#143).
 *
 * <h2>What happened</h2>
 *
 * {@code /tick rate 10000} on the live server. A tick is then due every 0.1 ms and takes 4, so the
 * due time falls behind the real one without end. Vanilla only forgives a server that is behind
 * after ten seconds OF DUE TIME, which at 0.1 ms a tick is 100,000 ticks; the watchdog looks at the
 * same gap and stopped the server first, six times. The seventh time it lived, everyone left, and it
 * ran at some 3,000 ticks a second for five days: every login timed out and the world clock went from
 * tens of millions of ticks to 1.3 billion.
 *
 * <h2>The guard</h2>
 *
 * {@link com.gonk.omnifix.mixin.TickRateCapMixin} refuses a rate above {@code tickRate.max}. This
 * class puts a raised rate back to 20, and ends a sprint, once nobody is online. A single-player
 * world is left alone.
 */
public final class TickRateGuard {
   private static final Logger LOGGER = LoggerFactory.getLogger("omnifix");
   private static final float NORMAL = 20.0F;

   private TickRateGuard() {
   }

   /** Whether {@code /tick rate <rate>} is to be refused on this server. */
   public static boolean refuses(MinecraftServer server, float rate) {
      final int max = OmniFixConfig.TICK_RATE_MAX.get();
      return server.isDedicatedServer() && max > 0 && rate > Math.max(max, NORMAL);
   }

   public static void onServerTick(ServerTickEvent.Post event) {
      final MinecraftServer server = event.getServer();
      final ServerTickRateManager ticks = server.tickRateManager();
      if (ticks.tickrate() <= NORMAL && !ticks.isSprinting()) {
         return;
      }
      if (!server.isDedicatedServer() || !OmniFixConfig.TICK_RATE_RESET_WHEN_EMPTY.get()
            || server.getPlayerCount() > 0) {
         return;
      }
      LOGGER.info("[omnifix] nobody is online: tick rate back to 20 (was {}, sprinting: {})", ticks.tickrate(),
            ticks.isSprinting());
      ticks.stopSprinting();
      if (ticks.tickrate() > NORMAL) {
         ticks.setTickRate(NORMAL);
      }
   }
}
