package com.gonk.atlas.client;

import java.lang.reflect.Field;

import org.lwjgl.glfw.GLFW;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.ClientAtlas;
import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.net.RegionInfo;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import xaero.map.WorldMap;
import xaero.map.element.render.ElementReader;
import xaero.map.element.render.ElementRenderInfo;
import xaero.map.element.render.ElementRenderLocation;
import xaero.map.element.render.ElementRenderProvider;
import xaero.map.element.render.ElementRenderer;
import xaero.map.graphics.renderer.multitexture.MultiTextureRenderTypeRendererProvider;
import xaero.map.gui.GuiMap;

// Continent and region names on Xaero's World Map, the hover name and the pinned region tab.
//
//   zoomed out   continent names, large, at each continent's centre
//   zoomed in    region names at each region's centre; the continent names go away
//   hover        over land, just the region's name by the mouse
//   click        a left click (not a drag - that still pans) on land pins that region's tab
//                (RegionTab) where you clicked: labelled rows of stone and ores, plants, trees
//                and mobs, every icon named on hover. One tab at a time; clicking another region
//                moves it there, clicking the sea, its close box or Esc closes it.
//   click, far   zoomed out to continents, the click pins the continent's card instead, and at
//                sea the ocean's (OceanTab, 1.38.0): the names on the map at that zoom
//                (ContinentTab, #18): its regions in a line each, and its stats.
//   rename       on either card, the player who discovered the place clicks its name to edit it
//                (NameEdit); while the field is open every key goes to it, not to the map.
//
// Up to 1.2.0 the whole card followed the mouse everywhere, unlabelled, with mobs as spawn
// eggs; players could not tell what the icons were or stop to read them (issue #4).
//
// HOW IT HOOKS IN. Same public route thee's nation territory layer uses: an ElementRenderer
// added to WorldMap.mapElementRenderHandler. This one renders no elements; it is there for
// preRender's ElementRenderInfo, which carries the zoom (`scale`, framebuffer pixels per block)
// and the world position under the mouse (`mouseX`/`mouseZ`). Everything is then drawn in GUI
// space from ScreenEvent.Render.Post, where text and item icons behave normally. Clicks come
// from ScreenEvent's mouse events, which fire before Xaero sees them.
//
// Mapping world to screen: one block is scale / guiScale GUI pixels. The map's centre in world
// coordinates is recovered from the mouse - the mouse's GUI position and its world position are
// the same point - so this does not depend on how Xaero names its camera field.
final class XaeroAtlasLayer {
    // Below this zoom (GUI pixels per block) the map shows continents; above it, regions.
    private static final double CONTINENT_ZOOM = 0.06;
    // A press and release further apart than this (GUI pixels) is a pan, not a click.
    private static final double CLICK_SLOP = 4;

    private static boolean registered;
    private static volatile Frame frame;

    // From the last render: how GUI space maps to the world, and where the tab went.
    private static View view;
    private static RegionTab.Bounds tab;

    private static Pin pinned;
    private static boolean pressOnMap;
    private static boolean pressOnTab;
    private static double pressX;
    private static double pressY;

    private record Frame(double scale, double mouseX, double mouseZ, boolean overworld) {
    }

    private record View(double k, double ox, double oz) {
    }

    // A pinned region (or, with `continent`, a continent) and the GUI point it was pinned at.
    private record Pin(int i, int j, int region, boolean continent, int x, int y) {
    }

    private XaeroAtlasLayer() {
    }

    static void init() {
        NeoForge.EVENT_BUS.addListener(XaeroAtlasLayer::onScreenInit);
        NeoForge.EVENT_BUS.addListener(XaeroAtlasLayer::onScreenRender);
        NeoForge.EVENT_BUS.addListener(XaeroAtlasLayer::onMousePressed);
        NeoForge.EVENT_BUS.addListener(XaeroAtlasLayer::onMouseReleased);
        NeoForge.EVENT_BUS.addListener(XaeroAtlasLayer::onKeyPressed);
        NeoForge.EVENT_BUS.addListener(XaeroAtlasLayer::onCharTyped);
        NeoForge.EVENT_BUS.addListener(XaeroAtlasLayer::onScreenClosing);
    }

    private static void onScreenInit(ScreenEvent.Init.Pre event) {
        if (event.getScreen() instanceof GuiMap && !registered && WorldMap.mapElementRenderHandler != null) {
            WorldMap.mapElementRenderHandler.add(new Probe());
            registered = true;
            Atlas.LOGGER.info("[atlas] region layer registered with Xaero's World Map");
        }
    }

    private static void onScreenClosing(ScreenEvent.Closing event) {
        if (event.getScreen() instanceof GuiMap) {
            unpin();
            ARROWS.clear();
        }
    }

    private static void onScreenRender(ScreenEvent.Render.Post event) {
        if (!(event.getScreen() instanceof GuiMap)) {
            return;
        }
        final Frame f = frame;
        final AtlasGeometry g = ClientAtlas.geometry();
        if (f == null || g == null || !f.overworld || f.scale <= 0) {
            view = null;
            tab = null;
            return;
        }
        final Minecraft mc = Minecraft.getInstance();
        final GuiGraphics gg = event.getGuiGraphics();
        final double k = f.scale / mc.getWindow().getGuiScale();
        final int w = event.getScreen().width;
        final int h = event.getScreen().height;
        final int mx = event.getMouseX();
        final int my = event.getMouseY();
        // World coordinate at GUI (0, 0).
        final double ox = f.mouseX - mx / k;
        final double oz = f.mouseZ - my / k;
        view = new View(k, ox, oz);

        gg.pose().pushPose();
        gg.pose().translate(0, 0, 300);
        drawCurrents(gg, mc.font, k, ox, oz, w, h);
        drawLabels(gg, mc.font, g, k, ox, oz, w, h);
        final boolean overTab = pinned != null && tab != null && tab.tab().contains(mx, my);
        // Nothing by the mouse on top of thee's colony trade panel (TheeMapPanels).
        if (!overTab && !TheeMapPanels.covers(mx, my)) {
            drawHoverName(gg, mc.font, g, f.mouseX, f.mouseZ, mx, my, w, h);
        }
        gg.pose().popPose();
        tab = null;
        // While thee's trade panel is up the card steps aside, still pinned, and comes back when
        // the panel closes: the two used to sit on top of each other.
        if (TheeMapPanels.open() && NameEdit.active()) {
            // A rename left open under the panel would still take every key, unseen: Esc, the
            // order amount's digits, Enter and M all went to it.
            NameEdit.cancel();
        }
        // No hover tooltips on a card while Xaero's right-click menu is open: they drew over it.
        final boolean menu = XAERO_RIGHT_CLICK_MENU.get(event.getScreen()) != null;
        final int hx = menu ? -10000 : mx;
        final int hy = menu ? -10000 : my;
        if (pinned != null && !TheeMapPanels.open()) {
            // A little in front of the labels: text sits a hair above its own z, so at the same z
            // the region names showed through the tab. Still below Xaero's right-click menu, which
            // has to stay on top.
            if (oceanPinned()) {
                final RegionInfo info = ClientAtlas.info(pinned.i, pinned.j, RegionInfo.SEA);
                if (info != null) {
                    gg.flush();
                    gg.pose().pushPose();
                    gg.pose().translate(0, 0, RegionTab.Z);
                    tab = OceanTab.render(gg, mc.font, info, pinned.x, pinned.y, w, h, hx, hy);
                    gg.pose().popPose();
                }
            } else if (riverPinned()) {
                gg.flush();
                gg.pose().pushPose();
                gg.pose().translate(0, 0, RegionTab.Z);
                tab = RiverTab.render(gg, mc.font, pinned.i, pinned.j, pinned.region - RegionInfo.RIVER, pinned.x,
                        pinned.y, w, h, hx, hy);
                gg.pose().popPose();
            } else if (pinned.continent) {
                gg.flush();
                gg.pose().pushPose();
                gg.pose().translate(0, 0, RegionTab.Z);
                tab = ContinentTab.render(gg, mc.font, g.plate(pinned.i, pinned.j), pinned.x, pinned.y, w, h, hx, hy);
                gg.pose().popPose();
            } else {
                final RegionInfo info = ClientAtlas.info(pinned.i, pinned.j, pinned.region);
                if (info != null) {
                    gg.flush();
                    gg.pose().pushPose();
                    gg.pose().translate(0, 0, RegionTab.Z);
                    tab = RegionTab.render(gg, mc.font, info, pinned.x, pinned.y, w, h, hx, hy);
                    gg.pose().popPose();
                }
            }
        }
        ClientAtlas.flush();
    }

    // ---- clicks --------------------------------------------------------------------------

    private static void onMousePressed(ScreenEvent.MouseButtonPressed.Pre event) {
        if (!(event.getScreen() instanceof GuiMap) || event.getButton() != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            return;
        }
        final double mx = event.getMouseX();
        final double my = event.getMouseY();
        pressOnTab = false;
        pressOnMap = false;
        if (TheeMapPanels.busy() || TheeMapPanels.covers(mx, my)) {
            // thee's: a press on its trade panel, or the pen while a nation border is drawn.
            return;
        }
        if (pinned != null && tab != null && tab.tab().contains(mx, my)) {
            // The tab swallows its own clicks, so pressing on it never starts a pan.
            pressOnTab = true;
            if (tab.close().contains(mx, my)) {
                unpin();
            } else if (tab.deaths() != null && tab.deaths().contains(mx, my)) {
                ContinentTab.toggleDeaths();
            } else if (tab.title() != null && tab.title().contains(mx, my) && !NameEdit.active() && oceanPinned()) {
                final RegionInfo info = ClientAtlas.info(pinned.i, pinned.j, RegionInfo.SEA);
                if (info != null) {
                    NameEdit.start(OceanTab.target(info), info.continent());
                }
            } else if (tab.title() != null && tab.title().contains(mx, my) && !NameEdit.active() && riverPinned()) {
                final int index = pinned.region - RegionInfo.RIVER;
                final java.util.List<com.gonk.atlas.net.AtlasNetwork.RiverName> names =
                        ClientAtlas.rivers(pinned.i, pinned.j);
                if (index < names.size()) {
                    NameEdit.start(RiverTab.target(pinned.i, pinned.j, index), names.get(index).name());
                }
            } else if (tab.title() != null && tab.title().contains(mx, my) && !NameEdit.active()) {
                final RegionInfo info = ClientAtlas.info(pinned.i, pinned.j, pinned.continent ? 0 : pinned.region);
                if (info != null) {
                    NameEdit.start(new NameEdit.Target(pinned.continent, pinned.i, pinned.j,
                            pinned.continent ? 0 : pinned.region), pinned.continent ? info.continent() : info.name());
                }
            }
            event.setCanceled(true);
            return;
        }
        pressOnMap = !overXaeroUi(event.getScreen(), mx, my);
        pressX = mx;
        pressY = my;
    }

    private static void onMouseReleased(ScreenEvent.MouseButtonReleased.Pre event) {
        if (!(event.getScreen() instanceof GuiMap) || event.getButton() != GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            return;
        }
        if (pressOnTab) {
            pressOnTab = false;
            event.setCanceled(true);
            return;
        }
        final double mx = event.getMouseX();
        final double my = event.getMouseY();
        // A click inside a colony opens thee's trade panel there and pins nothing (TheeMapPanels).
        if (pressOnMap && Math.abs(mx - pressX) <= CLICK_SLOP && Math.abs(my - pressY) <= CLICK_SLOP
                && !TheeMapPanels.claimsClick()) {
            pinAt(mx, my);
        }
        // Never cancelled: Xaero ends its pan on this release.
        pressOnMap = false;
    }

    private static void onKeyPressed(ScreenEvent.KeyPressed.Pre event) {
        if (event.getScreen() instanceof GuiMap && NameEdit.active()) {
            // The field has the keyboard: nothing reaches Xaero (M would close the map, and its
            // other keys would pan or open menus under the typing).
            final int key = event.getKeyCode();
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
                NameEdit.submit();
            } else if (key == GLFW.GLFW_KEY_ESCAPE) {
                NameEdit.cancel();
            } else if (key == GLFW.GLFW_KEY_BACKSPACE) {
                NameEdit.backspace();
            } else if (Screen.isPaste(key)) {
                NameEdit.paste();
            }
            event.setCanceled(true);
            return;
        }
        if (event.getScreen() instanceof GuiMap && pinned != null && event.getKeyCode() == GLFW.GLFW_KEY_ESCAPE
                && XAERO_RIGHT_CLICK_MENU.get(event.getScreen()) == null && !TheeMapPanels.open()) {
            // The first Esc closes the tab, the next one closes the map as usual. An open
            // right-click menu is Xaero's and goes first.
            unpin();
            event.setCanceled(true);
        }
    }

    private static void onCharTyped(ScreenEvent.CharacterTyped.Pre event) {
        if (event.getScreen() instanceof GuiMap && NameEdit.active()) {
            NameEdit.type(event.getCodePoint());
            event.setCanceled(true);
        }
    }

    static void pinAt(double mx, double my) {
        final View v = view;
        final AtlasGeometry g = ClientAtlas.geometry();
        if (v == null || g == null) {
            return;
        }
        // A river's name first (1.38.0, #100): it is drawn over the land, and up to 1.37.0 a click
        // on it opened the region underneath, so a river could never be picked at all.
        for (RiverBox river : RIVER_BOXES) {
            if (river.box().contains(mx, my)) {
                NameEdit.cancel();
                pinned = new Pin(river.i(), river.j(), RegionInfo.RIVER + river.index(), false, (int) mx, (int) my);
                tab = null;
                return;
            }
        }
        final double wx = v.ox + mx / v.k;
        final double wz = v.oz + my / v.k;
        final AtlasGeometry.Sample s = g.sample(wx, wz);
        if (!s.land()) {
            // A sea's card (#58); the shelf between beach and sea closes the tab. Zoomed out to
            // continents it is the OCEAN's card (1.38.0, #87), as on land it is the continent's:
            // that is the name written on the map at that zoom, and up to 1.37.0 a click on it
            // opened whichever sea region lay under the mouse. A sea on its own is no ocean's and
            // keeps its own card at every zoom; so does one whose info has not arrived yet.
            final AtlasGeometry.Sea sea = g.sea(wx, wz, s);
            NameEdit.cancel();
            final RegionInfo at = sea == null ? null : ClientAtlas.info(sea.i(), sea.j(), RegionInfo.SEA);
            final boolean ocean = v.k < CONTINENT_ZOOM && at != null && !at.continent().isEmpty();
            pinned = sea == null ? null : new Pin(sea.i(), sea.j(), RegionInfo.SEA, ocean, (int) mx, (int) my);
            tab = null;
            return;
        }
        NameEdit.cancel();
        final boolean continent = v.k < CONTINENT_ZOOM;
        pinned = new Pin(s.plate().i(), s.plate().j(), s.region(), continent, (int) mx, (int) my);
        if (continent) {
            ClientAtlas.requestStats(s.plate().i(), s.plate().j());
        }
    }

    // An ocean's card is pinned: a sea cell, with the flag that on land means the continent.
    private static boolean oceanPinned() {
        return pinned != null && pinned.continent && pinned.region == RegionInfo.SEA;
    }

    // A river's card is pinned: its continent, and RIVER + its place in the continent's list.
    private static boolean riverPinned() {
        return pinned != null && !pinned.continent && pinned.region >= RegionInfo.RIVER;
    }

    private static void unpin() {
        NameEdit.cancel();
        pinned = null;
        tab = null;
    }

    // True when the press belongs to Xaero rather than to the map under it: a button or dropdown,
    // the right-click menu (a left click while it is open picks an option or closes it), or the
    // waypoint and player side menus. The private fields are looked up by name and ignored if gone.
    private static boolean overXaeroUi(Screen screen, double mx, double my) {
        if (screen.getChildAt(mx, my).isPresent()) {
            return true;
        }
        return XAERO_RIGHT_CLICK_MENU.get(screen) != null
                || Boolean.TRUE.equals(XAERO_OVER_WAYPOINTS.get(screen))
                || Boolean.TRUE.equals(XAERO_OVER_PLAYERS.get(screen));
    }

    private static final Peek XAERO_RIGHT_CLICK_MENU = new Peek("rightClickMenu");
    private static final Peek XAERO_OVER_WAYPOINTS = new Peek("overWaypointsMenu");
    private static final Peek XAERO_OVER_PLAYERS = new Peek("overPlayersMenu");

    private static final class Peek {
        private final Field field;

        Peek(String name) {
            Field f = null;
            try {
                f = GuiMap.class.getDeclaredField(name);
                f.setAccessible(true);
            } catch (ReflectiveOperationException | RuntimeException e) {
                Atlas.LOGGER.warn("[atlas] Xaero's GuiMap has no field {}; map clicks may pin through it", name);
            }
            field = f;
        }

        Object get(Object target) {
            try {
                return field == null ? null : field.get(target);
            } catch (ReflectiveOperationException e) {
                return null;
            }
        }
    }

    // ---- drawing -------------------------------------------------------------------------

    // OCEAN CURRENTS (#101): an arrowhead every 10 pixels or so along each current, pointing the
    // way it runs, fainter toward its edges. The arrows sit on a grid fixed to the world (a power
    // of two in blocks), so they stay put while the map is dragged. Zoomed out a grid square is
    // wider than a current, so each square is searched every 64 blocks or so and marked at the
    // strongest; searched any coarser, a current slips between the points and its line of arrows
    // breaks up. That search is remembered per square until the zoom changes or the map closes.
    // Past about 400 tiles of the stream in view nothing is drawn: too much to ask the server for.
    private static final java.util.HashMap<Long, double[]> ARROWS = new java.util.HashMap<>();
    private static final double[] NO_ARROW = new double[0];
    private static int arrowStep;

    // The arrow for one grid square: {x, z, heading, strength}, NO_ARROW for still water, null
    // while the server has not yet said what flows there.
    private static double[] arrow(long i, long j, int step, int sub) {
        double best = 0.25;
        double[] found = NO_ARROW;
        for (int a = 0; a < sub; a++) {
            for (int b = 0; b < sub; b++) {
                final double x = (i + (a + 0.5) / sub) * step;
                final double z = (j + (b + 0.5) / sub) * step;
                final double[] f = ClientAtlas.flow(x, z, true);
                if (f == null) {
                    return null;
                }
                final double s = Math.hypot(f[0], f[1]);
                if (s > best) {
                    best = s;
                    found = new double[] {x, z, Math.atan2(f[1], f[0]), s};
                }
            }
        }
        return found;
    }

    private static void drawCurrents(GuiGraphics gg, Font font, double k, double ox, double oz, int w, int h) {
        final double tile = com.gonk.atlas.geo.Currents.CELL * (double) com.gonk.atlas.geo.Currents.TILE;
        if ((w / k / tile + 1) * (h / k / tile + 1) > 400) {
            return;
        }
        int step = 16;
        while (step * k < 10) {
            step <<= 1;
        }
        final int sub = Math.min(8, Math.max(1, step / 64));
        if (step != arrowStep || ARROWS.size() > 40000) {
            ARROWS.clear();
            arrowStep = step;
        }
        final long i0 = (long) Math.floor(ox / step);
        final long i1 = (long) Math.floor((ox + w / k) / step);
        final long j0 = (long) Math.floor(oz / step);
        final long j1 = (long) Math.floor((oz + h / k) / step);
        for (long i = i0; i <= i1; i++) {
            for (long j = j0; j <= j1; j++) {
                final long key = (i << 32) ^ (j & 0xFFFFFFFFL);
                double[] at = ARROWS.get(key);
                if (at == null) {
                    at = arrow(i, j, step, sub);
                    if (at == null) {
                        continue;
                    }
                    ARROWS.put(key, at);
                }
                if (at.length == 0) {
                    continue;
                }
                final int alpha = (int) (110 + 145 * Math.min(1, at[3]));
                gg.pose().pushPose();
                gg.pose().translate((float) ((at[0] - ox) * k), (float) ((at[1] - oz) * k), 0);
                gg.pose().mulPose(com.mojang.math.Axis.ZP.rotation((float) at[2]));
                gg.pose().scale(0.8f, 0.8f, 1);
                gg.drawString(font, ">", -3, -4, (alpha << 24) | 0xC8F0FF, false);
                gg.pose().popPose();
            }
        }
    }

    // Where each river's name was drawn last frame, so a click on one finds its river (#100).
    private record RiverBox(int i, int j, int index, RegionTab.Box box) {
    }

    private static final java.util.List<RiverBox> RIVER_BOXES = new java.util.ArrayList<>();

    private static void drawLabels(GuiGraphics gg, Font font, AtlasGeometry g, double k, double ox, double oz,
            int w, int h) {
        RIVER_BOXES.clear();
        final boolean continents = k < CONTINENT_ZOOM;
        final double x0 = ox;
        final double z0 = oz;
        final double x1 = ox + w / k;
        final double z1 = oz + h / k;
        drawSeaLabels(gg, font, g, k, ox, oz, w, h, continents);
        for (int i = g.cellOf(x0) - 1; i <= g.cellOf(x1) + 1; i++) {
            for (int j = g.cellOf(z0) - 1; j <= g.cellOf(z1) + 1; j++) {
                labelPlate(gg, font, g.plate(i, j), k, ox, oz, w, h, continents, 2.0f, 1.25f);
            }
        }
        // Island chains (#97): the chain's name zoomed out, each island's zoomed in, smaller than a
        // continent's.
        if (g.seaLayout >= 2) {
            final int c = g.seaCell();
            final int i0 = (int) Math.floor(x0 / c) - 1;
            final int i1 = (int) Math.floor(x1 / c) + 1;
            final int j0 = (int) Math.floor(z0 / c) - 1;
            final int j1 = (int) Math.floor(z1 / c) + 1;
            if ((long) (i1 - i0 + 1) * (j1 - j0 + 1) <= 400) {
                for (int i = i0; i <= i1; i++) {
                    for (int j = j0; j <= j1; j++) {
                        labelPlate(gg, font, g.islandPlate(i, j), k, ox, oz, w, h, continents, 1.2f, 0.85f);
                    }
                }
            }
        }
    }

    private static void labelPlate(GuiGraphics gg, Font font, AtlasGeometry.Plate p, double k, double ox, double oz,
            int w, int h, boolean continents, float big, float small) {
        if (!p.exists()) {
            return;
        }
        if (continents) {
            final double sx = (p.cx() - ox) * k;
            final double sz = (p.cz() - oz) * k;
            if (sx < -300 || sz < -50 || sx > w + 300 || sz > h + 50) {
                return;
            }
            final RegionInfo info = ClientAtlas.info(p.i(), p.j(), 0);
            if (info != null) {
                label(gg, font, info.continent().toUpperCase(), sx, sz, big, 0xFFF2D27A, w, h);
            }
            return;
        }
        // Rivers and inland seas by name (#100); the small ones only once zoomed well in.
        final java.util.List<com.gonk.atlas.net.AtlasNetwork.RiverName> rivers = ClientAtlas.rivers(p.i(), p.j());
        for (int index = 0; index < rivers.size(); index++) {
            final com.gonk.atlas.net.AtlasNetwork.RiverName n = rivers.get(index);
            if (n.kind() == 1 && k < 0.2) {
                continue;
            }
            final float size = n.kind() == 1 ? 0.75f : 0.95f;
            final double sx = (n.x() - ox) * k;
            final double sz = (n.z() - oz) * k;
            label(gg, font, n.name(), sx, sz, size, RIVER_COLOUR, w, h);
            final int tw = (int) Math.ceil(font.width(n.name()) * size);
            if (sx + tw / 2.0 >= 0 && sx - tw / 2.0 <= w && sz >= 0 && sz <= h) {
                RIVER_BOXES.add(new RiverBox(p.i(), p.j(), index, new RegionTab.Box((int) (sx - tw / 2.0) - 2,
                        (int) (sz - 4 * size) - 2, tw + 4, (int) Math.ceil(9 * size) + 4)));
            }
        }
        for (int r = 0; r < p.regionCount(); r++) {
            final double sx = (p.regionX(r) - ox) * k;
            final double sz = (p.regionZ(r) - oz) * k;
            if (sx < -200 || sz < -50 || sx > w + 200 || sz > h + 50) {
                continue;
            }
            final RegionInfo info = ClientAtlas.info(p.i(), p.j(), r);
            if (info != null) {
                label(gg, font, info.name(), sx, sz, small, 0xFFFFFFFF, w, h);
            }
        }
    }

    // Sea names (#58) at each sea's anchor point, in open water of its own.
    private static void drawSeaLabels(GuiGraphics gg, Font font, AtlasGeometry g, double k, double ox, double oz,
            int w, int h, boolean continents) {
        final int c = g.seaCell();
        final int i0 = (int) Math.floor(ox / c) - 1;
        final int i1 = (int) Math.floor((ox + w / k) / c) + 1;
        final int j0 = (int) Math.floor(oz / c) - 1;
        final int j1 = (int) Math.floor((oz + h / k) / c) + 1;
        if ((long) (i1 - i0 + 1) * (j1 - j0 + 1) > 400) {
            return;
        }
        for (int i = i0; i <= i1; i++) {
            for (int j = j0; j <= j1; j++) {
                // The seed point first: the anchor search runs only for seas near the screen.
                final double sx0 = (g.seaX(i, j) - ox) * k;
                final double sz0 = (g.seaZ(i, j) - oz) * k;
                final double reach = c * k * (g.seaLayout >= 2 ? 2.5 : 1);
                if (sx0 < -200 - reach || sz0 < -50 - reach || sx0 > w + 200 + reach || sz0 > h + 50 + reach) {
                    continue;
                }
                final double[] at = g.seaAnchor(i, j);
                final double sx = (at[0] - ox) * k;
                final double sz = (at[1] - oz) * k;
                if (sx < -200 || sz < -50 || sx > w + 200 || sz > h + 50) {
                    continue;
                }
                final AtlasGeometry.Sea sea = g.sea(at[0], at[1]);
                if (sea == null || sea.i() != i || sea.j() != j) {
                    continue;
                }
                final RegionInfo info = ClientAtlas.info(i, j, RegionInfo.SEA);
                if (info == null) {
                    continue;
                }
                // Like the land (#87): zoomed out, one name per ocean at its root cell, in capitals
                // and the sea's blue (a sea on its own is its own ocean, so its name is written the
                // same way); zoomed in, every sea region's name in white like any region's. The two
                // are never on the map together and never look alike.
                float size = 0.9f;
                String text = info.name();
                int colour = 0xFFFFFFFF;
                if (continents) {
                    colour = SEA_COLOUR;
                    text = text.toUpperCase();
                    size = 1.1f;
                    if (!sea.home()) {
                        // Found off the render thread; the label appears once it is known.
                        final com.gonk.atlas.geo.SeaBodies.Known body = g.bodies().soon(sea);
                        if (body == null || !body.root().equals(sea)) {
                            continue;
                        }
                        if (body.size() >= 3) {
                            size *= 1.25f;
                        }
                    }
                    if (!info.continent().isEmpty()) {
                        text = info.continent().toUpperCase();
                    }
                }
                label(gg, font, text, sx, sz, size, colour, w, h);
            }
        }
    }

    private static final int SEA_COLOUR = 0xFF9AD0FF;
    private static final int RIVER_COLOUR = 0xFF7FD6E8;

    private static void label(GuiGraphics gg, Font font, String text, double sx, double sz, float size, int colour,
            int w, int h) {
        final float tw = font.width(text) * size;
        if (sx + tw / 2 < 0 || sx - tw / 2 > w || sz < -20 || sz > h + 20) {
            return;
        }
        gg.pose().pushPose();
        gg.pose().translate((float) sx, (float) sz, 0);
        gg.pose().scale(size, size, 1);
        gg.drawString(font, text, -font.width(text) / 2, -4, colour, true);
        gg.pose().popPose();
    }

    // Just the region's name in a small box by the mouse; a click opens the rest.
    private static void drawHoverName(GuiGraphics gg, Font font, AtlasGeometry g, double wx, double wz, int mx,
            int my, int w, int h) {
        final AtlasGeometry.Sample s = g.sample(wx, wz);
        final RegionInfo info;
        if (s.land()) {
            info = ClientAtlas.info(s.plate().i(), s.plate().j(), s.region());
        } else {
            final AtlasGeometry.Sea sea = g.sea(wx, wz, s);
            info = sea == null ? null : ClientAtlas.info(sea.i(), sea.j(), RegionInfo.SEA);
        }
        if (info == null) {
            return;
        }
        final String title = info.name();
        final int cw = font.width(title) + 8;
        final int ch = 13;
        int x = mx + 12;
        int y = my + 8;
        if (x + cw > w) {
            x = mx - 12 - cw;
        }
        if (y + ch > h) {
            y = my - 8 - ch;
        }
        gg.fill(x, y, x + cw, y + ch, 0xD0141414);
        gg.drawString(font, title, x + 4, y + 3, 0xFFFFFFFF, true);
    }

    // ---- the probe renderer ------------------------------------------------------------

    static final class Context {
    }

    static final class Provider extends ElementRenderProvider<Object, Context> {
        @Override
        public void begin(ElementRenderLocation location, Context ctx) {
        }

        @Override
        public boolean hasNext(ElementRenderLocation location, Context ctx) {
            return false;
        }

        @Override
        public Object getNext(ElementRenderLocation location, Context ctx) {
            return null;
        }

        @Override
        public void end(ElementRenderLocation location, Context ctx) {
        }
    }

    static final class Reader extends ElementReader<Object, Context, Probe> {
        @Override public boolean isHidden(Object e, Context c) { return true; }
        @Override public double getRenderX(Object e, Context c, float pt) { return 0; }
        @Override public double getRenderZ(Object e, Context c, float pt) { return 0; }
        @Override public boolean isOnScreen(Object e, double cameraX, double cameraZ, int width, int height,
                double scale, double screenSizeBasedScale, double dimDiv, Context c, float pt) { return false; }
        @Override public boolean isInteractable(ElementRenderLocation location, Object e) { return false; }
        @Override public int getInteractionBoxLeft(Object e, Context c, float pt) { return 0; }
        @Override public int getInteractionBoxRight(Object e, Context c, float pt) { return 0; }
        @Override public int getInteractionBoxTop(Object e, Context c, float pt) { return 0; }
        @Override public int getInteractionBoxBottom(Object e, Context c, float pt) { return 0; }
        @Override public int getRenderBoxLeft(Object e, Context c, float pt) { return 0; }
        @Override public int getRenderBoxRight(Object e, Context c, float pt) { return 0; }
        @Override public int getRenderBoxTop(Object e, Context c, float pt) { return 0; }
        @Override public int getRenderBoxBottom(Object e, Context c, float pt) { return 0; }
        @Override public int getLeftSideLength(Object e, Minecraft mc) { return 0; }
        @Override public String getMenuName(Object e) { return ""; }
        @Override public String getFilterName(Object e) { return ""; }
        @Override public int getMenuTextFillLeftPadding(Object e) { return 0; }
        @Override public int getRightClickTitleBackgroundColor(Object e) { return 0; }
        @Override public boolean shouldScaleBoxWithOptionalScale() { return false; }
    }

    static final class Probe extends ElementRenderer<Object, Context, Probe> {
        Probe() {
            super(new Context(), new Provider(), new Reader());
        }

        @Override
        public boolean shouldBeDimScaled() {
            return false;
        }

        @Override
        public boolean shouldRender(ElementRenderLocation location, boolean shadowPass) {
            return location == ElementRenderLocation.WORLD_MAP && !shadowPass;
        }

        @Override
        public void preRender(ElementRenderInfo info, MultiBufferSource.BufferSource buffers,
                MultiTextureRenderTypeRendererProvider rendererProvider, boolean shadowPass) {
            frame = new Frame(info.scale, info.mouseX, info.mouseZ,
                    info.mapDimension == null || info.mapDimension == Level.OVERWORLD);
        }

        @Override
        public void postRender(ElementRenderInfo info, MultiBufferSource.BufferSource buffers,
                MultiTextureRenderTypeRendererProvider rendererProvider, boolean shadowPass) {
        }

        @Override
        public void renderElementShadow(Object e, boolean hovered, float optionalScale, double partialX,
                double partialY, ElementRenderInfo info, GuiGraphics gg, MultiBufferSource.BufferSource buffers,
                MultiTextureRenderTypeRendererProvider rendererProvider) {
        }

        @Override
        public boolean renderElement(Object e, boolean hovered, double depth, float optionalScale, double partialX,
                double partialY, ElementRenderInfo info, GuiGraphics gg, MultiBufferSource.BufferSource buffers,
                MultiTextureRenderTypeRendererProvider rendererProvider) {
            return false;
        }
    }
}
