package com.gonk.atlas.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.gonk.atlas.content.ChitinArrow;
import com.gonk.atlas.content.ChitinGear;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.phys.EntityHitResult;

// A chitin arrow (#71) hurts with atlas:chitin_arrow, which ignores armor, instead of an arrow's
// damage source. Same shooter and arrow, so kill credit and death messages work as usual.
@Mixin(AbstractArrow.class)
public abstract class ArrowDamageMixin {
    @ModifyExpressionValue(method = "onHitEntity", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/damagesource/DamageSources;arrow(Lnet/minecraft/world/entity/projectile/AbstractArrow;Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/world/damagesource/DamageSource;"))
    private DamageSource atlas$chitin(DamageSource original, EntityHitResult hit) {
        final AbstractArrow self = (AbstractArrow) (Object) this;
        if (!(self instanceof ChitinArrow)) {
            return original;
        }
        return new DamageSource(self.level().registryAccess().registryOrThrow(Registries.DAMAGE_TYPE)
                .getHolderOrThrow(ChitinGear.CHITIN_ARROW_DAMAGE), self, original.getEntity());
    }
}
