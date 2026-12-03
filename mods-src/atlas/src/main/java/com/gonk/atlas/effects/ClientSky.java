package com.gonk.atlas.effects;

import net.minecraft.util.Mth;

// The local weather over the client's own player (#61), as the server last said (AtlasNetwork.Sky),
// eased in and out like vanilla rain: about 5 seconds. Common code with no client classes, so the
// Level mixin can read it; it stays NONE on a dedicated server.
public final class ClientSky {
    private static volatile int sky = LocalWeather.NONE;
    // How far a local storm (rain, thunder) or fair sky has set in, 0..1, with last tick's values
    // for partial ticks.
    private static float rain;
    private static float rainO;
    private static float thunder;
    private static float thunderO;
    private static float fair;
    private static float fairO;

    private ClientSky() {
    }

    public static void set(int s) {
        sky = s;
    }

    public static void tick(boolean inLevel) {
        if (!inLevel) {
            sky = LocalWeather.NONE;
            rain = rainO = thunder = thunderO = fair = fairO = 0;
            return;
        }
        rainO = rain;
        thunderO = thunder;
        fairO = fair;
        final int s = sky;
        rain = Mth.approach(rain, s == LocalWeather.RAIN || s == LocalWeather.THUNDER ? 1 : 0, 0.01f);
        thunder = Mth.approach(thunder, s == LocalWeather.THUNDER ? 1 : 0, 0.01f);
        fair = Mth.approach(fair, s == LocalWeather.FAIR ? 1 : 0, 0.01f);
    }

    public static float rainLevel(float vanilla, float partial) {
        final float storm = Mth.lerp(partial, rainO, rain);
        final float clear = Mth.lerp(partial, fairO, fair);
        return Math.max(vanilla, storm) * (1 - clear);
    }

    public static float thunderLevel(float vanilla, float partial) {
        final float storm = Mth.lerp(partial, thunderO, thunder);
        final float clear = Mth.lerp(partial, fairO, fair);
        return Math.max(vanilla, storm) * (1 - clear);
    }
}
