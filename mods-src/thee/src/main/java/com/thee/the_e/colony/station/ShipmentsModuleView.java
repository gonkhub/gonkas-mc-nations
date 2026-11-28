package com.thee.the_e.colony.station;

import java.util.ArrayList;
import java.util.List;

import com.ldtteam.blockui.views.BOWindow;
import com.minecolonies.api.colony.buildings.modules.AbstractBuildingModuleView;

import com.thee.the_e.caravan.TradeReport;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

public class ShipmentsModuleView extends AbstractBuildingModuleView {

    private final List<TradeReport.ShipmentRow> rows = new ArrayList<>();

    @Override
    public void deserialize(final RegistryFriendlyByteBuf buf) {
        rows.clear();
        rows.addAll(TradeReport.readShipments(buf));
    }

    public List<TradeReport.ShipmentRow> rows() {
        return rows;
    }

    @Override
    public BOWindow getWindow() {
        return new ShipmentsWindow(this);
    }

    @Override
    public ResourceLocation getIconResourceLocation() {
        return ResourceLocation.fromNamespaceAndPath("minecolonies", "textures/gui/modules/inventory.png");
    }

    @Override
    public Component getDesc() {
        return Component.translatable("com.thee.trade.shipments");
    }
}
