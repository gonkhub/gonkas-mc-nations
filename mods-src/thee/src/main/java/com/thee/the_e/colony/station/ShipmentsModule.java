package com.thee.the_e.colony.station;

import java.util.List;

import com.minecolonies.api.colony.buildings.modules.AbstractBuildingModule;

import com.thee.the_e.caravan.TradeReport;

import net.minecraft.network.RegistryFriendlyByteBuf;

// The station's Shipments tab, server half (thee 1.51.0, #33): everything coming to or leaving
// this colony and what it is doing right now. The rows are TradeReport's; this only sends them.
public class ShipmentsModule extends AbstractBuildingModule {

    public static final String KEY = "thee_station_shipments";

    @Override
    public void serializeToView(final RegistryFriendlyByteBuf buf) {
        final StationTabs.Context ctx = StationTabs.of(building);
        TradeReport.writeShipments(buf, ctx == null || ctx.settlement() == null ? List.of()
                : TradeReport.shipments(ctx.server(), ctx.data(), ctx.settlement()));
    }
}
