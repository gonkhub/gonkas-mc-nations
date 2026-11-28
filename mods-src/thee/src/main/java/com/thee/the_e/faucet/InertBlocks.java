package com.thee.the_e.faucet;

import com.thee.the_e.theE;

import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredItem;

// Inert stand-ins for blocks produced by unbounded lava+water generators
// (ECONOMY_DESIGN.md §7.1).
//
// "Inert" is the whole design: these are not cobblestone and not stone. They are separate
// items carrying NO item tags at all — no c:stone, no stone_crafting_materials, nothing —
// so they participate in zero recipes anywhere in the pack, vanilla or modded, with no
// per-recipe exclusion list to maintain. A generator still produces a building block that
// looks and places exactly like the real thing; it just cannot be refined into value.
//
// They reuse the vanilla textures deliberately. The difference is the registry ID.
//
// The ONE tag they carry is minecraft:mineable/pickaxe, which is a *block* tag governing
// harvest, not a recipe tag. It is mandatory: these copy cobblestone's
// requiresCorrectToolForDrops, so without it no tool ever counts as correct and mining
// them drops nothing at all. It cannot make them usable in any recipe.
//
// Each drops itself via a plain drop-self loot table. No silk-touch branch is needed —
// the block item *is* the marker, so both silk touch and normal breaking yield the inert
// item. That is the point of swapping the block rather than the drop.
public final class InertBlocks {
    public static final DeferredBlock<Block> INERT_COBBLESTONE = theE.BLOCKS.registerSimpleBlock(
            "inert_cobblestone", BlockBehaviour.Properties.ofFullCopy(Blocks.COBBLESTONE));
    public static final DeferredItem<BlockItem> INERT_COBBLESTONE_ITEM = theE.ITEMS.registerSimpleBlockItem(
            "inert_cobblestone", INERT_COBBLESTONE);

    public static final DeferredBlock<Block> INERT_STONE = theE.BLOCKS.registerSimpleBlock(
            "inert_stone", BlockBehaviour.Properties.ofFullCopy(Blocks.STONE));
    public static final DeferredItem<BlockItem> INERT_STONE_ITEM = theE.ITEMS.registerSimpleBlockItem(
            "inert_stone", INERT_STONE);

    private InertBlocks() {
    }

    // Forces class initialization so the DeferredRegister entries above are created
    // before the registry events fire. Called from the mod constructor.
    public static void init() {
    }
}
