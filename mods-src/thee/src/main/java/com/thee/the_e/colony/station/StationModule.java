package com.thee.the_e.colony.station;

import java.util.List;

import com.minecolonies.api.colony.buildings.modules.AbstractBuildingModule;

import com.thee.the_e.caravan.TradeReport;
import com.thee.the_e.stock.SettlementStock;

import net.minecraft.network.RegistryFriendlyByteBuf;

// The station's Exports tab, server half. Was the Minimum Stock tab (thee 1.45.0); thee 1.51.0
// (#33) made it the colony's whole export list: the amounts the player set, the surplus the
// station offers on its own (StationService.refreshAutoExport), and the player's "never export"
// opt-outs. The KEY stays the 1.45.0 one, so worlds that already have the tab keep it.
//
// The caravans-on-the-road list that sat under the quotas moved to the Shipments tab.
//
// Persists nothing: a view onto the station ledger, so there is no second store to keep in step.
public class StationModule extends AbstractBuildingModule {

    public static final String KEY = "thee_station";

    @Override
    public void serializeToView(final RegistryFriendlyByteBuf buf) {
        final StationTabs.Context ctx = StationTabs.of(building);
        if (ctx == null) {
            buf.writeUtf("");
            buf.writeVarInt(0);
            buf.writeVarInt(0);
            buf.writeVarInt(0);
            TradeReport.writeExports(buf, List.of());
            return;
        }
        final SettlementStock stock = ctx.data().stockOf(ctx.ledger());
        buf.writeUtf(ctx.settlement() == null ? "" : ctx.settlement().name());
        buf.writeVarInt(stock.totalStored());
        buf.writeVarInt(stock.capacity());
        buf.writeVarInt(ctx.ledger().stations().size());
        TradeReport.writeExports(buf, TradeReport.exports(ctx.data(), ctx.ledger()));
    }
}
