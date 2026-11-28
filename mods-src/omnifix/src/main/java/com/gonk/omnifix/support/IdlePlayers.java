package com.gonk.omnifix.support;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.gonk.omnifix.OmniFixConfig;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

/**
 * How long each player has stayed in one spot (gonkhub/gonkas-mc-nations#50), for
 * {@link Champions#idleSuppressed}.
 *
 * <h2>Why not vanilla's idle timer</h2>
 *
 * {@code ServerPlayer.getLastActionTime} is what player-idle-timeout kicks on, but it is reset by
 * anything the client sends - swinging, using an item, turning the camera. A player AFK at a mob
 * farm holding the attack button, or with an auto-clicker on the kill chamber, never looks idle
 * to it. What makes a farm a farm is that the player does not go anywhere, so that is what is
 * measured here: each player has an anchor point, and the clock restarts only when they end a
 * tick more than {@code idleRadius} blocks from it (the anchor then moves to where they are).
 * Looking around, swinging, eating and stepping about inside the radius all count as staying put.
 *
 * <h2>State</h2>
 *
 * One small record per online player, keyed by UUID, in memory only: a restart or relog starts
 * the clock over, which errs towards treating a player as active. Time is the server's own tick
 * counter: a player's {@code tickCount} starts again at 0 on respawn and on every dimension
 * change (both make a new ServerPlayer), and level game time differs per dimension.
 */
public final class IdlePlayers {
   private record Anchor(Vec3 pos, int sinceTick) {
   }

   private static final Map<UUID, Anchor> ANCHORS = new ConcurrentHashMap<>();

   private IdlePlayers() {
   }

   public static void onTick(PlayerTickEvent.Post event) {
      if (!(event.getEntity() instanceof ServerPlayer player)) {
         return;
      }
      final double radius = OmniFixConfig.IDLE_RADIUS.get();
      final Anchor a = ANCHORS.get(player.getUUID());
      if (a == null || a.pos().distanceToSqr(player.position()) > radius * radius) {
         ANCHORS.put(player.getUUID(), new Anchor(player.position(), player.server.getTickCount()));
      }
   }

   public static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
      ANCHORS.remove(event.getEntity().getUUID());
   }

   /** Ticks this player has stayed within idleRadius of one spot; 0 for an unknown player. */
   public static int idleTicks(ServerPlayer player) {
      final Anchor a = ANCHORS.get(player.getUUID());
      return a == null ? 0 : Math.max(0, player.server.getTickCount() - a.sinceTick());
   }
}
