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
// Nothing is clickable. Registered from XaeroTerritoryLayer.ensureRegistered, so it is only ever
// loaded when Xaero's World Map is.
final class XaeroRouteLayer {

    private static final int ROAD = 0xD0A06830;
    private static final int RAIL = 0xD0808080;
    private static final int WATER = 0xD04FA0FF;
    private static final int LEAVING = 0xFFFF9020;
    private static final int ARRIVING = 0xFF40C040;
    private static final float LINE_WIDTH = 2f;
    private static final float DASH_ON = 6f;
    private static final float DASH_OFF = 4f;
    private static final float MARKER = 3f;
    // Labels only once a block is at least this many screen pixels; zoomed further out they
    // would pile into an unreadable smear over every busy route.
    private static final double LABEL_MIN_SCALE = 0.5D;

    private XaeroRouteLayer() {
    }

    static ElementRenderer<?, ?, ?> renderer() {
        return new Renderer();
    }

    record Element(TradeMapNetwork.Line line, TradeMapNetwork.Marker marker) {
        double x() {
            return line != null ? line.ax() : marker.x();
        }

        double z() {
            return line != null ? line.az() : marker.z();
        }
    }

    static final class Context {
        String dimension = "";
        final List<Element> items = new ArrayList<>();
        int index;
    }

    static final class Provider extends ElementRenderProvider<Element, Context> {
        @Override
        public void begin(ElementRenderLocation location, Context ctx) {
            ctx.items.clear();
            ctx.index = 0;
            for (TradeMapNetwork.Line line : ClientTradeMap.lines()) {
                if (line.dimension().equals(ctx.dimension)) {
                    ctx.items.add(new Element(line, null));
                }
            }
            for (TradeMapNetwork.Marker marker : ClientTradeMap.markers()) {
                if (marker.dimension().equals(ctx.dimension)) {
                    ctx.items.add(new Element(null, marker));
                }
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
                switch (line.mode()) {
                    case 1 -> segment(vc, matrix, x0, z0, x1, z1, LINE_WIDTH + 0.5f, RAIL);
                    case 2 -> dashed(vc, matrix, x0, z0, x1, z1, LINE_WIDTH, WATER);
                    default -> segment(vc, matrix, x0, z0, x1, z1, LINE_WIDTH, ROAD);
                }
                buffers.endBatch(RenderType.gui());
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
                gg.drawString(font, label, (int) (x + MARKER + 2), (int) (z - 4), colour, true);
            }
            return false;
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
