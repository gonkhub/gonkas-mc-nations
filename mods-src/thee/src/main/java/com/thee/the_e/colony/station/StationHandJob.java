package com.thee.the_e.colony.station;

import com.minecolonies.api.client.render.modeltype.ModModelTypes;
import com.minecolonies.api.colony.ICitizenData;
import com.minecolonies.core.colony.jobs.AbstractJob;

import net.minecraft.resources.ResourceLocation;

// THE STATION HAND (thee 1.52.0, gonkhub/gonkas-mc-nations#35): a colonist who works the Caravan
// Station's train platform, carrying cargo between the trains and the station.
//
// TOUCHES MINECOLONIES TYPES; registered in StationBuildings behind the Minecolonies guard, like the
// station itself. Built on the same shape as Create: Colony Logistics' Packer Agent (MIT), which the
// user pointed at: a job that hands the citizen a hand-written AI (StationHandAI).
//
// Dressed as a Courier: the work is the same kind of carrying, and Minecolonies has no porter model.
public class StationHandJob extends AbstractJob<StationHandAI, StationHandJob> {

    public StationHandJob(final ICitizenData citizen) {
        super(citizen);
    }

    @Override
    public ResourceLocation getModel() {
        return ModModelTypes.COURIER_ID;
    }

    @Override
    public StationHandAI generateAI() {
        return new StationHandAI(this);
    }
}
