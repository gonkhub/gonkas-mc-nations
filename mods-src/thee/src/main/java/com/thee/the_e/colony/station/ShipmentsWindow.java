package com.thee.the_e.colony.station;

import com.ldtteam.blockui.Pane;
import com.ldtteam.blockui.controls.ItemIcon;
import com.ldtteam.blockui.controls.Text;
import com.ldtteam.blockui.views.ScrollingList;
import com.minecolonies.core.client.gui.AbstractModuleWindow;

import com.thee.the_e.caravan.TradeReport;
import com.thee.the_e.theE;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

// The Shipments tab (thee 1.51.0, #33). Two lines a row: what and with whom, then what it is doing.
// The question this tab exists to answer is "why isn't anything happening?", so the state line
// always says what a shipment is waiting for, never just "pending".
public class ShipmentsWindow extends AbstractModuleWindow<ShipmentsModuleView> {

    private static final ResourceLocation LAYOUT =
            ResourceLocation.fromNamespaceAndPath(theE.MODID, "gui/layoutstationshipments.xml");

    public ShipmentsWindow(final ShipmentsModuleView moduleView) {
        super(moduleView, LAYOUT);
        setHeader(Component.translatable("com.thee.station.module").copy());
    }

    @Override
    public void onOpened() {
        super.onOpened();
        findPaneOfTypeByID("rows", ScrollingList.class).setDataProvider(new ScrollingList.DataProvider() {
            @Override
            public int getElementCount() {
                return moduleView.rows().size();
            }

            @Override
            public void updateElement(final int index, final Pane pane) {
                final TradeReport.ShipmentRow row = moduleView.rows().get(index);
                pane.findPaneOfTypeByID("icon", ItemIcon.class).setItem(new ItemStack(row.item()));
                pane.findPaneOfTypeByID("what", Text.class).setText(Component.translatable(
                        row.outbound() ? "com.thee.trade.to" : "com.thee.trade.from",
                        row.other().isEmpty() ? Component.translatable("com.thee.station.unknown") : row.other(),
                        row.count(), Component.translatable(row.item().getDescriptionId())));
                pane.findPaneOfTypeByID("state", Text.class).setText(state(row));
            }
        });
    }

    static MutableComponent state(final TradeReport.ShipmentRow row) {
        final MutableComponent text = switch (row.state()) {
            case "packing" -> Component.translatable("com.thee.trade.state.packing", row.arg());
            case "road" -> Component.translatable("com.thee.trade.state.road", StationTabs.eta(row.eta()));
            case "waiting_train" -> Component.translatable("com.thee.trade.state.waiting_train");
            case "waiting_vessel" -> Component.translatable("com.thee.trade.state.waiting_vessel", row.arg());
            case "aboard_train" -> Component.translatable("com.thee.trade.state.aboard_train", row.arg());
            case "aboard_vessel" -> Component.translatable("com.thee.trade.state.aboard_vessel", row.arg());
            case "held" -> Component.translatable("com.thee.trade.state.held", row.arg());
            default -> Component.literal(row.state());
        };
        if (!row.via().isEmpty()) {
            text.append(Component.translatable("com.thee.trade.via", row.via()));
        }
        return text;
    }
}
