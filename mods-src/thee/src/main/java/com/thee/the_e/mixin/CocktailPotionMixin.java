package com.thee.the_e.mixin;

import java.util.ArrayList;
import java.util.List;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.github.ysbbbbbb.kaleidoscopetavern.util.CocktailEffectHelper;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.alchemy.PotionContents;

// BREWED POTIONS COUNT IN A COCKTAIL (thee 1.73.0, gonkhub/gonkas-mc-nations#123; ruled
// 2026-12-14: the tavern is the one brewing system, and the Shaker takes the brewing stand's
// potions too).
//
// Kaleidoscope Tavern's Shaker makes a Signature Cocktail from three drinks that match no recipe,
// carrying every effect of all three. collectFromStorage reads a potion's effects from
// PotionContents.customEffects() only (1.2.0 bytecode), so a potion brewed at the stand - whose
// effect comes from its base potion, not from extras - added nothing: vanilla's, and thee's own
// Resistance, Absorption, Health Boost, Featherfall, Wayfarer and Cleansing. Mob Champions'
// medkits, which ARE extras, already counted. Here every effect the potion gives when drunk
// counts, the base potion's and the extras alike, through the tavern's own merge rule unchanged.
//
// An OPTIONAL config (thee.tavern.mixins.json): a pack without the tavern has no Shaker.
@Mixin(value = CocktailEffectHelper.class, remap = false)
public abstract class CocktailPotionMixin {

    @WrapOperation(method = "collectFromStorage", require = 1, at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/item/alchemy/PotionContents;customEffects()Ljava/util/List;"))
    private static List<MobEffectInstance> thee$everyEffect(PotionContents contents,
            Operation<List<MobEffectInstance>> original) {
        final List<MobEffectInstance> all = new ArrayList<>();
        contents.getAllEffects().forEach(all::add);
        return all;
    }
}
