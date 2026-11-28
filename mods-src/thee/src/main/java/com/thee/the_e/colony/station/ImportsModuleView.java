package com.thee.the_e.colony.station;

import java.util.ArrayList;
import java.util.List;

import com.ldtteam.blockui.views.BOWindow;
import com.minecolonies.api.colony.buildings.modules.AbstractBuildingModuleView;

import com.thee.the_e.caravan.TradeReport;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

public class ImportsModuleView extends AbstractBuildingModuleView {

    private long treasury;
    private final List<TradeReport.OrderRow> orders = new ArrayList<>();
    private final List<TradeReport.RequestRow> requests = new ArrayList<>();

    @Override
    public void deserialize(final RegistryFriendlyByteBuf buf) {
        treasury = buf.readVarLong();
        orders.clear();
        orders.addAll(TradeReport.readOrders(buf));
        requests.clear();
        requests.addAll(TradeReport.readRequests(buf));
    }

    public long treasury() {
        return treasury;
    }

    public List<TradeReport.OrderRow> orders() {
        return orders;
    }

    public List<TradeReport.RequestRow> requests() {
        return requests;
    }

    @Override
    public BOWindow getWindow() {
        return new ImportsWindow(this);
    }

    @Override
    public ResourceLocation getIconResourceLocation() {
        return ResourceLocation.fromNamespaceAndPath("minecolonies", "textures/gui/modules/requests.png");
    }

    @Override
    public Component getDesc() {
        return Component.translatable("com.thee.trade.imports");
    }
}
