package com.thee.the_e.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.minecolonies.core.network.messages.server.CreateColonyMessage;
import com.thee.the_e.outpost.Outposts;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;

// A NEW COLONY KEEPS ITS DISTANCE (thee 1.72.0, gonkhub/gonkas-mc-nations#116).
//
// The spacing rule the outpost is held to - 512 blocks from any colony's borders and from any
// other outpost - was passed to colonies as well by the user's ruling: a colony may not be
// founded with its borders inside that distance of another colony's, or of an outpost.
//
// CreateColonyMessage.onExecute is where Minecolonies founds a colony: the message a player's
// client sends when they confirm the founding covenant at an unclaimed Town Hall, handled on the
// server (read off the 1.1.1420 bytecode; omnifix patches the same method for another reason).
// Refusing at its head is before anything is created, so there is nothing to undo. The Town Hall
// block stays where it was put, as it does when Minecolonies' own distance rule refuses.
//
// The rule itself is Outposts.refuseColony, which needs no Minecolonies and is what is tested.
// This is only the door it is asked at, and it is in an OPTIONAL config (thee.colony.mixins.json):
// a pack without Minecolonies has no such class and no colonies to space.
@Mixin(value = CreateColonyMessage.class, remap = false)
public abstract class ColonySpacingMixin {

    @Shadow
    @Final
    private BlockPos townHall;

    @Inject(method = "onExecute", at = @At("HEAD"), cancellable = true, require = 1)
    private void thee$keepsItsDistance(IPayloadContext context, ServerPlayer player, CallbackInfo ci) {
        final String refusal = Outposts.refuseColony(player.server, player.serverLevel().dimension(), townHall);
        if (refusal != null) {
            player.displayClientMessage(Component.literal(refusal), false);
            ci.cancel();
        }
    }
}
