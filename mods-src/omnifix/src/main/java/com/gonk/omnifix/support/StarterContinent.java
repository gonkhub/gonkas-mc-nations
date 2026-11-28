package com.gonk.omnifix.support;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.world.RegionLookup;
import com.gonk.atlas.world.WorldgenState;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.neoforged.fml.ModList;

/**
 * "Is this monster on the starter continent?" for the champion lockout
 * (gonkhub/gonkas-mc-nations#45).
 *
 * The starter continent is atlas plate (0, 0): atlas guarantees that address never moves and the
 * continent never changes. A position belongs to whichever plate atlas's own region lookup says,
 * which takes in the plate's surrounding sea as well as its land, so a drowned off the coast counts
 * as on the starter continent too. Only the overworld has plates.
 *
 * Every atlas class is referenced from {@link Atlas} only, and that is only touched after
 * {@code ModList} says atlas is loaded, so omnifix still loads without atlas. Without atlas, or on
 * a world atlas has not set up, it falls back to a radius around spawn that matches the starter
 * continent's coast in the Nations world (the 4.8k anchor of the level curve).
 */
public final class StarterContinent {
   private static final double FALLBACK_RADIUS = 4800;
   private static Boolean atlasLoaded;

   private StarterContinent() {
   }

   public static boolean contains(Entity entity) {
      final Level level = entity.level();
      if (!(level instanceof ServerLevel server) || level.dimension() != Level.OVERWORLD) {
         return false;
      }
      if (atlasLoaded == null) {
         atlasLoaded = ModList.get().isLoaded("atlas");
      }
      if (atlasLoaded) {
         final Boolean onPlate = Atlas.onStarterPlate(entity.getBlockX(), entity.getBlockZ());
         if (onPlate != null) {
            return onPlate;
         }
      }
      final BlockPos spawn = server.getSharedSpawnPos();
      final double dx = spawn.getX() - entity.getX();
      final double dz = spawn.getZ() - entity.getZ();
      return dx * dx + dz * dz <= FALLBACK_RADIUS * FALLBACK_RADIUS;
   }

   private static final class Atlas {
      /** null when atlas has no geometry for this world (not an atlas world, or not set up yet). */
      static Boolean onStarterPlate(int x, int z) {
         final AtlasGeometry g = WorldgenState.geometry();
         if (g == null) {
            return null;
         }
         final AtlasGeometry.Plate plate = RegionLookup.chunk(g, x >> 4, z >> 4).plate();
         return plate != null && plate.i() == 0 && plate.j() == 0;
      }
   }
}
