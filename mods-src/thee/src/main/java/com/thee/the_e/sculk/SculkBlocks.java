package com.thee.the_e.sculk;

import com.thee.the_e.theE;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.PushReaction;
import net.neoforged.neoforge.registries.DeferredBlock;

// The Heart: the block at a node's centre that an assault is aimed at.
//
// NOT MINEABLE, AND THAT IS THE DESIGN. SCULK.md's push-back rule is *"players assault the
// Ancient City and damage the Heart… damaging the Heart removes mass, which shrinks the radius
// immediately and visibly."* Minecraft blocks have no hit points, so the siege is modelled on
// the node's MASS: every strike chips mass off, the ring shrinks, and the block only goes when
// the mass is gone.
//
// Which means ordinary mining must not work on it. `destroyTime(-1)` makes it unbreakable by
// any tool, exactly like bedrock, so there is no pickaxe that skips the siege and no silk-touch
// trick that pockets a Heart. SculkEvents intercepts the left-click and routes it to
// `SculkService.strike` instead.
//
// EXPLOSION-PROOF for the same reason. The pack ships Create Big Cannons; a Heart that could be
// shelled from outside its own field would make the whole cooperative objective a matter of
// standing far enough away. Cannons are still useful against what the Sculk sends — just not
// as a way to delete the objective.
//
// IMMOVABLE, so no piston, Create contraption or structure block can relocate or duplicate one.
// A node's position is its identity (see SculkData), so a Heart that moved would be a Heart
// that no longer matched any node.
public final class SculkBlocks {

    public static final DeferredBlock<Block> SCULK_HEART = theE.BLOCKS.registerSimpleBlock(
            "sculk_heart",
            BlockBehaviour.Properties.of()
                    .mapColor(MapColor.COLOR_CYAN)
                    .strength(-1.0F, 3600000.0F)
                    .sound(SoundType.SCULK_SHRIEKER)
                    .lightLevel(state -> 7)
                    .pushReaction(PushReaction.BLOCK)
                    .noLootTable());

    // NO BLOCK ITEM, deliberately. There is nothing to place: a Heart exists because a node
    // exists, and it is put there by SculkService when the city's chunk loads. A creative
    // player holding a Heart item could scatter blocks that belong to no node, which would
    // look like a bug in whichever system tried to read them.

    private SculkBlocks() {
    }

    // Forces class initialization so the DeferredBlock above is created before the registry
    // events fire. Called from the mod constructor, same as InertBlocks.init().
    public static void init() {
    }
}
