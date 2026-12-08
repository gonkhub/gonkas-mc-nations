package com.gonk.atlas.client;

import com.gonk.atlas.effects.ClientRegion;

import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.level.material.FogType;
import net.neoforged.neoforge.client.event.ViewportEvent;

// Which fog lies over the camera, if any (#40): blowing sand while it storms in a sandstorm region,
// hanging ash in an ash fall region, sea fog, a fog day. FogBank draws it (#102); here is only what
// it is, and vanilla's own fog under water, which everything still draws.
public final class RegionFog {
    // A fog: how thick (0 to 1), its colour, and how many blocks the eye reaches at full strength.
    record Kind(float strength, float[] colour, float reach) {
    }

    // No darker than this: the pack's shader takes a dim grey particle for campfire smoke and
    // halves it, which would leave ash too faint to be drawn at all.
    private static final float[] ASH = {0.62f, 0.59f, 0.56f};
    private static final float[] SAND = {0.95f, 0.78f, 0.42f};
    private static final float[] FOG = {0.93f, 0.96f, 0.98f};
    private static final Kind NONE = new Kind(0, FOG, 48);

    private RegionFog() {
    }

    static Kind kind() {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return NONE;
        }
        // Ash is the thickest (#91): about two chunks of sight. Sand and fog leave three.
        if (ClientRegion.hazard("ash_fall")) {
            return new Kind(1, ASH, 32);
        }
        if (ClientRegion.hazard("sandstorm") && mc.level.isRaining()) {
            return new Kind(mc.level.getRainLevel(1.0f), SAND, 48);
        }
        // On the surface only: not in a sealed base or a submarine far below it (#59).
        if (mc.gameRenderer.getMainCamera().getPosition().y <= mc.level.getSeaLevel() - 12) {
            return NONE;
        }
        // Sea fog (#58): always there, thicker in rain.
        if (ClientRegion.hazard("sea_fog")) {
            return new Kind(0.75f + 0.25f * mc.level.getRainLevel(1.0f), FOG, 48);
        }
        // A fog day (#90), on land or water.
        final float day = com.gonk.atlas.effects.ClientSky.fog();
        return day > 0 ? new Kind(0.8f * day, FOG, 48) : NONE;
    }

    // How dark the water is around the camera (#59): 0 down to DARK_FROM blocks under sea level,
    // 1 at DARK_FULL and below. The deeps close in; a trench is nearly black.
    private static final float DARK_FROM = 30;
    private static final float DARK_FULL = 100;

    static float deepness(ViewportEvent event) {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.level.dimension() != net.minecraft.world.level.Level.OVERWORLD) {
            return 0;
        }
        final double below = mc.level.getSeaLevel() - event.getCamera().getPosition().y;
        return Mth.clamp((float) ((below - DARK_FROM) / (DARK_FULL - DARK_FROM)), 0f, 1f);
    }

    public static void onFog(ViewportEvent.RenderFog event) {
        if (event.getType() == FogType.WATER) {
            // Clear water (#58): twice as far under water. Deep water (#59): closing in to 20.
            float far = event.getFarPlaneDistance() * (ClientRegion.boon("clear_water") ? 2 : 1);
            final float deep = deepness(event);
            far = Mth.lerp(deep, far, 20f);
            if (far != event.getFarPlaneDistance()) {
                event.setFarPlaneDistance(far);
                event.setCanceled(true);
            }
        }
    }

    public static void onColour(ViewportEvent.ComputeFogColor event) {
        if (event.getCamera().getFluidInCamera() == FogType.WATER) {
            final float deep = deepness(event) * 0.85f;
            if (deep > 0) {
                event.setRed(Mth.lerp(deep, event.getRed(), 0.01f));
                event.setGreen(Mth.lerp(deep, event.getGreen(), 0.03f));
                event.setBlue(Mth.lerp(deep, event.getBlue(), 0.08f));
            }
            return;
        }
        // The horizon takes the fog's colour, where vanilla's fog colour is drawn at all.
        final float strength = FogBank.strength();
        if (strength <= 0.001f || event.getCamera().getFluidInCamera() != FogType.NONE) {
            return;
        }
        final float[] c = FogBank.colour();
        final float dark = (float) Math.max(0.05, 0.3 * event.getRed() + 0.59 * event.getGreen() + 0.11 * event.getBlue());
        final float lit = Math.min(1f, dark / 0.75f);
        event.setRed(Mth.lerp(strength, event.getRed(), c[0] * lit));
        event.setGreen(Mth.lerp(strength, event.getGreen(), c[1] * lit));
        event.setBlue(Mth.lerp(strength, event.getBlue(), c[2] * lit));
    }
}
