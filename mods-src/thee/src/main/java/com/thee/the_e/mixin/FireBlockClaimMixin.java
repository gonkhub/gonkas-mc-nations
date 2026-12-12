package com.thee.the_e.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.thee.the_e.settlement.Claims;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.FireBlock;
import net.minecraft.world.level.block.state.BlockState;

// FIRE DOES NOT BURN CLAIMED GROUND (thee 1.67.0, gonkhub/gonkas-mc-nations#110).
//
// Minecolonies keeps hands and explosions off a colony's blocks. Nothing kept fire off them: a
// flint and steel at the edge of somebody's town, a lava bucket, a lightning strike, and the fire
// did the rest. Every one of those ends in vanilla's FireBlock, so that is where it is stopped,
// whatever lit it.
//
// TWO INJECTIONS, FOR THE TWO THINGS A FIRE DOES:
//
//   checkBurnOut   is the one place fire destroys a block (and lights TNT). Cancelled when the
//                  BLOCK ABOUT TO BURN is on claimed ground - the fire itself may be outside it,
//                  which is the case that matters: a fire lit one block beyond the border.
//
//   tick           is where a fire ages, spreads and looks for things to burn. A fire standing ON
//                  claimed ground does none of it. If it stands on something that burns for ever
//                  (netherrack, in the Overworld) it is a fireplace somebody built and it stays,
//                  standing still; anything else goes out on its first tick, about two seconds
//                  after it was lit. Without this a fire that could never burn its fuel away
//                  would sit on a wooden floor for good and walk across it.
//
// Soul fire is another block and never spread. Campfires, furnaces and Create's burners are not
// fire blocks. Nothing outside a claim changes.
//
// VANILLA'S CLASS, SO THIS CONFIG IS REQUIRED (thee.mixins.json): if a NeoForge update renames
// either method the game stops at startup and says so, rather than starting with claims that
// burn and nothing to show for it.
@Mixin(FireBlock.class)
public abstract class FireBlockClaimMixin {

    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void thee$noFireOnClaims(BlockState state, ServerLevel level, BlockPos pos, RandomSource random,
            CallbackInfo ci) {
        if (!Claims.fireproof(level, pos)) {
            return;
        }
        ci.cancel();
        if (!level.getBlockState(pos.below()).is(level.dimensionType().infiniburn())) {
            level.removeBlock(pos, false);
        }
    }

    @Inject(method = "checkBurnOut", at = @At("HEAD"), cancellable = true)
    private void thee$nothingBurnsOnClaims(Level level, BlockPos pos, int chance, RandomSource random, int age,
            Direction face, CallbackInfo ci) {
        if (Claims.fireproof(level, pos)) {
            ci.cancel();
        }
    }
}
