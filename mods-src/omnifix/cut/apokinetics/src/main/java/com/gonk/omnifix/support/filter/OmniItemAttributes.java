package com.gonk.omnifix.support.filter;

import com.gonk.omnifix.OmniFix;
import com.simibubi.create.api.registry.CreateRegistries;
import com.simibubi.create.content.logistics.item.filter.attribute.ItemAttributeType;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.registries.DeferredRegister;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Registers omnifix's additions to Create's {@code create:item_attribute_type} registry. */
public final class OmniItemAttributes {
   private static final Logger LOGGER = LoggerFactory.getLogger("omnifix");

   private static final String APOKINETICS = "apokinetics";

   private static final DeferredRegister<ItemAttributeType> ITEM_ATTRIBUTE_TYPES =
      DeferredRegister.create(CreateRegistries.ITEM_ATTRIBUTE_TYPE, OmniFix.MOD_ID);

   private OmniItemAttributes() {}

   public static void register(IEventBus modEventBus) {
      // Apokinetics is an optional dependency: everything below touches its classes, so nothing here
      // may load when it is absent from the pack.
      if (!ModList.get().isLoaded(APOKINETICS)) {
         LOGGER.info("Apokinetics is not installed, skipping the 'is fully charged' attribute filter.");
         return;
      }

      ITEM_ATTRIBUTE_TYPES.register("fully_charged", FullyChargedGemAttribute.Type::new);
      ITEM_ATTRIBUTE_TYPES.register(modEventBus);
   }
}
