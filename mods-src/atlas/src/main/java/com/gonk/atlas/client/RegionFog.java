package com.gonk.atlas.client;

import com.gonk.atlas.effects.ClientRegion;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.FogRenderer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.material.FogType;
import net.neoforged.neoforge.client.event.ViewportEvent;

// Hazard fog (#40): blowing sand while it storms in a sandstorm region, hanging ash in an ash fall
// region. It eases in and out over a few seconds rather than snapping, and never touches fog
// under water or lava.
public final class RegionFog {
    private static float strength;

    private RegionFog() {
    }

    private static float target() {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return 0;
        }
        if (ClientRegion.hazard("ash_fall")) {
            return 1;
        }
        if (ClientRegion.hazard("sandstorm") && mc.level.isRaining()) {
            return mc.level.getRainLevel(1.0f);
        }
        // Sea fog (#58): always there, thicker in rain - on the surface. Not in a sealed base or a
        // submarine far below it (#59).
        if (ClientRegion.hazard("sea_fog") && mc.gameRenderer.getMainCamera().getPosition().y
                > mc.level.getSeaLevel() - 12) {
            return 0.75f + 0.25f * mc.level.getRainLevel(1.0f);
        }
        // A fog day (#90), on land or water, on the surface.
        if (mc.gameRenderer.getMainCamera().getPosition().y > mc.level.getSeaLevel() - 12) {
            return 0.8f * com.gonk.atlas.effects.ClientSky.fog();
        }
        return 0;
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
            return;
        }
        if (event.getType() != FogType.NONE || event.getMode() != FogRenderer.FogMode.FOG_TERRAIN) {
            return;
        }
        strength = Mth.approach(strength, target(), 0.004f);
        if (strength <= 0.001f) {
            return;
        }
        // Ash is the thickest (#91): about a chunk and a half of sight. Sand and fog leave three.
        final float far = Mth.lerp(strength, event.getFarPlaneDistance(), ClientRegion.hazard("ash_fall") ? 24f : 48f);
        event.setNearPlaneDistance(Mth.lerp(strength, event.getNearPlaneDistance(), 0f));
        event.setFarPlaneDistance(Math.min(event.getFarPlaneDistance(), far));
        event.setCanceled(true);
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
        if (strength <= 0.001f || event.getCamera().getFluidInCamera() != FogType.NONE) {
            return;
        }
        final boolean ash = ClientRegion.hazard("ash_fall");
        final boolean fog = !ash && (ClientRegion.hazard("sea_fog") || com.gonk.atlas.effects.ClientSky.fog() > 0);
        final float r = ash ? 0.35f : fog ? 0.62f : 0.80f;
        final float g = ash ? 0.33f : fog ? 0.68f : 0.68f;
        final float b = ash ? 0.32f : fog ? 0.72f : 0.45f;
        event.setRed(Mth.lerp(strength, event.getRed(), r));
        event.setGreen(Mth.lerp(strength, event.getGreen(), g));
        event.setBlue(Mth.lerp(strength, event.getBlue(), b));
    }
}
