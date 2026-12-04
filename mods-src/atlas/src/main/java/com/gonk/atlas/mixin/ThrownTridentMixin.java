package com.gonk.atlas.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

import com.gonk.atlas.content.ChitinGear;

import net.minecraft.world.entity.projectile.ThrownTrident;

// A thrown chitin trident (#71) hits harder than a trident's 8.
@Mixin(ThrownTrident.class)
public abstract class ThrownTridentMixin {
    @ModifyConstant(method = "onHitEntity", constant = @Constant(floatValue = 8.0F))
    private float atlas$chitin(float damage) {
        return ChitinGear.isChitin(((ThrownTrident) (Object) this).getWeaponItem()) ? ChitinGear.TRIDENT_THROWN : damage;
    }
}
