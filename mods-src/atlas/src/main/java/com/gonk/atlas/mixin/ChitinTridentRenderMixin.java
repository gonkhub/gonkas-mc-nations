package com.gonk.atlas.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.content.ChitinGear;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;

import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

// A chitin trident (#71) in hand or on display wears the chitin texture on vanilla's trident model.
@Mixin(BlockEntityWithoutLevelRenderer.class)
public abstract class ChitinTridentRenderMixin {
    private static final ResourceLocation ATLAS$CHITIN = ResourceLocation.fromNamespaceAndPath(Atlas.MODID,
            "textures/entity/chitin_trident.png");

    @ModifyExpressionValue(method = "renderByItem", at = @At(value = "FIELD",
            target = "Lnet/minecraft/client/model/TridentModel;TEXTURE:Lnet/minecraft/resources/ResourceLocation;"))
    private ResourceLocation atlas$chitin(ResourceLocation texture, @Local(argsOnly = true) ItemStack stack) {
        return ChitinGear.isChitin(stack) ? ATLAS$CHITIN : texture;
    }
}
