package com.thee.the_e.sculk.client;

import com.thee.the_e.sculk.Hush;
import com.thee.the_e.theE;

import net.minecraft.util.FastColor;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;

// The Hush Draught wears vanilla's potion bottle with its liquid (layer 0) tinted.
@EventBusSubscriber(modid = theE.MODID, value = Dist.CLIENT)
public final class SculkClient {

    private SculkClient() {
    }

    @SubscribeEvent
    public static void onItemColors(RegisterColorHandlersEvent.Item event) {
        final int hush = FastColor.ARGB32.opaque(Hush.COLOR);
        event.register((stack, layer) -> layer == 0 ? hush : -1, Hush.DRAUGHT.get());
    }
}
