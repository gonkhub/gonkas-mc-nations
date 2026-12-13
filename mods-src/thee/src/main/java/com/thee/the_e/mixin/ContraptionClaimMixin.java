package com.thee.the_e.mixin;

import java.util.Map;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.simibubi.create.content.contraptions.AssemblyException;
import com.simibubi.create.content.contraptions.Contraption;
import com.thee.the_e.settlement.Claims;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

// A CONTRAPTION CANNOT LIFT A CLAIM'S BLOCKS (thee 1.72.0, gonkhub/gonkas-mc-nations#110).
//
// Super glue reaches 25 blocks, and whatever it holds is taken out of the world when the
// contraption assembles - with no player and no event. A bearing or a piston parked outside a
// claim could carry its walls away. searchMovedStructure is where every Create contraption, from a
// piston to a train, collects its blocks (read off the 6.0.10 bytecode); `blocks` holds them
// relative to `anchor`, the block it was assembled from. If any of them stands in a claim the
// anchor is not in, assembly fails with Create's own "cannot assemble" message, naming the reason.
//
// The anchor is kept in the contraption's save data and never moves, which is what
// BreakerClaimMixin judges a moving drill by.
//
// NOT STOPPED, and written down as accepted: a contraption setting down onto a claim. Create drops
// its own blocks as items wherever the ground is solid, so all it can overwrite is what has no
// collision - plants, torches, rails.
@Mixin(value = Contraption.class, remap = false)
public abstract class ContraptionClaimMixin {

    @Shadow
    public BlockPos anchor;

    @Shadow
    protected Map<BlockPos, StructureTemplate.StructureBlockInfo> blocks;

    @Inject(method = "searchMovedStructure", at = @At("RETURN"))
    private void thee$notFromClaims(Level level, BlockPos pos, Direction forced, CallbackInfoReturnable<Boolean> cir)
            throws AssemblyException {
        if (!cir.getReturnValueZ() || anchor == null || blocks == null) {
            return;
        }
        for (BlockPos local : blocks.keySet()) {
            final BlockPos world = anchor.offset(local);
            if (Claims.crosses(level, anchor, world)) {
                throw new AssemblyException(Component.literal("A block at " + world.toShortString()
                        + " is on claimed ground this contraption was not built on"));
            }
        }
    }
}
