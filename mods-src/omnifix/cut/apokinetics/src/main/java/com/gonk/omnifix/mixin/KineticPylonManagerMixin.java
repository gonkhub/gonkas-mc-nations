package com.gonk.omnifix.mixin;

import com.fishguy129.apokinetics.content.pylon.KineticPylonManager;
import com.gonk.omnifix.support.ApokineticsChunkGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Stops the Kinetic Pylon from crashing the server with a {@code StackOverflowError}.
 *
 * <p>{@code calculateNetworkSources} walks every member of a kinetic network and validates each
 * one with {@code level.getBlockEntity(member.getBlockPos()) != member}. That is the chunk-loading
 * overload. A member whose chunk has unloaded — routine in this pack, where
 * {@code create_power_loader} keeps networks that straddle loaded and unloaded chunks — makes it
 * load a chunk synchronously in the middle of a block entity tick, and loading a chunk initialises
 * the Create kinetic block entities inside it, which makes their network sync, which re-enters
 * this method one stack frame deeper:
 *
 * <pre>
 * KineticNetwork.updateNetwork [TAIL] -&gt; apokinetics$syncChangedPylonSource
 *   -&gt; KineticPylonManager.networkSources -&gt; calculateNetworkSources
 *     -&gt; Level.getBlockEntity(unloaded pos) -&gt; ServerChunkCache.getChunk -&gt; chunk load
 *       -&gt; KineticBlockEntity.initialize -&gt; joins a network -&gt; updateNetwork   *round again*
 * </pre>
 *
 * <p>Nothing bounds that. {@code NETWORK_SOURCES} would normally short-circuit a repeat, but it is
 * written after {@code calculateNetworkSources} returns, so a re-entrant call always finds it
 * empty. The stack runs out first — see the 2026-08-26 21:47 server crash, where the log dropped
 * 1011 lines of the cycle repeating.
 *
 * <p>Redirecting the lookup to a load-free one removes the forced chunk load. Members in loaded
 * chunks behave exactly as before; members in unloaded chunks are skipped, which is what the
 * {@code != member} check did anyway once the chunk load had produced a rebuilt block entity.
 *
 * <p>This is an upstream bug in Apokinetics 1.0.5 and should be dropped once it is fixed there.
 * Its sibling patches are {@link KineticPylonBlockEntityMixin} and
 * {@link ApokineticsKineticNetworkMixin}, which close the same hole on the pylon's own scan and on
 * Apokinetics' {@code KineticNetwork} hook.
 */
@Mixin(KineticPylonManager.class)
public abstract class KineticPylonManagerMixin {

   @Redirect(
         method = "calculateNetworkSources",
         at = @At(
               value = "INVOKE",
               target = "Lnet/minecraft/world/level/Level;getBlockEntity("
                     + "Lnet/minecraft/core/BlockPos;)"
                     + "Lnet/minecraft/world/level/block/entity/BlockEntity;"),
         require = 1)
   private static BlockEntity omnifix$skipUnloadedNetworkMember(Level level, BlockPos pos) {
      return ApokineticsChunkGuard.loadedOnly(level, pos);
   }
}
