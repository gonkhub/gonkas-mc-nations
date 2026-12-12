package com.thee.the_e.colony.station;

import com.ldtteam.blockui.Pane;
import com.ldtteam.blockui.controls.ItemIcon;
import com.ldtteam.blockui.controls.Text;
import com.ldtteam.blockui.controls.TextField;
import com.ldtteam.blockui.views.ScrollingList;
import com.minecolonies.core.client.gui.AbstractModuleWindow;

import com.thee.the_e.caravan.CounterNetwork;
import com.thee.the_e.client.ClientCounter;
import com.thee.the_e.theE;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;

// The Trade Stats tab: net spurs, caravans out and in, and every item traded each way.
// Client-only, reached from StationStatsModuleView.getWindow().
//
// THE COUNTER'S SETTINGS ARE AT THE FOOT (thee 1.65.0, #113): spurs a day the colony spends buying
// from players who walk up, and its margin. They do not come with the module like the figures
// above; the tab asks for them when it opens (CounterNetwork.AskSettings - see there for why) and
// fills the two boxes ONCE per answer, so nothing types over the owner while they are typing. An
// empty budget is the pack's default and an empty margin is automatic. Set sends both, and the
// answer to it fills the boxes again with what the server took.
public class StationStatsWindow extends AbstractModuleWindow<StationStatsModuleView> {

    private static final ResourceLocation LAYOUT =
            ResourceLocation.fromNamespaceAndPath(theE.MODID, "gui/layoutstationstats.xml");

    // The answer the boxes were last filled from.
    private CounterNetwork.Settings shown;

    public StationStatsWindow(final StationStatsModuleView moduleView) {
        super(moduleView, LAYOUT);
        setHeader(Component.translatable("com.thee.station.module").copy());
        registerButton("counterSet", this::setCounter);
    }

    // False on a server older than the counter: there is nobody to ask, and sending would be an
    // error rather than a no-op.
    private boolean counterOnServer() {
        return mc.getConnection() != null && mc.getConnection().hasChannel(CounterNetwork.AskSettings.TYPE);
    }

    private void setCounter() {
        if (counterOnServer()) {
            PacketDistributor.sendToServer(new CounterNetwork.SetSettings(
                    moduleView.getBuildingView().getPosition(), typed("counterBudget", 1_000_000_000L),
                    (int) typed("counterMargin", 95L)));
        }
    }

    // The number in a box, at most `most`; -1 when it is empty or not a number.
    private long typed(final String id, final long most) {
        final String text = findPaneOfTypeByID(id, TextField.class).getText().trim();
        if (text.isEmpty()) {
            return -1L;
        }
        try {
            return Math.max(0L, Math.min(most, Long.parseLong(text)));
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private void refreshCounter() {
        final CounterNetwork.Settings now = ClientCounter.settings();
        if (now == null || now == shown || !now.hut().equals(moduleView.getBuildingView().getPosition())) {
            return;
        }
        shown = now;
        findPaneOfTypeByID("counterBudget", TextField.class)
                .setText(now.budgetSet() ? String.valueOf(now.budget()) : "");
        findPaneOfTypeByID("counterMargin", TextField.class)
                .setText(now.margin() < 0 ? "" : String.valueOf(now.margin()));
        findPaneOfTypeByID("counterToday", Text.class).setText(Component.translatable(
                now.budget() <= 0L ? "com.thee.station.counter.closed" : "com.thee.station.counter.today",
                now.spent(), now.budget()));
        findPaneOfTypeByID("counterAuto", Text.class).setText(Component.translatable(
                "com.thee.station.counter.auto", now.autoMargin()));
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
        ClientCounter.clearSettings();
        shown = null;
        if (counterOnServer()) {
            PacketDistributor.sendToServer(
                    new CounterNetwork.AskSettings(moduleView.getBuildingView().getPosition()));
        }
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
        refreshCounter();
    }
}
