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
// ONE PLACE TO ASK, because the answer is about to have more than one source. Today a claim is a
// Minecolonies colony's chunks. Anything else that ever claims ground has to be added HERE, so
// that whatever a claim stops, it stops for every kind of claim at once - a protection written
// against colonies alone would guard a build from hands and not from fire the day a second kind
// of claim exists.
//
// WHAT A CLAIM STOPS, AND WHO STOPS IT:
//   - hands        Minecolonies, `enablecolonyprotection`
//   - explosions   Minecolonies, `turnoffexplosionsincolonies` (blocks only; entities are hurt)
//   - fire         here: fireproof(), enforced by mixin/FireBlockClaimMixin
// Not yet known, and to be tried in game before anybody relies on them: Create Big Cannons shells
// and The Factory Must Grow charges, which very likely break blocks on a path of their own.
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
        return ColonyIntegration.colonyAt(server.getServer(), server.dimension(), pos) != null;
    }

    // Is fire kept off this block: claimed ground, with the `claims.fireproof` switch on?
    public static boolean fireproof(Level level, BlockPos pos) {
        return MarketData.config().claims().fireproof() && covers(level, pos);
    }

    public static void setTestCover(@Nullable Predicate<BlockPos> cover) {
        testCover = cover;
    }
}
