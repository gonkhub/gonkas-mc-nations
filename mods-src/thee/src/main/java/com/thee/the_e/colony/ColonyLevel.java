package com.thee.the_e.colony;

import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.server.MinecraftServer;

// How developed a settlement is, as one number: its colony's TOWN HALL LEVEL, 0 to 5.
//
// THIS REPLACED `SettlementTier` (2026-11-20, the user's call). The tier was a `thee` ladder
// of five names bought with spurs. It keyed caravan reach, shipment size, passive income,
// store capacity, decay eligibility and — for one increment — the colony's border.
//
// The objection that retired it: a tier was something a rich player BOUGHT, in a pack whose
// stated principle is that resources come from colony effort. A town hall level is Minecolonies'
// own five-step ladder — blueprints, hauled materials, a Builder's time — so everything keyed
// to it is now keyed to something the colony earned. It also means `thee` has no upgrade
// command at all: you raise your settlement in Minecolonies' own Town Hall GUI, the same way
// you raise everything else in a colony.
//
// ZERO MEANS "NOT A GOING CONCERN": no colony bound to this settlement, or a colony whose town
// hall has not been built. Config tables key "0" to nothing — no passive income, no shipments,
// no border. That is deliberate rather than defensive: a settlement with no town hall is a name
// on a map, and the tables should say so rather than quietly granting it a starter tier.
public final class ColonyLevel {

    private ColonyLevel() {
    }

    // The town hall level behind this settlement, 0 when there is none.
    //
    // Resolved through the STATION LEDGER's recorded colony binding, which is the same path
    // the caravan layer, the treasury and the map layer already take. There is deliberately
    // no second record of which colony a settlement belongs to.
    public static int of(MinecraftServer server, Settlement settlement) {
        if (server == null || settlement == null || !ColonyIntegration.isAvailable()) {
            return 0;
        }
        final StationLedger ledger = SettlementData.get(server).ledgerForSettlement(settlement.id());
        if (ledger == null) {
            return 0;
        }
        final ColonyIntegration.ColonyStanding standing = ColonyIntegration.standing(
                new ColonyIntegration.ColonyRef(ledger.colonyId(), ledger.dimension()));
        return standing.exists() ? standing.townHallLevel() : 0;
    }

    // The same number as a config key. Every table that used to be keyed by tier name
    // ("outpost".."township") is now keyed by this ("0".."5").
    public static String key(MinecraftServer server, Settlement settlement) {
        return Integer.toString(of(server, settlement));
    }
}
