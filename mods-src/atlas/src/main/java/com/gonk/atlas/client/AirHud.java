package com.gonk.atlas.client;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.backpack.ClientAir;

import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.FluidTags;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;

// The dive meter (#71): while a player with a backpack air tank is under water and the tank is not
// full, a thin blue bar over the air bubbles shows what is left in it.
public final class AirHud {
    private AirHud() {
    }

    public static void register(RegisterGuiLayersEvent e) {
        e.registerAbove(VanillaGuiLayers.AIR_LEVEL, ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "air_tank"),
                AirHud::render);
    }

    private static void render(GuiGraphics gg, DeltaTracker delta) {
        final Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.options.hideGui || !ClientAir.fitted()
                || !mc.player.isEyeInFluid(FluidTags.WATER) || ClientAir.ticks() >= ClientAir.CAPACITY
                || mc.gameMode == null || !mc.gameMode.canHurtPlayer()) {
            return;
        }
        final int right = gg.guiWidth() / 2 + 91;
        final int y = gg.guiHeight() - mc.gui.rightHeight + 6;
        final int width = 81;
        gg.fill(right - width - 1, y - 1, right + 1, y + 3, 0xC0101820);
        gg.fill(right - width, y, right - width + Math.round(width * ClientAir.share()), y + 2, 0xFF3FA9E0);
        mc.gui.rightHeight += 5;
    }
}
