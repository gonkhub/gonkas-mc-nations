package com.gonk.omnifix.mixin;

import com.gonk.omnifix.support.Champions;
import com.leclowndu93150.thaumaturge.api.entity.trait.MobTraitModifiers;
import com.leclowndu93150.thaumaturge.content.entity.champion.trait.ModifierChampionTrait;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;

import net.minecraft.core.Holder;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * The second half of {@link ThaumChampionScaleMixin}. {@code ModifierChampionTrait} is the champion
 * type that adds one more attribute modifier of its own; Thaumaturge registers it twice, once as
 * +0.3 movement speed and once as a "warrior" with ANOTHER +2.0 ATTACK_DAMAGE ADD_MULTIPLIED_TOTAL,
 * which on top of the base champion bonus made a x9 hit. Its attack damage is scaled by the same
 * fraction the base bonus was (see {@code Champions.thaumExtraDamage}); speed is left alone.
 */
@Mixin(value = ModifierChampionTrait.class, remap = false)
public abstract class ThaumWarriorChampionScaleMixin {
   @WrapOperation(method = "championModifiers", require = 1, at = @At(value = "INVOKE",
         target = "Lcom/leclowndu93150/thaumaturge/api/entity/trait/MobTraitModifiers;add(Lnet/minecraft/core/Holder;DLnet/minecraft/world/entity/ai/attributes/AttributeModifier$Operation;)V"))
   private void omnifix$byDistance(MobTraitModifiers mods, Holder<Attribute> attribute, double amount,
         AttributeModifier.Operation op, Operation<Void> original, @Local(argsOnly = true) LivingEntity mob) {
      final double scaled = attribute.equals(Attributes.ATTACK_DAMAGE) ? Champions.thaumExtraDamage(mob, amount) : amount;
      original.call(mods, attribute, scaled, op);
   }
}
