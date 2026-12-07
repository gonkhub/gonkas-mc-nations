package com.gonk.atlas.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.gonk.atlas.world.PresetBiomes;

import net.minecraft.core.Holder;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;

// Abyss seas (#93): the Abyssal Chasm as whole sea regions, and nowhere else at sea. See
// PresetBiomes.abyss.
//
// A mixin of its own because of its priority. Alex's Caves answers this method at HEAD with
// priority -69420, ahead of everything, so the preset whitelist's handler (priority 500) never
// sees a lookup Alex's Caves took. This one is lower still, so it runs first: in an abyss sea it
// answers with the chasm, in any other unexplored sea with the source's own biome, and Alex's
// Caves' handler is never reached there. Everywhere else it returns at once.
@Mixin(value = MultiNoiseBiomeSource.class, priority = -70000)
public abstract class AbyssBiomeSourceMixin {
    @Inject(method = "getNoiseBiome(IIILnet/minecraft/world/level/biome/Climate$Sampler;)Lnet/minecraft/core/Holder;",
            at = @At("HEAD"), cancellable = true)
    private void atlas$abyssSea(int x, int y, int z, Climate.Sampler sampler,
            CallbackInfoReturnable<Holder<Biome>> cir) {
        final Holder<Biome> biome = PresetBiomes.abyss(this, x, y, z, sampler);
        if (biome != null) {
            cir.setReturnValue(biome);
        }
    }
}
