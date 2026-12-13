package com.thee.the_e.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.github.alexmodguy.alexscaves.server.entity.item.NuclearExplosionEntity;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.thee.the_e.settlement.Claims;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;

// THE NUKE CARVES NOTHING ON CLAIMED GROUND (thee 1.72.0, gonkhub/gonkas-mc-nations#110).
//
// Alex's Caves' nuclear bomb is craftable, can be set off from any distance with a remote
// detonator, and carves a 48-block sphere by setting blocks directly: its Explosion is a dummy
// that is never exploded, so no claim ever heard of it. removeChunk walks the sphere one 16x16
// column at a time and asks isDestroyable of each block (2.0.4 bytecode); a block on claimed
// ground is answered "no" and left standing, whoever set the bomb off and wherever. Entities are
// hurt as before - this is about ground, like every explosion rule here.
//
// The column is the bomb's own, not a chunk, so the claim is asked block by block; the last chunk
// looked at is remembered, since one column touches at most four.
//
// An OPTIONAL config (thee.alexscaves.mixins.json): a pack without Alex's Caves has no bomb.
@Mixin(value = NuclearExplosionEntity.class, remap = false)
public abstract class NuclearExplosionClaimMixin {

    private long thee$chunk = Long.MIN_VALUE;
    private boolean thee$claimed;

    @WrapOperation(method = "removeChunk", require = 1, at = @At(value = "INVOKE",
            target = "Lcom/github/alexmodguy/alexscaves/server/entity/item/NuclearExplosionEntity;isDestroyable(Lnet/minecraft/world/level/block/state/BlockState;)Z"))
    private boolean thee$sparesClaims(NuclearExplosionEntity self, BlockState state, Operation<Boolean> original,
            @Local(ordinal = 0) BlockPos.MutableBlockPos carve) {
        final long chunk = (((long) (carve.getX() >> 4)) << 32) | ((carve.getZ() >> 4) & 0xffffffffL);
        if (chunk != thee$chunk) {
            thee$chunk = chunk;
            thee$claimed = Claims.covers(((Entity) self).level(), carve)
                    && com.thee.the_e.market.MarketData.config().claims().borders();
        }
        return !thee$claimed && original.call(self, state);
    }
}
