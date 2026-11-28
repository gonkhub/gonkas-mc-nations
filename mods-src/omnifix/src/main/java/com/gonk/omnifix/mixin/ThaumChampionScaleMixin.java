package com.gonk.omnifix.mixin;

import com.gonk.omnifix.support.Champions;
import com.leclowndu93150.thaumaturge.api.entity.trait.MobTraitModifiers;
import com.leclowndu93150.thaumaturge.content.entity.champion.trait.AbstractChampionTrait;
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
 * Thaumaturge champions' +100 max health and x3 attack damage follow distance from spawn
 * (gonkhub/gonkas-mc-nations#45). The reasoning is on {@link Champions}.
 *
 * {@code AbstractChampionTrait.modifiers} is final and makes exactly two
 * {@code MobTraitModifiers.add} calls with constant amounts, MAX_HEALTH 100.0 ADD_VALUE and
 * ATTACK_DAMAGE 2.0 ADD_MULTIPLIED_TOTAL, then hands over to the subclass's championModifiers.
 * Wrapping the add call (rather than @ModifyConstant on the two doubles) keys the change on the
 * attribute, so a Thaumaturge update that reorders the calls or changes a constant still gets the
 * right number, and anything else added there passes through untouched.
 */
@Mixin(value = AbstractChampionTrait.class, remap = false)
public abstract class ThaumChampionScaleMixin {
   @WrapOperation(method = "modifiers", require = 1, at = @At(value = "INVOKE",
         target = "Lcom/leclowndu93150/thaumaturge/api/entity/trait/MobTraitModifiers;add(Lnet/minecraft/core/Holder;DLnet/minecraft/world/entity/ai/attributes/AttributeModifier$Operation;)V"))
   private void omnifix$byDistance(MobTraitModifiers mods, Holder<Attribute> attribute, double amount,
         AttributeModifier.Operation op, Operation<Void> original, @Local(argsOnly = true) LivingEntity mob) {
      double scaled = amount;
      if (attribute.equals(Attributes.MAX_HEALTH) && op == AttributeModifier.Operation.ADD_VALUE) {
         scaled = Champions.thaumHealth(mob, amount);
      } else if (attribute.equals(Attributes.ATTACK_DAMAGE)) {
         scaled = Champions.thaumDamage(mob, amount);
      }
      original.call(mods, attribute, scaled, op);
   }
}
