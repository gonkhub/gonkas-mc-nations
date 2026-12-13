package com.thee.the_e.mayor;

import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.server.MinecraftServer;

// THE PUPPET MAYOR'S DAILY BUDGET (#121, docs/PUPPET-MAYOR.md 5.4). While the mayor runs a colony,
// what the trade network charges that colony's bank as a BUYER is capped per game day: by the
// owner's figure, else Mayor.DEFAULT_BUDGET (2,500, owned and unclaimed alike, ruled Q6).
//
// The cap is on spending that already happens: any colony with a Caravan Station buys what its
// builders, citizens and crafters cannot get at home, from its bank. The mayor adds no buying of
// its own; it only limits it while it is in charge.
//
// THE OWNER'S OWN ORDERS ARE NEVER CAPPED (ruled Q5): what they type in at the Station is their
// decision, not the mayor's. OrderBook fills them inside `ownerOrders`, and nothing charged there
// is checked or counted.
//
// Checked beside every `canPay` on the network's buying paths (CaravanService, TradeNetwork);
// charged where the bank is debited.
public final class MayorBudget {

    // Set while OrderBook fills the owner's typed orders. The server thread only.
    private static boolean ownerOrder;

    private MayorBudget() {
    }

    public static <T> T ownerOrders(java.util.function.Supplier<T> fill) {
        final boolean was = ownerOrder;
        ownerOrder = true;
        try {
            return fill.get();
        } finally {
            ownerOrder = was;
        }
    }

    // Would charging `buyer` `due` spurs now go past the mayor's budget for today?
    public static boolean refuses(MinecraftServer server, SettlementData data, Settlement buyer, long due) {
        if (due <= 0L || ownerOrder || !capped(data, buyer)) {
            return false;
        }
        return buyer.mayor().spentOn(day(server)) + due > Mayor.budget(buyer);
    }

    // `buyer` was charged `due` spurs: counted against today's budget while the mayor runs it.
    public static void charged(MinecraftServer server, SettlementData data, Settlement buyer, long due) {
        if (due <= 0L || ownerOrder || !capped(data, buyer)) {
            return;
        }
        buyer.mayor().recordSpend(day(server), due);
        buyer.markMayorDirty();
    }

    public static long day(MinecraftServer server) {
        return server.overworld().getGameTime() / 24000L;
    }

    private static boolean capped(SettlementData data, Settlement buyer) {
        final StationLedger ledger = data.ledgerForSettlement(buyer.id());
        if (ledger == null || !ColonyIntegration.isAvailable()) {
            return false;
        }
        return Mayor.runs(new ColonyIntegration.ColonyRef(ledger.colonyId(), ledger.dimension()), buyer);
    }
}
