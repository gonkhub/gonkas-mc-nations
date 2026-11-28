package com.thee.the_e.faucet;

import java.util.Map;
import java.util.function.Supplier;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.market.MarketData;

import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.neoforge.event.level.BlockEvent;

// Closes the "something from nothing" loophole in lava+water block generation
// (ECONOMY_DESIGN.md §7.1).
//
// Create's refining chains will happily launder a free, unattended cobblestone
// generator into genuinely valuable outputs. Swapping the *produced block* (rather than
// filtering the drop) is what makes this robust: silk touch, Create's mechanical
// drills/saws, and any other harvest path all end up holding the marked item, because
// the marked item is the only thing the block was ever able to be.
//
// Which vanilla results are actually exploitable, from the NeoForge 1.21.1 sources:
//   - COBBLESTONE  flowing lava + water              unbounded, nothing consumed  -> swap
//   - STONE        lava flowing down onto water      unbounded, nothing consumed  -> swap
//   - BASALT       lava + soul soil below + blue ice unbounded, reagents reusable -> TODO
//   - OBSIDIAN     lava *source* + water             bounded: consumes the source -> leave
//
// Obsidian is deliberately untouched. It destroys a lava source per block, so it is not
// a free faucet, and marking it would break nether portals, enchanting tables and
// beacons for no gain.
//
// Lava sourcing itself is also deliberately untouched (decided 2026-07-26). Mantle
// tapping stays as vanilla/Create ship it — the answer to Molten Vents was removing the
// mod, not intercepting lava upstream. This hook only ever rewrites the block produced at
// the moment lava meets water; it never touches lava sources, pumping or fluid supply.
public final class FaucetInterception {
    // DeferredBlock is a Supplier, so this map can be built at class-init without
    // resolving the blocks before registration has run.
    private static final Map<Block, Supplier<? extends Block>> REPLACEMENTS = Map.of(
            Blocks.COBBLESTONE, InertBlocks.INERT_COBBLESTONE,
            Blocks.STONE, InertBlocks.INERT_STONE);

    private FaucetInterception() {
    }

    // Fires for every fluid-driven block placement, including lava setting fire to
    // flammable neighbours. Matching on the produced block keeps those cases untouched.
    //
    // Off by default since thee 1.49.0 (#31): see MarketConfig.Generators. The listener stays
    // registered and asks the switch each time, so turning it back on is a /reload.
    public static void onFluidPlaceBlock(BlockEvent.FluidPlaceBlockEvent event) {
        if (!MarketData.config().generators().inert()) {
            return;
        }
        Block replacement = replacementFor(event.getNewState().getBlock());
        if (replacement != null) {
            event.setNewState(replacement.defaultBlockState());
        }
    }

    @Nullable
    private static Block replacementFor(Block produced) {
        Supplier<? extends Block> replacement = REPLACEMENTS.get(produced);
        return replacement == null ? null : replacement.get();
    }
}
