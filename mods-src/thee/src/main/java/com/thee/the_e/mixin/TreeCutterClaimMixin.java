package com.thee.the_e.mixin;

import java.util.List;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.simibubi.create.content.kinetics.saw.TreeCutter;
import com.thee.the_e.settlement.Claims;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

// A FELLED TREE IS CUT AT THE BORDER (thee 1.72.0, gonkhub/gonkas-mc-nations#110).
//
// A Create saw that cuts a log fells the whole tree it belongs to - and a tree, or a run of
// touching trees, can stand across a claim's border. findTree gathers every log, leaf and
// attachment that will come down (6.0.10 bytecode); anything in a claim the cut was not made in
// is taken off the list, and stays standing. Both kinds of saw use it, on a contraption or not.
@Mixin(value = TreeCutter.class, remap = false)
public abstract class TreeCutterClaimMixin {

    @Inject(method = "findTree", at = @At("RETURN"))
    private static void thee$stopsAtBorder(BlockGetter reader, BlockPos pos, BlockState brokenState,
            CallbackInfoReturnable<TreeCutter.Tree> cir) {
        final TreeCutter.Tree tree = cir.getReturnValue();
        if (!(reader instanceof Level level) || tree == null || tree == TreeCutter.NO_TREE) {
            return;
        }
        final TreeAccessor lists = (TreeAccessor) tree;
        thee$trim(level, pos, lists.thee$logs());
        thee$trim(level, pos, lists.thee$leaves());
        thee$trim(level, pos, lists.thee$attachments());
    }

    private static void thee$trim(Level level, BlockPos cut, List<BlockPos> blocks) {
        try {
            blocks.removeIf(block -> Claims.crosses(level, cut, block));
        } catch (UnsupportedOperationException fixed) {
            // An unmodifiable list is an empty one in practice (NO_TREE's); nothing to trim.
        }
    }
}
