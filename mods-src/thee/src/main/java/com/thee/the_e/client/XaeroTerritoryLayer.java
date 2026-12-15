package com.thee.the_e.client;

import java.util.ArrayList;
import java.util.List;

import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.thee.the_e.nation.TerritoryGeometry;
import com.thee.the_e.nation.TerritoryNetwork;
import com.thee.the_e.nation.TerritoryService;
import com.thee.the_e.theE;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.network.PacketDistributor;
import xaero.map.WorldMap;
import xaero.map.WorldMapSession;
import xaero.map.element.render.ElementReader;
import xaero.map.element.render.ElementRenderInfo;
import xaero.map.element.render.ElementRenderLocation;
import xaero.map.element.render.ElementRenderProvider;
import xaero.map.element.render.ElementRenderer;
import xaero.map.graphics.renderer.multitexture.MultiTextureRenderTypeRendererProvider;
import xaero.map.gui.GuiMap;

// Nation territory on Xaero's World Map: drawn there, and hand-drawn there.
//
// MAP.md once recorded this as "high risk, low value — recommend not doing it", on the grounds
// that Xaero has no public API for shapes and XaeroBridge refused to reflect into GuiMap's
// private camera. Both facts still stand. What changed is finding the route `mapcolonies`
// already uses: Xaero's world map draws a list of ElementRenderers
// (WorldMap.mapElementRenderHandler — a public static, with a public add()), and every renderer
// is handed an ElementRenderInfo with PUBLIC fields that answer the two questions this needs:
//
//   info.scale            the current zoom, screen pixels per block
//   info.mouseX/mouseZ    the WORLD position under the cursor, every frame
//
// That is enough to both draw in world coordinates and turn a mouse drag into world points,
// with no reflection and no mixin. Verified against xaeroworldmap 1.47.0 with javap,
// 2026-11-22 — see the coordinate note on renderElement for exactly what was read.
//
// TWO LAYERS, as the user asked: the colonies' own chunk borders stay `mapcolonies`' job; this
// draws the nation's blob around them — translucent fill, DASHED outline, not chunk-snapped.
//
// DRAWING. `/nation border draw <nation>` (founder only) opens the world map in draw mode:
//   left-drag            draws the outline (one stroke = one closed loop; a new drag redraws)
//   Shift + left-drag    pans the map as usual
//   Enter                saves — simplified client-side, validated server-side
//   Backspace            clears the stroke
//   Esc                  leaves draw mode without saving
final class XaeroTerritoryLayer {

    // Dash pattern and widths in SCREEN pixels, so the outline reads the same at every zoom.
    private static final float DASH_ON = 8f;
    private static final float DASH_OFF = 5f;
    private static final float WIDTH_DRAWN = 2.5f;
    private static final float WIDTH_AUTO = 1.5f;
    private static final int FILL_ALPHA_DRAWN = 0x38;
    private static final int FILL_ALPHA_AUTO = 0x20;
    private static final int STROKE_COLOUR = 0xFFFFE066;

    private static boolean registered;

    private XaeroTerritoryLayer() {
    }

    static void init() {
        NeoForge.EVENT_BUS.addListener(XaeroTerritoryLayer::onScreenInit);
        NeoForge.EVENT_BUS.addListener(XaeroTerritoryLayer::onMousePressed);
        NeoForge.EVENT_BUS.addListener(XaeroTerritoryLayer::onMouseDragged);
        NeoForge.EVENT_BUS.addListener(XaeroTerritoryLayer::onMouseReleased);
        NeoForge.EVENT_BUS.addListener(XaeroTerritoryLayer::onKeyPressed);
        NeoForge.EVENT_BUS.addListener(XaeroTerritoryLayer::onScreenClosing);
        NeoForge.EVENT_BUS.addListener(XaeroTerritoryLayer::onScreenRender);
        XaeroTradePanel.init();
    }

    // Registered lazily, the first time the world map opens: WorldMap builds its handler in
    // its own client setup, and our setup is not ordered against it.
    private static void ensureRegistered() {
        if (registered || WorldMap.mapElementRenderHandler == null) {
            return;
        }
        // Trade routes first, so nation borders and their labels draw over the lines (thee 1.51.0, #33).
        WorldMap.mapElementRenderHandler.add(XaeroRouteLayer.renderer());
        WorldMap.mapElementRenderHandler.add(new Renderer());
        registered = true;
        theE.LOGGER.info("[{}] nation territory layer registered with Xaero's World Map", theE.MODID);
    }

    static void open() {
        final WorldMapSession session = WorldMapSession.getCurrentSession();
        final Minecraft client = Minecraft.getInstance();
        if (session == null || !session.isUsable() || client.player == null) {
            return;
        }
        client.setScreen(new GuiMap(client.screen, client.screen, session.getMapProcessor(),
                client.player));
    }

    // ---- input ----------------------------------------------------------------------

    private static boolean drawingOn(Screen screen) {
        return ClientTerritory.isEditing() && screen instanceof GuiMap;
    }

    private static void onScreenInit(ScreenEvent.Init.Pre event) {
        if (event.getScreen() instanceof GuiMap) {
            ensureRegistered();
        }
    }

    private static void onMousePressed(ScreenEvent.MouseButtonPressed.Pre event) {
        if (!drawingOn(event.getScreen()) || event.getButton() != GLFW.GLFW_MOUSE_BUTTON_LEFT
                || Screen.hasShiftDown()) {
            return;
        }
        ClientTerritory.beginStroke();
        // Cancelled so Xaero does not also start a pan under the pen.
        event.setCanceled(true);
    }

    private static void onMouseDragged(ScreenEvent.MouseDragged.Pre event) {
        if (drawingOn(event.getScreen()) && ClientTerritory.mouseDown()) {
            event.setCanceled(true);
        }
    }

    private static void onMouseReleased(ScreenEvent.MouseButtonReleased.Pre event) {
        if (drawingOn(event.getScreen()) && ClientTerritory.mouseDown()
                && event.getButton() == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            ClientTerritory.setMouseDown(false);
            event.setCanceled(true);
        }
    }

    private static void onKeyPressed(ScreenEvent.KeyPressed.Pre event) {
        if (!drawingOn(event.getScreen())) {
            return;
        }
        switch (event.getKeyCode()) {
            case GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> {
                submit();
                event.setCanceled(true);
            }
            case GLFW.GLFW_KEY_BACKSPACE -> {
                ClientTerritory.clearStroke();
                event.setCanceled(true);
            }
            case GLFW.GLFW_KEY_ESCAPE -> {
                // Not cancelled: Escape still closes the map, and closing ends draw mode.
                say("Stopped drawing " + ClientTerritory.editingName() + "'s territory - nothing saved");
                ClientTerritory.stopEditing();
            }
            default -> {
            }
        }
    }

    private static void onScreenClosing(ScreenEvent.Closing event) {
        if (drawingOn(event.getScreen())) {
            ClientTerritory.stopEditing();
        }
    }

    private static void onScreenRender(ScreenEvent.Render.Post event) {
        if (!drawingOn(event.getScreen())) {
            return;
        }
        final GuiGraphics gg = event.getGuiGraphics();
        final Minecraft mc = Minecraft.getInstance();
        final int width = event.getScreen().width;
        // Wrapped to the screen: on one line the hint is about 580 wide and lost both ends
        // whenever the GUI was narrower (1280x720 at GUI scale 3 is 427).
        final java.util.List<net.minecraft.util.FormattedCharSequence> hint = mc.font.split(Component.literal(
                "Drag to draw a closed loop  -  Shift+drag to pan  -  Enter to save  -  Backspace to clear  -  Esc to cancel"),
                width - 12);
        gg.pose().pushPose();
        gg.pose().translate(0f, 0f, 300f);
        gg.fill(0, 0, width, 14 + 10 * hint.size(), 0xB0000000);
        gg.drawCenteredString(mc.font, "Drawing " + ClientTerritory.editingName() + "'s territory",
                width / 2, 3, 0xFFFFE066);
        for (int i = 0; i < hint.size(); i++) {
            gg.drawCenteredString(mc.font, hint.get(i), width / 2, 13 + 10 * i, 0xFFDDDDDD);
        }
        gg.pose().popPose();
    }

    private static void submit() {
        final double[] raw = ClientTerritory.stroke();
        if (TerritoryGeometry.count(raw) < 3) {
            say("Draw a loop around your colonies first");
            return;
        }
        final double[] simple = TerritoryGeometry.simplifyTo(raw, 1.5, TerritoryService.MAX_POINTS);
        if (TerritoryGeometry.count(simple) < 3) {
            say("That stroke is too small to be a territory");
            return;
        }
        PacketDistributor.sendToServer(new TerritoryNetwork.SetTerritory(
                ClientTerritory.editing(), ClientTerritory.viewDimension(),
                TerritoryGeometry.toInt(simple)));
        say("Sending " + ClientTerritory.editingName() + "'s territory ("
                + TerritoryGeometry.count(simple) + " points)...");
        ClientTerritory.stopEditing();
    }

    private static void say(String message) {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.literal(message), false);
        }
    }

    // ---- rendering ------------------------------------------------------------------

    static final class Context {
        String dimension = "";
        double scale = 1;
        final List<ClientTerritory.View> items = new ArrayList<>();
        int index;
    }

    static final class Provider extends ElementRenderProvider<ClientTerritory.View, Context> {
        @Override
        public void begin(ElementRenderLocation location, Context ctx) {
            ctx.items.clear();
            ctx.index = 0;
            for (ClientTerritory.View view : ClientTerritory.views()) {
                // While a nation is being redrawn, hide its current shape so the founder sees
                // only the new stroke.
                if (view.dimension().equals(ctx.dimension)
                        && !view.id().equals(ClientTerritory.editing())) {
                    ctx.items.add(view);
                }
            }
            if (ClientTerritory.isEditing()) {
                final double[] stroke = ClientTerritory.stroke();
                if (TerritoryGeometry.count(stroke) >= 2) {
                    ctx.items.add(new ClientTerritory.View(null, ClientTerritory.editingName(),
                            STROKE_COLOUR, ctx.dimension, true, stroke, new int[0],
                            stroke[0], stroke[1]));
                }
            }
        }

        @Override
        public boolean hasNext(ElementRenderLocation location, Context ctx) {
            return ctx.index < ctx.items.size();
        }

        @Override
        public ClientTerritory.View getNext(ElementRenderLocation location, Context ctx) {
            return ctx.items.get(ctx.index++);
        }

        @Override
        public void end(ElementRenderLocation location, Context ctx) {
            ctx.items.clear();
        }
    }

    // The element is anchored at its first vertex; renderElement draws the whole shape
    // relative to that. Nothing about a territory is clickable, so every interaction box is
    // empty and interactability is switched off.
    static final class Reader extends ElementReader<ClientTerritory.View, Context, Renderer> {
        @Override
        public boolean isHidden(ClientTerritory.View e, Context c) {
            return false;
        }

        @Override
        public double getRenderX(ClientTerritory.View e, Context c, float pt) {
            return e.points()[0];
        }

        @Override
        public double getRenderZ(ClientTerritory.View e, Context c, float pt) {
            return e.points()[1];
        }

        @Override
        public boolean isOnScreen(ClientTerritory.View e, double cameraX, double cameraZ, int width,
                int height, double scale, double screenSizeBasedScale, double dimDiv, Context c,
                float pt) {
            // A territory larger than the screen is "on screen" even when its anchor vertex
            // is not; culling by anchor would make a nation vanish as you pan across it.
            return true;
        }

        @Override
        public boolean isInteractable(ElementRenderLocation location, ClientTerritory.View e) {
            return false;
        }

        @Override public int getInteractionBoxLeft(ClientTerritory.View e, Context c, float pt) { return 0; }
        @Override public int getInteractionBoxRight(ClientTerritory.View e, Context c, float pt) { return 0; }
        @Override public int getInteractionBoxTop(ClientTerritory.View e, Context c, float pt) { return 0; }
        @Override public int getInteractionBoxBottom(ClientTerritory.View e, Context c, float pt) { return 0; }
        @Override public int getRenderBoxLeft(ClientTerritory.View e, Context c, float pt) { return 0; }
        @Override public int getRenderBoxRight(ClientTerritory.View e, Context c, float pt) { return 0; }
        @Override public int getRenderBoxTop(ClientTerritory.View e, Context c, float pt) { return 0; }
        @Override public int getRenderBoxBottom(ClientTerritory.View e, Context c, float pt) { return 0; }
        @Override public int getLeftSideLength(ClientTerritory.View e, Minecraft mc) { return 0; }
        @Override public String getMenuName(ClientTerritory.View e) { return e.name(); }
        @Override public String getFilterName(ClientTerritory.View e) { return e.name(); }
        @Override public int getMenuTextFillLeftPadding(ClientTerritory.View e) { return 0; }
        @Override public int getRightClickTitleBackgroundColor(ClientTerritory.View e) { return 0; }
        @Override public boolean shouldScaleBoxWithOptionalScale() { return false; }
    }

    static final class Renderer extends ElementRenderer<ClientTerritory.View, Context, Renderer> {
        Renderer() {
            super(new Context(), new Provider(), new Reader());
        }

        // Territories are drawn in their own dimension's coordinates and only on a map of that
        // dimension (Provider filters on it), so no nether/overworld rescale applies.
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
            context.dimension = info.mapDimension == null ? "" : info.mapDimension.location().toString();
            context.scale = info.scale;
            ClientTerritory.setViewDimension(context.dimension);
            // The pen. Xaero has already worked out which world block is under the cursor
            // this frame; while the button is held, that is the next point of the stroke.
            if (ClientTerritory.isEditing() && ClientTerritory.mouseDown() && info.scale > 0) {
                ClientTerritory.sample(info.mouseX, info.mouseZ, 1.0 / info.scale);
            }
        }

        @Override
        public void postRender(ElementRenderInfo info, MultiBufferSource.BufferSource buffers,
                MultiTextureRenderTypeRendererProvider rendererProvider, boolean shadowPass) {
        }

        @Override
        public void renderElementShadow(ClientTerritory.View e, boolean hovered, float optionalScale,
                double partialX, double partialY, ElementRenderInfo info, GuiGraphics gg,
                MultiBufferSource.BufferSource buffers,
                MultiTextureRenderTypeRendererProvider rendererProvider) {
        }

        // THE COORDINATE NOTE. Read from MapElementRenderHandler's bytecode (1.47.0): before
        // each element Xaero scales the pose by 1/info.scale and translates it to
        // round((anchor - camera) * info.scale), passing the rounding remainder in as
        // partialX/partialY. So inside this call one unit is one SCREEN pixel, the anchor
        // sits at (partialX, partialY), and any world point lands at
        //
        //     partial + (world - anchor) * info.scale
        //
        // which is what `sx`/`sz` below compute.
        @Override
        public boolean renderElement(ClientTerritory.View e, boolean hovered, double depth,
                float optionalScale, double partialX, double partialY, ElementRenderInfo info,
                GuiGraphics gg, MultiBufferSource.BufferSource buffers,
                MultiTextureRenderTypeRendererProvider rendererProvider) {
            final double[] pts = e.points();
            final int n = TerritoryGeometry.count(pts);
            if (n < 2) {
                return false;
            }
            final double scale = info.scale;
            final double ax = pts[0];
            final double az = pts[1];
            final float[] sx = new float[n];
            final float[] sz = new float[n];
            for (int i = 0; i < n; i++) {
                sx[i] = (float) (partialX + (pts[2 * i] - ax) * scale);
                sz[i] = (float) (partialY + (pts[2 * i + 1] - az) * scale);
            }
            final Matrix4f matrix = gg.pose().last().pose();
            final VertexConsumer vc = buffers.getBuffer(RenderType.gui());
            final boolean isStroke = e.id() == null;
            final int rgb = e.colour() & 0xFFFFFF;

            // FILL. Triangles as degenerate quads (RenderType.gui is a quad buffer), emitted
            // in both windings because Xaero's pose may mirror an axis and the gui type culls.
            if (!isStroke) {
                final int fill = ((e.drawn() ? FILL_ALPHA_DRAWN : FILL_ALPHA_AUTO) << 24) | rgb;
                final int[] tris = e.triangles();
                for (int t = 0; t + 2 < tris.length; t += 3) {
                    final int a = tris[t];
                    final int b = tris[t + 1];
                    final int c = tris[t + 2];
                    quad(vc, matrix, sx[a], sz[a], sx[b], sz[b], sx[c], sz[c], sx[c], sz[c], fill);
                }
            }

            // OUTLINE. Dashed for a nation (the "amorphous, dotted" boundary the user asked
            // for, distinct from mapcolonies' solid chunk borders); solid for the pen stroke
            // so the founder can see exactly what they have drawn. Closed for a nation, open
            // for an in-progress stroke.
            final int line = (0xE6 << 24) | rgb;
            final float width = isStroke ? 2f : (e.drawn() ? WIDTH_DRAWN : WIDTH_AUTO);
            final int segments = isStroke ? n - 1 : n;
            float phase = 0f;
            for (int i = 0; i < segments; i++) {
                final int j = (i + 1) % n;
                phase = isStroke
                        ? segment(vc, matrix, sx[i], sz[i], sx[j], sz[j], width, line)
                        : dashed(vc, matrix, sx[i], sz[i], sx[j], sz[j], width, line, phase);
            }
            buffers.endBatch(RenderType.gui());

            // LABEL at the shape's centre, for nations only.
            if (!isStroke) {
                final float lx = (float) (partialX + (e.centreX() - ax) * scale);
                final float lz = (float) (partialY + (e.centreZ() - az) * scale);
                final var font = Minecraft.getInstance().font;
                final String label = e.name();
                // At GUI size, not 1/guiScale (XaeroRouteLayer.label).
                XaeroRouteLayer.Renderer.label(gg, label, lx, lz, -font.width(label) / 2f, -4f,
                        0xFF000000 | rgb);
            }
            return false;
        }

        // A dashed run along one edge, continuing the pattern from the previous edge so the
        // dashes do not restart at every vertex. Returns the phase to carry into the next edge.
        private static float dashed(VertexConsumer vc, Matrix4f m, float x0, float z0, float x1,
                float z1, float width, int colour, float phase) {
            final float len = (float) Math.hypot(x1 - x0, z1 - z0);
            if (len < 1.0e-3f) {
                return phase;
            }
            final float period = DASH_ON + DASH_OFF;
            float t = 0f;
            float p = phase;
            while (t < len) {
                final float remaining = period - p;
                final float step = Math.min(remaining, len - t);
                if (p < DASH_ON) {
                    final float on = Math.min(DASH_ON - p, step);
                    final float a = t / len;
                    final float b = (t + on) / len;
                    segment(vc, m, x0 + (x1 - x0) * a, z0 + (z1 - z0) * a,
                            x0 + (x1 - x0) * b, z0 + (z1 - z0) * b, width, colour);
                }
                t += step;
                p = (p + step) % period;
            }
            return p;
        }

        private static float segment(VertexConsumer vc, Matrix4f m, float x0, float z0, float x1,
                float z1, float width, int colour) {
            final float len = (float) Math.hypot(x1 - x0, z1 - z0);
            if (len < 1.0e-3f) {
                return 0f;
            }
            final float nx = -(z1 - z0) / len * width / 2f;
            final float nz = (x1 - x0) / len * width / 2f;
            quad(vc, m, x0 + nx, z0 + nz, x0 - nx, z0 - nz, x1 - nx, z1 - nz, x1 + nx, z1 + nz, colour);
            return 0f;
        }

        private static void quad(VertexConsumer vc, Matrix4f m, float x0, float y0, float x1,
                float y1, float x2, float y2, float x3, float y3, int argb) {
            vc.addVertex(m, x0, y0, 0f).setColor(argb);
            vc.addVertex(m, x1, y1, 0f).setColor(argb);
            vc.addVertex(m, x2, y2, 0f).setColor(argb);
            vc.addVertex(m, x3, y3, 0f).setColor(argb);
            vc.addVertex(m, x3, y3, 0f).setColor(argb);
            vc.addVertex(m, x2, y2, 0f).setColor(argb);
            vc.addVertex(m, x1, y1, 0f).setColor(argb);
            vc.addVertex(m, x0, y0, 0f).setColor(argb);
        }
    }
}
