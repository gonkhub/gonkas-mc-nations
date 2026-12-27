package com.thee.the_e.client;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import org.lwjgl.glfw.GLFW;

import com.thee.the_e.theE;
import com.thee.the_e.caravan.TradeMapNetwork;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.neoforged.neoforge.client.event.ClientTickEvent;

// For the development client only (runClient -Pxaero, which sets -Dthee.probe): lets a test drive
// the world map and take pictures with nobody at the keyboard. Every tick it looks for
// `thee-probe.txt` in the game folder, queues its lines and deletes it, then does one line a tick:
//   world <name>          from the title screen: open that singleplayer world, made if missing
//   colony <name> <dx> <dz> <radius> [items | many:N]
//                         a fake trading colony that far from the player (_ in a name is a space)
//   uncolony              drop the fake colonies
//   map [zoom]            open Xaero's World Map on the player, at that zoom if given
//   move <fx> <fy>        put the game's idea of the cursor at a fraction of the window
//   click <fx> <fy>       a real left click there, through MouseHandler, so every mod sees it
//   rclick <fx> <fy>      the same with the right button (Xaero's right-click menu)
//   guiclick <gx> <gy>    the same at a GUI point; negative counts back from the right or bottom
//   gui <n>               GUI scale n (0 is auto)
//   size <w> <h>          the window's size
//   shot <name>           save screenshots/<name>.png
//   state                 append what is open to thee-probe-out.txt
//   wait <ticks>, close
// When the queue runs dry it appends `idle` to thee-probe-out.txt. The real cursor is never moved
// and the mouse is never grabbed: whoever is at the desk keeps it. Nothing here runs in a player's game.
public final class DevProbe {

    private static final ArrayDeque<String[]> QUEUE = new ArrayDeque<>();
    private static final List<TradeMapNetwork.Node> FAKE = new ArrayList<>();
    private static int wait;
    private static boolean busy;
    private static double holdX = Double.NaN;
    private static double holdY;

    private DevProbe() {
    }

    public static void onTick(ClientTickEvent.Pre e) {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.mouseHandler.isMouseGrabbed()) {
            mc.mouseHandler.releaseMouse();
        }
        mc.options.pauseOnLostFocus = false;
        try {
            if (!Double.isNaN(holdX)) {
                setCursor(mc, holdX, holdY);
            }
            reinject();
            final Path file = mc.gameDirectory.toPath().resolve("thee-probe.txt");
            if (Files.exists(file)) {
                final List<String> lines = Files.readAllLines(file);
                Files.delete(file);
                for (String line : lines) {
                    if (!line.isBlank() && !line.startsWith("#")) {
                        QUEUE.add(line.trim().split("\\s+"));
                    }
                }
            }
            if (wait > 0) {
                wait--;
                return;
            }
            final String[] w = QUEUE.peek();
            if (w == null) {
                if (busy) {
                    busy = false;
                    out(mc, "idle");
                }
                return;
            }
            busy = true;
            // Everything but `world` waits for a world and a player.
            if (!w[0].equals("world") && (mc.level == null || mc.player == null)) {
                return;
            }
            QUEUE.poll();
            run(mc, w);
        } catch (Exception | LinkageError ex) {
            theE.LOGGER.warn("[thee] probe failed", ex);
            out(mc, "error " + ex);
        }
    }

    private static void run(Minecraft mc, String[] w) throws Exception {
        switch (w[0]) {
            case "world" -> {
                // A fresh game folder opens on the accessibility screen, not the title.
                if (!(mc.screen instanceof TitleScreen
                        || mc.screen instanceof net.minecraft.client.gui.screens.AccessibilityOnboardingScreen)
                        || mc.getOverlay() != null) {
                    QUEUE.addFirst(w);
                    wait = 10;
                    return;
                }
                if (mc.getLevelSource().levelExists(w[1])) {
                    mc.createWorldOpenFlows().openWorld(w[1], () -> mc.setScreen(new TitleScreen()));
                } else {
                    final LevelSettings settings = new LevelSettings(w[1], GameType.CREATIVE, false, Difficulty.PEACEFUL,
                            true, new GameRules(), WorldDataConfiguration.DEFAULT);
                    mc.createWorldOpenFlows().createFreshLevel(w[1], settings, new WorldOptions(20261215L, false, false),
                            WorldPresets::createNormalWorldDimensions, new TitleScreen());
                }
            }
            case "colony" -> {
                final List<TradeMapNetwork.Sale> sells = new ArrayList<>();
                for (int i = 5; i < w.length; i++) {
                    if (w[i].startsWith("many:")) {
                        final int n = Integer.parseInt(w[i].substring(5));
                        int k = 0;
                        for (Item item : BuiltInRegistries.ITEM) {
                            if (item != Items.AIR && k < n) {
                                sells.add(new TradeMapNetwork.Sale(item, 1 + (k * 37) % 5000));
                                k++;
                            }
                        }
                    } else {
                        sells.add(new TradeMapNetwork.Sale(BuiltInRegistries.ITEM.get(ResourceLocation.parse(w[i])),
                                64 * (i - 4)));
                    }
                }
                FAKE.add(new TradeMapNetwork.Node(mc.level.dimension().location().toString(),
                        mc.player.getBlockX() + Integer.parseInt(w[2]), mc.player.getBlockZ() + Integer.parseInt(w[3]),
                        w[1].replace('_', ' '), true, true, Integer.parseInt(w[4]), false, List.copyOf(sells)));
                reinject();
            }
            case "uncolony" -> {
                FAKE.clear();
                ClientTradeMap.accept(ClientTradeMap.lines(), ClientTradeMap.seas(), List.of(), ClientTradeMap.markers());
            }
            case "map" -> MapProbe.open(mc, w.length < 2 ? -1 : Double.parseDouble(w[1]));
            case "move" -> {
                holdX = Double.parseDouble(w[1]) * mc.getWindow().getScreenWidth();
                holdY = Double.parseDouble(w[2]) * mc.getWindow().getScreenHeight();
                setCursor(mc, holdX, holdY);
            }
            case "click", "rclick" -> {
                // Moved first and given two frames, so Xaero's frame knows the block under it.
                final String button = w[0].equals("rclick") ? "1" : "0";
                QUEUE.addFirst(new String[] {"wait", "2"});
                QUEUE.addFirst(new String[] {"press", "0", button});
                QUEUE.addFirst(new String[] {"wait", "1"});
                QUEUE.addFirst(new String[] {"press", "1", button});
                QUEUE.addFirst(new String[] {"wait", "3"});
                QUEUE.addFirst(new String[] {"move", w[1], w[2]});
            }
            case "guiclick" -> {
                // At a GUI point; a negative one counts back from the right or bottom edge.
                final double gx = Double.parseDouble(w[1]);
                final double gy = Double.parseDouble(w[2]);
                final double sw = mc.getWindow().getGuiScaledWidth();
                final double sh = mc.getWindow().getGuiScaledHeight();
                QUEUE.addFirst(new String[] {"click", Double.toString(((gx < 0 ? sw + gx : gx) + 0.5) / sw),
                        Double.toString(((gy < 0 ? sh + gy : gy) + 0.5) / sh)});
            }
            case "press" -> {
                final Method press = mc.mouseHandler.getClass().getDeclaredMethod("onPress", long.class, int.class,
                        int.class, int.class);
                press.setAccessible(true);
                press.invoke(mc.mouseHandler, mc.getWindow().getWindow(),
                        w.length > 2 ? Integer.parseInt(w[2]) : GLFW.GLFW_MOUSE_BUTTON_LEFT,
                        Integer.parseInt(w[1]) == 1 ? GLFW.GLFW_PRESS : GLFW.GLFW_RELEASE, 0);
            }
            case "gui" -> {
                mc.options.guiScale().set(Integer.parseInt(w[1]));
                mc.resizeDisplay();
                wait = 5;
            }
            case "size" -> {
                mc.getWindow().setWindowed(Integer.parseInt(w[1]), Integer.parseInt(w[2]));
                wait = 10;
            }
            case "shot" -> Screenshot.grab(mc.gameDirectory, w[1] + ".png", mc.getMainRenderTarget(), m -> {
            });
            case "state" -> out(mc, "state screen=" + (mc.screen == null ? "-" : mc.screen.getClass().getSimpleName())
                    + " gui=" + mc.getWindow().getGuiScale() + " window=" + mc.getWindow().getScreenWidth() + "x"
                    + mc.getWindow().getScreenHeight() + " scaled=" + mc.getWindow().getGuiScaledWidth() + "x"
                    + mc.getWindow().getGuiScaledHeight() + " panel=" + MapPanels.open() + " colonies="
                    + ClientTradeMap.nodes().size());
            case "wait" -> wait = Integer.parseInt(w[1]);
            case "close" -> mc.setScreen(null);
            default -> out(mc, "unknown " + String.join(" ", w));
        }
    }

    // The server's refreshes replace the colony list; the fakes go back on after each one.
    private static void reinject() {
        if (FAKE.isEmpty() || ClientTradeMap.nodes().containsAll(FAKE)) {
            return;
        }
        final List<TradeMapNetwork.Node> nodes = new ArrayList<>(ClientTradeMap.nodes());
        nodes.removeAll(FAKE);
        nodes.addAll(FAKE);
        ClientTradeMap.accept(ClientTradeMap.lines(), ClientTradeMap.seas(), nodes, ClientTradeMap.markers());
    }

    private static void setCursor(Minecraft mc, double x, double y) throws ReflectiveOperationException {
        final Field fx = mc.mouseHandler.getClass().getDeclaredField("xpos");
        final Field fy = mc.mouseHandler.getClass().getDeclaredField("ypos");
        fx.setAccessible(true);
        fy.setAccessible(true);
        fx.setDouble(mc.mouseHandler, x);
        fy.setDouble(mc.mouseHandler, y);
    }

    private static void out(Minecraft mc, String line) {
        try {
            Files.writeString(mc.gameDirectory.toPath().resolve("thee-probe-out.txt"), line + "\n",
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (java.io.IOException ex) {
            theE.LOGGER.warn("[thee] probe could not write", ex);
        }
    }

    // On its own so the probe still loads without Xaero's map.
    private static final class MapProbe {
        static void open(Minecraft mc, double zoom) throws ReflectiveOperationException {
            final xaero.map.WorldMapSession session = xaero.map.WorldMapSession.getCurrentSession();
            mc.setScreen(new xaero.map.gui.GuiMap(null, null, session.getMapProcessor(), mc.getCameraEntity()));
            if (zoom > 0) {
                final Field f = xaero.map.gui.GuiMap.class.getDeclaredField("destScale");
                f.setAccessible(true);
                f.setDouble(null, zoom);
            }
        }
    }
}
