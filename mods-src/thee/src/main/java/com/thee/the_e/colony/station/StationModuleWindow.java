package com.thee.the_e.colony.station;

import com.ldtteam.blockui.Pane;
import com.ldtteam.blockui.controls.Button;
import com.ldtteam.blockui.controls.ItemIcon;
import com.ldtteam.blockui.controls.Text;
import com.ldtteam.blockui.views.ScrollingList;
import com.minecolonies.core.client.gui.AbstractModuleWindow;

import com.thee.the_e.caravan.TradeReport;
import com.thee.the_e.stock.StationNetwork;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;

// The caravan station's Exports tab (thee 1.51.0, #33; the Minimum Stock tab from 1.45.0).
//
// TOUCHES MINECOLONIES AND BLOCKUI TYPES, and is client-only. Reached only from
// StationModuleView.getWindow().
//
// THE CRAFTSMAN WAY, KEPT (thee 1.45.0). Add opens Structurize's item picker with a quantity, the
// picked amount goes to the server as an absolute target (StationNetwork.SetQuota), and X sets it
// to zero. In ITEMS, not stacks: "sell 256 redstone" is how players talk about a station.
//
// WHAT 1.51.0 ADDED: the automatic exports appear here beside the player's own, marked as such,
// and every row has a Never / Allow toggle (StationNetwork.SetNeverExport). Never stops the
// station offering that item on its own; an amount the player sets still sells.
//
// EVERY NUMBER HERE IS DRAWN FROM THE LAST MESSAGE, never from a local edit. A click sends an
// absolute target and the screen does not pretend it landed; the next refresh shows the ledger.
public class StationModuleWindow extends AbstractModuleWindow<StationModuleView> {

    private static final ResourceLocation LAYOUT =
            ResourceLocation.fromNamespaceAndPath(theE.MODID, "gui/layoutstation.xml");

    private ScrollingList list;

    public StationModuleWindow(final StationModuleView moduleView) {
        super(moduleView, LAYOUT);
        setHeader(Component.translatable("com.thee.station.module").copy());
        registerButton("addStock", this::addStock);
        registerButton("removeStock", this::removeStock);
        registerButton("never", this::toggleNever);
    }

    @Override
    public void onOpened() {
        super.onOpened();
        list = findPaneOfTypeByID("quotas", ScrollingList.class);
        list.setDataProvider(new ScrollingList.DataProvider() {
            @Override
            public int getElementCount() {
                return moduleView.rows().size();
            }

            @Override
            public void updateElement(final int index, final Pane row) {
                final TradeReport.ExportRow line = moduleView.rows().get(index);
                row.findPaneOfTypeByID("icon", ItemIcon.class).setItem(new ItemStack(line.item()));
                row.findPaneOfTypeByID("name", Text.class)
                        .setText(Component.translatable(line.item().getDescriptionId()));
                final Component qty;
                if (line.quota() > 0) {
                    qty = Component.translatable("com.thee.trade.exports.own", line.held(), line.quota());
                } else if (line.never()) {
                    qty = Component.translatable("com.thee.trade.exports.never");
                } else {
                    qty = Component.translatable("com.thee.trade.exports.auto", line.held(), line.auto());
                }
                row.findPaneOfTypeByID("qty", Text.class).setText(qty);
                final Button remove = row.findPaneOfTypeByID("removeStock", Button.class);
                if (line.quota() > 0) {
                    remove.show();
                } else {
                    remove.hide();
                }
                row.findPaneOfTypeByID("never", Button.class).setText(Component.translatable(
                        line.never() ? "com.thee.trade.exports.autooff" : "com.thee.trade.exports.autoon"));
            }
        });
        refreshStatus();
    }

    @Override
    public void onUpdate() {
        super.onUpdate();
        refreshStatus();
    }

    private void refreshStatus() {
        final String settlement = moduleView.settlementName();
        findPaneOfTypeByID("settlement", Text.class).setText(settlement.isEmpty()
                ? Component.translatable("com.thee.station.nosettlement")
                : Component.literal(settlement));
        findPaneOfTypeByID("stored", Text.class).setText(Component.translatable(
                "com.thee.station.stored", moduleView.stored(), moduleView.capacity(), moduleView.stations()));
    }

    private void addStock() {
        new com.ldtteam.structurize.client.gui.WindowSelectRes(this, Component.empty(), null,
                com.minecolonies.api.util.ItemStackUtils.allItemsPlusInventory(mc.player),
                (stack, quantity) -> setTarget(stack.getItem(), quantity), true,
                Component.translatable("com.thee.station.stock.count")).open();
    }

    private TradeReport.ExportRow rowOf(final Button button) {
        final int index = list.getListElementIndexByPane(button);
        return index < 0 || index >= moduleView.rows().size() ? null : moduleView.rows().get(index);
    }

    private void removeStock(final Button button) {
        final TradeReport.ExportRow row = rowOf(button);
        if (row != null) {
            setTarget(row.item(), 0);
        }
    }

    private void toggleNever(final Button button) {
        final TradeReport.ExportRow row = rowOf(button);
        if (row != null) {
            PacketDistributor.sendToServer(new StationNetwork.SetNeverExport(hut(),
                    BuiltInRegistries.ITEM.getKey(row.item()), !row.never()));
        }
    }

    private void setTarget(final Item item, final int target) {
        PacketDistributor.sendToServer(new StationNetwork.SetQuota(hut(),
                BuiltInRegistries.ITEM.getKey(item), Math.max(0, target)));
    }

    private BlockPos hut() {
        return moduleView.getBuildingView().getPosition();
    }
}
