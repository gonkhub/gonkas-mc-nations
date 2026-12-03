package com.gonk.atlas.client;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.ClientAtlas;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.common.NeoForge;

public final class AtlasClient {
    private AtlasClient() {
    }

    public static void init(IEventBus modBus) {
        modBus.addListener(AtlasClient::onSetup);
        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut e) -> {
            ClientAtlas.clear();
            com.gonk.atlas.effects.ClientRegion.clear();
        });
        NeoForge.EVENT_BUS.addListener(RegionFog::onFog);
        NeoForge.EVENT_BUS.addListener(RegionFog::onColour);
        // Atmosphere (#59): after the hazard fog and depth darkening, so it recolours their result.
        NeoForge.EVENT_BUS.addListener(net.neoforged.bus.api.EventPriority.LOW, Atmosphere::onColour);
        NeoForge.EVENT_BUS.addListener(Atmosphere::onTick);
    }

    private static void onSetup(FMLClientSetupEvent event) {
        if (ModList.get().isLoaded("xaeroworldmap")) {
            XaeroAtlasLayer.init();
        } else {
            Atlas.LOGGER.info("[atlas] Xaero's World Map not installed - no region map layer");
        }
    }
}
