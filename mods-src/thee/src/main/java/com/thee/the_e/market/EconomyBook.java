package com.thee.the_e.market;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import com.thee.the_e.caravan.Caravan;
import com.thee.the_e.caravan.CaravanJob;
import com.thee.the_e.caravan.Shipment;
import com.thee.the_e.caravan.TradeNetworkData;
import com.thee.the_e.freight.Consignment;
import com.thee.the_e.freight.FreightData;
import com.thee.the_e.freight.Waybill;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.saveddata.SavedData;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

// What the money did (thee 1.74.0, gonkhub/gonkas-mc-nations#145), for operators: /economy
// (EconomyReport). It watches. Nothing here changes a price, a balance or a rule.
//
//   - FLOWS: every place spurs are made, destroyed or change hands calls `note`, which adds to
//     today's total. `grep EconomyBook.note` is the list.
//   - HOLDINGS: once a minute, what colonies, sales on the road, bank accounts and players hold
//     between them. A day keeps the last look taken in it.
//   - WALLETS: coins on a player, taken while they are online and as they leave, with the date, so
//     money held by people who have stopped playing can be told from money in use.
//
// Days are REAL ones, by UTC: a game day can be stopped or sprinted (#143, #144) and says nothing
// about how much was played. Coins in chests and vaults are not counted; nothing could.
public final class EconomyBook extends SavedData {
    public static final String ID = "thee_economy";

    public static final long DAY_MS = 86_400_000L;
    private static final long KEEP_DAYS = 400L;
    private static final long LOOK_EVERY_TICKS = 1_200L;

    // `sign`: +1 makes money, -1 destroys it, 0 moves it. The key is what is saved; never reuse one.
    public enum Flow {
        GRANT("grant", 1),
        MINT("mint", 1),
        OPERATOR("operator", 1),
        FEE("fee", -1),
        OUTPOST("outpost", -1),
        LOST("lost", -1),
        TRADE("trade", 0),
        FREIGHT("freight", 0),
        TRANSIT("transit", 0),
        COUNTER("counter", 0),
        BROKER_SOLD("broker_sold", 0),
        BROKER_BOUGHT("broker_bought", 0),
        OUTPOST_IN("outpost_in", 0),
        OUTPOST_OUT("outpost_out", 0),
        // Not money: how often a feature was used.
        GIFT("gift", 0);

        private final String key;
        private final int sign;

        Flow(String key, int sign) {
            this.key = key;
            this.sign = sign;
        }

        public int sign() {
            return sign;
        }
    }

    // Who holds the money. `moving` is what buyers have paid for goods still on their way.
    public record Holdings(long colonies, long moving, long banks, long carried) {
        public long total() {
            return colonies + moving + banks + carried;
        }
    }

    public record Wallet(long spurs, long seen) {
    }

    // One real day. `spurs` and `times` are by Flow ordinal in memory, by key on disk.
    public static final class Day {
        private final long[] spurs = new long[Flow.values().length];
        private final long[] times = new long[Flow.values().length];
        private Holdings close;

        public long spurs(Flow flow) {
            return spurs[flow.ordinal()];
        }

        public long times(Flow flow) {
            return times[flow.ordinal()];
        }

        // The last look taken that day, or null when none was.
        public Holdings close() {
            return close;
        }

        void add(Flow flow, long amount) {
            spurs[flow.ordinal()] += amount;
            times[flow.ordinal()]++;
        }

        void add(Day other) {
            for (int i = 0; i < spurs.length; i++) {
                spurs[i] += other.spurs[i];
                times[i] += other.times[i];
            }
        }

        // Made less destroyed.
        public long net() {
            long net = 0L;
            for (Flow flow : Flow.values()) {
                net += flow.sign * spurs(flow);
            }
            return net;
        }
    }

    private final TreeMap<Long, Day> days = new TreeMap<>();
    private final Map<UUID, Wallet> wallets = new HashMap<>();
    private long started = System.currentTimeMillis();

    // Where `note` writes while the test harness runs: its scenarios make and spend money that
    // never existed. Null in play.
    private static EconomyBook scratch;

    public EconomyBook() {
    }

    public static EconomyBook get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(EconomyBook::new, EconomyBook::load, null), ID);
    }

    public static void register() {
        NeoForge.EVENT_BUS.addListener((ServerTickEvent.Post event) -> tick(event.getServer()));
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedOutEvent event) -> {
            if (event.getEntity() instanceof ServerPlayer player) {
                get(player.server).seen(player, System.currentTimeMillis());
            }
        });
        NeoForge.EVENT_BUS.addListener(EconomyReport::register);
    }

    // ---- writing ------------------------------------------------------------------------------

    // For the test harness: every note goes to `book` instead of the world's; null ends it.
    public static void redirect(EconomyBook book) {
        scratch = book;
    }

    // The book `note` writes to now.
    public static EconomyBook current(MinecraftServer server) {
        return scratch != null ? scratch : get(server);
    }

    // `spurs` were made, destroyed or moved, once, just now. Nothing for zero.
    public static void note(Flow flow, long spurs) {
        final MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server != null && spurs != 0L) {
            current(server).add(flow, spurs, System.currentTimeMillis());
        }
    }

    // Something that is counted, not paid for.
    public static void used(Flow flow) {
        final MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server != null) {
            current(server).add(flow, 0L, System.currentTimeMillis());
        }
    }

    public void add(Flow flow, long spurs, long now) {
        day(now).add(flow, spurs);
        setDirty();
    }

    private Day day(long now) {
        final long today = now / DAY_MS;
        final Day known = days.get(today);
        if (known != null) {
            return known;
        }
        days.headMap(today - KEEP_DAYS).clear();
        final Day fresh = new Day();
        days.put(today, fresh);
        return fresh;
    }

    private static void tick(MinecraftServer server) {
        if (server.overworld().getGameTime() % LOOK_EVERY_TICKS != 0L) {
            return;
        }
        final EconomyBook book = get(server);
        final long now = System.currentTimeMillis();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            book.seen(player, now);
        }
        book.close(book.look(server), now);
    }

    public void close(Holdings holdings, long now) {
        final Day today = day(now);
        if (!holdings.equals(today.close)) {
            today.close = holdings;
            setDirty();
        }
    }

    private void seen(ServerPlayer player, long now) {
        if (player instanceof FakePlayer || !NumismaticsIntegration.isAvailable()) {
            return;
        }
        carried(player.getUUID(), NumismaticsIntegration.carried(player)
                + CoinPurse.totalSpurs(player.getEnderChestInventory()), now);
    }

    public void carried(UUID player, long spurs, long now) {
        wallets.put(player, new Wallet(spurs, now));
        setDirty();
    }

    // ---- reading ------------------------------------------------------------------------------

    // When this book was begun. Nothing before it is known.
    public long started() {
        return started;
    }

    public Map<UUID, Wallet> wallets() {
        return Map.copyOf(wallets);
    }

    // When `player` was last on, or when the book began for somebody it has never seen.
    public long lastSeen(UUID player) {
        final Wallet wallet = wallets.get(player);
        return wallet == null ? started : wallet.seen();
    }

    // The last `count` days ending today, added up.
    public Day total(int count, long now) {
        final Day sum = new Day();
        days.tailMap(now / DAY_MS - count + 1L).values().forEach(sum::add);
        return sum;
    }

    // What was held at the close of the newest day before the last `count`, or null when nobody
    // had looked by then.
    public Holdings before(int count, long now) {
        for (Day day : days.headMap(now / DAY_MS - count + 1L, false).descendingMap().values()) {
            if (day.close != null) {
                return day.close;
            }
        }
        return null;
    }

    public Holdings look(MinecraftServer server) {
        final SettlementData data = SettlementData.get(server);
        long colonies = 0L;
        for (Settlement settlement : data.all()) {
            colonies += settlement.treasury();
        }
        for (com.thee.the_e.nation.Nation nation : data.nations()) {
            colonies += nation.treasury();
        }
        // One leg of a longer sale carries no money of its own - the sale has it - so adding every
        // record up counts nothing twice.
        long moving = 0L;
        for (Shipment sale : TradeNetworkData.get(server).shipments()) {
            moving += sale.payment() + sale.freight() + sale.feesHeld();
        }
        for (CaravanJob job : data.stagingJobs()) {
            moving += job.payment() + job.freight() + job.courierReward();
        }
        for (Caravan caravan : data.caravans()) {
            moving += caravan.payment();
        }
        final FreightData freight = FreightData.get(server);
        for (Consignment waiting : freight.waiting()) {
            moving += waiting.payment() + waiting.freight();
        }
        for (Waybill aboard : freight.aboard()) {
            moving += aboard.payment() + aboard.freight();
        }
        long carried = 0L;
        for (Wallet wallet : wallets.values()) {
            carried += wallet.spurs();
        }
        long banks = 0L;
        for (long balance : NumismaticsIntegration.balances(false).values()) {
            banks += balance;
        }
        return new Holdings(colonies, moving, banks, carried);
    }

    // ---- persistence --------------------------------------------------------------------------

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putLong("started", started);
        final CompoundTag all = new CompoundTag();
        days.forEach((number, day) -> {
            final CompoundTag entry = new CompoundTag();
            for (Flow flow : Flow.values()) {
                if (day.times(flow) != 0L) {
                    entry.putLongArray(flow.key, new long[] {day.spurs(flow), day.times(flow)});
                }
            }
            if (day.close != null) {
                entry.putLongArray("held", new long[] {day.close.colonies(), day.close.moving(),
                        day.close.banks(), day.close.carried()});
            }
            all.put(Long.toString(number), entry);
        });
        tag.put("days", all);
        final CompoundTag purses = new CompoundTag();
        wallets.forEach((id, wallet) -> purses.putLongArray(id.toString(),
                new long[] {wallet.spurs(), wallet.seen()}));
        tag.put("wallets", purses);
        return tag;
    }

    public static EconomyBook load(CompoundTag tag, HolderLookup.Provider registries) {
        final EconomyBook book = new EconomyBook();
        if (tag.contains("started")) {
            book.started = tag.getLong("started");
        }
        final CompoundTag all = tag.getCompound("days");
        for (String number : all.getAllKeys()) {
            final CompoundTag entry = all.getCompound(number);
            final Day day = new Day();
            for (Flow flow : Flow.values()) {
                final long[] pair = entry.getLongArray(flow.key);
                if (pair.length == 2) {
                    day.spurs[flow.ordinal()] = pair[0];
                    day.times[flow.ordinal()] = pair[1];
                }
            }
            final long[] held = entry.getLongArray("held");
            if (held.length == 4) {
                day.close = new Holdings(held[0], held[1], held[2], held[3]);
            }
            try {
                book.days.put(Long.parseLong(number), day);
            } catch (NumberFormatException ignored) {
                // Not a day; nothing to remember.
            }
        }
        final CompoundTag purses = tag.getCompound("wallets");
        for (String id : purses.getAllKeys()) {
            final long[] pair = purses.getLongArray(id);
            try {
                if (pair.length == 2) {
                    book.wallets.put(UUID.fromString(id), new Wallet(pair[0], pair[1]));
                }
            } catch (IllegalArgumentException ignored) {
                // Not a player id.
            }
        }
        return book;
    }
}
