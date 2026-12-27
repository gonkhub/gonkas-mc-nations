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
// colonies of its leg, the same cheap interpolation the porters use. Goods waiting at a platform
// or aboard a train are not drawn: thee does not know where a train is.
//
// WATER IS DRAWN WHERE IT IS SAILED (thee 1.60.0, #79): a water link is the surveyed path from
// dock to dock (a Sea), thinned to the points that matter, and a boat's marker sits on that path.
public final class TradeMapNetwork {

    // "5" since thee 1.61.0 (#88) added ordering from the map: Home, Quote, Quoted, Order, Cancel.
    // "6" since thee 1.75.0 (#121) says which colonies have no mayor. A client one version apart
    // still joins (the channel is optional); it only has no trade map until it updates.
    private static final String VERSION = "6";
    private static final int MAX_ORDER = 100_000;
    // Blocks a drawn sea route may stray from the surveyed one: under a pixel at any zoom that
    // shows a whole crossing.
    private static final double SEA_TOLERANCE = 24.0D;
    private static final long INTERVAL_TICKS = 100L;

    private TradeMapNetwork() {
    }

    // A line between two colony centres. `mode` 0 road, 1 rail, 2 water.
    public record Line(String dimension, int ax, int az, int bx, int bz, int mode) {
    }

    // A water link as it is sailed: colony, dock, the surveyed path, dock, colony.
    public record Sea(String dimension, int[] xs, int[] zs) {
    }

    // A shipment on its way: where it is now, what it carries, how long to go, and the far end.
    public record Marker(String dimension, int x, int z, Item item, int count, long eta, String other,
            boolean outbound) {
    }

    // One kind of goods a colony has for sale and how many.
    public record Sale(Item item, int count) {
    }

    // `noMayor`: a real colony nobody owns, which anybody may take over (settlement/StandingColonies).
    // One is sent with neither station nor dock, so that a town somebody found can be found again.
    //
    // A colony that can trade (thee 1.57.0, #85): where it is, whether it has a caravan station and
    // a dock, and the most of what it sells. Everybody is sent every colony: what a station offers
    // is what its Network tab already shows any trading partner.
    // `radius` is how far its borders reach from its centre in blocks: a click on the map inside
    // that opens its trade panel (thee 1.58.0, #88).
    public record Node(String dimension, int x, int z, String name, boolean station, boolean dock, int radius,
            boolean noMayor, List<Sale> sells) {
    }

    private static final int NODE_SELLS = 96;

    public record TradeMap(List<Line> lines, List<Sea> seas, List<Node> nodes, List<Marker> markers)
            implements CustomPacketPayload {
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
        buf.writeVarInt(map.seas().size());
        for (Sea sea : map.seas()) {
            buf.writeUtf(sea.dimension());
            buf.writeVarIntArray(sea.xs());
            buf.writeVarIntArray(sea.zs());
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
            buf.writeBoolean(node.noMayor());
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
        final int seas = buf.readVarInt();
        final List<Sea> s = new ArrayList<>(seas);
        for (int i = 0; i < seas; i++) {
            s.add(new Sea(buf.readUtf(), buf.readVarIntArray(), buf.readVarIntArray()));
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
            final boolean noMayor = buf.readBoolean();
            final int count = buf.readVarInt();
            final List<Sale> sells = new ArrayList<>(count);
            for (int j = 0; j < count; j++) {
                sells.add(new Sale(BuiltInRegistries.ITEM.get(buf.readResourceLocation()), buf.readVarInt()));
            }
            n.add(new Node(dimension, x, z, name, station, dock, radius, noMayor, sells));
        }
        final int markers = buf.readVarInt();
        final List<Marker> m = new ArrayList<>(markers);
        for (int i = 0; i < markers; i++) {
            m.add(new Marker(buf.readUtf(), buf.readVarInt(), buf.readVarInt(),
                    BuiltInRegistries.ITEM.get(buf.readResourceLocation()), buf.readVarInt(), buf.readVarLong(),
                    buf.readUtf(), buf.readBoolean()));
        }
        return new TradeMap(l, s, n, m);
    }

    public static void register(final RegisterPayloadHandlersEvent event) {
        final net.neoforged.neoforge.network.registration.PayloadRegistrar registrar =
                event.registrar(VERSION).optional();
        registrar.playToClient(TradeMap.TYPE, TradeMap.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(
                        () -> com.thee.the_e.client.ClientTradeMap.accept(payload.lines(), payload.seas(),
                                payload.nodes(), payload.markers())));
        registrar.playToClient(Home.TYPE, Home.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(
                        () -> com.thee.the_e.client.ClientTradeMap.acceptHome(payload)));
        registrar.playToClient(Quoted.TYPE, Quoted.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(
                        () -> com.thee.the_e.client.ClientTradeMap.acceptQuote(payload)));
        registrar.playToServer(Quote.TYPE, Quote.STREAM_CODEC, TradeMapNetwork::handleQuote);
        registrar.playToServer(Order.TYPE, Order.STREAM_CODEC, TradeMapNetwork::handleOrder);
        registrar.playToServer(Cancel.TYPE, Cancel.STREAM_CODEC, TradeMapNetwork::handleCancel);
    }

    // ---- ordering from the map (thee 1.61.0, gonkhub/gonkas-mc-nations#88) ----------------
    //
    // A PLAYER ORDERS TO THE COLONY THEY ARE STANDING IN, AND ONLY THAT ONE (user, 2026-12-09).
    // No message names a colony or a position: the server works out which colony's borders hold
    // the player, and that colony's station takes the order, so there is nothing to forge. The
    // player must be allowed to manage its huts, the rule the station's own tabs use
    // (StationNetwork); what changes is "within 8 blocks of the hut" becoming "inside the borders".
    //
    // The order itself is the ordinary StationOrder: it is not tied to the colony whose panel was
    // clicked, and OrderBook fills it from the nearest sellers on the network, several if need be.

    // The colony the player may order to from where they stand, "" for none, with its open orders.
    public record Home(String dimension, String name, int x, int z, List<TradeReport.OrderRow> orders)
            implements CustomPacketPayload {
        public static final Type<Home> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "trade_map_home"));

        public static final Home NONE = new Home("", "", 0, 0, List.of());

        public static final StreamCodec<RegistryFriendlyByteBuf, Home> STREAM_CODEC = StreamCodec.of(
                (buf, home) -> {
                    buf.writeUtf(home.dimension());
                    buf.writeUtf(home.name());
                    buf.writeVarInt(home.x());
                    buf.writeVarInt(home.z());
                    buf.writeVarInt(home.orders().size());
                    for (TradeReport.OrderRow row : home.orders()) {
                        buf.writeUUID(row.id());
                        buf.writeResourceLocation(BuiltInRegistries.ITEM.getKey(row.item()));
                        buf.writeVarInt(row.ordered());
                        buf.writeVarInt(row.remaining());
                        buf.writeVarLong(row.maxPrice());
                        buf.writeVarInt(row.coming());
                        buf.writeUtf(row.state());
                        buf.writeUtf(row.arg());
                    }
                },
                buf -> {
                    final String dimension = buf.readUtf();
                    final String name = buf.readUtf();
                    final int x = buf.readVarInt();
                    final int z = buf.readVarInt();
                    final int count = buf.readVarInt();
                    final List<TradeReport.OrderRow> rows = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        rows.add(new TradeReport.OrderRow(buf.readUUID(),
                                BuiltInRegistries.ITEM.get(buf.readResourceLocation()), buf.readVarInt(),
                                buf.readVarInt(), buf.readVarLong(), buf.readVarInt(), buf.readUtf(), buf.readUtf()));
                    }
                    return new Home(dimension, name, x, z, rows);
                });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record Quote(ResourceLocation item, int amount) implements CustomPacketPayload {
        public static final Type<Quote> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "trade_map_quote"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Quote> STREAM_CODEC = StreamCodec.of(
                (buf, quote) -> {
                    buf.writeResourceLocation(quote.item());
                    buf.writeVarInt(quote.amount());
                },
                buf -> new Quote(buf.readResourceLocation(), buf.readVarInt()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // The answer to a Quote: how much of the amount is on offer now, from how many colonies, the
    // nearest of them, and the cost when trade costs money (zero when it does not).
    public record Quoted(ResourceLocation item, int amount, int covered, int sellers, String nearest, int stops,
            long total, long treasury) implements CustomPacketPayload {
        public static final Type<Quoted> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "trade_map_quoted"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Quoted> STREAM_CODEC = StreamCodec.of(
                (buf, quoted) -> {
                    buf.writeResourceLocation(quoted.item());
                    buf.writeVarInt(quoted.amount());
                    buf.writeVarInt(quoted.covered());
                    buf.writeVarInt(quoted.sellers());
                    buf.writeUtf(quoted.nearest());
                    buf.writeVarInt(quoted.stops());
                    buf.writeVarLong(quoted.total());
                    buf.writeVarLong(quoted.treasury());
                },
                buf -> new Quoted(buf.readResourceLocation(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(),
                        buf.readUtf(), buf.readVarInt(), buf.readVarLong(), buf.readVarLong()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record Order(ResourceLocation item, int amount) implements CustomPacketPayload {
        public static final Type<Order> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "trade_map_order"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Order> STREAM_CODEC = StreamCodec.of(
                (buf, order) -> {
                    buf.writeResourceLocation(order.item());
                    buf.writeVarInt(order.amount());
                },
                buf -> new Order(buf.readResourceLocation(), buf.readVarInt()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record Cancel(UUID order) implements CustomPacketPayload {
        public static final Type<Cancel> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "trade_map_cancel"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Cancel> STREAM_CODEC = StreamCodec.of(
                (buf, cancel) -> buf.writeUUID(cancel.order()), buf -> new Cancel(buf.readUUID()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // The station ledger of the colony whose borders hold `player`, if they may manage its huts
    // and it has a caravan station; else null.
    @org.jetbrains.annotations.Nullable
    static StationLedger homeLedger(MinecraftServer server, SettlementData data, ServerPlayer player) {
        // An outpost (thee 1.72.0, #116): its owner and the players they trust order to it from
        // inside its claim, the way a colony's people order to theirs from inside its borders.
        final com.thee.the_e.outpost.Outpost outpost = com.thee.the_e.outpost.OutpostData.get(server)
                .covering(player.serverLevel().dimension(), player.blockPosition());
        if (outpost != null) {
            if (!outpost.welcomes(player.getUUID()) || data.byId(outpost.id()) == null) {
                return null;
            }
            final StationLedger shelf = data.ledgerForSettlement(outpost.id());
            return shelf != null && shelf.hasStation() ? shelf : null;
        }
        final ColonyIntegration.ColonyRef ref = ColonyIntegration.colonyAt(server, player.serverLevel().dimension(),
                player.blockPosition());
        if (ref == null || !ColonyIntegration.canManageHuts(ref, player)) {
            return null;
        }
        final StationLedger ledger = data.ledgerForColony(ref.id(), ref.dimension());
        if (ledger == null || !ledger.hasStation() || ledger.settlementId().isEmpty()
                || data.byId(ledger.settlementId().get()) == null) {
            return null;
        }
        return ledger;
    }

    static Home homeFor(MinecraftServer server, SettlementData data, ServerPlayer player) {
        final StationLedger ledger = homeLedger(server, data, player);
        if (ledger == null) {
            return Home.NONE;
        }
        final Settlement self = data.byId(ledger.settlementId().get());
        return new Home(self.dimension().location().toString(), self.name(), self.center().getX(),
                self.center().getZ(), TradeReport.orders(data, self, ledger));
    }

    private static void handleQuote(final Quote payload, final net.neoforged.neoforge.network.handling.IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            final MinecraftServer server = player.serverLevel().getServer();
            final SettlementData data = SettlementData.get(server);
            final Item item = BuiltInRegistries.ITEM.get(payload.item());
            final StationLedger ledger = homeLedger(server, data, player);
            if (ledger == null || item == net.minecraft.world.item.Items.AIR
                    || !PacketThrottle.allow(player, PacketThrottle.QUOTE)) {
                return;
            }
            final int amount = Math.max(1, Math.min(payload.amount(), MAX_ORDER));
            final OrderBook.Sourcing sourcing = OrderBook.sourcing(server, data,
                    data.byId(ledger.settlementId().get()), item, amount);
            PacketDistributor.sendToPlayer(player, new Quoted(payload.item(), payload.amount(), sourcing.covered(),
                    sourcing.sellers(), sourcing.nearest(), sourcing.stops(), sourcing.total(), sourcing.treasury()));
        });
    }

    private static void handleOrder(final Order payload, final net.neoforged.neoforge.network.handling.IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            final MinecraftServer server = player.serverLevel().getServer();
            final SettlementData data = SettlementData.get(server);
            final Item item = BuiltInRegistries.ITEM.get(payload.item());
            final StationLedger ledger = homeLedger(server, data, player);
            if (ledger == null || item == net.minecraft.world.item.Items.AIR || payload.amount() <= 0
                    || !PacketThrottle.allow(player, PacketThrottle.ORDER)) {
                return;
            }
            if (!PacketThrottle.roomForOrder(ledger)) {
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "Your colony already has " + PacketThrottle.MAX_OPEN_ORDERS
                                + " open orders. Cancel some, or wait for them to fill."));
                return;
            }
            final int amount = Math.min(payload.amount(), MAX_ORDER);
            ledger.addOrder(com.thee.the_e.stock.StationOrder.create(item, amount, 0L,
                    server.overworld().getGameTime()));
            changed(server, data, ledger, player);
            theE.LOGGER.info("[{}] {} ordered {} x {} from the map at {}", theE.MODID,
                    player.getGameProfile().getName(), amount, payload.item(), ledger.describe());
        });
    }

    private static void handleCancel(final Cancel payload, final net.neoforged.neoforge.network.handling.IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            final MinecraftServer server = player.serverLevel().getServer();
            final SettlementData data = SettlementData.get(server);
            final StationLedger ledger = homeLedger(server, data, player);
            if (ledger != null && ledger.cancelOrder(payload.order())) {
                changed(server, data, ledger, player);
            }
        });
    }

    // The order list changed: the panel hears at once, and so does anyone with the station open.
    private static void changed(MinecraftServer server, SettlementData data, StationLedger ledger,
            ServerPlayer player) {
        for (net.minecraft.core.BlockPos hut : ledger.stations()) {
            ColonyIntegration.markBuildingDirty(
                    new ColonyIntegration.ColonyRef(ledger.colonyId(), ledger.dimension()), hut);
        }
        PacketDistributor.sendToPlayer(player, homeFor(server, data, player));
    }

    // Server tick. Costs one network graph read (cached for a minute) and a pass over caravans per
    // player, every five seconds; nothing at all with nobody online.
    public static void tick(MinecraftServer server) {
        if (server.overworld().getGameTime() % INTERVAL_TICKS != 0L || server.getPlayerList().getPlayerCount() == 0) {
            return;
        }
        final SettlementData data = SettlementData.get(server);
        final List<Line> lines = new ArrayList<>();
        final List<Sea> seas = new ArrayList<>();
        for (TradeNetwork.Link link : TradeNetwork.links(server, data)) {
            if (link.a().dimension() != link.b().dimension()) {
                continue;
            }
            if ("water".equals(link.mode())) {
                final Sea sea = sea(server, link.a(), link.b());
                if (sea != null) {
                    seas.add(sea);
                    continue;
                }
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
        final List<Sea> sharedSeas = List.copyOf(seas);
        final List<Node> nodes = nodes(data);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            PacketDistributor.sendToPlayer(player,
                    new TradeMap(shared, sharedSeas, nodes, markersFor(server, data, player)));
            PacketDistributor.sendToPlayer(player, homeFor(server, data, player));
        }
    }

    // The surveyed water path between two colonies, joined to each colony's square; null when
    // there is none to draw (the straight line is drawn instead).
    @org.jetbrains.annotations.Nullable
    private static Sea sea(MinecraftServer server, Settlement a, Settlement b) {
        final List<net.minecraft.core.BlockPos> path = simplify(
                com.thee.the_e.freight.WaterRoutes.get(server).path(a.id(), b.id()), SEA_TOLERANCE);
        if (path.size() < 2) {
            return null;
        }
        final int[] xs = new int[path.size() + 2];
        final int[] zs = new int[path.size() + 2];
        xs[0] = a.center().getX();
        zs[0] = a.center().getZ();
        for (int i = 0; i < path.size(); i++) {
            xs[i + 1] = path.get(i).getX();
            zs[i + 1] = path.get(i).getZ();
        }
        xs[xs.length - 1] = b.center().getX();
        zs[zs.length - 1] = b.center().getZ();
        return new Sea(a.dimension().location().toString(), xs, zs);
    }

    // The path with every point dropped that lies within `tolerance` blocks of the line through
    // its kept neighbours (Douglas-Peucker). Ends are always kept.
    public static List<net.minecraft.core.BlockPos> simplify(List<net.minecraft.core.BlockPos> path,
            double tolerance) {
        if (path.size() < 3) {
            return path;
        }
        final boolean[] keep = new boolean[path.size()];
        keep[0] = true;
        keep[path.size() - 1] = true;
        final java.util.ArrayDeque<int[]> spans = new java.util.ArrayDeque<>();
        spans.push(new int[] {0, path.size() - 1});
        while (!spans.isEmpty()) {
            final int[] span = spans.pop();
            final double ax = path.get(span[0]).getX();
            final double az = path.get(span[0]).getZ();
            final double dx = path.get(span[1]).getX() - ax;
            final double dz = path.get(span[1]).getZ() - az;
            final double length = Math.hypot(dx, dz);
            double worst = tolerance;
            int at = -1;
            for (int i = span[0] + 1; i < span[1]; i++) {
                final double px = path.get(i).getX() - ax;
                final double pz = path.get(i).getZ() - az;
                final double off;
                if (length < 1.0e-6D) {
                    off = Math.hypot(px, pz);
                } else {
                    final double t = Math.max(0.0D, Math.min(1.0D, (px * dx + pz * dz) / (length * length)));
                    off = Math.hypot(px - dx * t, pz - dz * t);
                }
                if (off > worst) {
                    worst = off;
                    at = i;
                }
            }
            if (at >= 0) {
                keep[at] = true;
                spans.push(new int[] {span[0], at});
                spans.push(new int[] {at, span[1]});
            }
        }
        final List<net.minecraft.core.BlockPos> out = new ArrayList<>();
        for (int i = 0; i < keep.length; i++) {
            if (keep[i]) {
                out.add(path.get(i));
            }
        }
        return out;
    }

    // Every colony with a caravan station or a dock, and every colony with no mayor.
    public static List<Node> nodes(SettlementData data) {
        final List<Node> out = new ArrayList<>();
        for (Settlement settlement : data.all()) {
            final StationLedger ledger = data.ledgerForSettlement(settlement.id());
            if (ledger == null) {
                continue;
            }
            final boolean station = ledger.hasStation();
            final boolean dock = com.thee.the_e.freight.WaterRoutes.hasDock(ledger.colonyId(), ledger.dimension());
            // An outpost or a frontier camp is not a colony, so nobody can be its mayor.
            final boolean noMayor = settlement.owner().isEmpty() && !ledger.isOutpost()
                    && ColonyIntegration.isUnowned(new ColonyIntegration.ColonyRef(ledger.colonyId(), ledger.dimension()));
            if (!station && !dock && !noMayor) {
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
                    com.thee.the_e.settlement.ClaimService.radiusBlocks(ledger.colonyId(), ledger.dimension()), noMayor,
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
            // On the water path where it is known, as the boat in the world is.
            final int[] afloat = com.thee.the_e.freight.BoatTrips.position(server, trip, now);
            final double t = trip.progress(now);
            final int x = afloat != null ? afloat[0]
                    : (int) Math.round(from.center().getX() + (to.center().getX() - from.center().getX()) * t);
            final int z = afloat != null ? afloat[1]
                    : (int) Math.round(from.center().getZ() + (to.center().getZ() - from.center().getZ()) * t);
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
