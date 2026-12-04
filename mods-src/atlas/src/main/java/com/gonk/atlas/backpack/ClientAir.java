package com.gonk.atlas.backpack;

// The air left in the client's own tank (#71), as the server last said: -1 without one. Plain
// common code (no Traveler's Backpack or client classes), so the network handler can set it.
public final class ClientAir {
    public static final int CAPACITY = 45 * 20;
    private static volatile int air = -1;

    private ClientAir() {
    }

    public static void set(int ticks) {
        air = ticks;
    }

    public static boolean fitted() {
        return air >= 0;
    }

    public static int ticks() {
        return air;
    }

    public static float share() {
        return air <= 0 ? 0 : Math.min(1f, air / (float) CAPACITY);
    }

    public static int seconds() {
        return Math.max(0, (air + 19) / 20);
    }
}
