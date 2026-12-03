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
        // Sea fog (#58): always there, thicker in rain.
        if (ClientRegion.hazard("sea_fog")) {
            return 0.75f + 0.25f * mc.level.getRainLevel(1.0f);
        }
        return 0;
    }

    public static void onFog(ViewportEvent.RenderFog event) {
        // Clear water (#58): twice as far under water.
        if (event.getType() == FogType.WATER && ClientRegion.boon("clear_water")) {
            event.setFarPlaneDistance(event.getFarPlaneDistance() * 2);
            event.setCanceled(true);
            return;
        }
        if (event.getType() != FogType.NONE || event.getMode() != FogRenderer.FogMode.FOG_TERRAIN) {
            return;
        }
        strength = Mth.approach(strength, target(), 0.004f);
        if (strength <= 0.001f) {
            return;
        }
        final float far = Mth.lerp(strength, event.getFarPlaneDistance(), 48f);
        event.setNearPlaneDistance(Mth.lerp(strength, event.getNearPlaneDistance(), 0f));
        event.setFarPlaneDistance(Math.min(event.getFarPlaneDistance(), far));
        event.setCanceled(true);
    }

    public static void onColour(ViewportEvent.ComputeFogColor event) {
        if (strength <= 0.001f || event.getCamera().getFluidInCamera() != FogType.NONE) {
            return;
        }
        final boolean ash = ClientRegion.hazard("ash_fall");
        final boolean fog = !ash && ClientRegion.hazard("sea_fog");
        final float r = ash ? 0.35f : fog ? 0.62f : 0.80f;
        final float g = ash ? 0.33f : fog ? 0.68f : 0.68f;
        final float b = ash ? 0.32f : fog ? 0.72f : 0.45f;
        event.setRed(Mth.lerp(strength, event.getRed(), r));
        event.setGreen(Mth.lerp(strength, event.getGreen(), g));
        event.setBlue(Mth.lerp(strength, event.getBlue(), b));
    }
}
