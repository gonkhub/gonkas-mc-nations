package com.gonk.omnifix.mixin;

import com.gonk.omnifix.support.ApokineticsChunkGuard;
import com.simibubi.create.content.kinetics.KineticNetwork;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * The last of the four load-free lookups, on the other half of the loop described in
 * {@link KineticPylonManagerMixin}.
 *
 * <p>Apokinetics injects {@code apokinetics$syncChangedPylonSource} at the tail of
 * {@code KineticNetwork.updateNetwork}. It walks {@code members} and validates each one with the
 * chunk-loading {@code Level.getBlockEntity} exactly as {@code calculateNetworkSources} does — the
 * same collection, the same check — and then calls {@code member.updateFromNetwork(..)}, which is
 * the method Apokinetics has hooked with {@code apokinetics$capturePylonNetworkState}, which calls
 * back into {@code KineticPylonManager.networkSources}. This method both opens the door and stands
 * on the other side of it. Since the crash proves {@code members} does hold block entities in
 * unloaded chunks, leaving this one alone would leave a forced chunk load on the live path and the
 * crash still reachable.
 *
 * <h2>Why the selector has no method name</h2>
 *
 * <p>Mixin renames the handlers it merges into a target. The crash report shows Apokinetics' other
 * hook arriving as {@code handler$dcl000$apokinetics$capturePylonNetworkState}, so by the time this
 * mixin runs the method is not called {@code apokinetics$syncChangedPylonSource} any more, and the
 * generated prefix is an internal counter that must not be hardcoded.
 *
 * <p>{@code MemberInfo} normalises an empty selector name to null and
 * {@code MemberInfo.matches} returns a match for a null name, so a selector that carries only a
 * descriptor matches whatever Mixin renamed the handler to. {@code (CallbackInfo)V} is narrow
 * enough to be exact here: Create's own two {@code Level.getBlockEntity} calls in this class sit in
 * {@code calculateCapacity()F} and {@code calculateStress()F} and are not eligible, Apokinetics'
 * other handlers on this class all take {@code CallbackInfoReturnable} or a leading
 * {@code KineticBlockEntity}, and no other mod in the pack mixes into {@code KineticNetwork}. The
 * {@code require = 1} inherited from the config asserts that at load: exactly this one call site,
 * or a reported failure.
 *
 * <p>The raised priority makes this apply after Apokinetics' own mixin, so the handler exists to be
 * matched. Being aimed at another mod's merged method makes this the most brittle of the four,
 * which is why all of them live in {@code omnifix.compat.mixins.json} — it is {@code required:
 * false}, so if a future Apokinetics drops this hook the pack still boots and the other three,
 * which target ordinary Apokinetics classes, still hold.
 */
@Mixin(value = KineticNetwork.class, priority = 1500)
public abstract class ApokineticsKineticNetworkMixin {

   @Redirect(
         method = "(Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfo;)V",
         at = @At(
               value = "INVOKE",
               target = "Lnet/minecraft/world/level/Level;getBlockEntity("
                     + "Lnet/minecraft/core/BlockPos;)"
                     + "Lnet/minecraft/world/level/block/entity/BlockEntity;"),
         require = 1)
   private BlockEntity omnifix$skipUnloadedSyncTarget(Level level, BlockPos pos) {
      return ApokineticsChunkGuard.loadedOnly(level, pos);
   }
}
