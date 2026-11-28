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

// A region preset's biome whitelist. See PresetBiomes.
//
// At HEAD, not RETURN: TerraBlender answers this method itself at HEAD and cancels, so a RETURN
// injection never runs with TerraBlender installed. Priority 500 puts this handler ahead of
// TerraBlender's (default 1000). In a region with no whitelist it returns at once and
// TerraBlender (or vanilla) answers as before; in one with a whitelist PresetBiomes works out
// the biome the same way they would, then applies the whitelist.
@Mixin(value = MultiNoiseBiomeSource.class, priority = 500)
public abstract class MultiNoiseBiomeSourceMixin {
    @Inject(method = "getNoiseBiome(IIILnet/minecraft/world/level/biome/Climate$Sampler;)Lnet/minecraft/core/Holder;",
            at = @At("HEAD"), cancellable = true)
    private void atlas$presetBiome(int x, int y, int z, Climate.Sampler sampler,
            CallbackInfoReturnable<Holder<Biome>> cir) {
        final Holder<Biome> biome = PresetBiomes.resolve(this, x, y, z, sampler);
        if (biome != null) {
            cir.setReturnValue(biome);
        }
    }
}
