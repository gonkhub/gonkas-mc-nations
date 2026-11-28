package com.gonk.omnifix.support.filter;

import java.util.List;

import com.fishguy129.apokinetics.config.AKConfig;
import com.fishguy129.apokinetics.content.rotation.GemRotation;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.simibubi.create.content.logistics.item.filter.attribute.ItemAttribute;
import com.simibubi.create.content.logistics.item.filter.attribute.ItemAttributeType;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

/**
 * Create attribute filter entry that matches an Apokinetics gem which has finished every Rotation
 * level -- Level 100 on the pack's default thresholds, or whatever
 * {@code rotation.levelThresholds} in apokinetics-server.toml ends at.
 *
 * <p>Modelled on Create's own {@code SingletonItemAttribute}, but with its own translation key so
 * the wording lives in omnifix's language file instead of Create's namespace. Create's
 * {@code format} default resolves keys against {@code create.}, which is why {@link #format(boolean)}
 * is overridden rather than left to {@link #getTranslationKey()}.
 */
public final class FullyChargedGemAttribute implements ItemAttribute {
   /** Create-relative key, kept for any caller that reads it directly. */
   private static final String TRANSLATION_KEY = "item_attributes.fully_charged";

   /** The key actually rendered by {@link #format(boolean)}. */
   private static final String LANG_KEY = "omnifix." + TRANSLATION_KEY;

   private final Type type;

   private FullyChargedGemAttribute(Type type) {
      this.type = type;
   }

   @Override
   public boolean appliesTo(ItemStack stack, Level level) {
      if (stack.isEmpty())
         return false;

      // The level thresholds are a server config value. Attribute filters are read from screens and
      // from block entities, both of which can tick for a moment after NeoForge has unloaded the
      // config on disconnect, and ModConfigSpec.get() throws there.
      if (!AKConfig.SERVER_SPEC.isLoaded())
         return false;

      // maximumRotation() is the sum of every level's requirement, so isAtMaximum means all levels
      // are complete. A config with no thresholds leaves the maximum at zero, which would otherwise
      // match every item in the game.
      return GemRotation.maximumRotation() > 0 && GemRotation.isAtMaximum(stack);
   }

   @Override
   public ItemAttributeType getType() {
      return type;
   }

   @Override
   public String getTranslationKey() {
      return TRANSLATION_KEY;
   }

   @Override
   public MutableComponent format(boolean inverted) {
      return Component.translatable(inverted ? LANG_KEY + ".inverted" : LANG_KEY);
   }

   /** Registry entry. Holds the single attribute instance the filter stores and syncs. */
   public static final class Type implements ItemAttributeType {
      private final FullyChargedGemAttribute attribute = new FullyChargedGemAttribute(this);

      @Override
      public ItemAttribute createAttribute() {
         return attribute;
      }

      @Override
      public List<ItemAttribute> getAllAttributes(ItemStack stack, Level level) {
         return attribute.appliesTo(stack, level) ? List.of(attribute) : List.of();
      }

      @Override
      public MapCodec<? extends ItemAttribute> codec() {
         return Codec.unit(attribute).fieldOf("value");
      }

      @Override
      public StreamCodec<? super RegistryFriendlyByteBuf, ? extends ItemAttribute> streamCodec() {
         return StreamCodec.unit(attribute);
      }
   }
}
