package com.thee.the_e.colony.station;

import java.util.List;

import com.minecolonies.api.colony.buildings.modules.AbstractBuildingModule;

import com.thee.the_e.caravan.TradeReport;

import net.minecraft.network.RegistryFriendlyByteBuf;

// The station's Network tab, server half (thee 1.51.0, #33): every colony this one can trade with,
// how the goods would go, and what each one sells. Nothing here calls any colony a hub; a hub is
// the colony that turns up as a stop on everyone's routes and sells the most.
public class NetworkModule extends AbstractBuildingModule {

    public static final String KEY = "thee_station_network";

    @Override
    public void serializeToView(final RegistryFriendlyByteBuf buf) {
        final StationTabs.Context ctx = StationTabs.of(building);
        TradeReport.writeNetwork(buf, ctx == null || ctx.settlement() == null ? List.of()
                : TradeReport.network(ctx.server(), ctx.data(), ctx.settlement()));
    }
}
