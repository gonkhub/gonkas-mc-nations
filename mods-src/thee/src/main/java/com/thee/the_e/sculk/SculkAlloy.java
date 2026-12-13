package com.thee.the_e.sculk;

import java.util.EnumMap;
import java.util.List;

import com.thee.the_e.theE;

import net.minecraft.Util;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ArmorMaterial;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.HoeItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.PickaxeItem;
import net.minecraft.world.item.ShovelItem;
import net.minecraft.world.item.SmithingTemplateItem;
import net.minecraft.world.item.SwordItem;
import net.minecraft.world.item.Tier;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.world.item.crafting.Ingredient;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.SimpleTier;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

// SCULK ALLOY: THE TIER ABOVE NETHERITE (thee 1.72.0, gonkhub/gonkas-mc-nations#118).
//
// The user's ruling, 2026-12-13: Sculk Crystals make an alloy, and it must be "consistent with
// netherite. Anything that can be upgraded into a netherite tier item, like from a diamond tier
// with smithing templates and such, the exact same system needs to be extended to sculk alloy.
// So netherite items can be smithing table upgraded into sculk items."
//
// So, exactly netherite's shape one step up:
//   - the INGOT is made from a netherite ingot and Sculk Crystals (recipe/sculk_alloy_ingot);
//   - the SCULK UPGRADE SMITHING TEMPLATE is a netherite template fed crystals, and copies
//     itself the way netherite's does (seven diamonds and a block of the place it comes from);
//   - every netherite tool and armour piece + template + ingot at a smithing table = its Sculk
//     version, keeping its enchantments, as the netherite upgrade keeps them.
//
// This class is VANILLA'S NINE. Modded netherite gear (Farmer's Delight's knife, Create's
// backtank and diving gear, the jetpack, Travelers' Backpack and the rest) are each a class of
// their own mod and get their Sculk versions one mod at a time. Silent Gear's netherite is a
// coating, and the alloy is a coating there too (data/thee/silentgear_materials).
//
// THE LOOK IS NETHERITE'S, TINTED, not new art: the item models point at vanilla's netherite
// textures with a tint (sculk/client/SculkAlloyClient), and the armour is drawn from vanilla's
// netherite armour texture as a DYEABLE layer, coloured by the DyedItemColor every piece is
// born with. Nothing here makes the armour dyeable by players: it is not in #minecraft:dyeable.
//
// STATS ARE PLACEHOLDERS, a step over netherite everywhere: +1 attack, more durability, more
// toughness and knockback resistance, better enchanting. Fire-proof, like netherite.
public final class SculkAlloy {

    // The teal every Sculk Alloy item is tinted, multiplied over netherite's own greys.
    public static final int TINT = 0x6FE3EA;

    public static final Tier TIER = new SimpleTier(BlockTags.INCORRECT_FOR_NETHERITE_TOOL,
            2_600, 10.0F, 5.0F, 18, () -> Ingredient.of(SculkAlloy.INGOT.get()));

    private static final DeferredRegister<ArmorMaterial> ARMOR_MATERIALS =
            DeferredRegister.create(Registries.ARMOR_MATERIAL, theE.MODID);

    public static final DeferredHolder<ArmorMaterial, ArmorMaterial> ARMOR = ARMOR_MATERIALS.register("sculk_alloy",
            () -> new ArmorMaterial(Util.make(new EnumMap<>(ArmorItem.Type.class), map -> {
                map.put(ArmorItem.Type.BOOTS, 3);
                map.put(ArmorItem.Type.LEGGINGS, 6);
                map.put(ArmorItem.Type.CHESTPLATE, 8);
                map.put(ArmorItem.Type.HELMET, 3);
                map.put(ArmorItem.Type.BODY, 11);
            }), 18, SoundEvents.ARMOR_EQUIP_NETHERITE, () -> Ingredient.of(SculkAlloy.INGOT.get()),
                    // Vanilla's netherite texture, drawn dyeable so the piece's colour tints it.
                    List.of(new ArmorMaterial.Layer(ResourceLocation.withDefaultNamespace("netherite"), "", true)),
                    4.0F, 0.15F));

    // Netherite is 37.
    private static final int ARMOR_DURABILITY = 42;

    public static final DeferredItem<Item> INGOT = theE.ITEMS.registerItem("sculk_alloy_ingot", Item::new,
            new Item.Properties().fireResistant());

    public static final DeferredItem<SmithingTemplateItem> TEMPLATE = theE.ITEMS.register("sculk_upgrade_smithing_template",
            SculkAlloy::template);

    public static final DeferredItem<SwordItem> SWORD = theE.ITEMS.register("sculk_alloy_sword",
            () -> new SwordItem(TIER, tool().attributes(SwordItem.createAttributes(TIER, 3, -2.4F))));
    public static final DeferredItem<PickaxeItem> PICKAXE = theE.ITEMS.register("sculk_alloy_pickaxe",
            () -> new PickaxeItem(TIER, tool().attributes(PickaxeItem.createAttributes(TIER, 1.0F, -2.8F))));
    public static final DeferredItem<AxeItem> AXE = theE.ITEMS.register("sculk_alloy_axe",
            () -> new AxeItem(TIER, tool().attributes(AxeItem.createAttributes(TIER, 5.0F, -3.0F))));
    public static final DeferredItem<ShovelItem> SHOVEL = theE.ITEMS.register("sculk_alloy_shovel",
            () -> new ShovelItem(TIER, tool().attributes(ShovelItem.createAttributes(TIER, 1.5F, -3.0F))));
    public static final DeferredItem<HoeItem> HOE = theE.ITEMS.register("sculk_alloy_hoe",
            () -> new HoeItem(TIER, tool().attributes(HoeItem.createAttributes(TIER, -5.0F, 0.0F))));

    public static final DeferredItem<ArmorItem> HELMET = armor("sculk_alloy_helmet", ArmorItem.Type.HELMET);
    public static final DeferredItem<ArmorItem> CHESTPLATE = armor("sculk_alloy_chestplate", ArmorItem.Type.CHESTPLATE);
    public static final DeferredItem<ArmorItem> LEGGINGS = armor("sculk_alloy_leggings", ArmorItem.Type.LEGGINGS);
    public static final DeferredItem<ArmorItem> BOOTS = armor("sculk_alloy_boots", ArmorItem.Type.BOOTS);

    public static final List<DeferredItem<? extends Item>> TOOLS = List.of(SWORD, PICKAXE, AXE, SHOVEL, HOE);
    public static final List<DeferredItem<ArmorItem>> ARMOR_PIECES = List.of(HELMET, CHESTPLATE, LEGGINGS, BOOTS);

    private SculkAlloy() {
    }

    public static void init(IEventBus modEventBus) {
        ARMOR_MATERIALS.register(modEventBus);
        modEventBus.addListener(SculkAlloy::addToCreativeTab);
    }

    private static Item.Properties tool() {
        return new Item.Properties().fireResistant();
    }

    private static DeferredItem<ArmorItem> armor(String name, ArmorItem.Type type) {
        return theE.ITEMS.register(name, () -> new ArmorItem(ARMOR, type, new Item.Properties().fireResistant()
                .durability(type.getDurability(ARMOR_DURABILITY))
                .component(DataComponents.DYED_COLOR, new DyedItemColor(TINT, false))));
    }

    // Worded as vanilla words the netherite template, with its own name.
    private static SmithingTemplateItem template() {
        return new SmithingTemplateItem(
                Component.translatable("item.thee.sculk_upgrade_smithing_template.applies_to")
                        .withStyle(net.minecraft.ChatFormatting.BLUE),
                Component.translatable("item.thee.sculk_upgrade_smithing_template.ingredients")
                        .withStyle(net.minecraft.ChatFormatting.BLUE),
                Component.translatable("upgrade.thee.sculk_upgrade").withStyle(net.minecraft.ChatFormatting.GRAY),
                Component.translatable("item.thee.sculk_upgrade_smithing_template.base_slot_description"),
                Component.translatable("item.thee.sculk_upgrade_smithing_template.additions_slot_description"),
                List.of(empty("helmet"), empty("sword"), empty("chestplate"), empty("pickaxe"), empty("leggings"),
                        empty("axe"), empty("boots"), empty("hoe"), empty("shovel")),
                List.of(empty("ingot")));
    }

    private static ResourceLocation empty(String what) {
        return ResourceLocation.withDefaultNamespace("item/empty_" + (what.equals("helmet") || what.equals("chestplate")
                || what.equals("leggings") || what.equals("boots") ? "armor_slot_" : "slot_") + what);
    }

    private static void addToCreativeTab(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.INGREDIENTS) {
            event.accept(INGOT);
            event.accept(TEMPLATE);
        } else if (event.getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES) {
            event.accept(SHOVEL);
            event.accept(PICKAXE);
            event.accept(AXE);
            event.accept(HOE);
        } else if (event.getTabKey() == CreativeModeTabs.COMBAT) {
            event.accept(SWORD);
            event.accept(AXE);
            event.accept(HELMET);
            event.accept(CHESTPLATE);
            event.accept(LEGGINGS);
            event.accept(BOOTS);
        }
    }
}
