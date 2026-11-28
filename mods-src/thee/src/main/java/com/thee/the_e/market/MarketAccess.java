package com.thee.the_e.market;

import java.util.Optional;

import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;

// Decides whether a player is close enough to a settlement to use its market
// (ECONOMY_DESIGN.md §6.3).
//
// **This class is what keeps the inventory button legal.** §6.3 forbids remote price
// viewing and Principle 5 forbids trade that skips travel; opening the market from the
// inventory would break both if it worked anywhere. It does not — the button is only an
// access *convenience*, and every open and every trade re-checks that the player is
// physically standing at a settlement. Range must be re-validated on the trade packet as
// well as on open, or a player could open the screen and then walk away trading.
public final class MarketAccess {
    // Straight-line blocks from a settlement's centre. Deliberately generous enough to
    // cover a village's footprint without letting someone trade from the next hill.
    public static final double DEFAULT_RANGE = 64.0D;

    private MarketAccess() {
    }

    // The settlement whose market this player may currently use, if any. Picks the
    // nearest when several overlap.
    public static Optional<Settlement> findFor(ServerPlayer player) {
        SettlementData data = SettlementData.get(player.server);
        Settlement best = null;
        double bestDistanceSq = Double.MAX_VALUE;

        for (Settlement settlement : data.all()) {
            if (settlement.dimension() != player.level().dimension()) {
                continue;
            }
            double range = rangeFor(player, settlement);
            double distanceSq = settlement.center().distToCenterSqr(player.position());
            if (distanceSq <= range * range && distanceSq < bestDistanceSq) {
                best = settlement;
                bestDistanceSq = distanceSq;
            }
        }
        return Optional.ofNullable(best);
    }

    private static double rangeFor(Player player, Settlement settlement) {
        return rangeFor(settlement);
    }

    // How close you have to be for a settlement to trade with you.
    //
    // One number for everyone now. It used to widen to Villager Overhaul's own hall radius
    // for a settlement bound to a Trading Hall, so "close enough" meant the same thing in
    // both mods; VO is not in the nations pack and the whole hall layer went with it, so
    // there is no second radius left to reconcile with. The Mechanical Broker — the only
    // automated counter that survives — asks this same question through the same method.
    public static double rangeFor(Settlement settlement) {
        return DEFAULT_RANGE;
    }

    // The settlement serving a fixed block, if any — nearest wins, exactly as for a player.
    //
    // Resolved fresh on every scan rather than stored on the block: a stored binding
    // goes stale the moment a nearer settlement is chartered or the serving one is removed,
    // and would then have to be repaired by hand.
    public static Optional<Settlement> nearestTo(net.minecraft.server.MinecraftServer server,
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension,
            net.minecraft.core.BlockPos pos) {
        Settlement best = null;
        double bestDistanceSq = Double.MAX_VALUE;
        for (Settlement settlement : SettlementData.get(server).all()) {
            if (settlement.dimension() != dimension) {
                continue;
            }
            double range = rangeFor(settlement);
            double distanceSq = settlement.center().distSqr(pos);
            if (distanceSq <= range * range && distanceSq < bestDistanceSq) {
                best = settlement;
                bestDistanceSq = distanceSq;
            }
        }
        return Optional.ofNullable(best);
    }

    public static boolean canUse(ServerPlayer player, Settlement settlement) {
        if (settlement.dimension() != player.level().dimension()) {
            return false;
        }
        double range = rangeFor(player, settlement);
        return settlement.center().distToCenterSqr(player.position()) <= range * range;
    }
}
