package com.gonk.atlas.compat;

import java.util.List;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.gonk.atlas.effects.AlchemicalSprings;
import com.simibubi.create.content.processing.basin.BasinBlockEntity;

import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.fluids.FluidStack;

// Alchemical springs (#40) for Create: potions a basin in the region makes (mixing potion fluids)
// come out extended, like a brewing stand's. Applied to the real run only, never the simulation.
@Mixin(value = BasinBlockEntity.class, remap = false)
public abstract class BasinSpringsMixin {
    @Inject(method = "acceptOutputs", at = @At("HEAD"))
    private void atlas$springs(List<ItemStack> items, List<FluidStack> fluids, boolean simulate,
            CallbackInfoReturnable<Boolean> cir) {
        final net.minecraft.world.level.block.entity.BlockEntity self = (net.minecraft.world.level.block.entity.BlockEntity) (Object) this;
        if (simulate || self.getLevel() == null || self.getLevel().isClientSide()
                || !AlchemicalSprings.here(self.getLevel(), self.getBlockPos())) {
            return;
        }
        try {
            items.replaceAll(AlchemicalSprings::extend);
            fluids.replaceAll(AlchemicalSprings::extend);
        } catch (UnsupportedOperationException e) {
            // An immutable output list: leave this batch as it is.
        }
    }
}
