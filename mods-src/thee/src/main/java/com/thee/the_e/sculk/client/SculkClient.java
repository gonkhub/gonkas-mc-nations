package com.thee.the_e.sculk.client;

import com.thee.the_e.sculk.Hush;
import com.thee.the_e.sculk.SculkAlloy;
import com.thee.the_e.theE;

import net.minecraft.util.FastColor;
import net.minecraft.world.item.Item;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterColorHandlersEvent;

// The Sculk Alloy items wear vanilla's netherite textures, tinted (see SculkAlloy), and the Hush
// Draught wears the potion bottle with its liquid tinted. Layer 0 is the tinted one in every
// model under assets/thee/models/item that names a "tintindex".
@EventBusSubscriber(modid = theE.MODID, value = Dist.CLIENT)
public final class SculkClient {

    private SculkClient() {
    }

    @SubscribeEvent
    public static void onItemColors(RegisterColorHandlersEvent.Item event) {
        final int alloy = FastColor.ARGB32.opaque(SculkAlloy.TINT);
        final java.util.List<Item> items = new java.util.ArrayList<>();
        items.add(SculkAlloy.INGOT.get());
        items.add(SculkAlloy.TEMPLATE.get());
        SculkAlloy.TOOLS.forEach(item -> items.add(item.get()));
        SculkAlloy.ARMOR_PIECES.forEach(item -> items.add(item.get()));
        event.register((stack, layer) -> layer == 0 ? alloy : -1, items.toArray(Item[]::new));
        final int hush = FastColor.ARGB32.opaque(Hush.COLOR);
        event.register((stack, layer) -> layer == 0 ? hush : -1, Hush.DRAUGHT.get());
    }
}
