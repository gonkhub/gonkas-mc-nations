package com.thee.the_e.client;

import java.util.ArrayList;
import java.util.List;

import org.joml.Matrix4f;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.thee.the_e.caravan.TradeMapNetwork;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.item.ItemStack;
import xaero.map.element.render.ElementReader;
import xaero.map.element.render.ElementRenderInfo;
import xaero.map.element.render.ElementRenderLocation;
import xaero.map.element.render.ElementRenderProvider;
import xaero.map.element.render.ElementRenderer;
import xaero.map.graphics.renderer.multitexture.MultiTextureRenderTypeRendererProvider;

// TRADE ROUTES ON XAERO'S WORLD MAP (thee 1.51.0, gonkhub/gonkas-mc-nations#33).
//
// Built on exactly the arrangement XaeroTerritoryLayer worked out for nation borders: a renderer
// added to WorldMap.mapElementRenderHandler, drawing in screen pixels around an anchor (see the
// coordinate note on XaeroTerritoryLayer.Renderer.renderElement, which applies here unchanged).
//
// Two kinds of element:
//   - a LINK between two colonies: brown for a road, grey for rail, blue and dashed for water.
//   - a SHIPMENT of the player's own colonies on its way: a square (orange leaving, green arriving)
//     and, when zoomed in far enough to read it, what it carries, where to and how long to go.
//   - a COLONY that can trade (thee 1.57.0, #85): a gold square for a caravan station, with a blue
//     centre when it also has a dock (blue alone for a dock and no station). Pointing at one
//     shows its name; clicking anywhere inside its borders opens XaeroTradePanel (1.58.0, #88).
// Nothing is clickable. Registered from XaeroTerritoryLayer.ensureRegistered, so it is only ever
// loaded when Xaero's World Map is.
final class XaeroRouteLayer {

    private static final int ROAD = 0xD0A06830;
    private static final int RAIL = 0xD0808080;
    private static final int WATER = 0xD04FA0FF;
    // A link the Sculk has cut, and the line from it to the city that cut it (#118).
    private static final int SCULK = 0xE0A855E6;
    private static final int CUT = 3;
    private static final int BLAME = 4;
    private static final int LEAVING = 0xFFFF9020;
    private static final int ARRIVING = 0xFF40C040;
    private static final int OUTLINE = 0xB0000000;
    private static final int STATION = 0xFFE8B030;
    private static final int DOCK = 0xFF4FA0FF;
    // A frontier camp's ring and label (#130).
    private static final int CAMP = 0xFFE05A3A;
    // A colony holding a fair: its ring and label (#133).
    private static final int FAIR = 0xFFF2D24B;
    private static final float NODE = 4f;
    // How near the cursor has to be to a colony's square, in screen pixels, to open its card.
    private static final double HOVER_PIXELS = 9.0D;
    private static final float LINE_WIDTH = 3f;
    private static final float DASH_ON = 6f;
    private static final float DASH_OFF = 4f;
    private static final float MARKER = 3f;
    // Labels only once a block is at least this many screen pixels; zoomed further out they
    // would pile into an unreadable smear over every busy route.
    private static final double LABEL_MIN_SCALE = 0.5D;

    private XaeroRouteLayer() {
    }

    // The world block under the cursor and the map's dimension, from Xaero's last frame.
    private static volatile double cursorX = Double.NaN;
    private static volatile double cursorZ;
    private static volatile String cursorDimension = "";

    // The trading colony whose borders hold the cursor, the nearest centre when borders overlap.
    static TradeMapNetwork.Node colonyUnderCursor() {
        if (Double.isNaN(cursorX)) {
            return null;
        }
        TradeMapNetwork.Node best = null;
        double bestD = Double.MAX_VALUE;
        for (TradeMapNetwork.Node node : ClientTradeMap.nodes()) {
            if (!node.dimension().equals(cursorDimension)) {
                continue;
            }
            final double dx = Math.abs(node.x() - cursorX);
            final double dz = Math.abs(node.z() - cursorZ);
            if (dx <= node.radius() && dz <= node.radius() && dx * dx + dz * dz < bestD) {
                bestD = dx * dx + dz * dz;
                best = node;
            }
        }
        return best;
    }

    static ElementRenderer<?, ?, ?> renderer() {
        return new Renderer();
    }

    record Element(TradeMapNetwork.Line line, TradeMapNetwork.Sea sea, TradeMapNetwork.Node node,
            TradeMapNetwork.Marker marker) {
        double x() {
            return line != null ? line.ax() : sea != null ? sea.xs()[0] : node != null ? node.x() : marker.x();
        }

        double z() {
            return line != null ? line.az() : sea != null ? sea.zs()[0] : node != null ? node.z() : marker.z();
        }
    }

    static final class Context {
        String dimension = "";
        final List<Element> items = new ArrayList<>();
        int index;
        // The world block under the cursor and the zoom, from the last preRender.
        double mouseX;
        double mouseZ;
        double scale;
        TradeMapNetwork.Node hovered;
    }

    static final class Provider extends ElementRenderProvider<Element, Context> {
        @Override
        public void begin(ElementRenderLocation location, Context ctx) {
            ctx.items.clear();
            ctx.index = 0;
            for (TradeMapNetwork.Line line : ClientTradeMap.lines()) {
                if (line.dimension().equals(ctx.dimension)) {
                    ctx.items.add(new Element(line, null, null, null));
                }
            }
            // What the Sculk has cut: the dead link from town to town, and a line from its middle
            // to the city to blame. Drawn as lines of two more kinds, so they go through the same
            // code as the links that are still open.
            for (com.thee.the_e.sculk.SculkMapNetwork.CutLine cut : ClientSculkMap.cuts()) {
                if (!cut.dimension().equals(ctx.dimension)) {
                    continue;
                }
                ctx.items.add(new Element(new TradeMapNetwork.Line(cut.dimension(), cut.ax(), cut.az(), cut.bx(),
                        cut.bz(), CUT), null, null, null));
                ctx.items.add(new Element(new TradeMapNetwork.Line(cut.dimension(), (cut.ax() + cut.bx()) / 2,
                        (cut.az() + cut.bz()) / 2, cut.cityX(), cut.cityZ(), BLAME), null, null, null));
            }
            for (TradeMapNetwork.Sea sea : ClientTradeMap.seas()) {
                if (sea.dimension().equals(ctx.dimension) && sea.xs().length >= 2
                        && sea.xs().length == sea.zs().length) {
                    ctx.items.add(new Element(null, sea, null, null));
                }
            }
            for (TradeMapNetwork.Marker marker : ClientTradeMap.markers()) {
                if (marker.dimension().equals(ctx.dimension)) {
                    ctx.items.add(new Element(null, null, null, marker));
                }
            }
            // Colonies last so their squares sit on the lines, and the one under the cursor last of
            // all so its card covers its neighbours.
            ctx.hovered = null;
            double best = HOVER_PIXELS * HOVER_PIXELS;
            for (TradeMapNetwork.Node node : ClientTradeMap.nodes()) {
                if (!node.dimension().equals(ctx.dimension)) {
                    continue;
                }
                final double dx = (node.x() - ctx.mouseX) * ctx.scale;
                final double dz = (node.z() - ctx.mouseZ) * ctx.scale;
                if (dx * dx + dz * dz <= best) {
                    best = dx * dx + dz * dz;
                    ctx.hovered = node;
                }
            }
            for (TradeMapNetwork.Node node : ClientTradeMap.nodes()) {
                if (node.dimension().equals(ctx.dimension) && node != ctx.hovered) {
                    ctx.items.add(new Element(null, null, node, null));
                }
            }
            if (ctx.hovered != null) {
                ctx.items.add(new Element(null, null, ctx.hovered, null));
            }
        }

        @Override
        public boolean hasNext(ElementRenderLocation location, Context ctx) {
            return ctx.index < ctx.items.size();
        }

        @Override
        public Element getNext(ElementRenderLocation location, Context ctx) {
            return ctx.items.get(ctx.index++);
        }

        @Override
        public void end(ElementRenderLocation location, Context ctx) {
            ctx.items.clear();
        }
    }

    static final class Reader extends ElementReader<Element, Context, Renderer> {
        @Override
        public boolean isHidden(Element e, Context c) {
            return false;
        }

        @Override
        public double getRenderX(Element e, Context c, float pt) {
            return e.x();
        }

        @Override
        public double getRenderZ(Element e, Context c, float pt) {
            return e.z();
        }

        @Override
        public boolean isOnScreen(Element e, double cameraX, double cameraZ, int width, int height, double scale,
                double screenSizeBasedScale, double dimDiv, Context c, float pt) {
            // A route crossing the screen has both ends off it; culling by anchor would drop it.
            return true;
        }

        @Override
        public boolean isInteractable(ElementRenderLocation location, Element e) {
            return false;
        }

        @Override public int getInteractionBoxLeft(Element e, Context c, float pt) { return 0; }
        @Override public int getInteractionBoxRight(Element e, Context c, float pt) { return 0; }
        @Override public int getInteractionBoxTop(Element e, Context c, float pt) { return 0; }
        @Override public int getInteractionBoxBottom(Element e, Context c, float pt) { return 0; }
        @Override public int getRenderBoxLeft(Element e, Context c, float pt) { return 0; }
        @Override public int getRenderBoxRight(Element e, Context c, float pt) { return 0; }
        @Override public int getRenderBoxTop(Element e, Context c, float pt) { return 0; }
        @Override public int getRenderBoxBottom(Element e, Context c, float pt) { return 0; }
        @Override public int getLeftSideLength(Element e, Minecraft mc) { return 0; }
        @Override public String getMenuName(Element e) { return ""; }
        @Override public String getFilterName(Element e) { return ""; }
        @Override public int getMenuTextFillLeftPadding(Element e) { return 0; }
        @Override public int getRightClickTitleBackgroundColor(Element e) { return 0; }
        @Override public boolean shouldScaleBoxWithOptionalScale() { return false; }
    }

    static final class Renderer extends ElementRenderer<Element, Context, Renderer> {
        Renderer() {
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
            context.dimension = info.mapDimension == null ? "" : info.mapDimension.location().toString();
            context.mouseX = info.mouseX;
            context.mouseZ = info.mouseZ;
            context.scale = info.scale;
            cursorX = info.mouseX;
            cursorZ = info.mouseZ;
            cursorDimension = context.dimension;
        }

        @Override
        public void postRender(ElementRenderInfo info, MultiBufferSource.BufferSource buffers,
                MultiTextureRenderTypeRendererProvider rendererProvider, boolean shadowPass) {
        }

        @Override
        public void renderElementShadow(Element e, boolean hovered, float optionalScale, double partialX,
                double partialY, ElementRenderInfo info, GuiGraphics gg, MultiBufferSource.BufferSource buffers,
                MultiTextureRenderTypeRendererProvider rendererProvider) {
        }

        // Screen point of a world point: partial + (world - anchor) * scale. See the coordinate note
        // on XaeroTerritoryLayer.Renderer.renderElement.
        @Override
        public boolean renderElement(Element e, boolean hovered, double depth, float optionalScale, double partialX,
                double partialY, ElementRenderInfo info, GuiGraphics gg, MultiBufferSource.BufferSource buffers,
                MultiTextureRenderTypeRendererProvider rendererProvider) {
            final Matrix4f matrix = gg.pose().last().pose();
            final VertexConsumer vc = buffers.getBuffer(RenderType.gui());
            final double scale = info.scale;
            if (e.line() != null) {
                final TradeMapNetwork.Line line = e.line();
                final float x0 = (float) partialX;
                final float z0 = (float) partialY;
                final float x1 = (float) (partialX + (line.bx() - line.ax()) * scale);
                final float z1 = (float) (partialY + (line.bz() - line.az()) * scale);
                if (line.mode() == BLAME) {
                    // Thin and unedged: it points at the city, it is not a way anything travels.
                    dashed(vc, matrix, x0, z0, x1, z1, 1.5f, SCULK);
                    buffers.endBatch(RenderType.gui());
                    return false;
                }
                // A dark edge under the colour, so a route reads over grass, sand and sea alike.
                segment(vc, matrix, x0, z0, x1, z1, LINE_WIDTH + 2f, OUTLINE);
                switch (line.mode()) {
                    case 1 -> segment(vc, matrix, x0, z0, x1, z1, LINE_WIDTH, RAIL);
                    case 2 -> dashed(vc, matrix, x0, z0, x1, z1, LINE_WIDTH, WATER);
                    case CUT -> dashed(vc, matrix, x0, z0, x1, z1, LINE_WIDTH, SCULK);
                    default -> segment(vc, matrix, x0, z0, x1, z1, LINE_WIDTH, ROAD);
                }
                buffers.endBatch(RenderType.gui());
                return false;
            }
            if (e.sea() != null) {
                // The sailed path, point to point: the dark edge first, then the dashes, which run
                // on round each bend instead of starting again at it.
                final TradeMapNetwork.Sea sea = e.sea();
                final int n = sea.xs().length;
                final float[] px = new float[n];
                final float[] pz = new float[n];
                for (int i = 0; i < n; i++) {
                    px[i] = (float) (partialX + (sea.xs()[i] - sea.xs()[0]) * scale);
                    pz[i] = (float) (partialY + (sea.zs()[i] - sea.zs()[0]) * scale);
                }
                for (int i = 0; i + 1 < n; i++) {
                    segment(vc, matrix, px[i], pz[i], px[i + 1], pz[i + 1], LINE_WIDTH + 2f, OUTLINE);
                }
                final float period = DASH_ON + DASH_OFF;
                float phase = 0f;
                for (int i = 0; i + 1 < n; i++) {
                    final float len = (float) Math.hypot(px[i + 1] - px[i], pz[i + 1] - pz[i]);
                    if (len < 1.0e-3f) {
                        continue;
                    }
                    for (float t = -phase; t < len; t += period) {
                        final float a = Math.max(0f, t) / len;
                        final float b = Math.min(len, t + DASH_ON) / len;
                        if (b > a) {
                            segment(vc, matrix, px[i] + (px[i + 1] - px[i]) * a, pz[i] + (pz[i + 1] - pz[i]) * a,
                                    px[i] + (px[i + 1] - px[i]) * b, pz[i] + (pz[i + 1] - pz[i]) * b, LINE_WIDTH,
                                    WATER);
                        }
                    }
                    phase = (phase + len) % period;
                }
                buffers.endBatch(RenderType.gui());
                return false;
            }
            if (e.node() != null) {
                final TradeMapNetwork.Node node = e.node();
                final float x = (float) partialX;
                final float z = (float) partialY;
                // A frontier camp (#130): a ring round its square and, at every zoom, how far out
                // it is, so explorers can steer by them.
                final com.thee.the_e.outpost.FrontierCampNetwork.Camp camp =
                        ClientFrontierCamps.at(node.dimension(), node.x(), node.z());
                // A fair (#133): a gold ring outside everything else, and a line saying so.
                final com.thee.the_e.festival.FestivalNetwork.Fair fair =
                        ClientFestivals.at(node.dimension(), node.x(), node.z());
                if (fair != null) {
                    square(vc, matrix, x, z, NODE + 6f, 0xFF000000);
                    square(vc, matrix, x, z, NODE + 5f, FAIR);
                }
                if (camp != null) {
                    square(vc, matrix, x, z, NODE + 4f, 0xFF000000);
                    square(vc, matrix, x, z, NODE + 3f, CAMP);
                }
                square(vc, matrix, x, z, NODE + 1f, 0xFF000000);
                square(vc, matrix, x, z, NODE, node.station() ? STATION : DOCK);
                if (node.station() && node.dock()) {
                    square(vc, matrix, x, z, NODE - 2f, DOCK);
                }
                buffers.endBatch(RenderType.gui());
                // Labels in GUI units from just right of the square (see label()).
                float labelY = -4f;
                if (node == context.hovered) {
                    // Cut short: a long name ran out over Xaero's button column.
                    label(gg, XaeroTradePanel.fit(Minecraft.getInstance().font, node.name(), 160), x + NODE + 4f, z,
                            0f, labelY, 0xFFFFFFFF);
                    labelY += 10f;
                }
                if (camp != null) {
                    label(gg, camp.label(), x + NODE + 4f, z, 2f, labelY, CAMP);
                    labelY += 10f;
                }
                if (fair != null) {
                    label(gg, fair.label(), x + NODE + 4f, z, 4f, labelY, FAIR);
                }
                return false;
            }
            final TradeMapNetwork.Marker marker = e.marker();
            final float x = (float) partialX;
            final float z = (float) partialY;
            final int colour = marker.outbound() ? LEAVING : ARRIVING;
            quad(vc, matrix, x - MARKER, z - MARKER, x + MARKER, z - MARKER, x + MARKER, z + MARKER, x - MARKER,
                    z + MARKER, 0xFF000000);
            quad(vc, matrix, x - MARKER + 1, z - MARKER + 1, x + MARKER - 1, z - MARKER + 1, x + MARKER - 1,
                    z + MARKER - 1, x - MARKER + 1, z + MARKER - 1, colour);
            buffers.endBatch(RenderType.gui());
            if (scale >= LABEL_MIN_SCALE) {
                final var font = Minecraft.getInstance().font;
                final String label = marker.count() + " " + new ItemStack(marker.item()).getHoverName().getString()
                        + (marker.outbound() ? " > " : " < ") + marker.other() + ", " + eta(marker.eta());
                label(gg, label, x + MARKER + 2, z, 0f, -4f, colour);
            }
            return false;
        }

        // Text at its normal GUI size. In here one unit is one SCREEN pixel (see
        // XaeroTerritoryLayer's coordinate note), so a plain drawString came out at 1/guiScale:
        // half size at GUI scale 2, a third at 3 - the map's names were the hardest thing in the
        // pack to read. (ax, ay) is the anchor in screen pixels, (dx, dy) the offset in GUI units.
        static void label(GuiGraphics gg, String text, float ax, float ay, float dx, float dy, int colour) {
            final float gs = (float) Minecraft.getInstance().getWindow().getGuiScale();
            gg.pose().pushPose();
            gg.pose().translate(ax, ay, 0f);
            gg.pose().scale(gs, gs, 1f);
            gg.drawString(Minecraft.getInstance().font, text, (int) dx, (int) dy, colour, true);
            gg.pose().popPose();
        }

        private static void square(VertexConsumer vc, Matrix4f m, float x, float z, float half, int colour) {
            quad(vc, m, x - half, z - half, x + half, z - half, x + half, z + half, x - half, z + half, colour);
        }

        private static String eta(long ticks) {
            final long seconds = Math.max(0L, ticks) / 20L;
            final long minutes = seconds / 60L;
            if (minutes >= 60L) {
                return (minutes / 60L) + "h " + (minutes % 60L) + "m";
            }
            return minutes > 0 ? minutes + "m" : seconds + "s";
        }

        private static void dashed(VertexConsumer vc, Matrix4f m, float x0, float z0, float x1, float z1, float width,
                int colour) {
            final float len = (float) Math.hypot(x1 - x0, z1 - z0);
            if (len < 1.0e-3f) {
                return;
            }
            final float period = DASH_ON + DASH_OFF;
            for (float t = 0f; t < len; t += period) {
                final float a = t / len;
                final float b = Math.min(len, t + DASH_ON) / len;
                segment(vc, m, x0 + (x1 - x0) * a, z0 + (z1 - z0) * a, x0 + (x1 - x0) * b, z0 + (z1 - z0) * b, width,
                        colour);
            }
        }

        private static void segment(VertexConsumer vc, Matrix4f m, float x0, float z0, float x1, float z1, float width,
                int colour) {
            final float len = (float) Math.hypot(x1 - x0, z1 - z0);
            if (len < 1.0e-3f) {
                return;
            }
            final float nx = -(z1 - z0) / len * width / 2f;
            final float nz = (x1 - x0) / len * width / 2f;
            quad(vc, m, x0 + nx, z0 + nz, x0 - nx, z0 - nz, x1 - nx, z1 - nz, x1 + nx, z1 + nz, colour);
        }

        // Both windings, as XaeroTerritoryLayer does: Xaero's pose may mirror an axis and the gui
        // render type culls back faces.
        private static void quad(VertexConsumer vc, Matrix4f m, float x0, float y0, float x1, float y1, float x2,
                float y2, float x3, float y3, int argb) {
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
