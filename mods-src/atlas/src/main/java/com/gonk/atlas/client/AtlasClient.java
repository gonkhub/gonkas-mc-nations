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
        // Deep Chitin gear (#71): the chitin arrow's renderer and the backpack air tank's dive meter.
        modBus.addListener((net.neoforged.neoforge.client.event.EntityRenderersEvent.RegisterRenderers e) ->
                e.registerEntityRenderer(com.gonk.atlas.content.ChitinGear.CHITIN_ARROW_ENTITY.get(),
                        ChitinArrowRenderer::new));
        modBus.addListener(AirHud::register);
        // Ocean currents (#101): foam on the water, and the push on a vanilla boat.
        modBus.addListener(CurrentsClient::onProviders);
        NeoForge.EVENT_BUS.addListener(CurrentsClient::onTick);
        // Connected textures on the hull plate and reinforced glass (#78): Create's CT model.
        if (ModList.get().isLoaded("create")) {
            HullConnectedTextures.init();
        }
        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut e) -> {
            ClientAtlas.clear();
            com.gonk.atlas.effects.ClientRegion.clear();
        });
        // Fog (#102): drawn the way particles are, so shaders and Distant Horizons show it.
        NeoForge.EVENT_BUS.addListener(FogBank::onTick);
        NeoForge.EVENT_BUS.addListener(FogBank::onRender);
        if (System.getProperty("atlas.probe") != null) {
            NeoForge.EVENT_BUS.addListener(DevProbe::onTick);
        }
        NeoForge.EVENT_BUS.addListener(RegionFog::onFog);
        NeoForge.EVENT_BUS.addListener(RegionFog::onColour);
        // Atmosphere (#59): after the hazard fog and depth darkening, so it recolours their result.
        NeoForge.EVENT_BUS.addListener(net.neoforged.bus.api.EventPriority.LOW, Atmosphere::onColour);
        NeoForge.EVENT_BUS.addListener(Atmosphere::onTick);
    }

    private static void onSetup(FMLClientSetupEvent event) {
        if (ModList.get().isLoaded("create")) {
            event.enqueueWork(HullConnectedTextures::setup);
        }
        if (ModList.get().isLoaded("travelersbackpack")) {
            com.gonk.atlas.backpack.AirTankWidget.install();
        }
        if (ModList.get().isLoaded("xaeroworldmap")) {
            XaeroAtlasLayer.init();
        } else {
            Atlas.LOGGER.info("[atlas] Xaero's World Map not installed - no region map layer");
        }
    }
}
