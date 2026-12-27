package com.thee.the_e.client;

import org.lwjgl.glfw.GLFW;

import com.thee.the_e.caravan.Counter;
import com.thee.the_e.caravan.CounterNetwork;
import com.thee.the_e.caravan.TradeMapNetwork;
import com.thee.the_e.caravan.TradeReport;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.PacketDistributor;
import xaero.map.gui.GuiMap;

// THE COLONY TRADE PANEL ON THE WORLD MAP (thee 1.58.0, gonkhub/gonkas-mc-nations#88).
//
// Clicking anywhere inside a trading colony's borders (a click, not the start of a drag) opens a
// panel docked on the right of the map: the colony's name, its caravan station and dock, and a
// scrolling list of everything it has for sale with item icons. The mouse wheel scrolls the list
// while the cursor is over the panel; the X, Esc or a click on the map outside any colony closes it.
//
// ORDERING (thee 1.61.0, #88). A player standing inside a colony they may manage can order to it
// from here: clicking a row of any colony's for-sale list opens an order box at the foot of the
// panel (amount, typed or stepped, and what the network has on offer), and Order places it at the
// colony the player is in. The order is not tied to the colony whose list was clicked; the network
// fills it from the nearest sellers. That colony's own panel has a second tab, its open orders,
// each with an x to cancel. The server decides which colony a player is in and whether they may
// order (TradeMapNetwork.homeLedger); this class only shows what it was told.
//
// SELLING (thee 1.65.0, #113). The panel of the colony a player is standing in - any player, not
// only one who may manage it - has a Sell tab: what that colony's counter gives for each kind of
// plain goods in their pack, goods somebody is asking for first and in green. Clicking a row opens
// the same box at the foot, with Sell in place of Order. While a panel is open the client asks the
// server every two seconds which colony it is in and what the counter offers
// (CounterNetwork.Look); the prices and the sale are the server's (caravan.Counter).
//
// THE WANTED BOARD (thee 1.66.0, #114). Every colony's panel has a Wanted tab: the goods its
// counter is paying for because somebody it can reach is asking for them, each with what it pays
// a stranger against the normal price (190% is nearly double; under 100% is still wanted, just
// not at a premium) and how many are asked for. The server sends every colony's board; a player
// may read the boards of THE COLONIES ON THEIR OWN MAP (the user's ruling, 2026-12-12: walked
// there or given that piece of map, either counts), which only this side can tell - onMap().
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
    // An order row is two lines: the goods and how far along, then why it is waiting.
    private static final int ORDER_ROW = 24;
    private static final int HEADER = 46;
    // The order box, and the one-line hint that stands in its place when nothing is being ordered.
    private static final int FOOTER = 86;
    private static final int HINT = 14;
    private static final int MAX_ORDER = 100_000;
    private static final int GOLD = 0xFFE8B030;
    private static final int BLUE = 0xFF4FA0FF;
    private static final int GREY = 0xFF909090;
    private static final int RED = 0xFFE06060;
    private static final int GREEN = 0xFF80E080;
    // The third tab: what this colony's counter gives for what the player carries.
    private static final int SELL = 2;
    // The fourth: what this colony's counter pays for goods somebody is asking for.
    private static final int WANTED = 3;
    private static final long LOOK_EVERY_MS = 2000L;
    // A press that moves less than this before release is a click; more is a pan of the map.
    private static final double CLICK_SLOP = 3.0D;
    // A quote is asked for this long after the amount last changed, not on every keystroke.
    private static final long QUOTE_DELAY_MS = 250L;

    // The open colony by name and place, so the panel follows the server's refreshes of its stock.
    private static String openName;
    private static int openX;
    private static int openZ;
    private static int scroll;
    private static double pressX = Double.NaN;
    private static double pressY;
    // 0 for sale, 1 the colony's open orders (its own panel only), SELL the counter (the colony
    // the player is standing in only), WANTED its board.
    private static int tab;
    // The goods in the box at the foot, null when it is closed, and the amount as typed. `selling`
    // says which box it is: a sale to this colony's counter, or an order.
    private static Item pending;
    private static boolean selling;
    private static long lookDue;
    private static String typed = "";
    private static long quoteDue;
    private static String notice = "";
    private static long noticeUntil;

    private XaeroTradePanel() {
    }

    static void init() {
        NeoForge.EVENT_BUS.addListener(XaeroTradePanel::onPressed);
        // LOW, so a click that atlas's region card swallows (it cancels the release) never also
        // opens the colony under the card.
        NeoForge.EVENT_BUS.addListener(EventPriority.LOW, XaeroTradePanel::onReleased);
        NeoForge.EVENT_BUS.addListener(XaeroTradePanel::onScrolled);
        NeoForge.EVENT_BUS.addListener(XaeroTradePanel::onKey);
        NeoForge.EVENT_BUS.addListener(XaeroTradePanel::onRender);
        NeoForge.EVENT_BUS.addListener(XaeroTradePanel::onClosing);
        MapPanels.install(() -> !ClientTerritory.isEditing() && XaeroRouteLayer.colonyUnderCursor() != null,
                ClientTerritory::isEditing);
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

    private static void close() {
        openName = null;
        MapPanels.hidden();
        pending = null;
        selling = false;
        tab = 0;
    }

    private static boolean canOrder() {
        return !ClientTradeMap.home().name().isEmpty();
    }

    // Is `node` the colony this player is standing in and may order to?
    private static boolean isHome(TradeMapNetwork.Node node) {
        final TradeMapNetwork.Home home = ClientTradeMap.home();
        return canOrder() && node.x() == home.x() && node.z() == home.z() && node.name().equals(home.name())
                && node.dimension().equals(home.dimension());
    }

    private static boolean showingOrders(TradeMapNetwork.Node node) {
        return tab == 1 && isHome(node);
    }

    // Is `node` the colony this player is standing in, as the server last said?
    private static boolean isHere(TradeMapNetwork.Node node) {
        final CounterNetwork.Offers here = ClientCounter.offers();
        return !here.name().isEmpty() && node.x() == here.x() && node.z() == here.z()
                && node.name().equals(here.name()) && node.dimension().equals(here.dimension());
    }

    private static boolean showingSell(TradeMapNetwork.Node node) {
        return tab == SELL && isHere(node);
    }

    // The lines of `node`'s wanted board this player may read: none for a colony that is not on
    // their map, or whose board has not come yet.
    private static java.util.List<Counter.Wanted> wanted(TradeMapNetwork.Node node) {
        final CounterNetwork.Board board = board(node);
        return board == null || !onMap(node) ? java.util.List.of() : board.wanted();
    }

    private static CounterNetwork.Board board(TradeMapNetwork.Node node) {
        for (CounterNetwork.Board board : ClientCounter.boards()) {
            if (board.x() == node.x() && board.z() == node.z() && board.name().equals(node.name())
                    && board.dimension().equals(node.dimension())) {
                return board;
            }
        }
        return null;
    }

    // Is this colony on the player's own world map? Xaero keeps a record of every 512-block
    // region it holds map for, whoever explored it, so a region shared by a Map Table counts the
    // same as one walked. Asked of the surface layer and of the one being looked at.
    //
    // TRUE when Xaero cannot be asked. The map is this mod's only way to know, and a board
    // hidden from everybody by a changed Xaero method would look like a feature that never worked.
    private static boolean onMap(TradeMapNetwork.Node node) {
        try {
            final Minecraft client = Minecraft.getInstance();
            if (client.level == null || !client.level.dimension().location().toString().equals(node.dimension())) {
                return false;
            }
            final xaero.map.WorldMapSession session = xaero.map.WorldMapSession.getCurrentSession();
            if (session == null || !session.isUsable()) {
                return true;
            }
            final xaero.map.MapProcessor map = session.getMapProcessor();
            final int rx = node.x() >> 9;
            final int rz = node.z() >> 9;
            return map.regionDetectionExists(Integer.MAX_VALUE, rx, rz)
                    || map.regionDetectionExists(map.getCurrentCaveLayer(), rx, rz);
        } catch (RuntimeException | LinkageError e) {
            return true;
        }
    }

    // How many plain `item` the server last counted in the pack.
    private static int carried(Item item) {
        for (CounterNetwork.Offer offer : ClientCounter.offers().offers()) {
            if (offer.item() == item) {
                return offer.count();
            }
        }
        return 0;
    }

    private static int amount() {
        if (typed.isEmpty()) {
            return 0;
        }
        try {
            return Math.min(MAX_ORDER, Integer.parseInt(typed));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static void setAmount(int value) {
        final int most = selling ? Math.max(1, carried(pending)) : MAX_ORDER;
        typed = Integer.toString(Math.max(1, Math.min(most, value)));
        quoteDue = System.currentTimeMillis() + QUOTE_DELAY_MS;
    }

    private static void place() {
        final int amount = amount();
        if (pending != null && selling) {
            if (amount > 0) {
                PacketDistributor.sendToServer(new CounterNetwork.Sell(BuiltInRegistries.ITEM.getKey(pending), amount));
                pending = null;
                selling = false;
            }
            return;
        }
        if (pending == null || amount <= 0 || !canOrder()) {
            return;
        }
        PacketDistributor.sendToServer(new TradeMapNetwork.Order(BuiltInRegistries.ITEM.getKey(pending), amount));
        notice = "Ordered " + amount + " x " + new ItemStack(pending).getHoverName().getString();
        noticeUntil = System.currentTimeMillis() + 4000L;
        pending = null;
    }

    private static int left(int screenWidth) {
        return screenWidth - WIDTH - MARGIN;
    }

    private static int height(int screenHeight) {
        return screenHeight - 2 * MARGIN;
    }

    private static int footer() {
        return pending != null ? FOOTER : HINT;
    }

    private static int rowHeight(TradeMapNetwork.Node node) {
        return showingOrders(node) ? ORDER_ROW : ROW;
    }

    private static int rows(TradeMapNetwork.Node node) {
        return showingOrders(node) ? ClientTradeMap.home().orders().size()
                : showingSell(node) ? ClientCounter.offers().offers().size()
                : tab == WANTED ? wanted(node).size() : node.sells().size();
    }

    private static int visible(TradeMapNetwork.Node node, int panelHeight) {
        // The list runs from HEADER + 12 down to the footer's rule; up to 1.72.0 this took 18
        // off and left a row's worth of empty space above the footer.
        return Math.max(1, (panelHeight - HEADER - 13 - footer()) / rowHeight(node));
    }

    private static boolean over(Screen screen, double mx, double my) {
        return open() != null && mx >= left(screen.width) && mx < left(screen.width) + WIDTH && my >= MARGIN
                && my < MARGIN + height(screen.height);
    }

    private static void onPressed(ScreenEvent.MouseButtonPressed.Pre event) {
        if (!(event.getScreen() instanceof GuiMap) || event.getButton() != GLFW.GLFW_MOUSE_BUTTON_LEFT
                || ClientTerritory.isEditing()) {
            return;
        }
        if (overXaeroUi(event.getScreen(), event.getMouseX(), event.getMouseY())) {
            // Xaero's: a button, its right-click menu (which may open over the panel), or the
            // waypoint and player side menus. Up to 1.72.0 the panel took these presses and the
            // release then closed it, or opened whatever colony lay under a menu entry.
            pressX = Double.NaN;
            return;
        }
        if (over(event.getScreen(), event.getMouseX(), event.getMouseY())) {
            clicked(event.getScreen(), event.getMouseX(), event.getMouseY());
            // The panel swallows its own clicks: nothing under it pans or pins.
            pressX = Double.NaN;
            event.setCanceled(true);
            return;
        }
        pressX = event.getMouseX();
        pressY = event.getMouseY();
    }

    // A click inside the panel: the X, the two tabs, a row of the list, or the order box.
    private static void clicked(Screen screen, double mx, double my) {
        final TradeMapNetwork.Node node = open();
        final int x = left(screen.width);
        final int y = MARGIN;
        final int h = height(screen.height);
        if (mx >= x + WIDTH - 14 && my < y + 14) {
            close();
            return;
        }
        if (my >= y + HEADER - 2 && my < y + HEADER + 10) {
            // For sale, Wanted, Orders (the player's own colony), Sell (the colony they stand in).
            int next = tab;
            for (Tab t : tabs(node, Minecraft.getInstance().font, x)) {
                if (mx >= t.x() - 3 && mx < t.x() + t.width() + 3) {
                    next = t.id();
                }
            }
            if (next != tab) {
                tab = next;
                scroll = 0;
                pending = null;
                selling = false;
            }
            return;
        }
        final int fy = y + h - footer();
        if (pending != null && my >= fy) {
            if (my >= fy + 22 && my < fy + 36) {
                final int step = Screen.hasShiftDown() ? 64 : 1;
                if (mx >= x + 6 && mx < x + 20) {
                    setAmount(amount() - step);
                } else if (mx >= x + 88 && mx < x + 102) {
                    setAmount(amount() + step);
                }
            } else if (my >= fy + 66 && my < fy + 80) {
                if (mx >= x + 6 && mx < x + 96) {
                    place();
                } else if (mx >= x + 100 && mx < x + WIDTH - 6) {
                    pending = null;
                    selling = false;
                }
            }
            return;
        }
        final int listTop = y + HEADER + 12;
        final int rowH = rowHeight(node);
        if (my < listTop || my >= fy) {
            return;
        }
        final int row = (int) ((my - listTop) / rowH);
        if (row >= visible(node, h) || scroll + row >= rows(node)) {
            return;
        }
        if (showingOrders(node)) {
            if (mx >= x + WIDTH - 18) {
                PacketDistributor.sendToServer(
                        new TradeMapNetwork.Cancel(ClientTradeMap.home().orders().get(scroll + row).id()));
            }
        } else if (showingSell(node)) {
            final CounterNetwork.Offers here = ClientCounter.offers();
            final CounterNetwork.Offer offer = here.offers().get(scroll + row);
            if (here.state() == CounterNetwork.OPEN && offer.filled() > 0) {
                pending = offer.item();
                selling = true;
                setAmount(offer.count());
            }
        } else if (tab != WANTED && canOrder()) {
            pending = node.sells().get(scroll + row).item();
            selling = false;
            setAmount(64);
        }
    }

    private record Tab(int id, String label, int x, int width) {
    }

    // The tabs this colony's panel has, laid end to end from their own widths. Up to 1.72.0 they
    // sat at fixed places, so "Orders (12)" ran into the Sell tab's click area and 100 orders
    // ran into its label.
    private static java.util.List<Tab> tabs(TradeMapNetwork.Node node, Font font, int x) {
        final java.util.List<Tab> out = new java.util.ArrayList<>();
        final java.util.List<Object[]> want = new java.util.ArrayList<>();
        want.add(new Object[] {0, "For sale"});
        want.add(new Object[] {WANTED, "Wanted"});
        if (isHome(node)) {
            final int n = ClientTradeMap.home().orders().size();
            want.add(new Object[] {1, n > 99 ? "Orders (99+)" : "Orders (" + n + ")"});
        }
        if (isHere(node)) {
            want.add(new Object[] {SELL, "Sell"});
        }
        int at = x + 6;
        for (Object[] w : want) {
            final String label = (String) w[1];
            final int width = font.width(label);
            out.add(new Tab((int) w[0], label, at, width));
            at += width + 8;
        }
        return out;
    }

    // True when the mouse is on Xaero's own UI rather than the map: a button, the right-click
    // menu, or the waypoint and player side menus. Private fields, looked up by name; a field
    // that is gone just reads as "not open". Atlas's XaeroAtlasLayer does the same.
    private static boolean overXaeroUi(Screen screen, double mx, double my) {
        if (screen.getChildAt(mx, my).isPresent()) {
            return true;
        }
        return peek(screen, "rightClickMenu") != null || Boolean.TRUE.equals(peek(screen, "overWaypointsMenu"))
                || Boolean.TRUE.equals(peek(screen, "overPlayersMenu"));
    }

    private static final java.util.Map<String, java.lang.reflect.Field> FIELDS = new java.util.HashMap<>();

    private static Object peek(Screen screen, String name) {
        final java.lang.reflect.Field f = FIELDS.computeIfAbsent(name, n -> {
            try {
                final java.lang.reflect.Field found = GuiMap.class.getDeclaredField(n);
                found.setAccessible(true);
                return found;
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        });
        try {
            return f == null ? null : f.get(screen);
        } catch (ReflectiveOperationException e) {
            return null;
        }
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
            close();
            return;
        }
        if (!node.name().equals(openName) || node.x() != openX || node.z() != openZ) {
            scroll = 0;
            tab = 0;
            pending = null;
            selling = false;
            // Ask at once which colony the player is in, so the Sell tab is there without a wait.
            lookDue = 0L;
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
        final int max = Math.max(0, rows(node) - visible(node, height(event.getScreen().height)));
        scroll = Math.max(0, Math.min(max, scroll - (int) Math.signum(event.getScrollDeltaY())));
        // Cancelled so the map does not zoom under the list.
        event.setCanceled(true);
    }

    private static void onKey(ScreenEvent.KeyPressed.Pre event) {
        if (!(event.getScreen() instanceof GuiMap) || openName == null) {
            return;
        }
        final int key = event.getKeyCode();
        if (pending != null) {
            // The order box takes the number keys, so typing an amount does not fire map hotkeys.
            final int digit = key >= GLFW.GLFW_KEY_0 && key <= GLFW.GLFW_KEY_9 ? key - GLFW.GLFW_KEY_0
                    : key >= GLFW.GLFW_KEY_KP_0 && key <= GLFW.GLFW_KEY_KP_9 ? key - GLFW.GLFW_KEY_KP_0 : -1;
            if (digit >= 0) {
                if (typed.length() < 6 && !(typed.isEmpty() && digit == 0)) {
                    typed = typed + digit;
                    quoteDue = System.currentTimeMillis() + QUOTE_DELAY_MS;
                }
            } else if (key == GLFW.GLFW_KEY_BACKSPACE) {
                typed = typed.isEmpty() ? "" : typed.substring(0, typed.length() - 1);
                quoteDue = System.currentTimeMillis() + QUOTE_DELAY_MS;
            } else if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                place();
            } else if (key == GLFW.GLFW_KEY_ESCAPE) {
                pending = null;
                selling = false;
            } else {
                return;
            }
            event.setCanceled(true);
            return;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            close();
            event.setCanceled(true);
        }
    }

    private static void onClosing(ScreenEvent.Closing event) {
        if (event.getScreen() instanceof GuiMap) {
            close();
            pressX = Double.NaN;
        }
    }

    private static void onRender(ScreenEvent.Render.Post event) {
        if (!(event.getScreen() instanceof GuiMap)) {
            return;
        }
        final TradeMapNetwork.Node node = open();
        if (node == null) {
            MapPanels.hidden();
            return;
        }
        MapPanels.shown(left(event.getScreen().width) - 1, MARGIN - 1, left(event.getScreen().width) + WIDTH + 1,
                MARGIN + height(event.getScreen().height) + 1);
        if (System.currentTimeMillis() >= lookDue) {
            lookDue = System.currentTimeMillis() + LOOK_EVERY_MS;
            // Not on a server older than the counter: there the Sell tab never appears, and
            // sending on a channel the server does not have is an error, not a no-op.
            final net.minecraft.client.multiplayer.ClientPacketListener connection =
                    Minecraft.getInstance().getConnection();
            if (connection != null && connection.hasChannel(CounterNetwork.Look.TYPE)) {
                PacketDistributor.sendToServer(new CounterNetwork.Look());
            } else {
                ClientCounter.acceptOffers(CounterNetwork.Offers.NONE);
            }
        }
        if (pending != null && (selling ? !showingSell(node) : !canOrder())) {
            // Walked out of the colony with the box open.
            pending = null;
            selling = false;
        }
        if (pending != null && quoteDue != 0L && System.currentTimeMillis() >= quoteDue) {
            quoteDue = 0L;
            if (amount() > 0) {
                PacketDistributor.sendToServer(selling
                        ? new CounterNetwork.Price(BuiltInRegistries.ITEM.getKey(pending), amount())
                        : new TradeMapNetwork.Quote(BuiltInRegistries.ITEM.getKey(pending), amount()));
            }
        }
        final CounterNetwork.Sold sold = ClientCounter.sold(4000L);
        if (sold != null && sold.result() >= 0 && sold.result() < Counter.Result.values().length) {
            final Counter.Result result = Counter.Result.values()[sold.result()];
            notice = result == Counter.Result.OK ? "Sold " + sold.moved() + " x "
                    + new ItemStack(BuiltInRegistries.ITEM.get(sold.item())).getHoverName().getString() + " for "
                    + sold.spurs() + " spurs" : CounterNetwork.refusal(result);
            noticeUntil = System.currentTimeMillis() + 250L;
        }
        final GuiGraphics gg = event.getGuiGraphics();
        final Font font = Minecraft.getInstance().font;
        final int mx = event.getMouseX();
        final int my = event.getMouseY();
        final int x = left(event.getScreen().width);
        final int y = MARGIN;
        final int h = height(event.getScreen().height);
        final boolean home = isHome(node);
        final boolean here = isHere(node);
        final boolean orders = showingOrders(node);
        final boolean sell = showingSell(node);
        final boolean asking = !orders && !sell && tab == WANTED;
        final java.util.List<Counter.Wanted> wantedLines = asking ? wanted(node) : java.util.List.of();
        final CounterNetwork.Offers counter = ClientCounter.offers();
        gg.pose().pushPose();
        // Above the map and its labels, below Xaero's own menus. 305, not 300: atlas writes its
        // region names at 300 and text sits a hair above its own z, so at 300 they showed
        // through the panel. Flushed first so the names are down before the panel covers them.
        // Not above Xaero's player arrow (971): item icons add their own depth and then drew
        // over Xaero's right-click menu (973).
        gg.flush();
        gg.pose().translate(0f, 0f, 305f);
        gg.fill(x - 1, y - 1, x + WIDTH + 1, y + h + 1, GOLD);
        gg.fill(x, y, x + WIDTH, y + h, 0xF0101018);
        gg.drawString(font, fit(font, node.name(), WIDTH - 24), x + 6, y + 6, 0xFFFFFFFF, true);
        gg.drawString(font, "x", x + WIDTH - 10, y + 4, 0xFFFFFFFF, false);
        gg.drawString(font, node.station() ? "Caravan station" : "No caravan station", x + 6, y + 19,
                node.station() ? GOLD : GREY, false);
        if (node.noMayor()) {
            gg.drawString(font, "No mayor", x + WIDTH - 6 - font.width("No mayor"), y + 19, 0xFFFFFFFF, false);
        }
        gg.drawString(font, node.dock() ? "Dock" : "No dock", x + 6, y + 30, node.dock() ? BLUE : GREY, false);
        gg.fill(x + 4, y + HEADER - 4, x + WIDTH - 4, y + HEADER - 3, 0x60FFFFFF);
        final int count = rows(node);
        final int shown = sell ? SELL : orders ? 1 : asking ? WANTED : 0;
        for (Tab t : tabs(node, font, x)) {
            gg.drawString(font, t.label(), t.x(), y + HEADER, t.id() == shown ? 0xFFFFFFFF : GREY, false);
            if (t.id() == shown) {
                gg.fill(t.x(), y + HEADER + 9, t.x() + t.width(), y + HEADER + 10, GOLD);
            }
        }
        final int listTop = y + HEADER + 12;
        final int rowH = rowHeight(node);
        final int visible = visible(node, h);
        final int fy = y + h - footer();
        scroll = Math.max(0, Math.min(Math.max(0, count - visible), scroll));
        final boolean inList = mx >= x && mx < x + WIDTH - 5 && my >= listTop && my < fy;
        for (int row = 0; row < visible && scroll + row < count; row++) {
            final int ry = listTop + row * rowH;
            final boolean hovered = inList && my >= ry && my < ry + rowH;
            if (orders) {
                final TradeReport.OrderRow order = ClientTradeMap.home().orders().get(scroll + row);
                final ItemStack stack = new ItemStack(order.item());
                gg.renderItem(stack, x + 6, ry + 3);
                final String progress = (order.ordered() - order.remaining()) + "/" + order.ordered();
                gg.drawString(font, font.plainSubstrByWidth(stack.getHoverName().getString(),
                        WIDTH - 54 - font.width(progress)), x + 26, ry + 2, 0xFFFFFFFF, false);
                gg.drawString(font, progress, x + WIDTH - 22 - font.width(progress), ry + 2, GOLD, false);
                gg.drawString(font, "x", x + WIDTH - 14, ry + 2, hovered && mx >= x + WIDTH - 18 ? 0xFFFFFFFF : RED,
                        false);
                gg.drawString(font, font.plainSubstrByWidth(Component.translatable(
                        "com.thee.trade.order.state." + order.state(), order.arg()).getString(), WIDTH - 36),
                        x + 26, ry + 13, GREY, false);
                continue;
            }
            if (asking) {
                final Counter.Wanted line = wantedLines.get(scroll + row);
                final ItemStack stack = new ItemStack(line.item());
                gg.renderItem(stack, x + 6, ry);
                final String pays = line.percent() + "%";
                final String units = "x" + line.units();
                final int paysAt = x + WIDTH - 10 - font.width(pays);
                final int unitsAt = paysAt - 8 - font.width(units);
                gg.drawString(font, font.plainSubstrByWidth(stack.getHoverName().getString(), unitsAt - x - 30),
                        x + 26, ry + 4, 0xFFFFFFFF, false);
                gg.drawString(font, units, unitsAt, ry + 4, GREY, false);
                gg.drawString(font, pays, paysAt, ry + 4, line.percent() >= 100 ? GREEN : GOLD, false);
                continue;
            }
            if (sell) {
                final CounterNetwork.Offer offer = counter.offers().get(scroll + row);
                final boolean takes = counter.state() == CounterNetwork.OPEN && offer.filled() > 0;
                if (selling && offer.item() == pending) {
                    gg.fill(x + 3, ry - 1, x + WIDTH - 6, ry + ROW - 1, 0x40E8B030);
                } else if (hovered && takes) {
                    gg.fill(x + 3, ry - 1, x + WIDTH - 6, ry + ROW - 1, 0x30FFFFFF);
                }
                final ItemStack stack = new ItemStack(offer.item());
                gg.renderItem(stack, x + 6, ry);
                final String price = takes ? offer.total() + " sp" : "-";
                final String carried = "x" + offer.count();
                final int priceAt = x + WIDTH - 10 - font.width(price);
                final int carriedAt = priceAt - 8 - font.width(carried);
                gg.drawString(font, font.plainSubstrByWidth(stack.getHoverName().getString(), carriedAt - x - 30),
                        x + 26, ry + 4, !takes ? GREY : offer.wanted() > 0 ? GREEN : 0xFFFFFFFF, false);
                gg.drawString(font, carried, carriedAt, ry + 4, GREY, false);
                gg.drawString(font, price, priceAt, ry + 4, takes ? GOLD : GREY, false);
                continue;
            }
            final TradeMapNetwork.Sale sale = node.sells().get(scroll + row);
            if (!selling && sale.item() == pending) {
                gg.fill(x + 3, ry - 1, x + WIDTH - 6, ry + ROW - 1, 0x40E8B030);
            } else if (hovered && canOrder()) {
                gg.fill(x + 3, ry - 1, x + WIDTH - 6, ry + ROW - 1, 0x30FFFFFF);
            }
            final ItemStack stack = new ItemStack(sale.item());
            gg.renderItem(stack, x + 6, ry);
            gg.drawString(font, font.plainSubstrByWidth(stack.getHoverName().getString(), WIDTH - 76), x + 26, ry + 4,
                    0xFFFFFFFF, false);
            final String amount = Integer.toString(sale.count());
            gg.drawString(font, amount, x + WIDTH - 10 - font.width(amount), ry + 4, GOLD, false);
        }
        if (count > visible) {
            // A scroll bar down the right edge of the list.
            final int track = visible * rowH;
            final int bar = Math.max(8, track * visible / count);
            final int at = (track - bar) * scroll / Math.max(1, count - visible);
            gg.fill(x + WIDTH - 4, listTop, x + WIDTH - 2, listTop + track, 0x40FFFFFF);
            gg.fill(x + WIDTH - 4, listTop + at, x + WIDTH - 2, listTop + at + bar, GOLD);
        }
        if (count == 0) {
            final String nothing = sell ? (counter.state() != CounterNetwork.OPEN
                            ? "Nothing to show while it is not buying" : "Nothing plain in your pack it deals in")
                    : orders ? "No orders placed"
                    : asking ? (!node.station() ? "Needs a caravan station to trade"
                            : !onMap(node) ? "Not on your map yet"
                            : board(node) == null ? "Waiting for its board..." : "Nobody it can reach is asking for anything")
                    : !node.station() ? "Needs a caravan station to trade" : "Nothing for sale";
            gg.drawString(font, font.plainSubstrByWidth(nothing, WIDTH - 12), x + 6, listTop + 4, GREY, false);
        }
        gg.fill(x + 4, fy, x + WIDTH - 4, fy + 1, 0x60FFFFFF);
        if (pending != null) {
            drawOrderBox(gg, font, x, fy, mx, my);
        } else {
            final String hint = System.currentTimeMillis() < noticeUntil ? notice
                    : sell ? counterLine(counter)
                    : asking ? boardLine(node)
                    : here && !canOrder() ? "Open Sell to sell " + counter.name() + " your goods"
                    : !canOrder() ? "Stand in your colony to order"
                    : orders ? "x cancels an order"
                    : "Click goods to order to " + ClientTradeMap.home().name();
            gg.drawString(font, font.plainSubstrByWidth(hint, WIDTH - 12), x + 6, fy + 4,
                    System.currentTimeMillis() < noticeUntil ? GOLD : GREY, false);
        }
        gg.pose().popPose();
    }

    // `text` cut to `width` with "..." when it does not fit, so a cut name reads as cut.
    static String fit(Font font, String text, int width) {
        if (font.width(text) <= width) {
            return text;
        }
        return font.plainSubstrByWidth(text, width - font.width("...")).stripTrailing() + "...";
    }

    // The order box: the goods, the amount between a - and a +, what the network has, two buttons.
    private static void drawOrderBox(GuiGraphics gg, Font font, int x, int fy, int mx, int my) {
        final ItemStack stack = new ItemStack(pending);
        gg.renderItem(stack, x + 6, fy + 3);
        gg.drawString(font, font.plainSubstrByWidth(stack.getHoverName().getString(), WIDTH - 34), x + 26, fy + 7,
                0xFFFFFFFF, false);
        button(gg, font, "-", x + 6, fy + 22, 14, mx, my);
        gg.fill(x + 24, fy + 22, x + 84, fy + 36, 0xFF000000);
        gg.fill(x + 24, fy + 35, x + 84, fy + 36, GOLD);
        gg.drawString(font, typed + (System.currentTimeMillis() / 500L % 2L == 0L ? "_" : ""), x + 28, fy + 25,
                0xFFFFFFFF, false);
        button(gg, font, "+", x + 88, fy + 22, 14, mx, my);
        gg.drawString(font, font.plainSubstrByWidth(selling ? "of " + carried(pending) + " carried"
                : "to " + ClientTradeMap.home().name(), WIDTH - 114), x + 108, fy + 25, GREY, false);
        final String[] lines = selling ? sellLines() : quoteLines();
        gg.drawString(font, font.plainSubstrByWidth(lines[0], WIDTH - 12), x + 6, fy + 41, 0xFFC0C0C0, false);
        gg.drawString(font, font.plainSubstrByWidth(lines[1], WIDTH - 12), x + 6, fy + 52, GREY, false);
        button(gg, font, selling ? "Sell" : "Order", x + 6, fy + 66, 90, mx, my);
        button(gg, font, "Cancel", x + 100, fy + 66, WIDTH - 106, mx, my);
    }

    private static void button(GuiGraphics gg, Font font, String label, int bx, int by, int width, int mx, int my) {
        final boolean hovered = mx >= bx && mx < bx + width && my >= by && my < by + 14;
        gg.fill(bx, by, bx + width, by + 14, hovered ? GOLD : 0xFF505058);
        gg.fill(bx + 1, by + 1, bx + width - 1, by + 13, hovered ? 0xFF303038 : 0xFF202028);
        gg.drawString(font, label, bx + (width - font.width(label)) / 2, by + 3, 0xFFFFFFFF, false);
    }

    // The line under the Wanted list: what the figures are, or why this counter is not paying.
    private static String boardLine(TradeMapNetwork.Node node) {
        final CounterNetwork.Board board = board(node);
        if (board == null || !onMap(node)) {
            return "";
        }
        return switch (board.state()) {
            case CounterNetwork.OPEN -> "What its counter pays, against the usual price";
            case CounterNetwork.CLOSED -> CounterNetwork.refusal(Counter.Result.CLOSED);
            case CounterNetwork.SPENT -> CounterNetwork.refusal(Counter.Result.BUDGET_SPENT);
            default -> CounterNetwork.refusal(Counter.Result.ECONOMY_SHELVED);
        };
    }

    // The line under the Sell list: whether this counter is buying and what it has left today.
    private static String counterLine(CounterNetwork.Offers counter) {
        return switch (counter.state()) {
            case CounterNetwork.OPEN -> "It can spend " + counter.budgetLeft() + " more spurs today";
            case CounterNetwork.CLOSED -> CounterNetwork.refusal(Counter.Result.CLOSED);
            case CounterNetwork.SPENT -> CounterNetwork.refusal(Counter.Result.BUDGET_SPENT);
            default -> CounterNetwork.refusal(Counter.Result.ECONOMY_SHELVED);
        };
    }

    // Two lines on what the counter gives for the amount in the box, from the server's last answer.
    private static String[] sellLines() {
        final int amount = amount();
        if (amount <= 0) {
            return new String[] {"Type how many to sell", ""};
        }
        final CounterNetwork.Priced priced = ClientCounter.priced();
        if (priced == null || priced.amount() != amount
                || !priced.item().equals(BuiltInRegistries.ITEM.getKey(pending))
                || priced.result() < 0 || priced.result() >= Counter.Result.values().length) {
            return new String[] {"Asking the counter...", ""};
        }
        final Counter.Result result = Counter.Result.values()[priced.result()];
        if (result != Counter.Result.OK) {
            return new String[] {CounterNetwork.refusal(result), ""};
        }
        final String pays = priced.filled() < amount
                ? "It takes " + priced.filled() + " of them for " + priced.total() + " spurs"
                : "It pays " + priced.total() + " spurs";
        final String asked = priced.wanted() >= priced.filled() ? "Somebody is asking for these"
                : priced.wanted() > 0 ? priced.wanted() + " are asked for; the rest pay little"
                : "Nobody is asking for these, so they pay little";
        return new String[] {pays, asked};
    }

    // Two lines on what the network has for the amount in the box, from the server's last answer.
    private static String[] quoteLines() {
        final int amount = amount();
        if (amount <= 0) {
            return new String[] {"Type how many to order", ""};
        }
        final TradeMapNetwork.Quoted quote = ClientTradeMap.quote();
        if (quote == null || quote.amount() != amount || !quote.item().equals(BuiltInRegistries.ITEM.getKey(pending))) {
            return new String[] {"Checking the network...", ""};
        }
        return describe(quote);
    }

    static String[] describe(TradeMapNetwork.Quoted quote) {
        if (quote.covered() <= 0) {
            return new String[] {"Nobody you can reach sells this now", "Order anyway: it ships when someone does"};
        }
        final String from = quote.sellers() > 1 ? "From " + quote.sellers() + " colonies, nearest " + quote.nearest()
                : "From " + quote.nearest() + (quote.stops() > 0 ? ", " + quote.stops() + " stops away" : "");
        if (quote.covered() < quote.amount()) {
            return new String[] {quote.covered() + " on offer now. " + from, "The rest ships as it turns up"};
        }
        return new String[] {from, quote.total() > 0L
                ? "About " + quote.total() + " spurs. You have " + quote.treasury() + "." : ""};
    }
}
