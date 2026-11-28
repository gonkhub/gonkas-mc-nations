package com.gonk.atlas.compat;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.gonk.atlas.roll.Effects;
import com.gonk.atlas.spawn.RegionSpawning;
import com.simibubi.create.content.fluids.tank.BoilerData;
import com.simibubi.create.content.fluids.tank.FluidTankBlockEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

// Geothermal (#40): a Create boiler in the region gets free heat levels, as if one or two more
// blaze burners were under it. Added just before updateTemperature compares the new heat with the
// old (its second read of passiveHeat), so the boiler sees the bonus as ordinary heat: it works
// with no burner at all, and the goggle tooltip shows it.
@Mixin(value = BoilerData.class, remap = false)
public abstract class BoilerHeatMixin {
    @Shadow
    public int activeHeat;

    @Inject(method = "updateTemperature", at = @At(value = "FIELD",
            target = "Lcom/simibubi/create/content/fluids/tank/BoilerData;passiveHeat:Z",
            opcode = org.objectweb.asm.Opcodes.GETFIELD, ordinal = 1))
    private void atlas$geothermal(FluidTankBlockEntity controller, CallbackInfoReturnable<Boolean> cir) {
        final net.minecraft.world.level.block.entity.BlockEntity be =
                (net.minecraft.world.level.block.entity.BlockEntity) (Object) controller;
        final Level level = be.getLevel();
        if (level == null || level.isClientSide()) {
            return;
        }
        final BlockPos pos = be.getBlockPos();
        final Effects e = RegionSpawning.at(level, pos.getX(), pos.getZ());
        activeHeat += e.hasBoon("geothermal_2") ? 2 : e.hasBoon("geothermal") ? 1 : 0;
    }
}
