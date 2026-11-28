package com.gonk.atlas.effects;

import java.util.List;

// What the server last said about the region the local player is standing in (#40): its hazards
// and boons. Kept in common code with no client classes, so the boat mixin (which also loads on a
// dedicated server, where this simply stays empty) can read it. Set by AtlasNetwork.Here.
public final class ClientRegion {
    private static volatile List<String> hazards = List.of();
    private static volatile List<String> boons = List.of();

    private ClientRegion() {
    }

    public static void set(List<String> h, List<String> b) {
        hazards = List.copyOf(h);
        boons = List.copyOf(b);
    }

    public static void clear() {
        set(List.of(), List.of());
    }

    public static boolean hazard(String id) {
        return hazards.contains(id);
    }

    public static boolean boon(String id) {
        return boons.contains(id);
    }
}
