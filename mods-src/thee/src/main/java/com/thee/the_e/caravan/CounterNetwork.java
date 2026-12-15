package com.thee.the_e.caravan;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.market.Economy;
import com.thee.the_e.market.NumismaticsIntegration;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.theE;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

// THE COUNTER'S WAY IN (thee 1.65.0, gonkhub/gonkas-mc-nations#113): the messages behind the Sell
// tab of the colony panel on the world map (client/XaeroTradePanel), and `/sell`.
//
// ANY PLAYER, AT THE COLONY THEY ARE STANDING IN, AND ONLY THAT ONE - the rule ordering from the
// map set (TradeMapNetwork), without its permission check: selling to a colony is open to
// everybody, which is the point of it. No message names a colony or a position. The server works
// out whose borders hold the player, so there is nothing to forge, and every message is answered
// from the player's real inventory, never from what the client says it carries.
//
// THE WANTED BOARDS (thee 1.66.0, #114) ride here too: every colony's board, worked out once
// every BOARDS_EVERY_TICKS for everybody and sent to each player who has the channel, and at once
// to a player who opens a colony's panel. Everybody is sent every board; which of them a player
// may READ - the colonies on their own map - is the client's call, because only the client knows
// what is on its map (XaeroTradePanel.onMap).
//
// ONLY THE 36 SLOTS OF THE PACK. Armour being worn and the off hand are not for sale by a click
// on a list.
//
// NAMES NO MINECOLONIES AND NO NUMISMATICS TYPE: the colony lookup goes through ColonyIntegration
// and the coins through NumismaticsIntegration, both guarded, so this registers in any pack.
//
// THE OWNER'S TWO SETTINGS travel here as well (AskSettings, SetSettings, Settings), not inside
// the station's Minecolonies module and not on StationNetwork. Both of those are read by every
// client on every server: adding a field to the module's stream or a message to that channel
// makes a client and a server one version apart unable to open a station, or unable to connect
// at all. This channel is OPTIONAL, so a client newer than its server simply finds no counter -
// which is why every send from the client is behind hasChannel (XaeroTradePanel,
// StationStatsWindow).
public final class CounterNetwork {

    private static final String VERSION = "1";
    // One look a player per this many ticks: a look prices a whole pack.
    private static final long LOOK_EVERY_TICKS = 10L;
    private static final Map<UUID, Long> LAST_LOOK = new HashMap<>();
    // Boards change as slowly as requests do, and a pass prices every colony's wants.
    private static final long BOARDS_EVERY_TICKS = 600L;
    private static final int BOARD_LINES = 24;
    private static Boards lastBoards;

    public static final int OPEN = 0;
    // Not inside a colony that has a caravan station.
    public static final int NOWHERE = 1;
    // The owner's budget is zero.
    public static final int CLOSED = 2;
    // Money is off, or there is no coin to pay in.
    public static final int NO_MONEY = 3;
    // Today's budget, or the colony's bank, is used up.
    public static final int SPENT = 4;

    private CounterNetwork() {
    }

    // One kind of goods in the seller's pack: how many they carry, how many of those the counter
    // would take now, for how much in all (new money included), and how many of them somebody is
    // asking for.
    public record Offer(Item item, int count, int filled, long total, int wanted) {
    }

    // "What will this colony give me for what I am carrying?"
    public record Look() implements CustomPacketPayload {
        public static final Type<Look> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "counter_look"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Look> STREAM_CODEC =
                StreamCodec.of((buf, look) -> { }, buf -> new Look());

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // The answer: the colony the player is standing in ("" for none), whether its counter is open,
    // what it can still spend today, and an offer for each kind of plain goods in their pack.
    public record Offers(String dimension, String name, int x, int z, int state, long budgetLeft, List<Offer> offers)
            implements CustomPacketPayload {
        public static final Type<Offers> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "counter_offers"));

        public static final Offers NONE = new Offers("", "", 0, 0, NOWHERE, 0L, List.of());

        public static final StreamCodec<RegistryFriendlyByteBuf, Offers> STREAM_CODEC = StreamCodec.of(
                (buf, offers) -> {
                    buf.writeUtf(offers.dimension());
                    buf.writeUtf(offers.name());
                    buf.writeVarInt(offers.x());
                    buf.writeVarInt(offers.z());
                    buf.writeVarInt(offers.state());
                    buf.writeVarLong(offers.budgetLeft());
                    buf.writeVarInt(offers.offers().size());
                    for (Offer offer : offers.offers()) {
                        buf.writeResourceLocation(BuiltInRegistries.ITEM.getKey(offer.item()));
                        buf.writeVarInt(offer.count());
                        buf.writeVarInt(offer.filled());
                        buf.writeVarLong(offer.total());
                        buf.writeVarInt(offer.wanted());
                    }
                },
                buf -> {
                    final String dimension = buf.readUtf();
                    final String name = buf.readUtf();
                    final int x = buf.readVarInt();
                    final int z = buf.readVarInt();
                    final int state = buf.readVarInt();
                    final long budgetLeft = buf.readVarLong();
                    final int count = buf.readVarInt();
                    final List<Offer> offers = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        offers.add(new Offer(BuiltInRegistries.ITEM.get(buf.readResourceLocation()), buf.readVarInt(),
                                buf.readVarInt(), buf.readVarLong(), buf.readVarInt()));
                    }
                    return new Offers(dimension, name, x, z, state, budgetLeft, offers);
                });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // "And for exactly this many?"
    public record Price(ResourceLocation item, int amount) implements CustomPacketPayload {
        public static final Type<Price> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "counter_price"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Price> STREAM_CODEC = StreamCodec.of(
                (buf, price) -> {
                    buf.writeResourceLocation(price.item());
                    buf.writeVarInt(price.amount());
                },
                buf -> new Price(buf.readResourceLocation(), buf.readVarInt()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // `result` is a Counter.Result by ordinal.
    public record Priced(ResourceLocation item, int amount, int filled, long total, int wanted, int result)
            implements CustomPacketPayload {
        public static final Type<Priced> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "counter_priced"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Priced> STREAM_CODEC = StreamCodec.of(
                (buf, priced) -> {
                    buf.writeResourceLocation(priced.item());
                    buf.writeVarInt(priced.amount());
                    buf.writeVarInt(priced.filled());
                    buf.writeVarLong(priced.total());
                    buf.writeVarInt(priced.wanted());
                    buf.writeVarInt(priced.result());
                },
                buf -> new Priced(buf.readResourceLocation(), buf.readVarInt(), buf.readVarInt(), buf.readVarLong(),
                        buf.readVarInt(), buf.readVarInt()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record Sell(ResourceLocation item, int amount) implements CustomPacketPayload {
        public static final Type<Sell> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "counter_sell"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Sell> STREAM_CODEC = StreamCodec.of(
                (buf, sell) -> {
                    buf.writeResourceLocation(sell.item());
                    buf.writeVarInt(sell.amount());
                },
                buf -> new Sell(buf.readResourceLocation(), buf.readVarInt()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record Sold(ResourceLocation item, int moved, long spurs, int result) implements CustomPacketPayload {
        public static final Type<Sold> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "counter_sold"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Sold> STREAM_CODEC = StreamCodec.of(
                (buf, sold) -> {
                    buf.writeResourceLocation(sold.item());
                    buf.writeVarInt(sold.moved());
                    buf.writeVarLong(sold.spurs());
                    buf.writeVarInt(sold.result());
                },
                buf -> new Sold(buf.readResourceLocation(), buf.readVarInt(), buf.readVarLong(), buf.readVarInt()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // ---- wanted boards (thee 1.66.0, #114) ----------------------------------------------

    // One colony's board: where it is, whether its counter is buying, and what it wants.
    public record Board(String dimension, int x, int z, String name, int state, List<Counter.Wanted> wanted) {
    }

    public record Boards(List<Board> boards) implements CustomPacketPayload {
        public static final Type<Boards> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "counter_boards"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Boards> STREAM_CODEC = StreamCodec.of(
                (buf, boards) -> {
                    buf.writeVarInt(boards.boards().size());
                    for (Board board : boards.boards()) {
                        buf.writeUtf(board.dimension());
                        buf.writeVarInt(board.x());
                        buf.writeVarInt(board.z());
                        buf.writeUtf(board.name());
                        buf.writeVarInt(board.state());
                        buf.writeVarInt(board.wanted().size());
                        for (Counter.Wanted line : board.wanted()) {
                            buf.writeResourceLocation(BuiltInRegistries.ITEM.getKey(line.item()));
                            buf.writeVarInt(line.percent());
                            buf.writeVarInt(line.units());
                        }
                    }
                },
                buf -> {
                    final int count = buf.readVarInt();
                    final List<Board> boards = new ArrayList<>(count);
                    for (int i = 0; i < count; i++) {
                        final String dimension = buf.readUtf();
                        final int x = buf.readVarInt();
                        final int z = buf.readVarInt();
                        final String name = buf.readUtf();
                        final int state = buf.readVarInt();
                        final int lines = buf.readVarInt();
                        final List<Counter.Wanted> wanted = new ArrayList<>(lines);
                        for (int j = 0; j < lines; j++) {
                            wanted.add(new Counter.Wanted(BuiltInRegistries.ITEM.get(buf.readResourceLocation()),
                                    buf.readVarInt(), buf.readVarInt()));
                        }
                        boards.add(new Board(dimension, x, z, name, state, wanted));
                    }
                    return new Boards(boards);
                });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private static Boards boards(MinecraftServer server) {
        final SettlementData data = SettlementData.get(server);
        final long now = server.overworld().getGameTime();
        final List<Board> out = new ArrayList<>();
        for (Settlement colony : data.all()) {
            final StationLedger ledger = data.ledgerForSettlement(colony.id());
            if (ledger == null || !ledger.hasStation()) {
                continue;
            }
            out.add(new Board(colony.dimension().location().toString(), colony.center().getX(),
                    colony.center().getZ(), colony.name(), state(colony, ledger, now),
                    Counter.board(server, data, colony, BOARD_LINES)));
        }
        return new Boards(out);
    }

    private static void sendBoards(ServerPlayer player) {
        if (lastBoards != null && player.connection.hasChannel(Boards.TYPE)) {
            PacketDistributor.sendToPlayer(player, lastBoards);
        }
    }

    // Server tick: the boards, for everybody online, every half minute. Nothing with nobody on.
    public static void tick(MinecraftServer server) {
        if (server.overworld().getGameTime() % BOARDS_EVERY_TICKS != 0L
                || server.getPlayerList().getPlayerCount() == 0) {
            return;
        }
        lastBoards = boards(server);
        // The day's most wanted good, for the Gazette (#126).
        com.thee.the_e.gazette.Gazette.boards(server, lastBoards.boards());
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            sendBoards(player);
        }
    }

    // OPEN, CLOSED, SPENT or NO_MONEY for a colony that has a station.
    private static int state(Settlement colony, StationLedger ledger, long now) {
        return !Economy.enabled() || !NumismaticsIntegration.isAvailable() ? NO_MONEY
                : Counter.budget(ledger) <= 0L ? CLOSED
                : Counter.budgetLeft(colony, ledger, now) <= 0L ? SPENT : OPEN;
    }

    // ---- the owner's settings, for the station's Trade Stats tab --------------------------

    public record AskSettings(BlockPos hut) implements CustomPacketPayload {
        public static final Type<AskSettings> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "counter_ask_settings"));

        public static final StreamCodec<RegistryFriendlyByteBuf, AskSettings> STREAM_CODEC = StreamCodec.of(
                (buf, ask) -> buf.writeBlockPos(ask.hut()), buf -> new AskSettings(buf.readBlockPos()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // Spurs a day the colony spends at its counter (-1 the pack's default, 0 closes it) and its
    // margin in percent (-1 automatic). Absolute, like a quota, and checked the same way.
    public record SetSettings(BlockPos hut, long budget, int margin) implements CustomPacketPayload {
        public static final Type<SetSettings> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "counter_set_settings"));

        public static final StreamCodec<RegistryFriendlyByteBuf, SetSettings> STREAM_CODEC = StreamCodec.of(
                (buf, set) -> {
                    buf.writeBlockPos(set.hut());
                    buf.writeLong(set.budget());
                    buf.writeInt(set.margin());
                },
                buf -> new SetSettings(buf.readBlockPos(), buf.readLong(), buf.readInt()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // What the station's counter is set to: the budget in force and whether it is the owner's own
    // figure, the owner's margin (-1 automatic), what it has spent today, and the automatic
    // margin in percent for the hint beside the box.
    public record Settings(BlockPos hut, long budget, boolean budgetSet, int margin, long spent, int autoMargin)
            implements CustomPacketPayload {
        public static final Type<Settings> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(theE.MODID, "counter_settings"));

        public static final StreamCodec<RegistryFriendlyByteBuf, Settings> STREAM_CODEC = StreamCodec.of(
                (buf, settings) -> {
                    buf.writeBlockPos(settings.hut());
                    buf.writeLong(settings.budget());
                    buf.writeBoolean(settings.budgetSet());
                    buf.writeInt(settings.margin());
                    buf.writeLong(settings.spent());
                    buf.writeInt(settings.autoMargin());
                },
                buf -> new Settings(buf.readBlockPos(), buf.readLong(), buf.readBoolean(), buf.readInt(),
                        buf.readLong(), buf.readInt()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    private static Settings settingsOf(MinecraftServer server, BlockPos hut, StationLedger ledger) {
        return new Settings(hut, Counter.budget(ledger), ledger.counterBudget() >= 0L, ledger.counterMargin(),
                ledger.counterSpent(Counter.day(server.overworld().getGameTime())),
                (int) Math.round(100.0D * com.thee.the_e.market.MarketData.config().economy().counterMargin()));
    }

    private static void handleAskSettings(final AskSettings payload, final IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            // The station's own checks: a real station, the player at it and allowed to manage it.
            final StationLedger ledger = com.thee.the_e.stock.StationNetwork.ledgerFor(player, payload.hut());
            if (ledger != null) {
                PacketDistributor.sendToPlayer(player,
                        settingsOf(player.serverLevel().getServer(), payload.hut(), ledger));
            }
        });
    }

    private static void handleSetSettings(final SetSettings payload, final IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            final StationLedger ledger = com.thee.the_e.stock.StationNetwork.ledgerFor(player, payload.hut());
            if (ledger == null) {
                return;
            }
            // The ledger clamps both, so a figure a client made up is no worse than a typo.
            ledger.setCounterBudget(payload.budget());
            ledger.setCounterMargin(payload.margin());
            theE.LOGGER.info("[{}] {} set the counter at {}: {} spurs a day, margin {}", theE.MODID,
                    player.getGameProfile().getName(), ledger.describe(),
                    ledger.counterBudget() < 0L ? "default" : ledger.counterBudget(),
                    ledger.counterMargin() < 0 ? "automatic" : ledger.counterMargin() + "%");
            PacketDistributor.sendToPlayer(player, settingsOf(player.serverLevel().getServer(), payload.hut(), ledger));
        });
    }

    public static void register(final RegisterPayloadHandlersEvent event) {
        final net.neoforged.neoforge.network.registration.PayloadRegistrar registrar =
                event.registrar(VERSION).optional();
        registrar.playToServer(AskSettings.TYPE, AskSettings.STREAM_CODEC, CounterNetwork::handleAskSettings);
        registrar.playToServer(SetSettings.TYPE, SetSettings.STREAM_CODEC, CounterNetwork::handleSetSettings);
        registrar.playToClient(Settings.TYPE, Settings.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(
                        () -> com.thee.the_e.client.ClientCounter.acceptSettings(payload)));
        registrar.playToServer(Look.TYPE, Look.STREAM_CODEC, CounterNetwork::handleLook);
        registrar.playToServer(Price.TYPE, Price.STREAM_CODEC, CounterNetwork::handlePrice);
        registrar.playToServer(Sell.TYPE, Sell.STREAM_CODEC, CounterNetwork::handleSell);
        registrar.playToClient(Offers.TYPE, Offers.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(
                        () -> com.thee.the_e.client.ClientCounter.acceptOffers(payload)));
        registrar.playToClient(Priced.TYPE, Priced.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(
                        () -> com.thee.the_e.client.ClientCounter.acceptPriced(payload)));
        registrar.playToClient(Sold.TYPE, Sold.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(
                        () -> com.thee.the_e.client.ClientCounter.acceptSold(payload)));
        registrar.playToClient(Boards.TYPE, Boards.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(
                        () -> com.thee.the_e.client.ClientCounter.acceptBoards(payload.boards())));
    }

    // ---- which counter ----------------------------------------------------------------

    // The colony whose borders hold `player`, if it has a caravan station and a record; else null.
    // Or the outpost whose claim does (1.72.0, #116): it trades like a colony, and anybody may
    // sell at its counter once its owner has opened one (Counter.budget).
    @org.jetbrains.annotations.Nullable
    static Settlement here(MinecraftServer server, SettlementData data, ServerPlayer player) {
        final com.thee.the_e.outpost.Outpost outpost = com.thee.the_e.outpost.OutpostData.get(server)
                .covering(player.serverLevel().dimension(), player.blockPosition());
        if (outpost != null) {
            final Settlement post = data.byId(outpost.id());
            return post != null && data.hasStation(post) ? post : null;
        }
        final ColonyIntegration.ColonyRef ref = ColonyIntegration.colonyAt(server, player.serverLevel().dimension(),
                player.blockPosition());
        if (ref == null) {
            return null;
        }
        final StationLedger ledger = data.ledgerForColony(ref.id(), ref.dimension());
        if (ledger == null || !ledger.hasStation() || ledger.settlementId().isEmpty()) {
            return null;
        }
        return data.byId(ledger.settlementId().get());
    }

    // Is `player` a stranger to the colony they are standing in? Its own people sell to it like
    // anybody, but only a stranger's sale creates money (Counter, #115).
    //
    // NOBODY IS A STRANGER AT AN OUTPOST, so no sale there creates money (#116). New money is
    // for goods a colony's citizens ran short of; all an outpost ever asks for is an order its
    // owner typed, and an owner with a friend could turn that into spurs at will. There is no
    // colony under an outpost's ground, so `ref` is null there and this is already false;
    // Counter.quote refuses the mint by itself as well.
    static boolean stranger(MinecraftServer server, ServerPlayer player) {
        final ColonyIntegration.ColonyRef ref = ColonyIntegration.colonyAt(server, player.serverLevel().dimension(),
                player.blockPosition());
        return ref != null && !ColonyIntegration.isMember(ref, player.getUUID());
    }

    static Offers offersFor(MinecraftServer server, SettlementData data, ServerPlayer player) {
        final Settlement colony = here(server, data, player);
        if (colony == null) {
            return Offers.NONE;
        }
        final StationLedger ledger = data.ledgerForSettlement(colony.id());
        final long now = server.overworld().getGameTime();
        final long left = ledger == null ? 0L : Counter.budgetLeft(colony, ledger, now);
        final int state = ledger == null ? CLOSED : state(colony, ledger, now);
        final List<Offer> offers = new ArrayList<>();
        if (state == OPEN) {
            final boolean stranger = stranger(server, player);
            final Container pack = new Pack(player.getInventory());
            final Map<Item, Integer> carried = new LinkedHashMap<>();
            for (int slot = 0; slot < pack.getContainerSize(); slot++) {
                final ItemStack stack = pack.getItem(slot);
                if (Counter.sellable(stack)) {
                    carried.merge(stack.getItem(), stack.getCount(), Integer::sum);
                }
            }
            for (Map.Entry<Item, Integer> entry : carried.entrySet()) {
                final Counter.Quote quote = Counter.quote(server, data, colony, entry.getKey(), entry.getValue(), now,
                        stranger);
                if (quote.result() == Counter.Result.NOT_DEALT_IN) {
                    continue;
                }
                offers.add(new Offer(entry.getKey(), entry.getValue(), quote.filled(), quote.total() + quote.mint(),
                        quote.wanted()));
            }
            // What somebody is asking for first, then by what it pays.
            offers.sort((a, b) -> a.wanted() > 0 != b.wanted() > 0 ? (a.wanted() > 0 ? -1 : 1)
                    : Long.compare(b.total(), a.total()));
        }
        return new Offers(colony.dimension().location().toString(), colony.name(), colony.center().getX(),
                colony.center().getZ(), state, left, offers);
    }

    private static void handleLook(final Look payload, final IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            final MinecraftServer server = player.serverLevel().getServer();
            final long now = server.overworld().getGameTime();
            final Long last = LAST_LOOK.get(player.getUUID());
            if (last != null && now >= last && now - last < LOOK_EVERY_TICKS) {
                return;
            }
            LAST_LOOK.put(player.getUUID(), now);
            PacketDistributor.sendToPlayer(player, offersFor(server, SettlementData.get(server), player));
            // Somebody has a panel open: they get the boards now, not at the next half minute.
            if (lastBoards == null) {
                lastBoards = boards(server);
            }
            sendBoards(player);
        });
    }

    private static void handlePrice(final Price payload, final IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            final MinecraftServer server = player.serverLevel().getServer();
            final SettlementData data = SettlementData.get(server);
            final Item item = BuiltInRegistries.ITEM.get(payload.item());
            final Settlement colony = here(server, data, player);
            if (colony == null || item == Items.AIR || payload.amount() <= 0
                    || !PacketThrottle.allow(player, PacketThrottle.QUOTE)) {
                return;
            }
            final int carried = Counter.sellableCount(new Pack(player.getInventory()), item);
            final Counter.Quote quote = Counter.quote(server, data, colony, item, Math.min(payload.amount(), carried),
                    server.overworld().getGameTime(), stranger(server, player));
            PacketDistributor.sendToPlayer(player, new Priced(payload.item(), payload.amount(), quote.filled(),
                    quote.total() + quote.mint(), quote.wanted(), quote.result().ordinal()));
        });
    }

    private static void handleSell(final Sell payload, final IPayloadContext context) {
        context.enqueueWork(() -> {
            if (!(context.player() instanceof ServerPlayer player)) {
                return;
            }
            final MinecraftServer server = player.serverLevel().getServer();
            final Item item = BuiltInRegistries.ITEM.get(payload.item());
            if (item == Items.AIR || payload.amount() <= 0) {
                return;
            }
            final Counter.Sale sale = sell(server, player, item, payload.amount());
            PacketDistributor.sendToPlayer(player,
                    new Sold(payload.item(), sale.moved(), sale.spurs() + sale.minted(), sale.result().ordinal()));
            LAST_LOOK.remove(player.getUUID());
            PacketDistributor.sendToPlayer(player, offersFor(server, SettlementData.get(server), player));
        });
    }

    // The one place a player's sale is made, for the panel and the command alike.
    static Counter.Sale sell(MinecraftServer server, ServerPlayer player, Item item, int amount) {
        final SettlementData data = SettlementData.get(server);
        final Settlement colony = here(server, data, player);
        if (colony == null) {
            return Counter.Sale.refused(Counter.Result.NO_STATION);
        }
        if (!NumismaticsIntegration.isAvailable()) {
            return Counter.Sale.refused(Counter.Result.ECONOMY_SHELVED);
        }
        final Counter.Sale sale = Counter.sell(server, data, colony, new Pack(player.getInventory()), spurs -> {
            NumismaticsIntegration.payPlayer(player, spurs);
            return 0L;
        }, item, amount, server.overworld().getGameTime(), stranger(server, player));
        if (sale.ok()) {
            player.containerMenu.broadcastChanges();
            theE.LOGGER.info("[{}] {} sold {} x {} to {} for {} spurs, {} more minted ({} wanted)", theE.MODID,
                    player.getGameProfile().getName(), sale.moved(), BuiltInRegistries.ITEM.getKey(item),
                    colony.name(), sale.spurs(), sale.minted(), sale.wanted());
        }
        return sale;
    }

    // ---- /sell ------------------------------------------------------------------------
    //
    // The same sale without the map: `/sell` sells the stack in the main hand, `/sell <count>`
    // that many of it from the whole pack. Open to every player, like the counter itself.

    public static void registerCommands(final RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("sell")
                .executes(context -> sellHeld(context.getSource(), 0))
                .then(Commands.argument("count", IntegerArgumentType.integer(1))
                        .executes(context -> sellHeld(context.getSource(),
                                IntegerArgumentType.getInteger(context, "count")))));
    }

    private static int sellHeld(CommandSourceStack source, int count)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        final ServerPlayer player = source.getPlayerOrException();
        final ItemStack held = player.getMainHandItem();
        if (held.isEmpty()) {
            source.sendFailure(Component.literal("Hold what you want to sell"));
            return 0;
        }
        if (!Counter.sellable(held)) {
            source.sendFailure(Component.literal(
                    "The counter only takes plain goods: nothing worn, enchanted, named or filled"));
            return 0;
        }
        final Item item = held.getItem();
        final Counter.Sale sale = sell(source.getServer(), player, item, count > 0 ? count : held.getCount());
        if (!sale.ok()) {
            source.sendFailure(Component.literal(refusal(sale.result())));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Sold " + sale.moved() + " x "
                + new ItemStack(item).getHoverName().getString() + " for " + (sale.spurs() + sale.minted())
                + " spurs"), false);
        return sale.moved();
    }

    // Why a sale did not happen, in a line. The panel shows the same words.
    public static String refusal(Counter.Result result) {
        return switch (result) {
            case OK -> "";
            case ECONOMY_SHELVED -> "There is no coin to trade in here";
            case NO_STATION -> "Stand in a colony that has a Caravan Station";
            case CLOSED -> "This colony is not buying";
            case NOT_DEALT_IN -> "No colony deals in that";
            case NO_GOODS -> "You are not carrying any plain ones";
            case NO_ROOM -> "Its station is full";
            case BUDGET_SPENT -> "It has spent all it will today";
            case WORTHLESS -> "That is not worth a spur here";
        };
    }

    // The 36 slots of a player's pack as a Container: no armour, no off hand.
    private record Pack(Inventory inventory) implements Container {
        @Override
        public int getContainerSize() {
            return inventory.items.size();
        }

        @Override
        public boolean isEmpty() {
            for (ItemStack stack : inventory.items) {
                if (!stack.isEmpty()) {
                    return false;
                }
            }
            return true;
        }

        @Override
        public ItemStack getItem(int slot) {
            return inventory.items.get(slot);
        }

        @Override
        public ItemStack removeItem(int slot, int amount) {
            return inventory.removeItem(slot, amount);
        }

        @Override
        public ItemStack removeItemNoUpdate(int slot) {
            return inventory.removeItemNoUpdate(slot);
        }

        @Override
        public void setItem(int slot, ItemStack stack) {
            inventory.items.set(slot, stack);
        }

        @Override
        public void setChanged() {
            inventory.setChanged();
        }

        @Override
        public boolean stillValid(Player player) {
            return true;
        }

        @Override
        public void clearContent() {
            inventory.items.clear();
        }
    }
}
