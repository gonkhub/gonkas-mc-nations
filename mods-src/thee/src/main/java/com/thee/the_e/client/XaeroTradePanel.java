package com.thee.the_e.client;

import org.lwjgl.glfw.GLFW;

import com.thee.the_e.caravan.TradeMapNetwork;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import xaero.map.gui.GuiMap;

// THE COLONY TRADE PANEL ON THE WORLD MAP (thee 1.58.0, gonkhub/gonkas-mc-nations#88).
//
// Clicking anywhere inside a trading colony's borders (a click, not the start of a drag) opens a
// panel docked on the right of the map: the colony's name, its caravan station and dock, and a
// scrolling list of everything it has for sale with item icons. The mouse wheel scrolls the list
// while the cursor is over the panel; the X, Esc or a click on the map outside any colony closes it.
//
// Drawn in ordinary screen coordinates after the map (ScreenEvent.Render.Post), not inside Xaero's
// element pass: there one unit is a map pixel under Xaero's own pose, which is why the first card
// (1.57.0) came out tiny and could not show an item icon.
//
// Which colony a click lands in comes from XaeroRouteLayer, which keeps the world block under the
// cursor from Xaero's last frame. Loaded only from XaeroTerritoryLayer.init, so only with Xaero.
final class XaeroTradePanel {

    private static final int WIDTH = 196;
    private static final int MARGIN = 28;
    private static final int ROW = 18;
    private static final int HEADER = 46;
    private static final int GOLD = 0xFFE8B030;
    private static final int BLUE = 0xFF4FA0FF;
    private static final int GREY = 0xFF909090;
    // A press that moves less than this before release is a click; more is a pan of the map.
    private static final double CLICK_SLOP = 3.0D;

    // The open colony by name and place, so the panel follows the server's refreshes of its stock.
    private static String openName;
    private static int openX;
    private static int openZ;
    private static int scroll;
    private static double pressX = Double.NaN;
    private static double pressY;

    private XaeroTradePanel() {
    }

    static void init() {
        NeoForge.EVENT_BUS.addListener(XaeroTradePanel::onPressed);
        NeoForge.EVENT_BUS.addListener(XaeroTradePanel::onReleased);
        NeoForge.EVENT_BUS.addListener(XaeroTradePanel::onScrolled);
        NeoForge.EVENT_BUS.addListener(XaeroTradePanel::onKey);
        NeoForge.EVENT_BUS.addListener(XaeroTradePanel::onRender);
        NeoForge.EVENT_BUS.addListener(XaeroTradePanel::onClosing);
    }

    private static TradeMapNetwork.Node open() {
        if (openName == null) {
            return null;
        }
        for (TradeMapNetwork.Node node : ClientTradeMap.nodes()) {
            if (node.x() == openX && node.z() == openZ && node.name().equals(openName)) {
                return node;
            }
        }
        return null;
    }

    private static int left(int screenWidth) {
        return screenWidth - WIDTH - MARGIN;
    }

    private static int height(int screenHeight) {
        return screenHeight - 2 * MARGIN;
    }

    private static boolean over(net.minecraft.client.gui.screens.Screen screen, double mx, double my) {
        return open() != null && mx >= left(screen.width) && mx < left(screen.width) + WIDTH && my >= MARGIN
                && my < MARGIN + height(screen.height);
    }

    private static void onPressed(ScreenEvent.MouseButtonPressed.Pre event) {
        if (!(event.getScreen() instanceof GuiMap) || event.getButton() != GLFW.GLFW_MOUSE_BUTTON_LEFT
                || ClientTerritory.isEditing()) {
            return;
        }
        if (over(event.getScreen(), event.getMouseX(), event.getMouseY())) {
            final int x = left(event.getScreen().width);
            if (event.getMouseX() >= x + WIDTH - 14 && event.getMouseY() < MARGIN + 14) {
                openName = null;
            }
            // The panel swallows its own clicks: nothing under it pans or pins.
            pressX = Double.NaN;
            event.setCanceled(true);
            return;
        }
        pressX = event.getMouseX();
        pressY = event.getMouseY();
    }

    private static void onReleased(ScreenEvent.MouseButtonReleased.Pre event) {
        if (!(event.getScreen() instanceof GuiMap) || event.getButton() != GLFW.GLFW_MOUSE_BUTTON_LEFT
                || Double.isNaN(pressX)) {
            return;
        }
        final boolean click = Math.abs(event.getMouseX() - pressX) <= CLICK_SLOP
                && Math.abs(event.getMouseY() - pressY) <= CLICK_SLOP;
        pressX = Double.NaN;
        if (!click) {
            return;
        }
        final TradeMapNetwork.Node node = XaeroRouteLayer.colonyUnderCursor();
        if (node == null) {
            openName = null;
            return;
        }
        if (!node.name().equals(openName) || node.x() != openX || node.z() != openZ) {
            scroll = 0;
        }
        openName = node.name();
        openX = node.x();
        openZ = node.z();
    }

    private static void onScrolled(ScreenEvent.MouseScrolled.Pre event) {
        if (!(event.getScreen() instanceof GuiMap) || !over(event.getScreen(), event.getMouseX(), event.getMouseY())) {
            return;
        }
        final TradeMapNetwork.Node node = open();
        final int visible = Math.max(1, (height(event.getScreen().height) - HEADER - 18) / ROW);
        final int max = Math.max(0, node.sells().size() - visible);
        scroll = Math.max(0, Math.min(max, scroll - (int) Math.signum(event.getScrollDeltaY())));
        // Cancelled so the map does not zoom under the list.
        event.setCanceled(true);
    }

    private static void onKey(ScreenEvent.KeyPressed.Pre event) {
        if (event.getScreen() instanceof GuiMap && openName != null && event.getKeyCode() == GLFW.GLFW_KEY_ESCAPE) {
            openName = null;
            event.setCanceled(true);
        }
    }

    private static void onClosing(ScreenEvent.Closing event) {
        if (event.getScreen() instanceof GuiMap) {
            openName = null;
            pressX = Double.NaN;
        }
    }

    private static void onRender(ScreenEvent.Render.Post event) {
        if (!(event.getScreen() instanceof GuiMap)) {
            return;
        }
        final TradeMapNetwork.Node node = open();
        if (node == null) {
            return;
        }
        final GuiGraphics gg = event.getGuiGraphics();
        final Font font = Minecraft.getInstance().font;
        final int x = left(event.getScreen().width);
        final int y = MARGIN;
        final int h = height(event.getScreen().height);
        gg.pose().pushPose();
        // Above the map and its labels, below Xaero's own menus.
        gg.pose().translate(0f, 0f, 300f);
        gg.fill(x - 1, y - 1, x + WIDTH + 1, y + h + 1, GOLD);
        gg.fill(x, y, x + WIDTH, y + h, 0xF0101018);
        gg.drawString(font, font.plainSubstrByWidth(node.name(), WIDTH - 24), x + 6, y + 6, 0xFFFFFFFF, true);
        gg.drawString(font, "x", x + WIDTH - 10, y + 4, 0xFFFFFFFF, false);
        gg.drawString(font, node.station() ? "Caravan station" : "No caravan station", x + 6, y + 19,
                node.station() ? GOLD : GREY, false);
        gg.drawString(font, node.dock() ? "Dock" : "No dock", x + 6, y + 30, node.dock() ? BLUE : GREY, false);
        gg.fill(x + 4, y + HEADER - 4, x + WIDTH - 4, y + HEADER - 3, 0x60FFFFFF);
        final int listTop = y + HEADER + 12;
        final int visible = Math.max(1, (h - HEADER - 18) / ROW);
        final int count = node.sells().size();
        scroll = Math.max(0, Math.min(Math.max(0, count - visible), scroll));
        gg.drawString(font, !node.station() ? "Needs a caravan station to trade"
                : count == 0 ? "Nothing for sale" : "For sale (" + count + ")", x + 6, y + HEADER, 0xFFC0C0C0, false);
        for (int row = 0; row < visible && scroll + row < count; row++) {
            final TradeMapNetwork.Sale sale = node.sells().get(scroll + row);
            final ItemStack stack = new ItemStack(sale.item());
            final int ry = listTop + row * ROW;
            gg.renderItem(stack, x + 6, ry);
            gg.drawString(font, font.plainSubstrByWidth(stack.getHoverName().getString(), WIDTH - 76), x + 26, ry + 4,
                    0xFFFFFFFF, false);
            final String amount = Integer.toString(sale.count());
            gg.drawString(font, amount, x + WIDTH - 10 - font.width(amount), ry + 4, GOLD, false);
        }
        if (count > visible) {
            // A scroll bar down the right edge of the list.
            final int track = visible * ROW;
            final int bar = Math.max(8, track * visible / count);
            final int at = (track - bar) * scroll / Math.max(1, count - visible);
            gg.fill(x + WIDTH - 4, listTop, x + WIDTH - 2, listTop + track, 0x40FFFFFF);
            gg.fill(x + WIDTH - 4, listTop + at, x + WIDTH - 2, listTop + at + bar, GOLD);
        }
        gg.pose().popPose();
    }
}
