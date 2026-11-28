package com.gonk.atlas.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.gonk.atlas.effects.AlchemicalSprings;

import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BrewingStandBlockEntity;

// Alchemical springs (#40): potions a brewing stand in the region finishes come out extended.
// Slots 0-2 are the bottles.
@Mixin(BrewingStandBlockEntity.class)
public abstract class BrewingStandMixin {
    @Inject(method = "doBrew", at = @At("TAIL"))
    private static void atlas$springs(Level level, BlockPos pos, NonNullList<ItemStack> items, CallbackInfo ci) {
        if (level.isClientSide() || !AlchemicalSprings.here(level, pos)) {
            return;
        }
        for (int k = 0; k < 3; k++) {
            items.set(k, AlchemicalSprings.extend(items.get(k)));
        }
    }
}
