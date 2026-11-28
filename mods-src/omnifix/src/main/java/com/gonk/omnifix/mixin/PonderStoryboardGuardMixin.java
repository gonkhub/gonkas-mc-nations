package com.gonk.omnifix.mixin;

import com.gonk.omnifix.support.PonderStoryboardGuard;
import net.createmod.ponder.api.scene.PonderStoryBoard;
import net.createmod.ponder.api.scene.SceneBuilder;
import net.createmod.ponder.api.scene.SceneBuildingUtil;
import net.createmod.ponder.foundation.registration.PonderSceneRegistry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Stops one broken Ponder storyboard from killing the client.
 *
 * {@code PonderSceneRegistry.compileScene} builds a scene by handing a fresh {@code SceneBuilder}
 * to the storyboard that an addon registered. Nothing between that call and
 * {@code ItemStack.getTooltipLines} catches anything, so a storyboard that throws takes the whole
 * game down through this path:
 *
 * <pre>
 * onItemTooltip -> PonderTooltipHandler.addToTooltip -> deferredTick -> PonderUI.of
 *   -> PonderSceneRegistry.compile -> compileScene -> someAddon::itsScene   *boom*
 * </pre>
 *
 * That is a mouse-over. Hovering an item in JEI is enough to trigger it, which turns any addon
 * whose storyboard references a field its host mod has since removed into a crash on cursor
 * movement. Create: Enchantment Industry 2.5.0-preview-alpha1 is the live example: its
 * {@code CEIAXPonderScenes.bulkSalvaging} reads {@code Apoth$Items.RARE_MATERIAL}, which
 * Apotheosis dropped in 8.6.0, so it throws {@code NoSuchFieldError} every time the scene compiles.
 *
 * Catching around the storyboard call turns that into a truncated scene and one log line. The
 * scene keeps whatever it had built before the throw, which is a cosmetic loss on a single ponder
 * page, and the client stays up. This is deliberately generic rather than a patch aimed at CEI:
 * an addon reaching for an API that moved underneath it is the recurring failure in this pack, and
 * none of those should ever be reachable from a tooltip.
 */
@Mixin(PonderSceneRegistry.class)
public abstract class PonderStoryboardGuardMixin {
   @Redirect(
         method = "compileScene",
         at = @At(
               value = "INVOKE",
               target = "Lnet/createmod/ponder/api/scene/PonderStoryBoard;program("
                     + "Lnet/createmod/ponder/api/scene/SceneBuilder;"
                     + "Lnet/createmod/ponder/api/scene/SceneBuildingUtil;)V"),
         require = 1)
   private static void omnifix$guardStoryboard(PonderStoryBoard board, SceneBuilder builder,
         SceneBuildingUtil util) {
      PonderStoryboardGuard.program(board, builder, util);
   }
}
