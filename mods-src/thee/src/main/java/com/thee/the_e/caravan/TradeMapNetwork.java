package com.thee.the_e.caravan;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.theE;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

// TRADE ROUTES ON THE MAP (thee 1.51.0, gonkhub/gonkas-mc-nations#33).
//
// Every few seconds each player is sent two things for the Xaero world map (client/XaeroRouteLayer):
//   - every link in the trade network, coloured by road, rail or water. Roads, docks and railways
//     are things in the world anybody can walk up to, so everybody sees them.
//   - the shipments moving to or from colonies the player belongs to (owner, or allowed to manage
//     its huts), as markers with what they carry and when they arrive. The user's call: a colony's
//     trade is its own business, so nobody sees anybody else's traffic.
//
// A caravan's marker is placed by its record's progress along the straight line between the two
// colonies of its leg, the same cheap interpolation the porters use; a boat's likewise. Goods
// waiting at a platform or aboard a train are not drawn: thee does not know where a train is.
public final class TradeMapNetwork {

    private static final String VERSION = "3";
    private static final long INTERVAL_TICKS = 100L;

    private TradeMapNetwork() {
    }

    // A line between two colony centres. `mode` 0 road, 1 rail, 2 water.
    public record Line(String dimension, int ax, int az, int bx, int bz, int mode) {
    }

    // A shipment on its way: where it is now, what it carries, how long to go, and the far end.
    public record Marker(String dimension, int x, int z, Item item, int count, long eta, String other,
            boolean outbound) {
    }

    // One kind of goods a colony has for sale and how many.
    public record Sale(Item item, int count) {
    }

    // A colony that can trade (thee 1.57.0, #85): where it is, whether it has a caravan station and
    // a dock, and the most of what it sells. Everybody is sent every colony: what a station offers
    // is what its Network tab already shows any trading partner.
    // `radius` is how far its borders reach from its centre in blocks: a click on the map inside
    // that opens its trade panel (thee 1.58.0, #88).
    public record Node(String dimension, int x, int z, String name, boolean station, boolean dock, int radius,
            List<Sale> sells) {
    }

    private static final int NODE_SELLS = 96;

    public record TradeMap(List<Line> lines, List<Node> nodes, List<Marker> markers) implements CustomPacketPayload {
        public static final Type<TradeMap> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "trade_map"));

        public static final StreamCodec<RegistryFriendlyByteBuf, TradeMap> STREAM_CODEC =
                StreamCodec.of(TradeMapNetwork::write, TradeMapNetwork::read);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private static void write(RegistryFriendlyByteBuf buf, TradeMap map) {
        buf.writeVarInt(map.lines().size());
        for (Line line : map.lines()) {
            buf.writeUtf(line.dimension());
            buf.writeVarInt(line.ax());
            buf.writeVarInt(line.az());
            buf.writeVarInt(line.bx());
            buf.writeVarInt(line.bz());
            buf.writeVarInt(line.mode());
        }
        buf.writeVarInt(map.nodes().size());
        for (Node node : map.nodes()) {
            buf.writeUtf(node.dimension());
            buf.writeVarInt(node.x());
            buf.writeVarInt(node.z());
            buf.writeUtf(node.name());
            buf.writeBoolean(node.station());
            buf.writeBoolean(node.dock());
            buf.writeVarInt(node.radius());
            buf.writeVarInt(node.sells().size());
            for (Sale sale : node.sells()) {
                buf.writeResourceLocation(BuiltInRegistries.ITEM.getKey(sale.item()));
                buf.writeVarInt(sale.count());
            }
        }
        buf.writeVarInt(map.markers().size());
        for (Marker marker : map.markers()) {
            buf.writeUtf(marker.dimension());
            buf.writeVarInt(marker.x());
            buf.writeVarInt(marker.z());
            buf.writeResourceLocation(BuiltInRegistries.ITEM.getKey(marker.item()));
            buf.writeVarInt(marker.count());
            buf.writeVarLong(marker.eta());
            buf.writeUtf(marker.other());
            buf.writeBoolean(marker.outbound());
        }
    }

    private static TradeMap read(RegistryFriendlyByteBuf buf) {
        final int lines = buf.readVarInt();
        final List<Line> l = new ArrayList<>(lines);
        for (int i = 0; i < lines; i++) {
            l.add(new Line(buf.readUtf(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(),
                    buf.readVarInt()));
        }
        final int nodes = buf.readVarInt();
        final List<Node> n = new ArrayList<>(nodes);
        for (int i = 0; i < nodes; i++) {
            final String dimension = buf.readUtf();
            final int x = buf.readVarInt();
            final int z = buf.readVarInt();
            final String name = buf.readUtf();
            final boolean station = buf.readBoolean();
            final boolean dock = buf.readBoolean();
            final int radius = buf.readVarInt();
            final int count = buf.readVarInt();
            final List<Sale> sells = new ArrayList<>(count);
            for (int j = 0; j < count; j++) {
                sells.add(new Sale(BuiltInRegistries.ITEM.get(buf.readResourceLocation()), buf.readVarInt()));
            }
            n.add(new Node(dimension, x, z, name, station, dock, radius, sells));
        }
        final int markers = buf.readVarInt();
        final List<Marker> m = new ArrayList<>(markers);
        for (int i = 0; i < markers; i++) {
            m.add(new Marker(buf.readUtf(), buf.readVarInt(), buf.readVarInt(),
                    BuiltInRegistries.ITEM.get(buf.readResourceLocation()), buf.readVarInt(), buf.readVarLong(),
                    buf.readUtf(), buf.readBoolean()));
        }
        return new TradeMap(l, n, m);
    }

    public static void register(final RegisterPayloadHandlersEvent event) {
        event.registrar(VERSION).optional().playToClient(TradeMap.TYPE, TradeMap.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(
                        () -> com.thee.the_e.client.ClientTradeMap.accept(payload.lines(), payload.nodes(), payload.markers())));
    }

    // Server tick. Costs one network graph read (cached for a minute) and a pass over caravans per
    // player, every five seconds; nothing at all with nobody online.
    public static void tick(MinecraftServer server) {
        if (server.overworld().getGameTime() % INTERVAL_TICKS != 0L || server.getPlayerList().getPlayerCount() == 0) {
            return;
        }
        final SettlementData data = SettlementData.get(server);
        final List<Line> lines = new ArrayList<>();
        for (TradeNetwork.Link link : TradeNetwork.links(server, data)) {
            if (link.a().dimension() != link.b().dimension()) {
                continue;
            }
            lines.add(new Line(link.a().dimension().location().toString(), link.a().center().getX(),
                    link.a().center().getZ(), link.b().center().getX(), link.b().center().getZ(),
                    switch (link.mode()) {
                        case "rail" -> 1;
                        case "water" -> 2;
                        default -> 0;
                    }));
        }
        final List<Line> shared = List.copyOf(lines);
        final List<Node> nodes = nodes(data);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            PacketDistributor.sendToPlayer(player, new TradeMap(shared, nodes, markersFor(server, data, player)));
        }
    }

    // Every colony with a caravan station or a dock.
    static List<Node> nodes(SettlementData data) {
        final List<Node> out = new ArrayList<>();
        for (Settlement settlement : data.all()) {
            final StationLedger ledger = data.ledgerForSettlement(settlement.id());
            if (ledger == null) {
                continue;
            }
            final boolean station = ledger.hasStation();
            final boolean dock = com.thee.the_e.freight.WaterRoutes.hasDock(ledger.colonyId(), ledger.dimension());
            if (!station && !dock) {
                continue;
            }
            final List<Sale> sells = new ArrayList<>();
            if (station) {
                for (Map.Entry<Item, Integer> held : ledger.goods().entrySet()) {
                    final int forSale = Math.min(held.getValue(), ledger.exportTarget(held.getKey()));
                    if (forSale > 0) {
                        sells.add(new Sale(held.getKey(), forSale));
                    }
                }
                sells.sort(java.util.Comparator.comparingInt(Sale::count).reversed());
            }
            out.add(new Node(settlement.dimension().location().toString(), settlement.center().getX(),
                    settlement.center().getZ(), settlement.name(), station, dock,
                    com.thee.the_e.settlement.ClaimService.radiusBlocks(ledger.colonyId(), ledger.dimension()),
                    List.copyOf(sells.subList(0, Math.min(NODE_SELLS, sells.size())))));
        }
        return out;
    }

    static List<Marker> markersFor(MinecraftServer server, SettlementData data, ServerPlayer player) {
        final java.util.Set<UUID> mine = new java.util.HashSet<>();
        for (Settlement settlement : data.all()) {
            if (belongs(data, settlement, player)) {
                mine.add(settlement.id());
            }
        }
        if (mine.isEmpty()) {
            return List.of();
        }
        final long now = server.overworld().getGameTime();
        final TradeNetworkData network = TradeNetworkData.get(server);
        final List<Marker> out = new ArrayList<>();
        for (Caravan caravan : data.caravans()) {
            if (caravan.isEmpty()) {
                continue;
            }
            // The sale's two ends: for a leg of a routed sale, its seller and buyer.
            UUID seller = caravan.originId();
            UUID buyer = caravan.finalDestination().orElse(caravan.destinationId());
            if (caravan.shipmentId().isPresent()) {
                final Shipment sale = network.shipment(caravan.shipmentId().get());
                if (sale != null) {
                    seller = sale.sellerId();
                    buyer = sale.buyerId();
                }
            }
            final boolean outbound = mine.contains(seller);
            if (!outbound && !mine.contains(buyer)) {
                continue;
            }
            final Settlement from = data.byId(caravan.originId());
            final Settlement to = data.byId(caravan.destinationId());
            if (from == null || to == null || from.dimension() != to.dimension()) {
                continue;
            }
            final double t = Math.max(0.0D, Math.min(1.0D, caravan.progress(now)));
            final int x = (int) Math.round(from.center().getX() + (to.center().getX() - from.center().getX()) * t);
            final int z = (int) Math.round(from.center().getZ() + (to.center().getZ() - from.center().getZ()) * t);
            final Settlement other = data.byId(outbound ? buyer : seller);
            for (Map.Entry<Item, Integer> entry : caravan.cargo().entrySet()) {
                out.add(new Marker(from.dimension().location().toString(), x, z, entry.getKey(), entry.getValue(),
                        Math.max(0L, caravan.ticksRemaining(now)), other == null ? "" : other.name(), outbound));
            }
        }
        // NPC boats on a water route: the trip has its own departure and arrival, the waybills
        // aboard say what it carries.
        final com.thee.the_e.freight.FreightData freight = com.thee.the_e.freight.FreightData.get(server);
        for (com.thee.the_e.freight.BoatTrips.Trip trip : com.thee.the_e.freight.BoatTrips.get(server).trips()) {
            final Settlement from = data.byId(trip.originId());
            final Settlement to = data.byId(trip.destinationId());
            if (from == null || to == null || from.dimension() != to.dimension()) {
                continue;
            }
            final long span = Math.max(1L, trip.arrives() - trip.departed());
            final double t = Math.max(0.0D, Math.min(1.0D, (now - trip.departed()) / (double) span));
            final int x = (int) Math.round(from.center().getX() + (to.center().getX() - from.center().getX()) * t);
            final int z = (int) Math.round(from.center().getZ() + (to.center().getZ() - from.center().getZ()) * t);
            for (com.thee.the_e.freight.Waybill bill : freight.aboard()) {
                if (!bill.trainId().equals(trip.boat())) {
                    continue;
                }
                UUID seller = bill.originId();
                UUID buyer = bill.destinationId();
                if (bill.shipmentId().isPresent()) {
                    final Shipment sale = network.shipment(bill.shipmentId().get());
                    if (sale != null) {
                        seller = sale.sellerId();
                        buyer = sale.buyerId();
                    }
                }
                final boolean outbound = mine.contains(seller);
                if (!outbound && !mine.contains(buyer)) {
                    continue;
                }
                final Settlement other = data.byId(outbound ? buyer : seller);
                out.add(new Marker(from.dimension().location().toString(), x, z, bill.item(), bill.count(),
                        Math.max(0L, trip.arrives() - now), other == null ? "" : other.name(), outbound));
            }
        }
        return out;
    }

    // Owner, or allowed to manage the colony's huts: the same people who can use its station.
    private static boolean belongs(SettlementData data, Settlement settlement, ServerPlayer player) {
        if (settlement.owner().map(player.getUUID()::equals).orElse(false)) {
            return true;
        }
        final StationLedger ledger = data.ledgerForSettlement(settlement.id());
        return ledger != null && ColonyIntegration.canManageHuts(
                new ColonyIntegration.ColonyRef(ledger.colonyId(), ledger.dimension()), player);
    }
}
