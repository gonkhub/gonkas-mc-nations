package com.thee.the_e.client;

import java.util.function.BooleanSupplier;

// WHAT THEE HAS OPEN ON XAERO'S WORLD MAP, for atlas (thee 1.73.0).
//
// The colony trade panel and atlas's region card both answered the same click: a click inside a
// colony opened the panel AND pinned the region's card, the two piled up on screen and there was
// no way to see only the panel. Atlas cannot depend on thee, so it reads this class by reflection
// (atlas client/TheeMapPanels) and keeps its card out of the way:
//
//   claimsClick()     a click here opens a colony's panel, so atlas pins nothing for it
//   open()            the panel is up: atlas hides its card (and puts it back when this closes)
//   covers(x, y)      a GUI point lies on the panel: no hover name there, no press starts a pin
//   busy()            a nation border is being drawn: every click is the pen's
//
// THE NAMES AND SIGNATURES ARE A CONTRACT with atlas. Change them only with atlas in the same
// release; a missing method there just means the two stop knowing about each other again.
//
// No Xaero types in here, so the class loads with or without Xaero; XaeroTradePanel fills it.
public final class MapPanels {

    private static volatile boolean open;
    private static volatile int left;
    private static volatile int top;
    private static volatile int right;
    private static volatile int bottom;
    private static volatile BooleanSupplier colonyUnderCursor = () -> false;
    private static volatile BooleanSupplier editing = () -> false;

    private MapPanels() {
    }

    public static boolean open() {
        return open;
    }

    public static boolean covers(double x, double y) {
        return open && x >= left && x < right && y >= top && y < bottom;
    }

    public static boolean claimsClick() {
        return colonyUnderCursor.getAsBoolean();
    }

    public static boolean busy() {
        return editing.getAsBoolean();
    }

    static void install(BooleanSupplier colony, BooleanSupplier drawing) {
        colonyUnderCursor = colony;
        editing = drawing;
    }

    static void shown(int x0, int y0, int x1, int y1) {
        left = x0;
        top = y0;
        right = x1;
        bottom = y1;
        open = true;
    }

    static void hidden() {
        open = false;
    }
}
