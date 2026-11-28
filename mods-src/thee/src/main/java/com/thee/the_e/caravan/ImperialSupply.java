package com.thee.the_e.caravan;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.thee.the_e.colony.ColonyDemand;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.debug.DebugLog;
import com.thee.the_e.market.MarketConfig;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.nation.Nation;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

// FREE TRADE INSIDE A NATION (thee 1.45.0).
//
// The user's rule: trade between colonies of one empire is completely free, and is a matter of
// one station telling another what it needs. If colony A has plenty of redstone and colony B's
// station keeps a minimum of 256, A sends it, as soon as A is able to, at no charge.
//
// WHAT "FREE" COVERS: MONEY ONLY -- no price for the goods, no freight, no treasury check.
// WHAT IT DOES NOT (both corrected by the user, 2026-11-22): the caravan is a real caravan. It
// stages at A's station and waits for FOOD for the road like any other, travels at the
// ordinary pace and can be waylaid. The only thing that is quicker is the DECISION, which runs
// every five seconds here instead of on the paid trade scan's five-minute cadence.
//
// TWO KINDS OF NEED, in this order of priority:
//
//   1. the colony's own wants (ColonyDemand.wants): every open request its Builders,
//      crafters, citizens and quests are stuck on, matched by each request's own test;
//   2. the station's minimum stock: what the player told the station to keep.
//
// TWO PLACES A SISTER CAN SUPPLY FROM:
//
//   - its station's stock. For a colony want, all of it up to the sister's own minimum stock
//     (that stock is the colony's trade buffer, and an empire's buffer is shared). For a
//     station minimum, only as much as leaves both stations equally full, so two colonies
//     keeping the same good cannot pass it back and forth forever;
//   - its WAREHOUSE, when the station holds none. The sister's station is told to fetch it
//     (StationLedger.setFetching) and its Couriers bring it up from the Warehouse like any
//     top-up; the next pass ships it. This is what makes "A has plenty of redstone" work when
//     A never set a minimum stock for redstone at all. Only asked of a colony whose Warehouse
//     actually holds the item, so a sister is never left with a request it cannot fill.
//
// Paid caravans between colonies of one nation no longer happen: CaravanService's scans skip
// same-nation pairs, and dispatch/stageDirect charge nothing between them if an operator
// sends one by hand.
public final class ImperialSupply {

    // Five seconds. A multiple of CaravanService.CHECK_INTERVAL_TICKS, which gates the tick
    // this runs from.
    static final int INTERVAL_TICKS = 100;

    private static final int ONE_STACK = 64;

    private ImperialSupply() {
    }

    // WHO SUPPLIES WHOM. One group per nation while money runs (thee 1.45.0's rule: free trade
    // is a nation's privilege). With money shelved (#11) every colony is one group: free trade
    // is simply how colonies trade, and a nation is cosmetic. Reachability is checked per pair
    // in tick, so one big group costs nothing extra in caravans that cannot travel.
    //
    // With money back but nations still cosmetic (1.50.0, #32) there are no groups at all: every
    // colony buys and sells over the paid network, and nothing is given away.
    private static List<? extends Iterable<UUID>> groups(SettlementData data) {
        if (com.thee.the_e.market.Economy.enabled() && !com.thee.the_e.market.Economy.nationsMechanical()) {
            return List.of();
        }
        if (com.thee.the_e.market.Economy.enabled()) {
            final List<Iterable<UUID>> perNation = new ArrayList<>();
            for (Nation nation : data.nations()) {
                perNation.add(nation.members());
            }
            return perNation;
        }
        final List<UUID> everyone = new ArrayList<>();
        for (Settlement settlement : data.all()) {
            everyone.add(settlement.id());
        }
        return List.of(everyone);
    }

    // A sister colony, resolved once per pass.
    private record Member(Settlement settlement, StationLedger ledger) {
    }

    public static void tick(MinecraftServer server, SettlementData data, long gameTime) {
        final MarketConfig.Caravans config = MarketData.config().caravans();
        final Map<StationLedger, Map<Item, Integer>> fetch = new HashMap<>();
        final List<StationLedger> involved = new ArrayList<>();

        for (Iterable<UUID> group : groups(data)) {
            final List<Member> members = new ArrayList<>();
            for (UUID id : group) {
                final Settlement settlement = data.byId(id);
                if (settlement == null || !data.hasStation(settlement)) {
                    continue;
                }
                final StationLedger ledger = data.ledgerForSettlement(id);
                if (ledger != null) {
                    members.add(new Member(settlement, ledger));
                    involved.add(ledger);
                }
            }
            if (members.size() < 2) {
                continue;
            }
            for (Member to : members) {
                // Only colonies that can actually reach `to` may supply it. Inside one small
                // nation this was nearly always all of them; across a whole server of
                // unrelated colonies (#11) most pairs have no road, so asking them would only
                // stage nothing and, worse, set Warehouse errands nobody can ship.
                final List<Member> reach = new ArrayList<>();
                for (Member from : members) {
                    if (from == to || CaravanService.canCarry(server, data,
                            from.settlement(), to.settlement())) {
                        reach.add(from);
                    }
                }
                if (reach.size() < 2) {
                    continue;
                }
                supplyWants(server, data, config, reach, to, fetch, gameTime);
                supplyMinimums(server, data, config, reach, to, fetch, gameTime);
            }
        }

        // Replace every involved station's errand list wholesale, an empty one included: a
        // need that has gone away must stop the fetching, or the Warehouse is drained into a
        // station for nobody.
        //
        // Player orders send errands of their own (OrderBook, thee 1.51.1): a seller's Station
        // fetching the ordered goods out of its Warehouse. Added in here so one pass owns every
        // station's errand list, and applied to EVERY station, so a colony that has left its
        // nation, or whose order was filled, keeps nothing it no longer needs.
        for (Map.Entry<StationLedger, Map<Item, Integer>> errand : OrderBook.errands().entrySet()) {
            final Map<Item, Integer> into = fetch.computeIfAbsent(errand.getKey(), ledger -> new HashMap<>());
            errand.getValue().forEach((item, amount) -> into.merge(item, amount, Integer::sum));
        }
        for (StationLedger ledger : data.stationLedgers()) {
            ledger.setFetching(fetch.getOrDefault(ledger, Map.of()));
        }
    }

    // ---- 1. the colony's own wants -------------------------------------------------------

    private static void supplyWants(MinecraftServer server, SettlementData data, MarketConfig.Caravans config,
            List<Member> members, Member to, Map<StationLedger, Map<Item, Integer>> fetch, long gameTime) {
        for (ColonyIntegration.Want want : ColonyDemand.wants(server, to.settlement())) {
            int remaining = want.count() - CaravanService.covered(data, to.settlement(), want);
            if (remaining <= 0) {
                continue;
            }
            for (Member from : members) {
                if (remaining <= 0) {
                    break;
                }
                if (from == to) {
                    continue;
                }
                for (Item item : List.copyOf(from.ledger().goods().keySet())) {
                    if (remaining <= 0) {
                        break;
                    }
                    if (!want.wants(item)) {
                        continue;
                    }
                    // The sister's whole buffer of it, minimum stock and errands included, but
                    // never goods above that: those are its own imports on their way in.
                    final int spare = Math.min(from.ledger().count(item), from.ledger().keep(item));
                    remaining -= send(server, data, config, from, to, item, Math.min(spare, remaining),
                            "for " + describe(want), gameTime);
                }
            }
            if (remaining > 0 && want.item() != Items.AIR) {
                askWarehouse(members, to, want.item(), remaining, fetch);
            }
        }
    }

    // ---- 2. the station's minimum stock --------------------------------------------------

    private static void supplyMinimums(MinecraftServer server, SettlementData data, MarketConfig.Caravans config,
            List<Member> members, Member to, Map<StationLedger, Map<Item, Integer>> fetch, long gameTime) {
        for (Map.Entry<Item, Integer> entry : Map.copyOf(to.ledger().quotas()).entrySet()) {
            final Item item = entry.getKey();
            final int target = entry.getValue();
            int held = to.ledger().count(item) + data.inboundCargo(to.settlement().id(), item);
            int short_ = target - held;
            if (short_ <= 0) {
                continue;
            }
            for (Member from : members) {
                if (short_ <= 0) {
                    break;
                }
                if (from == to) {
                    continue;
                }
                final int count = from.ledger().count(item);
                final int theirs = from.ledger().quota(item);
                // What the sister fetched up from its Warehouse for its sisters goes in full, and
                // is spent FIRST: it was gathered for exactly this.
                final int errand = Math.min(count, from.ledger().fetching(item));
                // From its own minimum stock, only down to the point where both stations are
                // equally full: (own - t) / theirs >= (held + t) / target. Floored, so a
                // balanced pair stays put rather than trading one item each way.
                int level = 0;
                if (theirs > 0) {
                    final long base = Math.min(count - errand, theirs);
                    level = (int) Math.max(0L, (base * target - (long) held * theirs) / (theirs + target));
                }
                final int sent = send(server, data, config, from, to, item, Math.min(short_, errand + level),
                        "to keep its minimum stock", gameTime);
                short_ -= sent;
                held += sent;
            }
            if (short_ > 0) {
                askWarehouse(members, to, item, short_, fetch);
            }
        }
    }

    // ---- shared ---------------------------------------------------------------------------

    // Tells the sister whose Warehouse holds the most of this item to bring it up to its
    // station. One sister per need, so two colonies are not both drained for one order.
    private static void askWarehouse(List<Member> members, Member to, Item item, int amount,
            Map<StationLedger, Map<Item, Integer>> fetch) {
        Member best = null;
        int bestCount = 0;
        for (Member from : members) {
            if (from == to) {
                continue;
            }
            final int inWarehouse = ColonyIntegration.warehouseCount(
                    new ColonyIntegration.ColonyRef(from.ledger().colonyId(), from.ledger().dimension()), item);
            if (inWarehouse > bestCount) {
                best = from;
                bestCount = inWarehouse;
            }
        }
        if (best == null) {
            return;
        }
        fetch.computeIfAbsent(best.ledger(), ledger -> new HashMap<>())
                .merge(item, Math.min(amount, bestCount), Integer::sum);
    }

    // Stages one free caravan, bounded by what the origin's town hall lets it load. Returns
    // how many items left.
    private static int send(MinecraftServer server, SettlementData data, MarketConfig.Caravans config,
            Member from, Member to, Item item, int amount, String why, long gameTime) {
        if (amount <= 0) {
            return 0;
        }
        // At least a stack. A paid scan refuses a colony whose town hall is not rated yet
        // (load cap 0), but an empire helping a young member is the case this exists for.
        final int cap = Math.max(ONE_STACK, config.maxLoadFor(
                com.thee.the_e.colony.ColonyLevel.key(server, from.settlement()),
                CaravanService.distanceBetween(from.settlement(), to.settlement())))
                // A Stable horse's bags and cart carry more on top (#7), as on a paid caravan.
                + CaravanService.mountCapacity(server, data, from.settlement());
        final int load = Math.min(amount, cap);
        if (load <= 0) {
            return 0;
        }
        final CaravanService.Dispatch result = CaravanService.stageDirect(server, data, from.settlement(),
                from.settlement(), to.settlement(), item, load, gameTime);
        if (!result.ok()) {
            return 0;
        }
        DebugLog.log(server, DebugLog.Channel.CARAVAN, () -> String.format(
                "%s -> %s (free trade): %d x %s %s",
                from.settlement().name(), to.settlement().name(), result.shipped(),
                BuiltInRegistries.ITEM.getKey(item).getPath(), why));
        return result.shipped();
    }

    private static String describe(ColonyIntegration.Want want) {
        return want.item() == Items.AIR ? "a colony request"
                : "a request for " + BuiltInRegistries.ITEM.getKey(want.item()).getPath();
    }
}
