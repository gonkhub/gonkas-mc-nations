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

// The Network tab (thee 1.51.0, #33). A row per colony: name, then distance, stops and how, then
// up to three icons of what it sells.
public class NetworkWindow extends AbstractModuleWindow<NetworkModuleView> {

    private static final ResourceLocation LAYOUT =
            ResourceLocation.fromNamespaceAndPath(theE.MODID, "gui/layoutstationnetwork.xml");

    private static final String[] SELLS = {"sell0", "sell1", "sell2"};

    public NetworkWindow(final NetworkModuleView moduleView) {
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
                final TradeReport.NetworkRow row = moduleView.rows().get(index);
                pane.findPaneOfTypeByID("name", Text.class).setText(Component.literal(row.name()));
                pane.findPaneOfTypeByID("how", Text.class).setText(how(row));
                for (int i = 0; i < SELLS.length; i++) {
                    final ItemIcon icon = pane.findPaneOfTypeByID(SELLS[i], ItemIcon.class);
                    if (i < row.sells().size()) {
                        icon.setItem(new ItemStack(row.sells().get(i)));
                        icon.show();
                    } else {
                        icon.hide();
                    }
                }
            }
        });
    }

    private static MutableComponent how(final TradeReport.NetworkRow row) {
        final Component mode = Component.translatable("com.thee.trade.mode." + row.mode());
        if (row.stops() == 0) {
            return Component.translatable("com.thee.trade.network.direct", row.distance(), mode);
        }
        return Component.translatable("com.thee.trade.network.via", row.distance(), mode, row.via());
    }
}
