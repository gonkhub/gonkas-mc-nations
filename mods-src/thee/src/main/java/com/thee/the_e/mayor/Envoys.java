package com.thee.the_e.mayor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.caravan.CaravanService;
import com.thee.the_e.caravan.TradeNetwork;
import com.thee.the_e.colony.ColonyDemand;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.Luxuries;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.theE;

import net.minecraft.ChatFormatting;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.neoforged.neoforge.common.util.FakePlayer;

// ENVOYS (thee 1.73.0, gonkhub/gonkas-mc-nations#131). The world comes to them (DESIGN.md 1).
//
// A colony that runs itself (Mayor.runs: nobody owns it, or its owner switched the puppet mayor on)
// now and then sends a gift to the nearest player colony it can reach on the trade network. Players
// learn their neighbours exist by being given something.
//
//   - WHEN: checked once per day the world has run (its age, not the time of day), and only while a real player is online; a day with
//     nobody on is checked when somebody logs in. A colony sends at most once every
//     `envoys.every_days` game days (7).
//   - WHAT: from the sender's own station stock, only what the station holds for sale
//     (StationLedger.exportTarget: above the colony's reserve, never what it is fetching for
//     anyone else). Up to KINDS kinds, up to MOST_EACH of each: what the receiver is asking for
//     first, then regional specialties, then the sender's biggest surpluses. Nothing is made: the
//     goods leave the sender's station when the gift is sent. No money moves and nothing is minted.
//   - HOW: one Shipment per kind (TradeNetwork.stageGift), carried leg by leg by the same
//     caravans, trains and ships as a sale, so a gift takes as long to arrive as anything else.
//   - TO WHOM: the nearest colony on the network, by distance along the path, that has a station
//     and an owner and does not run itself. Never an outpost.
//   - ON ARRIVAL: when the gift's last shipment closes, the receiving colony's owner, if online, is
//     told what came ("Banana's mayor sends a gift: 32 Taiga Resin, 16 Salmon."). A gift that came
//     back (no way through) says nothing.
//
// CHAT ONLY: no packet, no registry entry. `envoys.enabled` in prices.json turns it off.
public final class Envoys {

    // Kinds of goods in one gift, and the most of each.
    public static final int KINDS = 3;
    public static final int MOST_EACH = 32;

    private static final long TICKS_PER_DAY = 24_000L;
    private static final long CHECK_EVERY_TICKS = 20L;

    // Stand-ins for the test harness, which has no Minecolonies colonies to run themselves and no
    // players. Null in play.
    @Nullable
    private static Predicate<Settlement> runsOverride;
    @Nullable
    private static BooleanSupplier onlineOverride;
    // The last arrival line made, for the test harness.
    @Nullable
    private static String lastLine;

    private Envoys() {
    }

    public static void setTestHooks(@Nullable Predicate<Settlement> runs, @Nullable BooleanSupplier online) {
        runsOverride = runs;
        onlineOverride = online;
    }

    @Nullable
    public static String lastLine() {
        return lastLine;
    }

    public static boolean enabled() {
        return MarketData.config().envoys().enabled();
    }

    public static int everyDays() {
        return Math.max(1, MarketData.config().envoys().everyDays());
    }

    // ---- the day ------------------------------------------------------------------------------

    public static void tick(MinecraftServer server) {
        if (server.overworld().getGameTime() % CHECK_EVERY_TICKS != 0L) {
            return;
        }
        // Days the world has run, NOT getDayTime (1.74.0, #144): with doDaylightCycle off that one
        // stands still, and no colony ever sent a thing.
        final long day = server.overworld().getGameTime() / TICKS_PER_DAY;
        EnvoyData.get(server).toGameClock(day);
        dawn(server, day);
    }

    // Day `day` of the world: the first look at it with a player online sends every gift that is due.
    // Returns how many were sent.
    public static int dawn(MinecraftServer server, long day) {
        if (!enabled()) {
            return 0;
        }
        final EnvoyData book = EnvoyData.get(server);
        if (book.lastDay() == day || !playersOnline(server)) {
            return 0;
        }
        book.setLastDay(day);
        final SettlementData data = SettlementData.get(server);
        book.prune(data, day);
        int sent = 0;
        for (Settlement sender : List.copyOf(data.all())) {
            try {
                if (send(server, data, book, sender, day) != null) {
                    sent++;
                }
            } catch (RuntimeException failed) {
                theE.LOGGER.warn("[{}] {} could not send a gift", theE.MODID, sender.name(), failed);
            }
        }
        return sent;
    }

    // One colony's gift, if it is due one and has something to give and someone to give it to.
    // Returns the receiver, or null when nothing was sent.
    @Nullable
    static Settlement send(MinecraftServer server, SettlementData data, EnvoyData book, Settlement sender,
            long day) {
        if (!data.hasStation(sender) || CaravanService.isOutpost(data, sender) || !runsItself(data, sender)) {
            return null;
        }
        final Long last = book.lastGift(sender.id());
        // A clock set back (an older save restored under a newer record) is not a reason to wait
        // forever, nor to send at once: the week starts again from today.
        if (last != null && day < last) {
            book.setLastGift(sender.id(), day);
            return null;
        }
        if (last != null && day - last < everyDays()) {
            return null;
        }
        final List<Settlement> path = nearestReceiver(server, data, sender);
        if (path == null) {
            return null;
        }
        final Settlement receiver = path.get(path.size() - 1);
        final Map<Item, Integer> chosen = choose(server, data, sender, receiver);
        if (chosen.isEmpty()) {
            return null;
        }
        final UUID gift = UUID.randomUUID();
        final long now = server.overworld().getGameTime();
        book.open(gift, sender, receiver, day);
        int shipments = 0;
        try {
            for (Map.Entry<Item, Integer> entry : chosen.entrySet()) {
                final int left = TradeNetwork.stageGift(server, data, path, gift, entry.getKey(), entry.getValue(),
                        now);
                if (left > 0) {
                    book.shipped(gift);
                    shipments++;
                }
            }
        } finally {
            // Once anything has left, the gift was sent, even if staging the rest failed: the
            // week is used, or the colony would send again tomorrow.
            if (shipments > 0) {
                book.setLastGift(sender.id(), day);
            }
        }
        if (shipments == 0) {
            book.drop(gift);
            return null;
        }
        com.thee.the_e.market.EconomyBook.used(com.thee.the_e.market.EconomyBook.Flow.GIFT);
        theE.LOGGER.info("[{}] {} sent a gift of {} kinds to {}", theE.MODID, sender.name(), shipments,
                receiver.name());
        return receiver;
    }

    // ---- who and what -------------------------------------------------------------------------

    // Does this colony run itself? (Mayor.runs, through the colony behind its station.)
    public static boolean runsItself(SettlementData data, Settlement settlement) {
        if (runsOverride != null) {
            return runsOverride.test(settlement);
        }
        final ColonyIntegration.ColonyRef ref = colonyOf(data, settlement);
        return ref != null && ColonyIntegration.isAvailable() && Mayor.runs(ref, settlement);
    }

    // The player the colony belongs to: its Minecolonies owner, else the settlement's own record.
    @Nullable
    public static UUID owner(SettlementData data, Settlement settlement) {
        final UUID colonyOwner = ColonyIntegration.ownerOf(colonyOf(data, settlement));
        return colonyOwner != null ? colonyOwner : settlement.owner().orElse(null);
    }

    @Nullable
    private static ColonyIntegration.ColonyRef colonyOf(SettlementData data, Settlement settlement) {
        final StationLedger ledger = data.ledgerForSettlement(settlement.id());
        return ledger == null || ledger.isOutpost() ? null
                : new ColonyIntegration.ColonyRef(ledger.colonyId(), ledger.dimension());
    }

    // The path to the nearest player colony `sender` can reach, or null.
    @Nullable
    public static List<Settlement> nearestReceiver(MinecraftServer server, SettlementData data, Settlement sender) {
        List<Settlement> best = null;
        int bestDistance = Integer.MAX_VALUE;
        for (Settlement other : TradeNetwork.reachable(server, data, sender)) {
            if (!data.hasStation(other) || CaravanService.isOutpost(data, other) || owner(data, other) == null
                    || runsItself(data, other)) {
                continue;
            }
            final List<Settlement> path = TradeNetwork.path(server, data, sender, other);
            if (path == null || path.size() < 2) {
                continue;
            }
            final int distance = TradeNetwork.pathDistance(path);
            if (distance < bestDistance) {
                best = path;
                bestDistance = distance;
            }
        }
        return best;
    }

    // What `sender` would give `receiver`, in order: what the receiver asks for, then regional
    // specialties, then the biggest surpluses. Empty when it has nothing to spare.
    public static Map<Item, Integer> choose(MinecraftServer server, SettlementData data, Settlement sender,
            Settlement receiver) {
        final StationLedger ledger = data.ledgerForSettlement(sender.id());
        if (ledger == null) {
            return Map.of();
        }
        final Map<Item, Integer> spare = new HashMap<>();
        for (Item item : List.copyOf(ledger.goods().keySet())) {
            final int n = spare(ledger, item);
            if (n > 0) {
                spare.put(item, n);
            }
        }
        if (spare.isEmpty()) {
            return Map.of();
        }
        final List<ColonyIntegration.Want> wants = ColonyDemand.wants(server, receiver);
        final Map<Item, Integer> rank = new HashMap<>();
        for (Item item : spare.keySet()) {
            boolean wanted = false;
            for (ColonyIntegration.Want want : wants) {
                if (want.count() > 0 && want.wants(item)) {
                    wanted = true;
                    break;
                }
            }
            rank.put(item, wanted ? 0 : Luxuries.is(item) ? 1 : 2);
        }
        final List<Item> order = new ArrayList<>(spare.keySet());
        order.sort(Comparator.<Item>comparingInt(rank::get)
                .thenComparing(Comparator.<Item>comparingInt(spare::get).reversed())
                .thenComparing(item -> BuiltInRegistries.ITEM.getKey(item).toString()));
        final Map<Item, Integer> chosen = new LinkedHashMap<>();
        for (Item item : order) {
            if (chosen.size() >= KINDS) {
                break;
            }
            chosen.put(item, Math.min(MOST_EACH, spare.get(item)));
        }
        return chosen;
    }

    // How much of `item` the station could give away: what it holds for sale, less nothing it is
    // fetching for a sister colony.
    public static int spare(StationLedger ledger, Item item) {
        return Math.max(0, Math.min(ledger.count(item) - ledger.fetching(item), ledger.exportTarget(item)));
    }

    // ---- arrival ------------------------------------------------------------------------------

    // Goods of gift `gift` were shelved at the receiver (TradeNetwork.deliver).
    public static void received(MinecraftServer server, UUID gift, Item item, int count) {
        EnvoyData.get(server).received(gift, BuiltInRegistries.ITEM.getKey(item).toString(), count);
    }

    // One shipment of gift `gift` is finished: delivered, lost or sent back. When it was the last,
    // the gift is announced.
    public static void closed(MinecraftServer server, UUID gift) {
        final EnvoyData book = EnvoyData.get(server);
        final EnvoyData.Pending pending = book.closed(gift);
        if (pending == null || pending.outstanding() > 0) {
            return;
        }
        book.drop(gift);
        if (pending.delivered().isEmpty()) {
            return;
        }
        final Map<Item, Integer> goods = new LinkedHashMap<>();
        pending.delivered().forEach((id, count) -> BuiltInRegistries.ITEM
                .getOptional(net.minecraft.resources.ResourceLocation.tryParse(id))
                .ifPresent(item -> goods.merge(item, count, Integer::sum)));
        final Component line = message(pending.senderName(), goods);
        lastLine = line.getString();
        final SettlementData data = SettlementData.get(server);
        final Settlement receiver = data.byId(pending.receiver());
        final UUID owner = receiver == null ? null : owner(data, receiver);
        final ServerPlayer player = owner == null ? null : server.getPlayerList().getPlayer(owner);
        if (player != null) {
            player.sendSystemMessage(line);
        }
    }

    // "Banana's mayor sends a gift: 32 Taiga Resin, 16 Salmon."
    public static MutableComponent message(String sender, Map<Item, Integer> goods) {
        final MutableComponent out = Component.literal(sender + "'s mayor sends a gift: ")
                .withStyle(ChatFormatting.GOLD);
        boolean first = true;
        for (Map.Entry<Item, Integer> entry : goods.entrySet()) {
            out.append(Component.literal((first ? "" : ", ") + entry.getValue() + " ").withStyle(ChatFormatting.GRAY))
                    .append(entry.getKey().getDescription().copy().withStyle(ChatFormatting.GRAY));
            first = false;
        }
        return out.append(Component.literal(".").withStyle(ChatFormatting.GRAY));
    }

    private static boolean playersOnline(MinecraftServer server) {
        if (onlineOverride != null) {
            return onlineOverride.getAsBoolean();
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!(player instanceof FakePlayer)) {
                return true;
            }
        }
        return false;
    }
}
