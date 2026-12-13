package com.thee.the_e.sculk;

import com.thee.the_e.market.MarketData;
import com.thee.the_e.theE;

import it.unimi.dsi.fastutil.HashCommon;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.util.valueproviders.UniformInt;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DropExperienceBlock;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredItem;

// WHAT A DEAD CITY LEAVES IN THE GROUND (thee 1.72.0, gonkhub/gonkas-mc-nations#118).
//
// The user's ruling, 2026-12-12: the Sculk's reward material is MINED WHERE SCULK RECEDED. When a
// Heart dies and its sculk goes back, the ground it held leaves deposits to dig up. Not a drop at
// the Heart, and not both.
//
// So SculkRecession, putting a sculk block back as grass or stone, puts a Sculk Deposit there
// instead for about one block in `sculk_terrain.deposit_one_in`. Mined with an iron pickaxe or
// better it gives Sculk Crystals, more with Fortune, and the block itself with Silk Touch.
//
// WHICH BLOCK is decided by the world seed and the position alone, never by chance on the day: the
// same sculk in the same world leaves the same deposits whenever it goes back and whoever is
// standing there. The recession keeps no record of what it changed, so this is also what stops a
// chunk that is put right twice from leaving twice as much.
//
// Only sculk the Sculk could have put there turns into a deposit - SculkRecession's own rules on
// where and how deep - so a dead city is the only source. Veins, catalysts, sensors and shriekers
// leave nothing.
public final class SculkDeposits {

    public static final DeferredBlock<DropExperienceBlock> BLOCK = theE.BLOCKS.registerBlock("sculk_deposit",
            properties -> new DropExperienceBlock(UniformInt.of(3, 7), properties),
            BlockBehaviour.Properties.ofFullCopy(Blocks.DEEPSLATE_DIAMOND_ORE).mapColor(MapColor.COLOR_CYAN));

    public static final DeferredItem<BlockItem> ITEM = theE.ITEMS.registerSimpleBlockItem(BLOCK);

    // The material itself. What it makes is not decided yet; until then it is a trade good.
    public static final DeferredItem<Item> CRYSTAL = theE.ITEMS.registerSimpleItem("sculk_crystal");

    private SculkDeposits() {
    }

    // Forces class initialization so the DeferredRegister entries above exist before the registry
    // events fire. Called from the mod constructor.
    public static void init() {
    }

    public static void addToCreativeTab(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.NATURAL_BLOCKS) {
            event.accept(ITEM);
        } else if (event.getTabKey() == CreativeModeTabs.INGREDIENTS) {
            event.accept(CRYSTAL);
        }
    }

    // Does sculk going back at this position leave a deposit, in a world with this seed?
    public static boolean at(long seed, BlockPos pos) {
        final int oneIn = MarketData.config().sculkTerrain().depositOneIn();
        if (oneIn <= 0) {
            return false;
        }
        return Math.floorMod(HashCommon.mix(Mth.getSeed(pos) ^ seed), (long) oneIn) == 0L;
    }
}
