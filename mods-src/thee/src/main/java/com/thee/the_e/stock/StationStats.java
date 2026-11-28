package com.thee.the_e.stock;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import com.thee.the_e.settlement.SettlementData;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;

// LIFETIME TRADE FIGURES FOR A COLONY'S CARAVAN STATION (thee 1.45.0), shown on the station's
// Trade Stats tab.
//
// Kept on the StationLedger rather than on a hut, for the reason the ledger itself is: a colony
// may run several station huts as frontages onto one store, and breaking one must not wipe the
// record. "This station's" figures therefore mean this colony's.
//
// What counts, so the tab can be read without guessing:
//   - items sent / received: goods that LEFT this colony on a caravan or a train, and goods that
//     were SHELVED here on arrival. A relay passing through counts at neither end of the bridge.
//   - spurs earned / spent: every coin movement of trade, refunds netted back out. Earned is
//     payment for goods delivered, freight, and relay fees; spent is what this colony paid as a
//     buyer. Trade inside a nation is free, so it moves goods here and no spurs.
//   - caravans departed / received: caravans only (a train is not a caravan), counted once per
//     leg that physically set off from or unloaded at this colony.
public final class StationStats {

    public static final Codec<StationStats> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.unboundedMap(BuiltInRegistries.ITEM.byNameCodec(), Codec.LONG)
                    .optionalFieldOf("sent", Map.of()).forGetter(s -> s.sent),
            Codec.unboundedMap(BuiltInRegistries.ITEM.byNameCodec(), Codec.LONG)
                    .optionalFieldOf("received", Map.of()).forGetter(s -> s.received),
            Codec.LONG.optionalFieldOf("earned", 0L).forGetter(s -> s.earned),
            Codec.LONG.optionalFieldOf("spent", 0L).forGetter(s -> s.spent),
            Codec.INT.optionalFieldOf("departed", 0).forGetter(s -> s.departed),
            Codec.INT.optionalFieldOf("arrived", 0).forGetter(s -> s.arrived)
    ).apply(instance, StationStats::new));

    private final Map<Item, Long> sent = new HashMap<>();
    private final Map<Item, Long> received = new HashMap<>();
    private long earned;
    private long spent;
    private int departed;
    private int arrived;

    public StationStats() {
    }

    private StationStats(Map<Item, Long> sent, Map<Item, Long> received, long earned, long spent,
            int departed, int arrived) {
        this.sent.putAll(sent);
        this.received.putAll(received);
        this.earned = earned;
        this.spent = spent;
        this.departed = departed;
        this.arrived = arrived;
    }

    public Map<Item, Long> sent() {
        return sent;
    }

    public Map<Item, Long> received() {
        return received;
    }

    public long earned() {
        return earned;
    }

    public long spent() {
        return spent;
    }

    public int departed() {
        return departed;
    }

    public int arrived() {
        return arrived;
    }

    // ---- recording, by settlement -------------------------------------------------------
    //
    // Static and keyed on the settlement so each call site in the caravan and freight code is
    // one line, and a settlement with no station ledger (no station ever built) is a no-op
    // rather than a null check at every site.

    private static StationLedger ledger(SettlementData data, UUID settlement) {
        return settlement == null ? null : data.ledgerForSettlement(settlement);
    }

    public static void sent(SettlementData data, UUID settlement, Map<Item, Integer> cargo, boolean caravan) {
        final StationLedger ledger = ledger(data, settlement);
        if (ledger == null) {
            return;
        }
        cargo.forEach((item, count) -> {
            if (count > 0) {
                ledger.stats().sent.merge(item, (long) count, Long::sum);
            }
        });
        if (caravan) {
            ledger.stats().departed++;
        }
        ledger.statsChanged();
    }

    public static void received(SettlementData data, UUID settlement, Item item, int count) {
        final StationLedger ledger = ledger(data, settlement);
        if (ledger == null || count <= 0) {
            return;
        }
        ledger.stats().received.merge(item, (long) count, Long::sum);
        ledger.statsChanged();
    }

    public static void caravanArrived(SettlementData data, UUID settlement) {
        final StationLedger ledger = ledger(data, settlement);
        if (ledger == null) {
            return;
        }
        ledger.stats().arrived++;
        ledger.statsChanged();
    }

    // Negative amounts are refunds of earlier earnings or payments and net straight back out.
    public static void earned(SettlementData data, UUID settlement, long spurs) {
        final StationLedger ledger = ledger(data, settlement);
        if (ledger == null || spurs == 0L) {
            return;
        }
        ledger.stats().earned += spurs;
        ledger.statsChanged();
    }

    public static void spent(SettlementData data, UUID settlement, long spurs) {
        final StationLedger ledger = ledger(data, settlement);
        if (ledger == null || spurs == 0L) {
            return;
        }
        ledger.stats().spent += spurs;
        ledger.statsChanged();
    }
}
