package com.gonk.atlas.client;

import java.util.Map;

import com.gonk.atlas.effects.ClientRegion;

import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.ViewportEvent;

// Atmosphere (#59): every region and sea looks like what it rolled. Each hazard and boon may carry
// a tint for the sky (and clouds), the horizon fog and the water seen from inside it; a place's
// tint is the blend of its effects' tints, eased in over a few seconds as the player crosses into
// it. Tints change the HUE and keep the vanilla brightness, so night is still night; `dim` darkens
// on top (gloom, unending dusk). A tint may hold only by day or only at night.
//
// The sky and cloud colours are applied by ClientLevelMixin; fog and water here. Shader packs that
// draw their own sky ignore the sky part.
public final class Atmosphere {
    private static final int ANY = 0;
    private static final int DAY = 1;
    private static final int NIGHT = 2;

    record Tint(float[] sky, float[] fog, float[] water, float strength, float dim, int when) {
    }

    private static float[] rgb(int hex) {
        return new float[] {((hex >> 16) & 255) / 255f, ((hex >> 8) & 255) / 255f, (hex & 255) / 255f};
    }

    private static Tint t(int sky, int fog, int water, float strength, float dim, int when) {
        return new Tint(sky < 0 ? null : rgb(sky), fog < 0 ? null : rgb(fog), water < 0 ? null : rgb(water), strength,
                dim, when);
    }

    // -1 leaves that layer alone.
    private static final Map<String, Tint> HAZARDS = Map.ofEntries(
            Map.entry("witchwater", t(0x8CA672, 0x809E6B, 0x3F7A33, 0.55f, 0.95f, ANY)),
            Map.entry("miasma", t(0x9C9E7A, 0x949872, -1, 0.45f, 0.95f, ANY)),
            Map.entry("corrosive_rain", t(0xA2A866, 0x9CA460, 0x6E7A30, 0.5f, 0.95f, ANY)),
            Map.entry("radiation", t(0x9CB474, 0x8CAE66, 0x5C8C3A, 0.5f, 1f, ANY)),
            Map.entry("unending_dusk", t(0x6B4D7A, 0x5A4066, -1, 0.6f, 0.75f, ANY)),
            Map.entry("gloom", t(0x403852, 0x332E42, 0x140F26, 0.6f, 0.6f, ANY)),
            Map.entry("whispers", t(-1, 0x80739A, -1, 0.3f, 0.95f, ANY)),
            Map.entry("thunderheads", t(0x595E6B, 0x666B78, -1, 0.55f, 0.85f, ANY)),
            Map.entry("ender_drift", t(0x5A3373, 0x4D2E66, 0x2A1A40, 0.55f, 0.9f, ANY)),
            Map.entry("heat_exhaustion", t(0xD9B88C, 0xD9BF99, -1, 0.4f, 1f, DAY)),
            Map.entry("scorching", t(0xE0B080, 0xE0BA90, -1, 0.45f, 1f, DAY)),
            Map.entry("frostbite", t(0xBFD9F2, 0xD9E6FA, -1, 0.35f, 1f, ANY)),
            Map.entry("freezing", t(0xC4DDF5, 0xE0EBFA, 0x7FA6CC, 0.45f, 1f, ANY)),
            Map.entry("frigid_water", t(0xBFD6EB, 0xD6E3F2, 0x5C8CB8, 0.35f, 1f, ANY)),
            Map.entry("pollen", t(-1, 0xE6D98C, -1, 0.35f, 1f, DAY)),
            Map.entry("stingers", t(-1, -1, 0x3A8C8C, 0.3f, 1f, NIGHT)));
    private static final Map<String, Tint> BOONS = Map.ofEntries(
            Map.entry("bioluminescence", t(0x2E7A80, 0x1F5C5C, 0x1AA899, 0.55f, 1f, NIGHT)),
            Map.entry("clear_water", t(-1, -1, 0x33B8CC, 0.45f, 1f, ANY)),
            Map.entry("hallowed_ground", t(0xF2D999, 0xF2E0B0, -1, 0.35f, 1f, ANY)),
            Map.entry("crystal_fields", t(0xB3BFF2, 0xC4CCF2, -1, 0.3f, 1f, ANY)),
            Map.entry("ley_convergence", t(0x8C73BF, 0x9985C4, -1, 0.3f, 1f, ANY)),
            Map.entry("flux_sink", t(0x7A66A6, -1, -1, 0.25f, 1f, ANY)));

    private static final float[] SKY = new float[3];
    private static final float[] FOG = new float[3];
    private static final float[] WATER = new float[3];
    private static float skyStrength;
    private static float fogStrength;
    private static float waterStrength;
    private static float dim = 1f;

    private Atmosphere() {
    }

    public static void onTick(ClientTickEvent.Post e) {
        final Minecraft mc = Minecraft.getInstance();
        com.gonk.atlas.effects.ClientSky.tick(mc.level != null);
        if (mc.level == null) {
            skyStrength = fogStrength = waterStrength = 0;
            dim = 1f;
            return;
        }
        final long time = mc.level.getDayTime() % 24000;
        final boolean day = time < 12300 || time > 23500;
        final float[] sky = new float[3];
        final float[] fog = new float[3];
        final float[] water = new float[3];
        final float[] w = new float[3];
        float sMax = 0;
        float fMax = 0;
        float wMax = 0;
        float d = 1f;
        for (int pass = 0; pass < 2; pass++) {
            for (Map.Entry<String, Tint> en : (pass == 0 ? HAZARDS : BOONS).entrySet()) {
                if (!(pass == 0 ? ClientRegion.hazard(en.getKey()) : ClientRegion.boon(en.getKey()))) {
                    continue;
                }
                final Tint t = en.getValue();
                if (t.when() == DAY && !day || t.when() == NIGHT && day) {
                    continue;
                }
                d = Math.min(d, t.dim());
                if (t.sky() != null) {
                    add(sky, t.sky(), t.strength());
                    w[0] += t.strength();
                    sMax = Math.max(sMax, t.strength());
                }
                if (t.fog() != null) {
                    add(fog, t.fog(), t.strength());
                    w[1] += t.strength();
                    fMax = Math.max(fMax, t.strength());
                }
                if (t.water() != null) {
                    add(water, t.water(), t.strength());
                    w[2] += t.strength();
                    wMax = Math.max(wMax, t.strength());
                }
            }
        }
        // Ease the colour while it is showing, and the strength always: about 4 seconds end to end.
        skyStrength = ease(SKY, sky, w[0], skyStrength, sMax);
        fogStrength = ease(FOG, fog, w[1], fogStrength, fMax);
        waterStrength = ease(WATER, water, w[2], waterStrength, wMax);
        dim = Mth.approach(dim, d, 0.004f);
    }

    private static void add(float[] into, float[] c, float k) {
        for (int i = 0; i < 3; i++) {
            into[i] += c[i] * k;
        }
    }

    private static float ease(float[] current, float[] sum, float weight, float strength, float target) {
        if (weight > 0) {
            for (int i = 0; i < 3; i++) {
                final float goal = sum[i] / weight;
                current[i] = strength <= 0.001f ? goal : Mth.lerp(0.02f, current[i], goal);
            }
        }
        return Mth.approach(strength, target, 0.004f);
    }

    // `base` recoloured toward `tint` by `k`, keeping base's brightness.
    private static Vec3 recolour(Vec3 base, float[] tint, float k, float darken) {
        final double lb = 0.3 * base.x + 0.59 * base.y + 0.11 * base.z;
        final double lt = Math.max(0.05, 0.3 * tint[0] + 0.59 * tint[1] + 0.11 * tint[2]);
        final double s = lb / lt;
        final double r = Mth.lerp(k, base.x, Math.min(1, tint[0] * s)) * darken;
        final double g = Mth.lerp(k, base.y, Math.min(1, tint[1] * s)) * darken;
        final double b = Mth.lerp(k, base.z, Math.min(1, tint[2] * s)) * darken;
        return new Vec3(r, g, b);
    }

    public static Vec3 sky(Vec3 base) {
        if (skyStrength <= 0.001f && dim >= 0.999f) {
            return base;
        }
        return recolour(base, SKY, skyStrength, dim);
    }

    public static Vec3 clouds(Vec3 base) {
        if (skyStrength <= 0.001f && dim >= 0.999f) {
            return base;
        }
        return recolour(base, SKY, skyStrength * 0.5f, Mth.lerp(0.5f, 1f, dim));
    }

    public static void onColour(ViewportEvent.ComputeFogColor event) {
        final FogType type = event.getCamera().getFluidInCamera();
        final float[] tint;
        final float k;
        float darken = 1f;
        if (type == FogType.WATER) {
            tint = WATER;
            k = waterStrength * 0.7f;
        } else if (type == FogType.NONE) {
            tint = FOG;
            k = fogStrength;
            darken = dim;
        } else {
            return;
        }
        if (k <= 0.001f && darken >= 0.999f) {
            return;
        }
        final Vec3 c = recolour(new Vec3(event.getRed(), event.getGreen(), event.getBlue()), tint, k, darken);
        event.setRed((float) c.x);
        event.setGreen((float) c.y);
        event.setBlue((float) c.z);
    }
}
