package com.thee.the_e.client;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.thee.the_e.nation.TerritoryGeometry;
import com.thee.the_e.nation.TerritoryService;

// What the client knows about nation territories, and the state of the border editor.
//
// PLAIN DATA, NO CLIENT CLASSES. TerritoryNetwork's client-bound handlers call straight into
// this class, and those handlers are registered on the dedicated server too (NeoForge wants
// both directions declared on both sides). Keeping Minecraft's client types out of here means
// nothing client-only can be dragged onto a server by a stray class load. Everything that does
// touch the client or Xaero lives in XaeroTerritoryLayer, reached only through XaeroIntegration.
public final class ClientTerritory {

    // One nation's shape, pre-digested for drawing: doubles for the geometry, and the fill's
    // triangulation computed once on arrival rather than every frame.
    public record View(UUID id, String name, int colour, String dimension, boolean drawn,
            double[] points, int[] triangles, double centreX, double centreZ) {
    }

    private static volatile List<View> views = List.of();

    // ---- editor state ---------------------------------------------------------------
    //
    // Non-null `editing` means draw mode is on: XaeroTerritoryLayer turns a left-drag on the
    // world map into a stroke instead of a pan. Set by `/nation border draw` via OpenEditor.
    private static UUID editing;
    private static String editingName = "";
    private static double[] stroke = new double[256];
    private static int strokeLength;
    private static boolean mouseDown;
    // The dimension the world map was last drawn in, captured from Xaero's render info. Sent
    // with the outline so the server can check it is the capital's.
    private static String viewDimension = "";

    // A hand-drawn loop is sampled every few screen pixels; this caps a pathological stroke.
    private static final int MAX_SAMPLES = 20000;

    private ClientTerritory() {
    }

    public static void accept(List<TerritoryService.Outline> outlines) {
        final List<View> next = new ArrayList<>(outlines.size());
        for (TerritoryService.Outline o : outlines) {
            final double[] pts = TerritoryGeometry.toDouble(o.points());
            if (TerritoryGeometry.count(pts) < 3) {
                continue;
            }
            next.add(view(o.nation(), o.name(), o.colour(), o.dimension(), o.drawn(), pts));
        }
        views = List.copyOf(next);
    }

    static View view(UUID id, String name, int colour, String dimension, boolean drawn,
            double[] pts) {
        double cx = 0;
        double cz = 0;
        final int n = TerritoryGeometry.count(pts);
        for (int i = 0; i < n; i++) {
            cx += pts[2 * i];
            cz += pts[2 * i + 1];
        }
        return new View(id, name, colour, dimension, drawn, pts,
                TerritoryGeometry.triangulate(pts), cx / n, cz / n);
    }

    public static List<View> views() {
        return views;
    }

    public static void openEditor(UUID nation, String name) {
        editing = nation;
        editingName = name;
        clearStroke();
        XaeroIntegration.openTerritoryEditor(name);
    }

    public static boolean isEditing() {
        return editing != null;
    }

    static UUID editing() {
        return editing;
    }

    static String editingName() {
        return editingName;
    }

    static void stopEditing() {
        editing = null;
        mouseDown = false;
        clearStroke();
    }

    static void clearStroke() {
        strokeLength = 0;
    }

    static void setMouseDown(boolean down) {
        mouseDown = down;
    }

    static boolean mouseDown() {
        return mouseDown;
    }

    static void setViewDimension(String dimension) {
        viewDimension = dimension;
    }

    static String viewDimension() {
        return viewDimension;
    }

    // A new starting press throws away the previous stroke: one stroke is one outline, and
    // redrawing is how a founder corrects it.
    static void beginStroke() {
        clearStroke();
        mouseDown = true;
    }

    // Called every frame while the button is held, with the world position under the cursor.
    // Only kept when it has moved a few SCREEN pixels, so zoom level does not change how dense
    // the stroke is.
    static void sample(double x, double z, double blocksPerPixel) {
        if (strokeLength >= MAX_SAMPLES * 2) {
            return;
        }
        if (strokeLength >= 2) {
            final double dx = x - stroke[strokeLength - 2];
            final double dz = z - stroke[strokeLength - 1];
            if (Math.hypot(dx, dz) < 3 * blocksPerPixel) {
                return;
            }
        }
        if (strokeLength + 2 > stroke.length) {
            stroke = java.util.Arrays.copyOf(stroke, stroke.length * 2);
        }
        stroke[strokeLength++] = x;
        stroke[strokeLength++] = z;
    }

    static double[] stroke() {
        return java.util.Arrays.copyOf(stroke, strokeLength);
    }
}
