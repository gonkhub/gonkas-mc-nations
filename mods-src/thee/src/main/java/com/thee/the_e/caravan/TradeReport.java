package com.thee.the_e.caravan;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.thee.the_e.colony.ColonyDemand;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.freight.Consignment;
import com.thee.the_e.freight.FreightData;
import com.thee.the_e.freight.Waybill;
import com.thee.the_e.market.MarketConfig;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.stock.StationOrder;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

// WHAT THE STATION'S TRADE TABS SHOW (thee 1.51.0, gonkhub/gonkas-mc-nations#33).
//
// One place that turns the server's trade state into rows for one colony: Shipments, Network,
// Exports and Imports. The hut modules (colony/station) only write these to the client and the
// windows only draw them, so everything a player is told is decided here, where the headless
// scenarios can check it without Minecolonies or a client.
//
// NAMES NO MINECOLONIES TYPE, which is why it lives in caravan/ and not colony/station.
//
// Every row carries its state as a translation key plus plain arguments, never as finished text:
// the server does not know the player's language.
public final class TradeReport {

    private TradeReport() {
    }

    // ---- Shipments --------------------------------------------------------------------

    // One parcel of goods coming to or leaving this colony. `other` is the colony at the far end of
    // the SALE (not of the current leg); `via` names the leg it is on when that differs, so a
    // routed sale reads "from Subwayn ... via Banana City > here".
    public record ShipmentRow(boolean outbound, String other, Item item, int count, String state, String arg,
            long eta, String via) {
    }

    public static List<ShipmentRow> shipments(MinecraftServer server, SettlementData data, Settlement self) {
        final long now = server.overworld().getGameTime();
        final UUID me = self.id();
        final List<ShipmentRow> rows = new ArrayList<>();
        final MarketConfig.CaravanStaging staging = MarketData.config().caravanStaging();
        final FreightData freight = FreightData.get(server);

        // Direct trade: the leg IS the sale.
        for (CaravanJob job : data.stagingJobs()) {
            if (job.shipmentId().isPresent()) {
                continue;
            }
            final boolean out = job.originId().equals(me);
            if (!out && !job.trueDestinationId().equals(me)) {
                continue;
            }
            rows.add(new ShipmentRow(out, name(data, out ? job.trueDestinationId() : job.originId()), job.item(),
                    job.amount(), "packing",
                    job.provisioned() + "/" + CaravanService.provisionsRequired(data, job, staging), 0L, ""));
        }
        for (Caravan caravan : data.caravans()) {
            if (caravan.shipmentId().isPresent() || caravan.isEmpty()) {
                continue;
            }
            final UUID to = caravan.finalDestination().orElse(caravan.destinationId());
            final boolean out = caravan.originId().equals(me);
            if (!out && !to.equals(me)) {
                continue;
            }
            for (Map.Entry<Item, Integer> entry : caravan.cargo().entrySet()) {
                rows.add(new ShipmentRow(out, name(data, out ? to : caravan.originId()), entry.getKey(),
                        entry.getValue(), "road", "", Math.max(0L, caravan.ticksRemaining(now)), ""));
            }
        }
        for (Consignment c : freight.waiting()) {
            if (c.shipmentId().isPresent()) {
                continue;
            }
            final boolean out = c.originId().equals(me);
            if (!out && !c.destinationId().equals(me)) {
                continue;
            }
            rows.add(new ShipmentRow(out, name(data, out ? c.destinationId() : c.originId()), c.item(), c.amount(),
                    waitingState(server, data, c.originId(), c.destinationId()), waitingArg(server, data,
                            c.originId(), c.destinationId()), 0L, ""));
        }
        for (Waybill w : freight.aboard()) {
            if (w.shipmentId().isPresent()) {
                continue;
            }
            final boolean out = w.originId().equals(me);
            if (!out && !w.destinationId().equals(me)) {
                continue;
            }
            rows.add(new ShipmentRow(out, name(data, out ? w.destinationId() : w.originId()), w.item(), w.count(),
                    Waybill.TRAIN.equals(w.carrier()) ? "aboard_train" : "aboard_vessel",
                    w.trainName(), 0L, ""));
        }

        // Routed sales: one row per piece, wherever that piece is now.
        for (Shipment sale : TradeNetworkData.get(server).shipments()) {
            final boolean out = sale.sellerId().equals(me);
            if (!out && !sale.buyerId().equals(me)) {
                continue;
            }
            final String other = name(data, out ? sale.buyerId() : sale.sellerId());
            final UUID id = sale.id();
            for (CaravanJob job : data.stagingJobs()) {
                if (job.shipmentId().map(id::equals).orElse(false)) {
                    rows.add(new ShipmentRow(out, other, job.item(), job.amount(), "packing",
                            job.provisioned() + "/" + CaravanService.provisionsRequired(data, job, staging), 0L,
                            leg(data, job.originId(), job.destinationId())));
                }
            }
            for (Caravan caravan : data.caravans()) {
                if (caravan.shipmentId().map(id::equals).orElse(false)) {
                    for (Map.Entry<Item, Integer> entry : caravan.cargo().entrySet()) {
                        rows.add(new ShipmentRow(out, other, entry.getKey(), entry.getValue(), "road", "",
                                Math.max(0L, caravan.ticksRemaining(now)),
                                leg(data, caravan.originId(), caravan.destinationId())));
                    }
                }
            }
            for (Consignment c : freight.waiting()) {
                if (c.shipmentId().map(id::equals).orElse(false)) {
                    rows.add(new ShipmentRow(out, other, c.item(), c.amount(),
                            waitingState(server, data, c.originId(), c.destinationId()),
                            waitingArg(server, data, c.originId(), c.destinationId()), 0L,
                            leg(data, c.originId(), c.destinationId())));
                }
            }
            for (Waybill w : freight.aboard()) {
                if (w.shipmentId().map(id::equals).orElse(false)) {
                    rows.add(new ShipmentRow(out, other, w.item(), w.count(),
                            Waybill.TRAIN.equals(w.carrier()) ? "aboard_train" : "aboard_vessel", w.trainName(), 0L,
                            leg(data, w.originId(), w.destinationId())));
                }
            }
            for (Shipment.Held held : sale.held()) {
                rows.add(new ShipmentRow(out, other, sale.item(), held.count(), "held", name(data, held.at()), 0L,
                        ""));
            }
        }
        rows.sort(Comparator.comparing(ShipmentRow::outbound).thenComparingLong(ShipmentRow::eta));
        return rows;
    }

    private static String waitingState(MinecraftServer server, SettlementData data, UUID from, UUID to) {
        final Settlement a = data.byId(from);
        final Settlement b = data.byId(to);
        if (a != null && b != null && !com.thee.the_e.freight.Vessels.linkKind(server, a, b).isEmpty()
                && !com.thee.the_e.freight.FreightService.served(server, data, a, b)) {
            return "waiting_vessel";
        }
        return "waiting_train";
    }

    private static String waitingArg(MinecraftServer server, SettlementData data, UUID from, UUID to) {
        final Settlement a = data.byId(from);
        final Settlement b = data.byId(to);
        return a == null || b == null ? "" : com.thee.the_e.freight.Vessels.linkKind(server, a, b);
    }

    private static String leg(SettlementData data, UUID from, UUID to) {
        return name(data, from) + " > " + name(data, to);
    }

    // ---- Network ----------------------------------------------------------------------

    // A colony this one can trade with. `mode` is how the goods would go: road, rail, water, or
    // mixed when the path changes carrier. `sells` is what that colony has for sale, most first.
    public record NetworkRow(String name, int distance, int stops, String mode, String via, List<Item> sells) {
    }

    public static List<NetworkRow> network(MinecraftServer server, SettlementData data, Settlement self) {
        final List<NetworkRow> rows = new ArrayList<>();
        for (Settlement other : TradeNetwork.reachable(server, data, self)) {
            final List<Settlement> path = TradeNetwork.path(server, data, self, other);
            if (path == null) {
                continue;
            }
            final Set<String> modes = new LinkedHashSet<>();
            for (int i = 1; i < path.size(); i++) {
                modes.add(edgeMode(server, data, path.get(i - 1), path.get(i)));
            }
            final StringBuilder via = new StringBuilder();
            for (int i = 1; i < path.size() - 1; i++) {
                via.append(via.length() == 0 ? "" : ", ").append(path.get(i).name());
            }
            rows.add(new NetworkRow(other.name(), TradeNetwork.pathDistance(path), path.size() - 2,
                    modes.size() == 1 ? modes.iterator().next() : "mixed", via.toString(), sells(data, other, 3)));
        }
        rows.sort(Comparator.comparingInt(NetworkRow::stops).thenComparingInt(NetworkRow::distance));
        return rows;
    }

    static String edgeMode(MinecraftServer server, SettlementData data, Settlement a, Settlement b) {
        if (!com.thee.the_e.freight.FreightService.shouldFreight(server, data, a, b)) {
            return "road";
        }
        if (com.thee.the_e.rail.RailLinks.isAvailable() && com.thee.the_e.rail.RailLinks.linked(server, data, a, b,
                MarketData.config().caravans().railStationRange())) {
            return "rail";
        }
        return "water";
    }

    // What `colony` has for sale right now, biggest first, at most `limit` kinds.
    public static List<Item> sells(SettlementData data, Settlement colony, int limit) {
        final StationLedger ledger = data.ledgerForSettlement(colony.id());
        if (ledger == null) {
            return List.of();
        }
        final List<Map.Entry<Item, Integer>> offer = new ArrayList<>();
        for (Map.Entry<Item, Integer> held : ledger.goods().entrySet()) {
            final int forSale = Math.min(held.getValue(), ledger.exportTarget(held.getKey()));
            if (forSale > 0) {
                offer.add(Map.entry(held.getKey(), forSale));
            }
        }
        offer.sort(Map.Entry.<Item, Integer>comparingByValue().reversed());
        final List<Item> out = new ArrayList<>();
        for (int i = 0; i < offer.size() && i < limit; i++) {
            out.add(offer.get(i).getKey());
        }
        return out;
    }

    // ---- Exports ----------------------------------------------------------------------

    // `quota` is the player's own amount (zero for none); `auto` the automatic one; `never` the
    // player's opt-out from automatic export.
    public record ExportRow(Item item, int held, int quota, int auto, boolean never) {
    }

    public static List<ExportRow> exports(SettlementData data, StationLedger ledger) {
        final Set<Item> items = new LinkedHashSet<>(ledger.quotas().keySet());
        items.addAll(ledger.autoExports().keySet());
        items.addAll(ledger.neverExports());
        final List<ExportRow> rows = new ArrayList<>();
        for (Item item : items) {
            rows.add(new ExportRow(item, ledger.count(item), ledger.quota(item), ledger.autoExport(item),
                    ledger.neverExports(item)));
        }
        rows.sort(Comparator.comparing(row -> BuiltInRegistries.ITEM.getKey(row.item()).toString()));
        return rows;
    }

    // ---- Imports ----------------------------------------------------------------------

    // `state`/`arg`: why the order is where it is, from OrderBook's last pass (thee 1.51.1): coming,
    // fetching (arg: the seller fetching it from its Warehouse), cannot_afford, over_cap, nobody, or
    // waiting before the first pass has looked at it.
    public record OrderRow(UUID id, Item item, int ordered, int remaining, long maxPrice, int coming, String state,
            String arg) {
    }

    // `item` is AIR for a request any of several items fills ("food", "any planks").
    public record RequestRow(Item item, int wanted, int coming) {
    }

    public static List<OrderRow> orders(SettlementData data, Settlement self, StationLedger ledger) {
        final List<OrderRow> rows = new ArrayList<>();
        for (StationOrder order : ledger.orders()) {
            final String[] status = OrderBook.status(self.id(), order.item());
            rows.add(new OrderRow(order.id(), order.item(), order.ordered(), order.remaining(), order.maxPrice(),
                    data.inboundCargo(self.id(), order.item()), status == null ? "waiting" : status[0],
                    status == null ? "" : status[1]));
        }
        return rows;
    }

    public static List<RequestRow> requests(MinecraftServer server, SettlementData data, Settlement self) {
        final List<RequestRow> rows = new ArrayList<>();
        for (ColonyIntegration.Want want : ColonyDemand.colonyWants(server, self)) {
            rows.add(new RequestRow(want.item(), want.count(), CaravanService.covered(data, self, want)));
        }
        return rows;
    }

    // ---- the wire ---------------------------------------------------------------------
    //
    // Written by the hut modules, read by their views. Kept beside the rows so the two halves
    // cannot drift apart.

    public static void writeShipments(RegistryFriendlyByteBuf buf, List<ShipmentRow> rows) {
        buf.writeVarInt(rows.size());
        for (ShipmentRow row : rows) {
            buf.writeBoolean(row.outbound());
            buf.writeUtf(row.other());
            writeItem(buf, row.item());
            buf.writeVarInt(row.count());
            buf.writeUtf(row.state());
            buf.writeUtf(row.arg());
            buf.writeVarLong(row.eta());
            buf.writeUtf(row.via());
        }
    }

    public static List<ShipmentRow> readShipments(RegistryFriendlyByteBuf buf) {
        final int n = buf.readVarInt();
        final List<ShipmentRow> rows = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            rows.add(new ShipmentRow(buf.readBoolean(), buf.readUtf(), readItem(buf), buf.readVarInt(), buf.readUtf(),
                    buf.readUtf(), buf.readVarLong(), buf.readUtf()));
        }
        return rows;
    }

    public static void writeNetwork(RegistryFriendlyByteBuf buf, List<NetworkRow> rows) {
        buf.writeVarInt(rows.size());
        for (NetworkRow row : rows) {
            buf.writeUtf(row.name());
            buf.writeVarInt(row.distance());
            buf.writeVarInt(row.stops());
            buf.writeUtf(row.mode());
            buf.writeUtf(row.via());
            buf.writeVarInt(row.sells().size());
            for (Item item : row.sells()) {
                writeItem(buf, item);
            }
        }
    }

    public static List<NetworkRow> readNetwork(RegistryFriendlyByteBuf buf) {
        final int n = buf.readVarInt();
        final List<NetworkRow> rows = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            final String name = buf.readUtf();
            final int distance = buf.readVarInt();
            final int stops = buf.readVarInt();
            final String mode = buf.readUtf();
            final String via = buf.readUtf();
            final int m = buf.readVarInt();
            final List<Item> sells = new ArrayList<>(m);
            for (int j = 0; j < m; j++) {
                sells.add(readItem(buf));
            }
            rows.add(new NetworkRow(name, distance, stops, mode, via, sells));
        }
        return rows;
    }

    public static void writeExports(RegistryFriendlyByteBuf buf, List<ExportRow> rows) {
        buf.writeVarInt(rows.size());
        for (ExportRow row : rows) {
            writeItem(buf, row.item());
            buf.writeVarInt(row.held());
            buf.writeVarInt(row.quota());
            buf.writeVarInt(row.auto());
            buf.writeBoolean(row.never());
        }
    }

    public static List<ExportRow> readExports(RegistryFriendlyByteBuf buf) {
        final int n = buf.readVarInt();
        final List<ExportRow> rows = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            rows.add(new ExportRow(readItem(buf), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(),
                    buf.readBoolean()));
        }
        return rows;
    }

    public static void writeOrders(RegistryFriendlyByteBuf buf, List<OrderRow> rows) {
        buf.writeVarInt(rows.size());
        for (OrderRow row : rows) {
            buf.writeUUID(row.id());
            writeItem(buf, row.item());
            buf.writeVarInt(row.ordered());
            buf.writeVarInt(row.remaining());
            buf.writeVarLong(row.maxPrice());
            buf.writeVarInt(row.coming());
            buf.writeUtf(row.state());
            buf.writeUtf(row.arg());
        }
    }

    public static List<OrderRow> readOrders(RegistryFriendlyByteBuf buf) {
        final int n = buf.readVarInt();
        final List<OrderRow> rows = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            rows.add(new OrderRow(buf.readUUID(), readItem(buf), buf.readVarInt(), buf.readVarInt(), buf.readVarLong(),
                    buf.readVarInt(), buf.readUtf(), buf.readUtf()));
        }
        return rows;
    }

    public static void writeRequests(RegistryFriendlyByteBuf buf, List<RequestRow> rows) {
        buf.writeVarInt(rows.size());
        for (RequestRow row : rows) {
            writeItem(buf, row.item());
            buf.writeVarInt(row.wanted());
            buf.writeVarInt(row.coming());
        }
    }

    public static List<RequestRow> readRequests(RegistryFriendlyByteBuf buf) {
        final int n = buf.readVarInt();
        final List<RequestRow> rows = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            rows.add(new RequestRow(readItem(buf), buf.readVarInt(), buf.readVarInt()));
        }
        return rows;
    }

    private static void writeItem(RegistryFriendlyByteBuf buf, Item item) {
        buf.writeResourceLocation(BuiltInRegistries.ITEM.getKey(item == null ? Items.AIR : item));
    }

    private static Item readItem(RegistryFriendlyByteBuf buf) {
        return BuiltInRegistries.ITEM.get(buf.readResourceLocation());
    }

    private static String name(SettlementData data, UUID id) {
        final Settlement settlement = data.byId(id);
        return settlement == null ? "" : settlement.name();
    }
}
