package com.thee.the_e.settlement;

import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.market.MarketData;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

// "Is this block on claimed ground?" (thee 1.67.0, gonkhub/gonkas-mc-nations#110)
//
// ONE PLACE TO ASK, because the answer has more than one source: a Minecolonies colony's chunks,
// and since 1.72.0 an outpost's. Anything else that ever claims ground has to be added HERE, so
// that whatever a claim stops, it stops for every kind of claim at once - a protection written
// against colonies alone would guard a build from hands and not from fire the day a second kind
// of claim exists.
//
// WHAT A CLAIM STOPS, AND WHO STOPS IT:
//   - hands        Minecolonies, `enablecolonyprotection`
//   - explosions   Minecolonies, `turnoffexplosionsincolonies` (blocks only; entities are hurt)
//   - fire         here: fireproof(), enforced by mixin/FireBlockClaimMixin
//   - what reaches in from outside: crosses(), enforced by settlement/ClaimBorders and the
//                  *ClaimMixin classes (1.72.0, #110)
//
// False on the client and for a chunk that is not loaded: nothing burns in a chunk that is not
// there, and a protection must never load one to find out.
public final class Claims {

    // TEST ONLY: stands in for a colony's borders, which do not exist without Minecolonies. Null
    // outside a scenario.
    @Nullable
    private static Predicate<BlockPos> testCover;

    private Claims() {
    }

    public static boolean covers(Level level, BlockPos pos) {
        if (!(level instanceof ServerLevel server)) {
            return false;
        }
        final Predicate<BlockPos> forced = testCover;
        if (forced != null && forced.test(pos)) {
            return true;
        }
        // An outpost's claim (1.72.0, #116) is save data, so it answers for any chunk; a colony's
        // is asked of Minecolonies and only of a loaded one.
        if (com.thee.the_e.outpost.OutpostData.get(server.getServer()).covering(server.dimension(), pos) != null) {
            return true;
        }
        return ColonyIntegration.colonyAt(server.getServer(), server.dimension(), pos) != null;
    }

    // WHICH claim holds this block: an outpost's id, a colony's ColonyRef, TEST_CLAIM under a
    // scenario's stand-in, or null for open ground. Two blocks are in the same claim when these
    // are equal. Asked of the outpost first because that answer is save data and costs nothing.
    @Nullable
    public static Object claimAt(Level level, @Nullable BlockPos pos) {
        if (pos == null || !(level instanceof ServerLevel server)) {
            return null;
        }
        final Predicate<BlockPos> forced = testCover;
        if (forced != null && forced.test(pos)) {
            return TEST_CLAIM;
        }
        final var outpost = com.thee.the_e.outpost.OutpostData.get(server.getServer()).covering(server.dimension(), pos);
        if (outpost != null) {
            return outpost.id();
        }
        return ColonyIntegration.colonyAt(server.getServer(), server.dimension(), pos);
    }

    private static final Object TEST_CLAIM = new Object();

    // Does something at `from` reach into a claim that `from` is not part of? (1.72.0, #110)
    //
    // THE BORDER RULE for everything that acts at a distance with no player to ask: a machine, a
    // fluid, a dispenser, a shell. It may change a block on claimed ground only when it stands in
    // that same claim itself - which only the claim's own people could have arranged. Open ground
    // reaching into a claim is refused, one claim reaching into another is refused, and anything
    // reaching out of a claim onto open ground is no business of this rule.
    //
    // Claims are whole chunks, so two blocks in one chunk never cross and are not looked up. That
    // keeps this cheap enough for flowing water, which asks it on every spread.
    public static boolean crosses(Level level, @Nullable BlockPos from, BlockPos to) {
        if (!(level instanceof ServerLevel) || !MarketData.config().claims().borders()) {
            return false;
        }
        if (from != null && testCover == null && from.getX() >> 4 == to.getX() >> 4 && from.getZ() >> 4 == to.getZ() >> 4) {
            return false;
        }
        final Object there = claimAt(level, to);
        return there != null && !there.equals(claimAt(level, from));
    }

    // Is any claimed ground within `blocks` of here? Claims are whole chunks, so this asks once
    // for each chunk the square around `pos` touches. For things that spread from where they
    // start (the Sculk's catalysts and blooms): keeping the seed off a claim is not enough when
    // what grows from it can reach one.
    public static boolean near(Level level, BlockPos pos, int blocks) {
        final int reach = Math.max(0, blocks);
        for (int cx = (pos.getX() - reach) >> 4; cx <= (pos.getX() + reach) >> 4; cx++) {
            for (int cz = (pos.getZ() - reach) >> 4; cz <= (pos.getZ() + reach) >> 4; cz++) {
                if (covers(level, new BlockPos((cx << 4) + 8, pos.getY(), (cz << 4) + 8))) {
                    return true;
                }
            }
        }
        return false;
    }

    // Is fire kept off this block: claimed ground, with the `claims.fireproof` switch on?
    public static boolean fireproof(Level level, BlockPos pos) {
        return MarketData.config().claims().fireproof() && covers(level, pos);
    }

    public static void setTestCover(@Nullable Predicate<BlockPos> cover) {
        testCover = cover;
    }
}
