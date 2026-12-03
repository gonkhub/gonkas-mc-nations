package com.gonk.atlas.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.gonk.atlas.effects.ClientSky;
import com.gonk.atlas.effects.LocalWeather;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

// Local weather (#61). On the server, isRainingAt answers for the place's own storms and fair
// skies. On the client, the rain and thunder levels (which drive the rain drawn, the darkened sky,
// rain sounds and the client's own isRaining/isRainingAt) take in the local sky over the player.
@Mixin(Level.class)
public abstract class LevelWeatherMixin {
    @Inject(method = "isRainingAt", at = @At("HEAD"), cancellable = true)
    private void atlas$localRain(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
        final Level self = (Level) (Object) this;
        if (self.isClientSide()) {
            return;
        }
        final Boolean local = LocalWeather.rainingAt(self, pos);
        if (local != null) {
            cir.setReturnValue(local);
        }
    }

    @Inject(method = "getRainLevel", at = @At("RETURN"), cancellable = true)
    private void atlas$clientRain(float partial, CallbackInfoReturnable<Float> cir) {
        if (((Level) (Object) this).isClientSide()) {
            cir.setReturnValue(ClientSky.rainLevel(cir.getReturnValue(), partial));
        }
    }

    @Inject(method = "getThunderLevel", at = @At("RETURN"), cancellable = true)
    private void atlas$clientThunder(float partial, CallbackInfoReturnable<Float> cir) {
        if (((Level) (Object) this).isClientSide()) {
            cir.setReturnValue(ClientSky.thunderLevel(cir.getReturnValue(), partial));
        }
    }
}
