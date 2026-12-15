package com.gonk.atlas.client;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

import com.gonk.atlas.Atlas;

// What thee has open on Xaero's World Map (1.39.0): its colony trade panel. Read by reflection
// from thee's public com.thee.the_e.client.MapPanels, since atlas does not depend on thee.
//
// Up to 1.38.0 a click inside a colony opened thee's trade panel AND pinned this mod's region
// card, and the two sat on top of each other. Now the panel wins: a click that opens it pins
// nothing, a card pinned before it is hidden while the panel is up and comes back when it
// closes, and nothing atlas draws by the mouse shows on top of the panel.
//
// Without thee (or with a thee that predates MapPanels) every answer is false and the map
// behaves as it did.
final class TheeMapPanels {
    private static final MethodHandle OPEN = find("open", MethodType.methodType(boolean.class));
    private static final MethodHandle COVERS = find("covers",
            MethodType.methodType(boolean.class, double.class, double.class));
    private static final MethodHandle CLAIMS = find("claimsClick", MethodType.methodType(boolean.class));
    private static final MethodHandle BUSY = find("busy", MethodType.methodType(boolean.class));

    private TheeMapPanels() {
    }

    private static MethodHandle find(String name, MethodType type) {
        try {
            final Class<?> c = Class.forName("com.thee.the_e.client.MapPanels");
            return MethodHandles.publicLookup().findStatic(c, name, type);
        } catch (ClassNotFoundException e) {
            return null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Atlas.LOGGER.warn("[atlas] thee's MapPanels has no {}; the region card may overlap its panels", name);
            return null;
        }
    }

    // thee's trade panel is on screen.
    static boolean open() {
        return call(OPEN);
    }

    // A GUI point lies on thee's trade panel.
    static boolean covers(double x, double y) {
        if (COVERS == null) {
            return false;
        }
        try {
            return (boolean) COVERS.invokeExact(x, y);
        } catch (Throwable e) {
            return false;
        }
    }

    // A click where the mouse is now opens a colony's trade panel.
    static boolean claimsClick() {
        return call(CLAIMS);
    }

    // thee has the mouse for drawing a nation's border.
    static boolean busy() {
        return call(BUSY);
    }

    private static boolean call(MethodHandle handle) {
        if (handle == null) {
            return false;
        }
        try {
            return (boolean) handle.invokeExact();
        } catch (Throwable e) {
            return false;
        }
    }
}
