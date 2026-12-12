package com.thee.the_e.stock;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.theE;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;

// LUXURY GOODS (thee 1.63.0, gonkhub/gonkas-mc-nations#104).
//
// A luxury is any item in #thee:luxury_goods. thee adds none itself: atlas fills the tag with
// its regional specialties, one per themed region and rarer sea, each found only there. What a
// colony gets from them is the user's ruling (2026-12-09): "a luxury good that increases citizen
// happiness when you have them... if you have a bunch of different luxury goods stocked".
//
//   - STOCKED MEANS AT THE CARAVAN STATION. Luxuries count while they sit in the station's
//     store, and the Station Hands never carry them off to the Warehouse (keep() is everything).
//     One place to look, one place they are used up from.
//   - VARIETY, NOT BULK. The bonus goes by how many different kinds are in stock, full at
//     FULL_KINDS. A stack of one kind is worth exactly what one of it is.
//   - THEY ARE USED UP SLOWLY. Each dawn every kind in stock loses one per CITIZENS_PER_UNIT
//     citizens (at least one), so a colony keeps wanting more and the routes keep running.
//   - SO COLONIES TRADE THEM. A colony wants KEEP of every kind and sells whatever it holds
//     above that, with no minimum load: eight pearls are a shipment worth sending.
//
// The happiness itself is a MineColonies modifier on each citizen, "luxuries", shown in the
// citizen's happiness window with the others. A colony with none has the modifier at no weight,
// so going without costs nothing; luxuries only ever add.
public final class Luxuries {

    public static final TagKey<Item> TAG =
            TagKey.create(Registries.ITEM, ResourceLocation.fromNamespaceAndPath(theE.MODID, "luxury_goods"));

    // How many of each kind a colony keeps for itself. The rest is for sale.
    public static final int KEEP = 8;
    // Kinds in stock for the whole bonus.
    public static final int FULL_KINDS = 8;
    // The modifier's factor with FULL_KINDS in stock (1.0 is "content"), and its weight beside
    // MineColonies' own modifiers.
    public static final double MAX_FACTOR = 2.0D;
    public static final double WEIGHT = 2.0D;
    // Spurs, before the market's usual adjustments. No recipe makes one, so nothing derives it.
    public static final double BASE_PRICE = 60.0D;
    // One of each kind in stock is used up per this many citizens, each dawn.
    public static final int CITIZENS_PER_UNIT = 25;

    private static final long INTERVAL_TICKS = 1200L;
    private static final long DAY_TICKS = 24000L;
    // Citizens are born and hired between passes: the modifier is re-applied this often even
    // when the colony's kinds have not changed.
    private static final long REAPPLY_TICKS = 12000L;

    // The factor last applied to each colony, by ledger description. Memory only: a restart
    // re-applies it once, which is harmless.
    private static final Map<String, Double> APPLIED = new HashMap<>();

    private Luxuries() {
    }

    public static boolean is(Item item) {
        return item.builtInRegistryHolder().is(TAG);
    }

    public static List<Item> all() {
        final List<Item> out = new ArrayList<>();
        for (Holder<Item> holder : BuiltInRegistries.ITEM.getTagOrEmpty(TAG)) {
            out.add(holder.value());
        }
        return out;
    }

    // How many different luxuries this station has in stock.
    public static int kinds(StationLedger ledger) {
        int kinds = 0;
        for (Map.Entry<Item, Integer> held : ledger.goods().entrySet()) {
            if (held.getValue() > 0 && is(held.getKey())) {
                kinds++;
            }
        }
        return kinds;
    }

    // The happiness factor for `kinds` in stock: 1.0 with none, MAX_FACTOR from FULL_KINDS up.
    public static double factor(int kinds) {
        final int counted = Math.max(0, Math.min(FULL_KINDS, kinds));
        return 1.0D + (MAX_FACTOR - 1.0D) * counted / FULL_KINDS;
    }

    // How many of each kind a colony of `citizens` uses up in a day.
    public static int dailyUse(int citizens) {
        return Math.max(1, (citizens + CITIZENS_PER_UNIT - 1) / CITIZENS_PER_UNIT);
    }

    // What this colony still wants: every kind up to KEEP. Joins the colony's other wants
    // (ColonyDemand.wants), so the ordinary trade scan buys them from whoever has spare.
    public static List<ColonyIntegration.Want> wants(StationLedger ledger) {
        final List<ColonyIntegration.Want> out = new ArrayList<>();
        // An outpost (#116) has no citizens to keep happy, so it asks for none.
        if (!ledger.hasStation() || ledger.isOutpost()) {
            return out;
        }
        for (Item item : all()) {
            final int missing = KEEP - ledger.count(item);
            if (missing > 0) {
                out.add(new ColonyIntegration.Want(item, stack -> stack.is(item), missing));
            }
        }
        return out;
    }

    // Uses up a day's luxuries at `ledger`'s colony. Returns how many items went.
    public static int consume(StationLedger ledger, int citizens) {
        if (citizens <= 0) {
            return 0;
        }
        final int each = dailyUse(citizens);
        int gone = 0;
        for (Item item : new ArrayList<>(ledger.goods().keySet())) {
            if (is(item)) {
                gone += ledger.debit(item, each);
            }
        }
        return gone;
    }

    // Server tick. Once a minute per colony with a station: at dawn the day's luxuries are used
    // up, and whenever the number of kinds changed the citizens' modifier is set again.
    public static void tick(MinecraftServer server, SettlementData data, long gameTime) {
        if (gameTime % INTERVAL_TICKS != 0L) {
            return;
        }
        final boolean dawn = gameTime % DAY_TICKS < INTERVAL_TICKS;
        final boolean reapply = gameTime % REAPPLY_TICKS == 0L;
        for (StationLedger ledger : data.stationLedgers()) {
            if (!ledger.hasStation() || ledger.settlementId().isEmpty()) {
                continue;
            }
            final ColonyIntegration.ColonyRef ref =
                    new ColonyIntegration.ColonyRef(ledger.colonyId(), ledger.dimension());
            if (dawn) {
                consume(ledger, ColonyIntegration.citizenCount(ref));
            }
            final int kinds = kinds(ledger);
            final double factor = factor(kinds);
            final String key = ledger.describe();
            final Double before = APPLIED.get(key);
            // A colony that has never had a luxury gets no modifier at all.
            if (before == null && kinds == 0) {
                continue;
            }
            if (reapply || before == null || before != factor) {
                ColonyIntegration.setLuxuryHappiness(ref, factor, kinds > 0 ? WEIGHT : 0.0D);
                APPLIED.put(key, factor);
            }
        }
    }
}
