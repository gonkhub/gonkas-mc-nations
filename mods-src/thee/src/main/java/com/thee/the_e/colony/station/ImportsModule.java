package com.thee.the_e.colony.station;

import java.util.List;

import com.minecolonies.api.colony.buildings.modules.AbstractBuildingModule;

import com.thee.the_e.caravan.TradeReport;

import net.minecraft.network.RegistryFriendlyByteBuf;

// The station's Imports tab, server half (thee 1.51.0, #33): the orders a player placed here, and
// what the colony's own citizens and buildings are asking for, each with how much is on its way.
public class ImportsModule extends AbstractBuildingModule {

    public static final String KEY = "thee_station_imports";

    @Override
    public void serializeToView(final RegistryFriendlyByteBuf buf) {
        final StationTabs.Context ctx = StationTabs.of(building);
        if (ctx == null || ctx.settlement() == null) {
            buf.writeVarLong(0L);
            TradeReport.writeOrders(buf, List.of());
            TradeReport.writeRequests(buf, List.of());
            return;
        }
        buf.writeVarLong(ctx.settlement().treasury());
        TradeReport.writeOrders(buf, TradeReport.orders(ctx.data(), ctx.settlement(), ctx.ledger()));
        TradeReport.writeRequests(buf, TradeReport.requests(ctx.server(), ctx.data(), ctx.settlement()));
    }
}
