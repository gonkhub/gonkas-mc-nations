package com.gonk.atlas.content;

import com.gonk.atlas.Atlas;

import net.minecraft.core.registries.Registries;
import net.minecraft.util.valueproviders.UniformInt;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.DropExperienceBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

// Atlas's own blocks and items, all from the deep ocean (#59).
//
//   Deep Chitin Ore        seafloor deposits where the water is deeper than a stone hull holds
//                          (ChitinDepositFeature); drops Deep Chitin
//   Reinforced Hull Plate  8 iron ingots around a Deep Chitin -> 4. Chitin is light and very hard:
//                          a quarter of a normal block's weight on a Sable vehicle
//                          (data/atlas/physics_block_properties), blast resistance like obsidian,
//                          Big Cannons armour above iron (data/atlas/block_armor), and no crush
//                          depth (effects.HullTiers)
//   Reinforced Glass       8 glass around a Deep Chitin -> 8. Windows as tough and light as the
//                          hull plate; drops itself
//   Abyssal Lamp           a full-brightness light as tough and light as the hull plate, for the
//                          dark the deep water now has
//   Trawl Net              catches from the water a vehicle sails through (TrawlNet)
public final class OceanContent {
    public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(Atlas.MODID);
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(Atlas.MODID);
    public static final DeferredRegister<Feature<?>> FEATURES = DeferredRegister.create(Registries.FEATURE, Atlas.MODID);
    public static final DeferredRegister<net.minecraft.world.level.block.entity.BlockEntityType<?>> BLOCK_ENTITIES =
            DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, Atlas.MODID);

    public static final DeferredBlock<Block> DEEP_CHITIN_ORE = BLOCKS.register("deep_chitin_ore",
            () -> new DropExperienceBlock(UniformInt.of(2, 5), BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_CYAN).strength(4.5f, 6.0f).requiresCorrectToolForDrops()
                    .sound(SoundType.DEEPSLATE)));
    // Nine Deep Chitin as a block (#89): storage, and what a hull plate is forged from.
    public static final DeferredBlock<Block> CHITIN_BLOCK = BLOCKS.register("chitin_block",
            () -> new Block(BlockBehaviour.Properties.of().mapColor(MapColor.COLOR_CYAN)
                    .strength(5.0f, 6.0f).requiresCorrectToolForDrops().sound(SoundType.DEEPSLATE)));
    public static final DeferredBlock<Block> REINFORCED_HULL_PLATE = BLOCKS.register("reinforced_hull_plate",
            () -> new Block(BlockBehaviour.Properties.of().mapColor(MapColor.WARPED_STEM)
                    .strength(6.0f, 1200.0f).requiresCorrectToolForDrops().sound(SoundType.METAL)));
    public static final DeferredBlock<Block> REINFORCED_GLASS = BLOCKS.register("reinforced_glass",
            () -> new net.minecraft.world.level.block.TransparentBlock(BlockBehaviour.Properties
                    .ofFullCopy(net.minecraft.world.level.block.Blocks.GLASS).mapColor(MapColor.COLOR_CYAN)
                    .strength(6.0f, 1200.0f).requiresCorrectToolForDrops()));
    public static final DeferredBlock<Block> ABYSSAL_LAMP = BLOCKS.register("abyssal_lamp",
            () -> new Block(BlockBehaviour.Properties.of().mapColor(MapColor.COLOR_CYAN).strength(6.0f, 1200.0f)
                    .requiresCorrectToolForDrops().sound(SoundType.GLASS).lightLevel(s -> 15)));
    public static final DeferredBlock<TrawlNetBlock> TRAWL_NET = BLOCKS.register("trawl_net",
            () -> new TrawlNetBlock(BlockBehaviour.Properties.of().mapColor(MapColor.WOOL)
                    .strength(1.0f).sound(SoundType.WOOL).noOcclusion()));

    public static final DeferredItem<Item> DEEP_CHITIN = ITEMS.registerSimpleItem("deep_chitin");
    public static final DeferredItem<BlockItem> DEEP_CHITIN_ORE_ITEM = ITEMS.registerSimpleBlockItem(DEEP_CHITIN_ORE);
    public static final DeferredItem<BlockItem> CHITIN_BLOCK_ITEM = ITEMS.registerSimpleBlockItem(CHITIN_BLOCK);
    public static final DeferredItem<BlockItem> REINFORCED_HULL_PLATE_ITEM =
            ITEMS.registerSimpleBlockItem(REINFORCED_HULL_PLATE);
    public static final DeferredItem<BlockItem> REINFORCED_GLASS_ITEM = ITEMS.registerSimpleBlockItem(REINFORCED_GLASS);
    public static final DeferredItem<BlockItem> ABYSSAL_LAMP_ITEM = ITEMS.registerSimpleBlockItem(ABYSSAL_LAMP);
    public static final DeferredItem<BlockItem> TRAWL_NET_ITEM = ITEMS.registerSimpleBlockItem(TRAWL_NET);
    // A rare catch that opens into a map to a cache farther out (#127, MessageBottles).
    public static final DeferredItem<MessageBottles.BottleItem> MESSAGE_BOTTLE = ITEMS.register("message_bottle",
            () -> new MessageBottles.BottleItem(new Item.Properties().stacksTo(16)
                    .rarity(net.minecraft.world.item.Rarity.UNCOMMON)));

    public static final DeferredHolder<Feature<?>, ChitinDepositFeature> CHITIN_DEPOSIT = FEATURES.register(
            "chitin_deposit", () -> new ChitinDepositFeature(NoneFeatureConfiguration.CODEC));
    // Chitin mounds on the floor of the Abyssal Chasm (#89).
    public static final DeferredHolder<Feature<?>, ChasmChitinFeature> CHITIN_CHASM_DEPOSIT = FEATURES.register(
            "chitin_chasm_deposit", () -> new ChasmChitinFeature(NoneFeatureConfiguration.CODEC));
    public static final DeferredHolder<Feature<?>, TrenchFeature> TRENCH_SPOILS = FEATURES.register(
            "trench_spoils", () -> new TrenchFeature(NoneFeatureConfiguration.CODEC));

    public static final DeferredHolder<net.minecraft.world.level.block.entity.BlockEntityType<?>,
            net.minecraft.world.level.block.entity.BlockEntityType<TrawlNetBlockEntity>> TRAWL_NET_ENTITY =
            BLOCK_ENTITIES.register("trawl_net", () -> net.minecraft.world.level.block.entity.BlockEntityType.Builder
                    .of(TrawlNetBlockEntity::new, TRAWL_NET.get()).build(null));

    private OceanContent() {
    }

    public static void register(IEventBus modBus) {
        BLOCKS.register(modBus);
        ITEMS.register(modBus);
        FEATURES.register(modBus);
        BLOCK_ENTITIES.register(modBus);
        modBus.addListener(OceanContent::tabs);
        modBus.addListener(TrawlNetBlockEntity::capabilities);
    }

    private static void tabs(BuildCreativeModeTabContentsEvent e) {
        if (e.getTabKey() == CreativeModeTabs.NATURAL_BLOCKS) {
            e.accept(DEEP_CHITIN_ORE_ITEM.get());
        } else if (e.getTabKey() == CreativeModeTabs.INGREDIENTS) {
            e.accept(DEEP_CHITIN.get());
        } else if (e.getTabKey() == CreativeModeTabs.BUILDING_BLOCKS) {
            e.accept(CHITIN_BLOCK_ITEM.get());
            e.accept(REINFORCED_HULL_PLATE_ITEM.get());
            e.accept(REINFORCED_GLASS_ITEM.get());
        } else if (e.getTabKey() == CreativeModeTabs.FUNCTIONAL_BLOCKS) {
            e.accept(TRAWL_NET_ITEM.get());
            e.accept(ABYSSAL_LAMP_ITEM.get());
        } else if (e.getTabKey() == CreativeModeTabs.TOOLS_AND_UTILITIES) {
            e.accept(MESSAGE_BOTTLE.get());
        }
    }
}
