package com.thee.the_e.caravan.presence;

import com.thee.the_e.theE;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

// Registration for the caravan's visible crew.
//
// MobCategory.MISC on purpose: the porter must never be a candidate for natural spawning,
// mob-cap accounting or any of the despawn passes that act on living categories. The only
// thing that may create one is CaravanPresence, from a record that says a caravan is there.
public final class CaravanPorters {
    public static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
            DeferredRegister.create(Registries.ENTITY_TYPE, theE.MODID);

    public static final DeferredHolder<EntityType<?>, EntityType<CaravanPorter>> PORTER =
            ENTITY_TYPES.register("caravan_porter", () -> EntityType.Builder
                    .<CaravanPorter>of(CaravanPorter::new, MobCategory.MISC)
                    .sized(0.6F, 1.95F)
                    // Short tracking range: a caravan is only ever materialised when
                    // somebody is already close, so paying to track it from 80 blocks would
                    // be paying for a case that cannot happen.
                    .clientTrackingRange(8)
                    .updateInterval(3)
                    .build("caravan_porter"));

    private CaravanPorters() {
    }

    public static void registerAttributes(EntityAttributeCreationEvent event) {
        event.put(PORTER.get(), CaravanPorter.createAttributes().build());
    }
}
