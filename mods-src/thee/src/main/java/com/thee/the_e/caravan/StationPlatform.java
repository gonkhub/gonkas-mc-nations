package com.thee.the_e.caravan;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.thee.the_e.freight.Consignment;
import com.thee.the_e.freight.FreightData;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.PlatformParcel;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;

// THE PLATFORM BETWEEN A TRAIN AND THE STATION (thee 1.52.0, gonkhub/gonkas-mc-nations#35).
//
// The user liked Colony Logistics' Packer Agents walking out to a train and unloading it, and asked
// for that in thee's own trade system, with one hard rule: trade must still happen with nobody
// online. So the platform is a STEP, not a gate:
//
//   - A colony with Station Hands at work (StationLedger.handsActive, refreshed by the hut while the
//     colony is loaded) has its train cargo set down here, and the hands carry it into the station
//     a stack a trip (colony/station/StationHandAI). Outgoing goods only go aboard once a hand has
//     carried them out (StationLedger.platformOut).
//   - A colony with no hands, or one that has unloaded, is exactly as before: cargo lands at once,
//     and a train takes everything waiting. Anything still on the platform when the hands stop
//     lands on its own (tick), so goods never strand there.
//
// Money is untouched by all of this. A direct sale is paid when the train unloads, as it always
// was; the platform only decides when the goods become usable in the colony.
//
// NAMES NO MINECOLONIES TYPE; the AI reaches the ledger through here.
public final class StationPlatform {

    private StationPlatform() {
    }

    // The most one hand carries in one trip.
    public static final int CARRY = 64;

    // Puts goods unloaded from a train into the colony: on the platform when hands are at work,
    // otherwise straight in. Returns how many were taken off the train.
    public static int receive(MinecraftServer server, SettlementData data, Settlement here, PlatformParcel parcel,
            long gameTime) {
        final StationLedger ledger = data.ledgerForSettlement(here.id());
        if (ledger != null && ledger.handsActive(gameTime)) {
            ledger.addToPlatform(parcel);
            return parcel.count();
        }
        return land(server, data, here, parcel, parcel.count(), gameTime);
    }

    // Moves up to `count` of a parcel from the platform into the station: the one place goods on
    // the platform become the colony's. Used by a hand finishing a trip and by the fallback below.
    public static int carryIn(MinecraftServer server, SettlementData data, Settlement here, PlatformParcel which,
            int count, long gameTime) {
        final StationLedger ledger = data.ledgerForSettlement(here.id());
        if (ledger == null) {
            return 0;
        }
        final int taken = ledger.takeFromPlatform(which, count);
        if (taken <= 0) {
            return 0;
        }
        final int landed = land(server, data, here, new PlatformParcel(which.item(), taken, which.shipment()), taken,
                gameTime);
        if (landed < taken) {
            // The station is full: what did not fit goes back down on the platform.
            ledger.addToPlatform(new PlatformParcel(which.item(), taken - landed, which.shipment()));
        }
        return landed;
    }

    // What an instant unload did before 1.52.0, for one parcel: a routed sale's goods go to
    // TradeNetwork, a direct sale's onto the shelf, counted against the colony's orders.
    private static int land(MinecraftServer server, SettlementData data, Settlement here, PlatformParcel parcel,
            int count, long gameTime) {
        if (count <= 0) {
            return 0;
        }
        if (parcel.shipment().isPresent()) {
            return TradeNetwork.arrived(server, data, parcel.shipment().get(), here, parcel.item(), count, gameTime);
        }
        final var stock = data.stock(here);
        stock.markFreshIfEmpty(parcel.item(), gameTime);
        final int accepted = stock.deposit(parcel.item(), count);
        if (accepted > 0) {
            com.thee.the_e.stock.StationStats.received(data, here.id(), parcel.item(), accepted);
            TradeNetwork.countOffOrders(data, here, parcel.item(), accepted);
            CaravanService.rememberDelivery(here.id(), parcel.item(), accepted, gameTime);
        }
        return accepted;
    }

    // How much of `item` may go aboard a train at `origin` right now: everything waiting when nobody
    // works the platform, otherwise only what the hands have carried out.
    public static int loadable(SettlementData data, Settlement origin, Item item, int waiting, long gameTime) {
        final StationLedger ledger = data.ledgerForSettlement(origin.id());
        if (ledger == null || !ledger.handsActive(gameTime)) {
            return waiting;
        }
        return Math.min(waiting, ledger.stagedOut(item));
    }

    // A train took `count` of `item` that the hands had carried out.
    public static void loaded(SettlementData data, Settlement origin, Item item, int count) {
        final StationLedger ledger = data.ledgerForSettlement(origin.id());
        if (ledger != null) {
            ledger.setStagedOut(item, ledger.stagedOut(item) - count);
        }
    }

    // What the hands still have to carry OUT: goods waiting for a train at this colony, less what is
    // already on the platform. Item -> count.
    public static Map<Item, Integer> toCarryOut(MinecraftServer server, SettlementData data, Settlement origin) {
        final StationLedger ledger = data.ledgerForSettlement(origin.id());
        final Map<Item, Integer> waiting = new HashMap<>();
        if (ledger == null) {
            return waiting;
        }
        for (Consignment consignment : FreightData.get(server).waiting()) {
            if (consignment.originId().equals(origin.id())) {
                waiting.merge(consignment.item(), consignment.amount(), Integer::sum);
            }
        }
        waiting.replaceAll((item, count) -> count - ledger.stagedOut(item));
        waiting.values().removeIf(count -> count <= 0);
        return waiting;
    }

    // A hand set `count` of `item` down on the platform for the next train.
    public static void carriedOut(SettlementData data, Settlement origin, Item item, int count) {
        final StationLedger ledger = data.ledgerForSettlement(origin.id());
        if (ledger != null) {
            ledger.setStagedOut(item, ledger.stagedOut(item) + count);
        }
    }

    // Server tick, on the freight interval. Where nobody works the platform any more (the colony
    // unloaded, the hands were fired, or a restart), whatever was left on it lands now and the
    // outgoing tally is dropped, so goods never wait there for a hand that is not coming.
    public static void tick(MinecraftServer server, SettlementData data, long gameTime) {
        for (StationLedger ledger : data.stationLedgers()) {
            if (ledger.handsActive(gameTime) || (ledger.platformIn().isEmpty() && ledger.platformOut().isEmpty())) {
                continue;
            }
            final Settlement here = ledger.settlementId().map(data::byId).orElse(null);
            if (here == null) {
                continue;
            }
            for (PlatformParcel parcel : List.copyOf(ledger.platformIn())) {
                carryIn(server, data, here, parcel, parcel.count(), gameTime);
            }
            ledger.clearStagedOut();
        }
    }
}
