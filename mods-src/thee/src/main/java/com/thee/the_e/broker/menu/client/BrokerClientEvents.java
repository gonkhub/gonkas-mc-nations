package com.thee.the_e.broker.menu.client;

import com.simibubi.create.foundation.blockEntity.renderer.SmartBlockEntityRenderer;

import com.thee.the_e.broker.MechanicalBrokers;
import com.thee.the_e.broker.menu.BrokerMenus;
import com.thee.the_e.theE;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;

// Client wiring for the Mechanical Broker. One line of it, kept in its own class next to the
// screen rather than folded into MarketClientEvents so the two features stay separable —
// MarketClientEvents also owns an inventory-screen button and a packet listener, none of
// which the Broker has anything to do with.
@EventBusSubscriber(modid = theE.MODID, value = Dist.CLIENT)
public final class BrokerClientEvents {
    private BrokerClientEvents() {
    }

    @SubscribeEvent
    static void onRegisterScreens(RegisterMenuScreensEvent event) {
        event.register(BrokerMenus.MECHANICAL_BROKER.get(), BrokerScreen::new);
    }

    // What draws the filter slot on the block face, and the chosen item inside it.
    //
    // Reported from play as "the selected item is not displayed in the slot on the broker",
    // and the cause is a step that is easy to miss because the filter WORKS without it: the
    // FilteringBehaviour is server-side state and setting it needs no renderer at all, so the
    // block accepts a filter, obeys it, and shows nothing. Create draws the value box from
    // SmartBlockEntityRenderer.renderSafe, which calls FilteringRenderer.renderOnBlockEntity —
    // and a block entity with no registered renderer never reaches it.
    //
    // SmartBlockEntityRenderer directly, not KineticBlockEntityRenderer, even though this is a
    // kinetic block. KineticBlockEntityRenderer extends SafeBlockEntityRenderer rather than the
    // Smart one, so it does NOT draw value boxes — and what it does do is spin the rendered
    // block model, which for a solid casing whose shaft ends are painted on as flat texture
    // would rotate the whole brass cube. A separately modelled, genuinely rotating shaft is a
    // model change, not a renderer change; see the block's own header.
    @SubscribeEvent
    static void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(MechanicalBrokers.BLOCK_ENTITY_TYPE.get(),
                SmartBlockEntityRenderer::new);
    }
}
