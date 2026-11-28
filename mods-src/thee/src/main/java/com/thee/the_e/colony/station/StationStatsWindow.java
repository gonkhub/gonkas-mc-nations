package com.thee.the_e.colony.station;

import com.ldtteam.blockui.Pane;
import com.ldtteam.blockui.controls.ItemIcon;
import com.ldtteam.blockui.controls.Text;
import com.ldtteam.blockui.views.ScrollingList;
import com.minecolonies.core.client.gui.AbstractModuleWindow;

import com.thee.the_e.theE;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;

// The Trade Stats tab: net spurs, caravans out and in, and every item traded each way.
// Client-only, reached from StationStatsModuleView.getWindow().
public class StationStatsWindow extends AbstractModuleWindow<StationStatsModuleView> {

    private static final ResourceLocation LAYOUT =
            ResourceLocation.fromNamespaceAndPath(theE.MODID, "gui/layoutstationstats.xml");

    public StationStatsWindow(final StationStatsModuleView moduleView) {
        super(moduleView, LAYOUT);
        setHeader(Component.translatable("com.thee.station.module").copy());
    }

    @Override
    public void onOpened() {
        super.onOpened();
        findPaneOfTypeByID("items", ScrollingList.class).setDataProvider(new ScrollingList.DataProvider() {
            @Override
            public int getElementCount() {
                return moduleView.rows().size();
            }

            @Override
            public void updateElement(final int index, final Pane row) {
                final StationStatsModuleView.Row line = moduleView.rows().get(index);
                row.findPaneOfTypeByID("icon", ItemIcon.class).setItem(new ItemStack(line.item()));
                row.findPaneOfTypeByID("name", Text.class)
                        .setText(Component.translatable(line.item().getDescriptionId()));
                row.findPaneOfTypeByID("sent", Text.class).setText(Component.literal(String.valueOf(line.sent())));
                row.findPaneOfTypeByID("received", Text.class)
                        .setText(Component.literal(String.valueOf(line.received())));
            }
        });
        refresh();
    }

    @Override
    public void onUpdate() {
        super.onUpdate();
        refresh();
    }

    private void refresh() {
        final long net = moduleView.earned() - moduleView.spent();
        findPaneOfTypeByID("net", Text.class).setText(Component.translatable("com.thee.station.stats.net",
                Component.literal((net > 0 ? "+" : "") + net)
                        .withStyle(net > 0 ? ChatFormatting.DARK_GREEN : net < 0 ? ChatFormatting.DARK_RED
                                : ChatFormatting.BLACK)));
        findPaneOfTypeByID("money", Text.class).setText(Component.translatable("com.thee.station.stats.money",
                moduleView.earned(), moduleView.spent()));
        findPaneOfTypeByID("caravans", Text.class).setText(Component.translatable(
                "com.thee.station.stats.caravans", moduleView.departed(), moduleView.arrived()));
    }
}
