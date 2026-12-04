package com.gonk.atlas.content;

import java.util.List;

import com.gonk.atlas.Atlas;

import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SmithingTemplateItem;
import net.minecraft.world.item.component.CustomData;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

// Deep Chitin gear (#71): what the chitin mined from the deep floor is for, besides hull blocks.
//
//   Chitin Upgrade        a smithing template, found in trench hoards and copied with chitin
//   Chitin Trident        a trident upgraded on the smithing table (template + trident + Deep
//                         Chitin). Still a minecraft:trident, so it keeps its enchantments, name
//                         and wear; the recipe's result adds the chitin mark (custom data
//                         CHITIN_TAG), 12 melee damage, 1,000 durability and its name. Thrown, it
//                         hits for TRIDENT_THROWN instead of 8 (ThrownTridentMixin); held, it shows
//                         a chitin texture (ChitinTridentRenderMixin)
//   Chitin Arrow          goes through PIERCE mobs and ignores armor (ChitinArrow)
//   Chitin Bait           Tide bait (data/atlas/bait), one used per catch: much more fishing luck,
//                         so rarer fish and more crates; only with Tide
//   Air Tank Upgrade      Traveler's Backpack upgrade: about 45 seconds of air underwater, refilled
//                         in the open (atlas.backpack); only with Traveler's Backpack
public final class ChitinGear {
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(Atlas.MODID);
    public static final DeferredRegister<EntityType<?>> ENTITIES = DeferredRegister.create(Registries.ENTITY_TYPE,
            Atlas.MODID);

    public static final String CHITIN_TAG = "atlas_chitin";
    public static final float TRIDENT_THROWN = 12.0f;

    public static final ResourceKey<DamageType> CHITIN_ARROW_DAMAGE = ResourceKey.create(Registries.DAMAGE_TYPE,
            ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "chitin_arrow"));

    public static final DeferredItem<SmithingTemplateItem> CHITIN_UPGRADE = ITEMS.register(
            "chitin_upgrade_smithing_template", ChitinGear::template);
    public static final DeferredItem<ChitinArrowItem> CHITIN_ARROW = ITEMS.register("chitin_arrow",
            () -> new ChitinArrowItem(new Item.Properties()));
    public static final DeferredItem<Item> CHITIN_BAIT = ModList.get().isLoaded("tide")
            ? ITEMS.registerSimpleItem("chitin_bait") : null;
    public static final DeferredItem<? extends Item> AIR_TANK_UPGRADE = ModList.get().isLoaded("travelersbackpack")
            ? com.gonk.atlas.backpack.AirTank.register(ITEMS) : null;

    public static final DeferredHolder<EntityType<?>, EntityType<ChitinArrow>> CHITIN_ARROW_ENTITY = ENTITIES.register(
            "chitin_arrow", () -> EntityType.Builder.<ChitinArrow>of(ChitinArrow::new, MobCategory.MISC)
                    .sized(0.5f, 0.5f).eyeHeight(0.13f).clientTrackingRange(4).updateInterval(20)
                    .build("chitin_arrow"));

    private ChitinGear() {
    }

    public static void register(IEventBus modBus) {
        ITEMS.register(modBus);
        ENTITIES.register(modBus);
        modBus.addListener(ChitinGear::tabs);
        if (AIR_TANK_UPGRADE != null) {
            com.gonk.atlas.backpack.AirTank.init();
        }
    }

    // A trident the chitin upgrade went into.
    public static boolean isChitin(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        final CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        return data != null && data.contains(CHITIN_TAG);
    }

    private static SmithingTemplateItem template() {
        final ChatFormatting desc = ChatFormatting.BLUE;
        return new SmithingTemplateItem(
                Component.translatable("item.atlas.chitin_upgrade.applies_to").withStyle(desc),
                Component.translatable("item.atlas.chitin_upgrade.ingredients").withStyle(desc),
                Component.translatable("upgrade.atlas.chitin_upgrade").withStyle(ChatFormatting.GRAY),
                Component.translatable("item.atlas.chitin_upgrade.base_slot"),
                Component.translatable("item.atlas.chitin_upgrade.additions_slot"),
                List.of(ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "item/empty_slot_trident")),
                List.of(ResourceLocation.withDefaultNamespace("item/empty_slot_ingot")));
    }

    private static void tabs(BuildCreativeModeTabContentsEvent e) {
        if (e.getTabKey() == CreativeModeTabs.INGREDIENTS) {
            e.accept(CHITIN_UPGRADE.get());
        } else if (e.getTabKey() == CreativeModeTabs.COMBAT) {
            e.accept(CHITIN_ARROW.get());
        } else if (e.getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES) {
            if (CHITIN_BAIT != null) {
                e.accept(CHITIN_BAIT.get());
            }
            if (AIR_TANK_UPGRADE != null) {
                e.accept(AIR_TANK_UPGRADE.get());
            }
        }
    }
}
