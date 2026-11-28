package com.thee.the_e.colony.station;

import java.util.ArrayList;
import java.util.List;

import com.ldtteam.blockui.views.BOWindow;
import com.minecolonies.api.colony.buildings.modules.AbstractBuildingModuleView;

import com.thee.the_e.caravan.TradeReport;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

// The client's copy of what StationModule sent: the Exports tab (thee 1.51.0, #33; the Minimum
// Stock tab before that).
//
// TOUCHES MINECOLONIES TYPES, and is CLIENT-ONLY besides: it is produced through the
// Supplier<Supplier<..>> on the ModuleProducer precisely so a dedicated server never loads it.
// Same arrangement, and the same reason, as CaravanStationBuildingView.
public class StationModuleView extends AbstractBuildingModuleView {

    private String settlement = "";
    private int stored;
    private int capacity;
    private int stations;
    private final List<TradeReport.ExportRow> rows = new ArrayList<>();

    @Override
    public void deserialize(final RegistryFriendlyByteBuf buf) {
        settlement = buf.readUtf();
        stored = buf.readVarInt();
        capacity = buf.readVarInt();
        stations = buf.readVarInt();
        rows.clear();
        rows.addAll(TradeReport.readExports(buf));
    }

    public String settlementName() {
        return settlement;
    }

    public int stored() {
        return stored;
    }

    public int capacity() {
        return capacity;
    }

    public int stations() {
        return stations;
    }

    public List<TradeReport.ExportRow> rows() {
        return rows;
    }

    @Override
    public BOWindow getWindow() {
        return new StationModuleWindow(this);
    }

    @Override
    public ResourceLocation getIconResourceLocation() {
        return ResourceLocation.fromNamespaceAndPath("minecolonies", "textures/gui/modules/stock.png");
    }

    @Override
    public Component getDesc() {
        return Component.translatable("com.thee.trade.exports");
    }
}
