package com.gonk.omnifix.mixin;

import com.gonk.omnifix.support.ArenaDistance;

import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Cataclysm's boss arenas do not generate near the middle of the world
 * (gonkhub/gonkas-mc-nations#117; see {@link ArenaDistance} and the {@code arenas} config).
 *
 * Every Cataclysm structure set uses the mod's own placement, {@code CataclysmRandomSpread}, and
 * {@code isPlacementChunk} is where that placement says whether a chunk is the one its grid cell
 * picked. Answering "no" there is all it takes: generation asks it for every chunk, and
 * {@code /locate} and the mod's eye items only ever report a chunk generation has agreed to.
 *
 * The placement already carries an optional {@code min_distance_from_world_origin} that does the
 * same thing, read in this same method, and no structure set of the mod's sets it. Setting it
 * would mean replacing Cataclysm's structure set files from a data pack, and whether this mod's
 * copy or Cataclysm's own wins is a matter of pack order that nothing here controls. So the line
 * is drawn in code, where it cannot lose.
 *
 * Named by string and in the optional config: without Cataclysm the mixin has no target and is
 * skipped. The method overrides a vanilla one, so it has the same name at run time.
 */
@Mixin(targets = "com.github.L_Ender.cataclysm.world.structures.placements.CataclysmRandomSpread", remap = false)
public abstract class CataclysmArenaDistanceMixin {
   @Inject(method = "isPlacementChunk", at = @At("HEAD"), cancellable = true, require = 1)
   private void omnifix$pastTheLine(ChunkGeneratorStructureState state, int x, int z,
         CallbackInfoReturnable<Boolean> cir) {
      if (ArenaDistance.tooClose(this, state, x, z)) {
         cir.setReturnValue(false);
      }
   }
}
