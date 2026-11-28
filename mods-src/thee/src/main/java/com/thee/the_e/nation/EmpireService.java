package com.thee.the_e.nation;

import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.debug.DebugLog;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.theE;

import net.minecraft.server.MinecraftServer;

// WHAT A NATION IS WORTH: knowledge spreads through it.
//
// RE-KEYED 2026-11-22. "Empire" below meant the overlord graph of vassal nations; since the
// membership rework it means one nation and the colonies that joined it. The research pool is
// every member colony's completed research, and the buyer is a member colony.
//
// A colony in an empire gradually gains the research its empire-mates have already finished,
// effects included. A small city-state that joins a developed empire inherits its accumulated
// tech instead of climbing the whole ladder alone.
//
// WHY THIS EXISTS AT ALL. Vassalage became agreement-only (NATIONS.md, "Absentees,
// reconsidered"), so there is no route that bypasses a player: a casual one has to *want* to
// accept, every time. That turned the standing rule — "a small productive city-state has to end
// up richer inside an empire than outside it" — from an aspiration in a design table into the
// thing the layer lives on. A vassal pays 20% of its levy up the chain; this is a large part of
// what comes back.
//
// IT OVERTURNS A DECIDED ROW, deliberately and on the user's instruction.
// MINECOLONIES-INTEGRATION.md had "Research tree | Minecolonies | Untouched", reasoning that it
// is colony-internal and "gives the one-city player a long ladder of their own". It still does —
// an INDEPENDENT colony researches exactly as before, at the same pace, with nothing changed.
// What an empire adds is a second route up that ladder, and that is the point: the ladder is
// the best thing Minecolonies has to offer as a reward, so it is the best thing an empire can
// offer a share of.
//
// ONE RESEARCH PER PASS, PER COLONY, LOWEST DEPTH FIRST. Not an instant dump of everything the
// empire knows, for three reasons: a power jump that large on signing makes the decision to
// join the only interesting moment; filling from the shallow end keeps prerequisites honest
// without modelling them (see ColonyBridge.nextShareableResearch); and a trickle reads as
// knowledge spreading, which is what it is meant to be.
public final class EmpireService {

    // Once per game day, matching TreasuryService and DecayService. Research is a long-term
    // reward and anything finer would be a different feature — and the whole pass is a walk
    // over nations, so a coarse interval keeps it off the hot path entirely.
    private static final long SHARE_INTERVAL_TICKS = 24000L;

    private EmpireService() {
    }

    // What this empire could teach this colony next, or null if nothing.
    //
    // NO LONGER A TIMER, AND NO LONGER FREE (2026-11-20, the user's call). Research used to be
    // pushed down to every member once per game day, one research per colony, at no cost. Two
    // things were wrong with that:
    //
    //   - it gave a vassal nothing to spend money on, in a pack where a small colony's whole
    //     reward loop is supposed to be "sell what you make, buy what you need";
    //   - the direction was backwards. The user's framing: *"the empire should not be the one
    //     that manages passing down research. It should be the vassals that are able to
    //     basically lease out research and soldiers from the empire."* A gift arriving on a
    //     timer is invisible; a purchase a player chose to make is not.
    //
    // So this only ANSWERS a question now. `NationCommand.lease` asks it, charges the vassal's
    // settlement, pays the overlord nation, and grants what comes back.
    //
    // POOLED FROM THE WHOLE EMPIRE, not only from the overlord. A vassal's niche research is
    // worth as much to its overlord as the reverse, and a large empire should not be a worse
    // place to be than a small one for the nation at the top. Membership is what is being
    // sold; direction is not.
    //
    // LOWEST DEPTH FIRST, which `ColonyIntegration.nextShareableResearch` handles: filling
    // from the shallow end keeps prerequisites honest, and it means the cheap early research a
    // small colony actually wants is what it gets first.
    //
    // Offline-safe. A settlement's colony comes off its station ledger rather than from a
    // position lookup, so this works for colonies nobody is standing in.
    @org.jetbrains.annotations.Nullable
    public static String offer(SettlementData data, Nation nation,
            ColonyIntegration.ColonyRef buyer) {
        if (!ColonyIntegration.isAvailable()) {
            return null;
        }
        final Set<String> pool = new LinkedHashSet<>();
        // The nation's own colonies. (Was: every colony of every nation in the empire graph,
        // which the 2026-11-22 membership rework flattened into one nation.)
        {
            for (UUID settlementId : nation.members()) {
                final StationLedger ledger = data.ledgerForSettlement(settlementId);
                if (ledger == null) {
                    continue;
                }
                final ColonyIntegration.ColonyRef colony =
                        new ColonyIntegration.ColonyRef(ledger.colonyId(), ledger.dimension());
                if (colony.id() == buyer.id()) {
                    // A colony cannot sell itself what it already knows.
                    continue;
                }
                pool.addAll(ColonyIntegration.completedResearch(colony));
            }
        }
        if (pool.isEmpty()) {
            return null;
        }
        return ColonyIntegration.nextShareableResearch(buyer, pool);
    }
}
