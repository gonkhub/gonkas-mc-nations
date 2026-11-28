package com.thee.the_e.caravan.presence.client;

import com.thee.the_e.caravan.presence.CaravanPorters;
import com.thee.the_e.theE;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;

// Client wiring for the caravan crew. Its own class next to the renderer, same reasoning as
// BrokerClientEvents: one feature, one place, nothing else tangled into it.
//
// An entity type with no renderer registered crashes the client the first time one comes
// into view, so this is not optional decoration - it is the other half of registering the
// entity at all.
@EventBusSubscriber(modid = theE.MODID, value = Dist.CLIENT)
public final class CaravanClientEvents {
    private CaravanClientEvents() {
    }

    @SubscribeEvent
    static void onRegisterRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerEntityRenderer(CaravanPorters.PORTER.get(), CaravanPorterRenderer::new);
    }
}
