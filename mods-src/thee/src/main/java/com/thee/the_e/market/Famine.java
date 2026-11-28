package com.thee.the_e.market;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.core.component.DataComponents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.Item;

// The famine price: food costs more at a colony whose citizens are going hungry.
//
// Replaces village.FoodSecurity (cut 1.41.0). That class ran a larder simulation of its own:
// citizens x a ration per day against the edible goods in thee's TRADE LEDGER, and from that
// it priced a famine, ordered food by caravan and held back a food reserve from export. All
// three read the wrong shelf. Minecolonies citizens eat from their colony's restaurant and
// warehouse, never from the trade ledger, and the station pushes food above quota OUT of the
// ledger and back to the warehouse - so a colony with a full kitchen could read as starving
// and pay six times the price for bread it did not need.
//
// What survives is the one thing the design wanted from it: "food prices should increase if
// there is not enough food available for the NPCs to eat." The input is now the citizens'
// own saturation, read through ColonyIntegration.hunger, which Minecolonies maintains and
// which answers with no chunks loaded. The caravan food order went with the rest: a hungry
// colony's cooks raise Minecolonies requests for food, and those already reach the caravan
// scan through ColonyDemand like any other request.
//
// NO-ARBITRAGE: the multiplier depends only on citizen saturation, which no trade at this
// colony's shelf moves, so it is the same number before and after any order. A factor that is
// constant across a trade scales bid and ask together and cannot open a round trip.
public final class Famine {
    // Hunger per settlement, memoised for one game tick. A caravan scan prices the same
    // colony's food many times in one tick, and each read walks its citizen list; the answer
    // cannot change within the tick, so the memo changes cost and never a result.
    private static final Map<UUID, Double> HUNGER = new HashMap<>();
    private static long hungerTick = Long.MIN_VALUE;

    private Famine() {
    }

    // Nutrition per unit, or 0 for anything that is not edible. Floored at 1 for an edible
    // item whose nutrition is 0 (some modded foods, suspicious stew), so "edible" and "counts
    // as food" can never disagree.
    public static double nutritionOf(Item item) {
        FoodProperties food = item.components().get(DataComponents.FOOD);
        return food == null ? 0.0D : Math.max(1.0D, food.nutrition());
    }

    public static boolean isEdible(Item item) {
        return nutritionOf(item) > 0.0D;
    }

    // 0 (fed) to 1 (every citizen at zero saturation). 0 when the settlement has no colony
    // behind it, nobody lives there, Minecolonies is absent, or the price is switched off.
    public static double hunger(MinecraftServer server, Settlement settlement) {
        MarketConfig.FoodNeeds config = MarketData.config().foodNeeds();
        if (!config.enabled()) {
            return 0.0D;
        }
        long now = server.overworld().getGameTime();
        if (now != hungerTick) {
            HUNGER.clear();
            hungerTick = now;
        }
        Double cached = HUNGER.get(settlement.id());
        if (cached != null) {
            return cached;
        }
        StationLedger ledger = SettlementData.get(server).ledgerForSettlement(settlement.id());
        double hunger = ledger == null ? 0.0D
                : ColonyIntegration.hunger(new ColonyIntegration.ColonyRef(ledger.colonyId(), ledger.dimension()),
                        config.comfortSaturation());
        HUNGER.put(settlement.id(), hunger);
        return hunger;
    }

    // max_price_multiplier ^ hunger: 1.0 for a fed colony, the full multiplier for a starving
    // one, and smooth in between. Exponential so the last of the food is dearer than the
    // first of the shortage: at 6.0 a colony half-way hungry pays about 2.4x.
    public static double priceMultiplier(MinecraftServer server, Settlement settlement) {
        double hunger = hunger(server, settlement);
        if (hunger <= 0.0D) {
            return 1.0D;
        }
        double max = Math.max(1.0D, MarketData.config().foodNeeds().maxPriceMultiplier());
        return Math.pow(max, Math.min(1.0D, hunger));
    }

    // Three states for the caravan debug channel, which logs on change.
    public static String status(MinecraftServer server, Settlement settlement) {
        double hunger = hunger(server, settlement);
        if (hunger >= 0.5D) {
            return "famine";
        }
        return hunger > 0.0D ? "hungry" : "fed";
    }

    // One line for the debug channel and the admin info command.
    public static String describe(MinecraftServer server, Settlement settlement) {
        double hunger = hunger(server, settlement);
        return String.format(Locale.ROOT, "food: citizens %.0f%% hungry (%s), food prices x%.2f",
                hunger * 100.0D, status(server, settlement), priceMultiplier(server, settlement));
    }
}
