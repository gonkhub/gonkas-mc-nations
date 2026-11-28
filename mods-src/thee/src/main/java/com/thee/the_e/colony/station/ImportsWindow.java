package com.thee.the_e.colony.station;

import com.ldtteam.blockui.Pane;
import com.ldtteam.blockui.controls.Button;
import com.ldtteam.blockui.controls.ItemIcon;
import com.ldtteam.blockui.controls.Text;
import com.ldtteam.blockui.controls.TextField;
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
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.network.PacketDistributor;

// The Imports tab (thee 1.51.0, #33).
//
// ORDERING IS TWO STEPS, ON PURPOSE. "Order" opens the item picker; the pick is sent as a
// QuoteOrder, and the server's answer (StationNetwork.lastQuote) fills the panel under the button
// with who sells it, how many stops away, and the estimated total against the colony's money. Only
// "Place" commits. The user asked to see the cost and the source before confirming.
//
// The max-price box is per item and optional: empty or 0 means no limit. It is enforced when a
// shipment is priced (OrderBook.priceAllowed), so it can hold an order back but never overcharge.
//
// Below, two lists: the player's orders (X cancels) and what the colony asks for on its own, each
// with how much is on its way.
public class ImportsWindow extends AbstractModuleWindow<ImportsModuleView> {

    private static final ResourceLocation LAYOUT =
            ResourceLocation.fromNamespaceAndPath(theE.MODID, "gui/layoutstationimports.xml");

    // What the player picked and is waiting for a quote on, or null.
    private Item pendingItem;
    private int pendingAmount;
    private ScrollingList orderList;

    public ImportsWindow(final ImportsModuleView moduleView) {
        super(moduleView, LAYOUT);
        setHeader(Component.translatable("com.thee.station.module").copy());
        registerButton("order", this::pickOrder);
        registerButton("place", this::placeOrder);
        registerButton("discard", this::discard);
        registerButton("cancelOrder", this::cancelOrder);
    }

    @Override
    public void onOpened() {
        super.onOpened();
        StationNetwork.lastQuote = null;
        orderList = findPaneOfTypeByID("orders", ScrollingList.class);
        orderList.setDataProvider(new ScrollingList.DataProvider() {
            @Override
            public int getElementCount() {
                return moduleView.orders().size();
            }

            @Override
            public void updateElement(final int index, final Pane row) {
                final TradeReport.OrderRow order = moduleView.orders().get(index);
                row.findPaneOfTypeByID("icon", ItemIcon.class).setItem(new ItemStack(order.item()));
                row.findPaneOfTypeByID("name", Text.class)
                        .setText(Component.translatable(order.item().getDescriptionId()));
                row.findPaneOfTypeByID("qty", Text.class).setText(Component.translatable(
                        order.maxPrice() > 0 ? "com.thee.trade.order.rowcap" : "com.thee.trade.order.row",
                        order.ordered() - order.remaining(), order.ordered(), order.coming(), order.maxPrice()));
                // Why it is waiting, so an order that cannot move says so (thee 1.51.1).
                row.findPaneOfTypeByID("status", Text.class).setText(Component.translatable(
                        "com.thee.trade.order.state." + order.state(), order.arg()));
            }
        });
        findPaneOfTypeByID("requests", ScrollingList.class).setDataProvider(new ScrollingList.DataProvider() {
            @Override
            public int getElementCount() {
                return moduleView.requests().size();
            }

            @Override
            public void updateElement(final int index, final Pane row) {
                final TradeReport.RequestRow request = moduleView.requests().get(index);
                final boolean any = request.item() == Items.AIR;
                row.findPaneOfTypeByID("icon", ItemIcon.class).setItem(new ItemStack(request.item()));
                row.findPaneOfTypeByID("name", Text.class).setText(any
                        ? Component.translatable("com.thee.trade.request.any")
                        : Component.translatable(request.item().getDescriptionId()));
                row.findPaneOfTypeByID("qty", Text.class).setText(Component.translatable(
                        "com.thee.trade.request.row", request.wanted(), request.coming()));
            }
        });
        refreshQuote();
    }

    @Override
    public void onUpdate() {
        super.onUpdate();
        refreshQuote();
    }

    private void refreshQuote() {
        final StationNetwork.OrderQuote quote = StationNetwork.lastQuote;
        final boolean show = pendingItem != null && quote != null
                && quote.item().equals(BuiltInRegistries.ITEM.getKey(pendingItem));
        for (String id : new String[] {"quote1", "quote2", "quote3", "maxLabel", "maxPrice", "place", "discard"}) {
            final Pane pane = findPaneByID(id);
            if (pane != null) {
                if (show) {
                    pane.show();
                } else {
                    pane.hide();
                }
            }
        }
        findPaneOfTypeByID("money", Text.class).setText(Component.translatable("com.thee.trade.imports.money",
                moduleView.treasury()));
        if (!show) {
            return;
        }
        findPaneOfTypeByID("quote1", Text.class).setText(Component.translatable("com.thee.trade.quote.what",
                quote.amount(), Component.translatable(pendingItem.getDescriptionId())));
        if (quote.available()) {
            findPaneOfTypeByID("quote2", Text.class).setText(Component.translatable(
                    quote.stops() == 0 ? "com.thee.trade.quote.from" : "com.thee.trade.quote.fromvia",
                    quote.seller(), quote.sellerHas(), quote.stops()));
            findPaneOfTypeByID("quote3", Text.class).setText(Component.translatable("com.thee.trade.quote.cost",
                    quote.total(), quote.treasury()));
        } else {
            findPaneOfTypeByID("quote2", Text.class).setText(Component.translatable("com.thee.trade.quote.nobody"));
            findPaneOfTypeByID("quote3", Text.class).setText(Component.translatable("com.thee.trade.quote.wait"));
        }
    }

    private void pickOrder() {
        new com.ldtteam.structurize.client.gui.WindowSelectRes(this, Component.empty(), null,
                com.minecolonies.api.util.ItemStackUtils.allItemsPlusInventory(mc.player),
                (stack, quantity) -> {
                    pendingItem = stack.getItem();
                    pendingAmount = Math.max(1, quantity);
                    StationNetwork.lastQuote = null;
                    PacketDistributor.sendToServer(new StationNetwork.QuoteOrder(hut(),
                            BuiltInRegistries.ITEM.getKey(pendingItem), pendingAmount));
                }, true, Component.translatable("com.thee.trade.order.count")).open();
    }

    private void placeOrder() {
        if (pendingItem == null) {
            return;
        }
        long cap = 0L;
        final String typed = findPaneOfTypeByID("maxPrice", TextField.class).getText().trim();
        if (!typed.isEmpty()) {
            try {
                cap = Math.max(0L, Long.parseLong(typed));
            } catch (NumberFormatException ignored) {
                cap = 0L;
            }
        }
        PacketDistributor.sendToServer(new StationNetwork.PlaceOrder(hut(),
                BuiltInRegistries.ITEM.getKey(pendingItem), pendingAmount, cap));
        discard();
    }

    private void discard() {
        pendingItem = null;
        pendingAmount = 0;
        StationNetwork.lastQuote = null;
        findPaneOfTypeByID("maxPrice", TextField.class).setText("");
        refreshQuote();
    }

    private void cancelOrder(final Button button) {
        final int index = orderList.getListElementIndexByPane(button);
        if (index >= 0 && index < moduleView.orders().size()) {
            PacketDistributor.sendToServer(new StationNetwork.CancelOrder(hut(), moduleView.orders().get(index).id()));
        }
    }

    private BlockPos hut() {
        return moduleView.getBuildingView().getPosition();
    }
}
