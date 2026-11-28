package com.gonk.omnifix.mixin;

import com.fishguy129.apokinetics.content.pylon.KineticPylonBlockEntity;
import com.gonk.omnifix.support.ApokineticsChunkGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * The same load-free lookup as {@link KineticPylonManagerMixin}, applied to the Kinetic Pylon's
 * own periodic scan.
 *
 * <p>{@code addKineticCandidate} and {@code refreshKineticNetworks} both resolve scanned positions
 * with the chunk-loading {@code Level.getBlockEntity}. The scan runs every
 * {@code kineticPylon.scanIntervalTicks} ticks (80 by default) over {@code kineticPylon.radius}
 * blocks — 24, so ±2 chunks — which reaches past the pylon's own chunk. Every position out there
 * whose chunk is not loaded is a synchronous chunk load on the server thread mid-tick, and each
 * one initialises the kinetic block entities it contains, which is the same door the crash in
 * {@link KineticPylonManagerMixin} came through.
 *
 * <p>Patching only the manager would leave the pylon still able to open it. It would no longer run
 * away — the recursion needs a forced load on every lap and there would be none left further in —
 * but it is the identical mistake and worth the identical fix, and loading chunks off a scan timer
 * is a tick-time problem on its own.
 */
@Mixin(KineticPylonBlockEntity.class)
public abstract class KineticPylonBlockEntityMixin {

   @Redirect(
         method = "addKineticCandidate",
         at = @At(
               value = "INVOKE",
               target = "Lnet/minecraft/world/level/Level;getBlockEntity("
                     + "Lnet/minecraft/core/BlockPos;)"
                     + "Lnet/minecraft/world/level/block/entity/BlockEntity;"),
         require = 1)
   private BlockEntity omnifix$skipUnloadedCandidate(Level level, BlockPos pos) {
      return ApokineticsChunkGuard.loadedOnly(level, pos);
   }

   @Redirect(
         method = "refreshKineticNetworks",
         at = @At(
               value = "INVOKE",
               target = "Lnet/minecraft/world/level/Level;getBlockEntity("
                     + "Lnet/minecraft/core/BlockPos;)"
                     + "Lnet/minecraft/world/level/block/entity/BlockEntity;"),
         require = 1)
   private BlockEntity omnifix$skipUnloadedAnchor(Level level, BlockPos pos) {
      return ApokineticsChunkGuard.loadedOnly(level, pos);
   }
}
