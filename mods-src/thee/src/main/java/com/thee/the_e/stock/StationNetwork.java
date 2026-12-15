package com.thee.the_e.stock;

import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

// Client-to-server message from the caravan station's screen: set one item's quota.
//
// NAMES NO MINECOLONIES TYPE, which is why it lives here beside the ledger rather than in
// colony/station. theE registers payloads unconditionally, so a class in that path would be
// loaded with Minecolonies absent. The one thing it needs from the colony layer -- may this
// player do this -- goes through ColonyIntegration, which is guarded and returns false when
// Minecolonies is not there.
//
// NOTHING HERE TRUSTS THE CLIENT, the same rule BrokerNetwork states, and there is more to
// distrust than usual: a station ledger is global save data addressable by position, so a
// forged message is an attempt to stock somebody else's colony. Four things are checked.
//
//   1. THE POSITION IS A REAL STATION. The ledger is found BY the hut position -- a position
//      that is not a registered frontage matches no ledger and the message dies here. There is
//      no path from an arbitrary BlockPos to a quota.
//   2. THE PLAYER IS AT IT. Within 8 blocks, which is further than the hut window's own reach
//      and nowhere near "anywhere on the server".
//   3. THE PLAYER MAY MANAGE THAT COLONY'S HUTS. Minecolonies' MANAGE_HUTS permission, read
//      off the colony that actually claims the hut.
//   4. THE NUMBER IS SANE. Clamped to the ledger's real capacity, so a quota cannot be set to
//      a figure the station could never hold and then sit permanently short, raising courier
//      requests forever.
//
// AN ABSOLUTE TARGET, not a delta: a delta would apply twice if a packet were ever duplicated
// or if two players had the screen open at once.
public final class StationNetwork {
    // "3" since thee 1.45.0 removed the export manifest's OpenManifest and ManifestSync again
    // (the station tab is a minimum-stock list now). A client on an older version is refused at
    // login with a clear mismatch rather than connecting to a channel set that differs.
    // "4" since thee 1.51.0 (#33) added the trade tabs' messages: never-export, order quotes,
    // placing and cancelling orders.
    private static final String VERSION = "4";

    // How close the player has to be standing to the hut.
    private static final double REACH = 8.0D;

    private StationNetwork() {
    }

    public record SetQuota(BlockPos hut, ResourceLocation item, int target) implements CustomPacketPayload {
        public static final Type<SetQuota> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "station_quota"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SetQuota> STREAM_CODEC =
                StreamCodec.composite(
                        BlockPos.STREAM_CODEC, SetQuota::hut,
                        ResourceLocation.STREAM_CODEC, SetQuota::item,
                        ByteBufCodecs.VAR_INT, SetQuota::target,
                        SetQuota::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // ---- the trade tabs (thee 1.51.0, gonkhub/gonkas-mc-nations#33) ---------------------
    //
    // Every one of these is checked exactly as SetQuota is (ledgerFor below): a real station, the
    // player standing at it, and allowed to manage that colony's huts. An order spends the
    // colony's money, so it is held to the same bar as a quota and no lower.

    // Never export this item automatically (or undo that). Absolute, like SetQuota.
    public record SetNeverExport(BlockPos hut, ResourceLocation item, boolean never) implements CustomPacketPayload {
        public static final Type<SetNeverExport> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "station_never_export"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SetNeverExport> STREAM_CODEC =
                StreamCodec.composite(
                        BlockPos.STREAM_CODEC, SetNeverExport::hut,
                        ResourceLocation.STREAM_CODEC, SetNeverExport::item,
                        ByteBufCodecs.BOOL, SetNeverExport::never,
                        SetNeverExport::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // "What would this order cost?" Answered with an OrderQuote; changes nothing.
    public record QuoteOrder(BlockPos hut, ResourceLocation item, int amount) implements CustomPacketPayload {
        public static final Type<QuoteOrder> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "station_quote_order"));

        public static final StreamCodec<RegistryFriendlyByteBuf, QuoteOrder> STREAM_CODEC =
                StreamCodec.composite(
                        BlockPos.STREAM_CODEC, QuoteOrder::hut,
                        ResourceLocation.STREAM_CODEC, QuoteOrder::item,
                        ByteBufCodecs.VAR_INT, QuoteOrder::amount,
                        QuoteOrder::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // The server's answer to QuoteOrder. The client keeps the latest one in `lastQuote` for the
    // Imports tab to show; it is data only, so this class stays loadable on a dedicated server.
    public record OrderQuote(ResourceLocation item, int amount, boolean available, String seller, int stops,
            int sellerHas, long goods, long total, long treasury) implements CustomPacketPayload {
        public static final Type<OrderQuote> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "station_order_quote"));

        public static final StreamCodec<RegistryFriendlyByteBuf, OrderQuote> STREAM_CODEC = StreamCodec.of(
                (buf, q) -> {
                    buf.writeResourceLocation(q.item());
                    buf.writeVarInt(q.amount());
                    buf.writeBoolean(q.available());
                    buf.writeUtf(q.seller());
                    buf.writeVarInt(q.stops());
                    buf.writeVarInt(q.sellerHas());
                    buf.writeVarLong(q.goods());
                    buf.writeVarLong(q.total());
                    buf.writeVarLong(q.treasury());
                },
                buf -> new OrderQuote(buf.readResourceLocation(), buf.readVarInt(), buf.readBoolean(), buf.readUtf(),
                        buf.readVarInt(), buf.readVarInt(), buf.readVarLong(), buf.readVarLong(),
                        buf.readVarLong()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // Only ever written on the client; the Imports window reads it.
    @org.jetbrains.annotations.Nullable
    public static volatile OrderQuote lastQuote;

    // Place an order: `maxPrice` per item, zero for no limit.
    public record PlaceOrder(BlockPos hut, ResourceLocation item, int amount, long maxPrice)
            implements CustomPacketPayload {
        public static final Type<PlaceOrder> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "station_place_order"));

        public static final StreamCodec<RegistryFriendlyByteBuf, PlaceOrder> STREAM_CODEC =
                StreamCodec.composite(
                        BlockPos.STREAM_CODEC, PlaceOrder::hut,
                        ResourceLocation.STREAM_CODEC, PlaceOrder::item,
                        ByteBufCodecs.VAR_INT, PlaceOrder::amount,
                        ByteBufCodecs.VAR_LONG, PlaceOrder::maxPrice,
                        PlaceOrder::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record CancelOrder(BlockPos hut, java.util.UUID order) implements CustomPacketPayload {
        public static final Type<CancelOrder> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "station_cancel_order"));

        public static final StreamCodec<RegistryFriendlyByteBuf, CancelOrder> STREAM_CODEC =
                StreamCodec.composite(
                        BlockPos.STREAM_CODEC, CancelOrder::hut,
                        net.minecraft.core.UUIDUtil.STREAM_CODEC, CancelOrder::order,
                        CancelOrder::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // The most one order may ask for. Generous - a whole town hall's worth of stone - but bounded,
    // so a typo cannot hold a colony's demand at two billion for good.
    private static final int MAX_ORDER = 100_000;

    public static void register(final RegisterPayloadHandlersEvent event) {
        final var registrar = event.registrar(VERSION);
        registrar.playToServer(SetQuota.TYPE, SetQuota.STREAM_CODEC, StationNetwork::handleSetQuota);
        registrar.playToServer(SetNeverExport.TYPE, SetNeverExport.STREAM_CODEC, StationNetwork::handleNeverExport);
        registrar.playToServer(QuoteOrder.TYPE, QuoteOrder.STREAM_CODEC, StationNetwork::handleQuoteOrder);
        registrar.playToServer(PlaceOrder.TYPE, PlaceOrder.STREAM_CODEC, StationNetwork::handlePlaceOrder);
        registrar.playToServer(CancelOrder.TYPE, CancelOrder.STREAM_CODEC, StationNetwork::handleCancelOrder);
        registrar.playToClient(OrderQuote.TYPE, OrderQuote.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(() -> lastQuote = payload));
    }

    // The ledger behind `hut` if `player` may act on it, else null. The four checks SetQuota makes,
    // in one place for every trade-tab message. Public for the counter's settings
    // (caravan.CounterNetwork), which are held to the same bar.
    @org.jetbrains.annotations.Nullable
    public static StationLedger ledgerFor(final ServerPlayer player, final BlockPos hut) {
        if (!player.blockPosition().closerThan(hut, REACH)) {
            return null;
        }
        final SettlementData data = SettlementData.get(player.serverLevel().getServer());
        final StationLedger ledger = ledgerAt(data, player, hut);
        if (ledger == null) {
            return null;
        }
        if (!ColonyIntegration.canManageHuts(
                ColonyIntegration.colonyAt(player.serverLevel().getServer(), player.serverLevel().dimension(), hut),
                player)) {
            return null;
        }
        return ledger;
    }

    private static void handleNeverExport(final SetNeverExport payload, final IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            final Item item = BuiltInRegistries.ITEM.get(payload.item());
            final StationLedger ledger = ledgerFor(player, payload.hut());
            if (item == null || ledger == null) {
                return;
            }
            ledger.setNeverExport(item, payload.never());
            refresh(ledger, payload.hut());
        });
    }

    // Shows the change in the open window at once (thee 1.51.1): without this the tab waited for
    // the station's next work pass, and a player who saw no new order row placed it again.
    public static void refresh(final StationLedger ledger, final BlockPos hut) {
        ColonyIntegration.markBuildingDirty(
                new ColonyIntegration.ColonyRef(ledger.colonyId(), ledger.dimension()), hut);
    }

    private static void handleQuoteOrder(final QuoteOrder payload, final IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            final Item item = BuiltInRegistries.ITEM.get(payload.item());
            final StationLedger ledger = ledgerFor(player, payload.hut());
            if (item == null || ledger == null || ledger.settlementId().isEmpty()
                    || !com.thee.the_e.caravan.PacketThrottle.allow(player, com.thee.the_e.caravan.PacketThrottle.QUOTE)) {
                return;
            }
            final SettlementData data = SettlementData.get(player.serverLevel().getServer());
            final com.thee.the_e.settlement.Settlement buyer = data.byId(ledger.settlementId().get());
            if (buyer == null) {
                return;
            }
            final int amount = Math.max(1, Math.min(payload.amount(), MAX_ORDER));
            final com.thee.the_e.caravan.OrderBook.Estimate estimate = com.thee.the_e.caravan.OrderBook.estimate(
                    player.serverLevel().getServer(), data, buyer, item, amount);
            context.reply(new OrderQuote(payload.item(), amount, estimate.available(), estimate.seller(),
                    estimate.stops(), estimate.sellerHas(), estimate.goods(), estimate.total(), estimate.treasury()));
        });
    }

    private static void handlePlaceOrder(final PlaceOrder payload, final IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            final Item item = BuiltInRegistries.ITEM.get(payload.item());
            final StationLedger ledger = ledgerFor(player, payload.hut());
            if (item == null || item == net.minecraft.world.item.Items.AIR || ledger == null || payload.amount() <= 0
                    || !com.thee.the_e.caravan.PacketThrottle.allow(player, com.thee.the_e.caravan.PacketThrottle.ORDER)) {
                return;
            }
            if (!com.thee.the_e.caravan.PacketThrottle.roomForOrder(ledger)) {
                player.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "This station already has " + com.thee.the_e.caravan.PacketThrottle.MAX_OPEN_ORDERS
                                + " open orders. Cancel some, or wait for them to fill."));
                return;
            }
            final int amount = Math.min(payload.amount(), MAX_ORDER);
            ledger.addOrder(StationOrder.create(item, amount, Math.max(0L, payload.maxPrice()),
                    player.serverLevel().getServer().overworld().getGameTime()));
            refresh(ledger, payload.hut());
            theE.LOGGER.info("[{}] {} ordered {} x {} at {} (max {} each)", theE.MODID,
                    player.getGameProfile().getName(), amount, payload.item(), ledger.describe(),
                    payload.maxPrice() <= 0L ? "no limit" : payload.maxPrice());
        });
    }

    private static void handleCancelOrder(final CancelOrder payload, final IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            final StationLedger ledger = ledgerFor(player, payload.hut());
            if (ledger != null) {
                ledger.cancelOrder(payload.order());
                refresh(ledger, payload.hut());
            }
        });
    }



    private static void handleSetQuota(final SetQuota payload, final IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            final Item item = BuiltInRegistries.ITEM.get(payload.item());
            if (item == null) {
                return;
            }
            if (!player.blockPosition().closerThan(payload.hut(), REACH)) {
                return;
            }

            final SettlementData data = SettlementData.get(player.serverLevel().getServer());
            final StationLedger ledger = ledgerAt(data, player, payload.hut());
            if (ledger == null) {
                return;
            }
            if (!ColonyIntegration.canManageHuts(
                    ColonyIntegration.colonyAt(player.serverLevel().getServer(),
                            player.serverLevel().dimension(), payload.hut()),
                    player)) {
                return;
            }

            final int capacity = data.stockOf(ledger).capacity();
            final int target = Math.max(0, Math.min(payload.target(), capacity));
            ledger.setQuota(item, target);
            theE.LOGGER.debug("[{}] {} set the quota for {} to {} in {}", theE.MODID,
                    player.getGameProfile().getName(), payload.item(), target, ledger.describe());
        });
    }

    // The ledger that owns this hut, or null. Matching on the frontage list rather than on the
    // colony is what makes point 1 above true: the position has to be one the station service
    // registered, in the dimension the player is standing in.
    static StationLedger ledgerAt(final SettlementData data, final ServerPlayer player,
            final BlockPos hut) {
        for (StationLedger ledger : data.stationLedgers()) {
            if (ledger.dimension() != player.serverLevel().dimension()) {
                continue;
            }
            if (ledger.stations().contains(hut)) {
                return ledger;
            }
        }
        return null;
    }
}
