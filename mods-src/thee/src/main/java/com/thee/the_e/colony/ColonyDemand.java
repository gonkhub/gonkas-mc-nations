package com.thee.the_e.colony;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import com.thee.the_e.market.MarketData;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;

// A COLONY'S SHOPPING LIST, AS MARKET DEMAND.
//
// MINECOLONIES-INTEGRATION.md calls this "the single change that makes `thee` the brain for
// inter-colony trade rather than a parallel shop", and the reasoning is worth restating because
// it is the whole justification for the class:
//
//   - A nation's needs become visible and profitable to somebody else without either player
//     filing paperwork. "The Builder wanting 4,000 andesite *is* the market signal."
//   - Caravans and the broker can fulfil another nation's shopping list for profit, which is
//     the trade loop the pack wants and the thing Minecolonies cannot do alone.
//   - Regional scarcity gets teeth: if your region has no copper, your colony's requests
//     broadcast that, and somebody with copper has a reason to build a rail line to you.
//
// It replaces what MarketConfig.VillagerNeeds used to feed, which was deleted in 1.7.0 with the
// vanilla villagers it was named after.
//
// THE PRICING QUESTION ANSWERED ITSELF. It looked like the hard part — a colony request is a
// quantity with no price attached, so what does published demand cost? But `PricingEngine`
// already turns demand into price through its own elasticity, and `demandPerDay` is already a
// sum of several sources. So a request is not a new pricing model; it is a fourth term in an
// existing one, and it is priced exactly as everything else at that settlement is.
//
// NO MINECOLONIES TYPES. The colony is reached through ColonyIntegration's guarded facade and
// identified by the binding its station ledger recorded, which is the same offline-safe route
// TreasuryService.housing uses — this is read from pricing and from the caravan scan, both of
// which run with nobody nearby.
public final class ColonyDemand {

    // PER-TICK MEMO, and it is not an optimisation so much as a correctness aid.
    //
    // Reading a colony's requests means walking two resolver queues and resolving every token
    // through the request manager. `PricingEngine.demandPerDay` is called once per quote, and
    // the caravan scan quotes every candidate pair for every item a settlement holds — so an
    // uncached read would turn one scan pass into thousands of token lookups.
    //
    // Memoised for exactly one game tick, following the pattern market.Famine uses
    // already establishes here. Within a tick nothing can change the answer, so the memo
    // changes no result, only the cost — and it makes a scan pass internally consistent, which
    // an uncached read would not guarantee if a request completed halfway through it.
    //
    // Server thread only, like the rest of this mod's simulation; no synchronisation.
    private static final Map<UUID, Map<Item, Integer>> REQUESTS = new HashMap<>();
    private static long requestsTick = Long.MIN_VALUE;

    private ColonyDemand() {
    }

    // Everything this settlement's colony is short of, as item -> count. Empty for a
    // settlement with no colony bound, which is the honest answer rather than a failure.
    public static Map<Item, Integer> requests(MinecraftServer server, Settlement settlement) {
        final long now = server.overworld().getGameTime();
        if (now != requestsTick) {
            REQUESTS.clear();
            requestsTick = now;
        }
        final Map<Item, Integer> cached = REQUESTS.get(settlement.id());
        if (cached != null) {
            return cached;
        }

        final StationLedger ledger = SettlementData.get(server).ledgerForSettlement(settlement.id());
        final Map<Item, Integer> wanted = ledger == null
                ? Map.of()
                : ColonyIntegration.openRequests(
                        new ColonyIntegration.ColonyRef(ledger.colonyId(), ledger.dimension()),
                        // The station's own quota top-ups are excluded, or a quota for a good
                        // the warehouse lacks reads as demand and caravans import what the
                        // colony meant to export.
                        java.util.Set.copyOf(ledger.stations()));
        REQUESTS.put(settlement.id(), wanted);
        return wanted;
    }

    // The colony's whole shopping list as Wants (see ColonyIntegration.Want), memoised on the
    // same one-tick rule as requests(). This is what TRADE reads (thee 1.45.0): a supplier is
    // matched against each request's own test, so food, fuel, tools and "any planks" requests
    // can be filled by any item that satisfies them, and quest deliveries count too.
    private static final Map<UUID, java.util.List<ColonyIntegration.Want>> WANTS = new HashMap<>();
    private static long wantsTick = Long.MIN_VALUE;

    // Everything this colony is asking for: its own requests plus the orders a player placed at its
    // station (thee 1.51.0, #33). The orders come off the saved ledger, so unlike the requests they
    // stand while the colony is dormant.
    public static java.util.List<ColonyIntegration.Want> wants(MinecraftServer server, Settlement settlement) {
        final java.util.List<ColonyIntegration.Want> requests = colonyWants(server, settlement);
        final StationLedger ledger = SettlementData.get(server).ledgerForSettlement(settlement.id());
        if (ledger == null) {
            return requests;
        }
        // Luxuries the colony is short of (#104), wanted like anything else it asks for.
        final java.util.List<ColonyIntegration.Want> luxuries = com.thee.the_e.stock.Luxuries.wants(ledger);
        if (ledger.orders().isEmpty() && luxuries.isEmpty()) {
            return requests;
        }
        final java.util.List<ColonyIntegration.Want> all = new java.util.ArrayList<>(requests);
        all.addAll(luxuries);
        for (com.thee.the_e.stock.StationOrder order : ledger.orders()) {
            final Item item = order.item();
            all.add(new ColonyIntegration.Want(item, stack -> stack.is(item), order.remaining()));
        }
        return all;
    }

    // Only what the colony's own citizens and buildings are asking for, no player orders: the
    // Imports tab shows the two apart, and a price cap on an order must not hold back an item a
    // Builder needs (OrderBook.priceAllowed).
    public static java.util.List<ColonyIntegration.Want> colonyWants(MinecraftServer server, Settlement settlement) {
        final long now = server.overworld().getGameTime();
        if (now != wantsTick) {
            WANTS.clear();
            wantsTick = now;
        }
        final java.util.List<ColonyIntegration.Want> injected = TEST_WANTS.get(settlement.id());
        if (injected != null) {
            return injected;
        }
        final java.util.List<ColonyIntegration.Want> cached = WANTS.get(settlement.id());
        if (cached != null) {
            return cached;
        }
        final StationLedger ledger = SettlementData.get(server).ledgerForSettlement(settlement.id());
        final java.util.List<ColonyIntegration.Want> wanted = ledger == null
                ? java.util.List.of()
                : ColonyIntegration.openWants(
                        new ColonyIntegration.ColonyRef(ledger.colonyId(), ledger.dimension()),
                        java.util.Set.copyOf(ledger.stations()));
        WANTS.put(settlement.id(), wanted);
        return wanted;
    }

    // Test hook: lets a headless scenario stand in for a colony's request queues, which do not
    // exist without Minecolonies running. Stays until cleared; production never sets it.
    private static final Map<UUID, java.util.List<ColonyIntegration.Want>> TEST_WANTS = new HashMap<>();

    public static void setTestWants(UUID settlement, java.util.List<ColonyIntegration.Want> wanted) {
        TEST_WANTS.put(settlement, wanted);
        WANTS.remove(settlement);
    }

    public static void clearTestWants() {
        TEST_WANTS.clear();
        WANTS.clear();
    }

    // How many of this item the colony is short of. Zero when it is not asking.
    public static int outstanding(MinecraftServer server, Settlement settlement, Item item) {
        return requests(server, settlement).getOrDefault(item, 0);
    }

    // The same figure as a DAILY RATE, for PricingEngine's demand sum.
    //
    // A request is a one-off quantity and demand is a rate, so the two need a window to
    // reconcile. The window says how urgently the market should read a request: a short one
    // makes a single Builder order look like a famine, a long one makes it barely register.
    //
    // It reuses `outflow_window_days`, which already exists for exactly this conversion on the
    // caravan side — turning in-flight cargo into an export rate. Sharing it rather than adding
    // a second knob keeps "how far ahead does this market look" one number, and a request and
    // a shipment are the same kind of thing: a committed quantity with no rate of its own.
    public static double perDay(MinecraftServer server, Settlement settlement, Item item) {
        final int outstanding = outstanding(server, settlement, item);
        if (outstanding <= 0) {
            return 0.0D;
        }
        final double window = Math.max(1.0D, MarketData.config().defaults().outflowWindowDays());
        return outstanding / window;
    }
}
