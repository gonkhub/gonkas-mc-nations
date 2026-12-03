package com.gonk.atlas.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.Constant;
import org.spongepowered.asm.mixin.injection.ModifyConstant;

import com.gonk.atlas.effects.ClientRegion;

import net.minecraft.world.entity.vehicle.Boat;

// Calm waters (#40): boats paddle forward faster. A player's boat moves on that player's own
// client, so this reads what the server told the client about the region (ClientRegion); on a
// dedicated server ClientRegion is always empty and nothing changes.
@Mixin(Boat.class)
public abstract class BoatMixin {
    @ModifyConstant(method = "controlBoat", constant = @Constant(floatValue = 0.04F))
    private float atlas$calmWaters(float forward) {
        final float calm = ClientRegion.boon("calm_waters") ? forward * 1.35f : forward;
        // Rough seas (#58) slow every boat a quarter.
        return ClientRegion.hazard("rough_seas") ? calm * 0.75f : calm;
    }
}
