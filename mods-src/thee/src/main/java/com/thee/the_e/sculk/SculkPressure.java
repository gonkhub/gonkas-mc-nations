package com.thee.the_e.sculk;

import com.thee.the_e.market.MarketConfig;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.nation.Nation;
import com.thee.the_e.nation.NationService;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;

import net.minecraft.server.MinecraftServer;

// How hard the Sculk is pushing at one node, and why.
//
// THE DESIGN IN ONE LINE: left alone, the sculk is barely a thing; the closer an empire
// gets and the bigger that empire is, the harder it pushes back. So the threat is something
// players create by expanding, not a timer that runs whether or not anyone is there.
//
// Pressure is a number from 0 to 1:
//
//     proximity = 1 - (distance to nearest settlement / pressure_radius_blocks)
//     size      = 1 + per_empire_member * (members of that settlement's empire - 1)
//     pressure  = clamp(proximity * size, 0, 1)
//
// Both halves matter. Proximity alone would mean a lone outpost provokes as much as a
// capital; size alone would mean a huge empire on the far side of the world provokes a node
// nobody has ever been near. A node with nothing within `pressure_radius_blocks` reads 0 and
// grows at its baseline, which is deliberately almost nothing.
//
// DERIVED, NEVER STORED. Pressure is recomputed from settlements and nations whenever it is
// asked for, so it cannot drift out of date, there is nothing to migrate, and a settlement
// founded or lost changes the answer immediately. It is also why this is safe with unloaded
// chunks: it reads positions and numbers, never blocks.
//
// COST: O(settlements) per node, and it is asked once per node per growth cycle - every
// 6000 ticks by default. At a hundred settlements and fifty nodes that is 5,000 distance
// comparisons every five minutes, which is nothing. It is deliberately NOT called per tick
// or per death.
public final class SculkPressure {
    private SculkPressure() {
    }

    // What the sculk feels at a node, plus a sentence explaining it. The explanation is not
    // decoration: pressure is invisible, drives growth and invasions, and would otherwise be
    // impossible to balance. `/sculk pressure` prints these.
    public record Reading(double pressure, double growthMultiplier, String why) {
    }

    public static Reading at(MinecraftServer server, SculkNode node) {
        final MarketConfig.SculkPressure config = MarketData.config().sculkPressure();
        final int radius = Math.max(1, config.radiusBlocks());
        final SettlementData data = SettlementData.get(server);

        Settlement nearest = null;
        double nearestDistance = Double.MAX_VALUE;
        for (Settlement settlement : data.all()) {
            if (!settlement.dimension().equals(node.dimension())) {
                continue;
            }
            final double distance = Math.sqrt(settlement.center().distSqr(node.pos()));
            if (distance < nearestDistance) {
                nearestDistance = distance;
                nearest = settlement;
            }
        }

        if (nearest == null || nearestDistance >= radius) {
            return new Reading(0.0D, 1.0D, nearest == null
                    ? "no settlement in this dimension"
                    : String.format("nearest settlement %s is %.0f blocks away (radius %d)",
                            nearest.name(), nearestDistance, radius));
        }

        final double proximity = 1.0D - (nearestDistance / radius);
        final int members = empireSize(data, nearest);
        final double size = 1.0D + config.perEmpireMember() * (members - 1);
        final double pressure = Math.max(0.0D, Math.min(1.0D, proximity * size));
        final double multiplier = 1.0D + pressure * (config.maxGrowthMultiplier() - 1.0D);

        final Settlement reported = nearest;
        final double reportedDistance = nearestDistance;
        return new Reading(pressure, multiplier, String.format(
                "%s is %.0f blocks away (proximity %.2f), nation of %d (size %.2f) -> pressure %.2f, growth x%.2f",
                reported.name(), reportedDistance, proximity, members, size, pressure, multiplier));
    }

    // How many settlements the nearest one's empire holds. One if it is unaligned - a lone
    // colony is still presence, just the least of it.
    private static int empireSize(SettlementData data, Settlement settlement) {
        final Nation holding = NationService.holding(data.nations(), settlement.id());
        if (holding == null) {
            return 1;
        }
        final int members = holding.size();
        return Math.max(1, members);
    }
}
