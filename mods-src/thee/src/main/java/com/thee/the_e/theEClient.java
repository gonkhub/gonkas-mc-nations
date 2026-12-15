package com.thee.the_e;

import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

// This class will not load on dedicated servers. Accessing client side code from here is safe.
@Mod(value = theE.MODID, dist = Dist.CLIENT)
// You can use EventBusSubscriber to automatically register all static methods in the class annotated with @SubscribeEvent
@EventBusSubscriber(modid = theE.MODID, value = Dist.CLIENT)
public class theEClient {
    public theEClient(ModContainer container) {
        // Allows NeoForge to create a config screen for this mod's configs.
        // The config screen is accessed by going to the Mods screen > clicking on your mod > clicking on config.
        // Do not forget to add translations for your config options to the en_us.json file.
        container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
        // Nation territories drawn on (and drawn ON) Xaero's World Map. Guarded inside.
        com.thee.the_e.client.XaeroIntegration.initTerritoryLayer();
        // Fair and frontier-camp rings belong to one server: without this they carried over into
        // the next server or world joined in the same game.
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(
                (net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut out) -> {
                    com.thee.the_e.client.ClientFestivals.accept(java.util.List.of());
                    com.thee.the_e.client.ClientFrontierCamps.accept(java.util.List.of());
                });
        // The development client's probe (runClient -Pxaero); never on in a player's game.
        if (Boolean.getBoolean("thee.probe")) {
            net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(com.thee.the_e.client.DevProbe::onTick);
        }
    }

    @SubscribeEvent
    static void onClientSetup(FMLClientSetupEvent event) {
        // Some client setup code
        theE.LOGGER.info("HELLO FROM CLIENT SETUP");
        theE.LOGGER.info("MINECRAFT NAME >> {}", Minecraft.getInstance().getUser().getName());
    }
}
