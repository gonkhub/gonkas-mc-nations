package com.thee.the_e.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.simibubi.create.content.schematics.cannon.SchematicannonBlockEntity;
import com.thee.the_e.settlement.Claims;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

// A SCHEMATICANNON PRINTS INTO A CLAIM ONLY FROM INSIDE IT (thee 1.72.0, gonkhub/gonkas-mc-nations#110).
//
// Set to "Replace with Empty" or "Replace Any", a schematicannon clears or overwrites every block
// its schematic covers, up to 256 blocks from where it stands, for the price of gunpowder - and
// it places through Create's BlockHelper.placeSchematicBlock, which posts no event. shouldPlace is
// where the cannon decides, block by block, whether to fire at a target (read off the 6.0.10
// bytecode); a target in a claim the cannon is not standing in is skipped as if already done.
@Mixin(value = SchematicannonBlockEntity.class, remap = false)
public abstract class SchematicannonClaimMixin {

    @Inject(method = "shouldPlace", at = @At("HEAD"), cancellable = true)
    private void thee$notIntoClaims(BlockPos pos, BlockState state, BlockEntity be, BlockState toReplace,
            BlockState toReplaceOther, boolean isNormalCube, CallbackInfoReturnable<Boolean> cir) {
        final BlockEntity self = (BlockEntity) (Object) this;
        if (self.getLevel() != null && Claims.crosses(self.getLevel(), self.getBlockPos(), pos)) {
            cir.setReturnValue(false);
        }
    }
}
