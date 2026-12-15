package com.thee.the_e.festival;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.ToIntFunction;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.settlement.ClaimService;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.theE;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

// FESTIVALS (thee 1.73.0, gonkhub/gonkas-mc-nations#133). A reason to visit.
//
// When a colony's Town Hall reaches a new level, the colony holds a fair for one game day:
//   - ITS COUNTER PAYS MORE: every price it offers is `festivals.bonus` higher (a tenth), up to the
//     counter's usual ceiling (Counter.lot). It is the colony's own money: out of its own bank and
//     off its own daily budget, which still stops a sale part way. The new money a stranger is
//     paid (#115) is worked out on the price without the bonus, so a fair mints nothing extra.
//   - THE WORLD MAP marks it for everyone (FestivalNetwork, an optional channel).
//   - THE GAZETTE prints "Banana is holding a fair for its new Town Hall - its counter pays more
//     today." in the next dispatch, and players standing in the colony are told at once.
//
// HOW A LEVEL-UP IS NOTICED: every few seconds the Town Hall level of each colony with a trade
// ledger is compared with the one last seen (FestivalData). The first time a colony is seen its
// level is only written down, so a world taking this build does not start a fair everywhere. A
// level that goes down is written down too and starts nothing. Levels are written down with the
// switch off as well, so switching it on later does not start fairs for old upgrades.
//
// No Minecolonies type here: the level comes from ColonyIntegration.standing.
public final class Festivals {

    public static final long LENGTH_TICKS = 24_000L;
    private static final long CHECK_EVERY_TICKS = 100L;
    // Players this far outside a colony's borders still count as there for the news.
    private static final int NEARBY_BLOCKS = 32;

    // Stand-in for the test harness: a colony's Town Hall level, or -1 for none known. Null in play.
    @Nullable
    private static ToIntFunction<Settlement> townHallOverride;
    @Nullable
    private static Boolean enabledOverride;
    @Nullable
    private static String lastLine;

    private Festivals() {
    }

    public static void setTestHooks(@Nullable ToIntFunction<Settlement> townHall) {
        townHallOverride = townHall;
    }

    @Nullable
    public static String lastLine() {
        return lastLine;
    }

    public static boolean enabled() {
        final Boolean forced = enabledOverride;
        return forced != null ? forced : MarketData.config().festivals().enabled();
    }

    // Runs `body` with festivals forced on or off, as Economy.withEconomy does. Test scenarios only.
    public static void withFestivals(boolean enabled, Runnable body) {
        final Boolean previous = enabledOverride;
        enabledOverride = enabled;
        try {
            body.run();
        } finally {
            enabledOverride = previous;
        }
    }

    public static double bonus() {
        return Math.max(0.0D, MarketData.config().festivals().bonus());
    }

    // ---- the counter --------------------------------------------------------------------------

    // Is `colony` holding a fair at game time `now`?
    public static boolean holding(MinecraftServer server, UUID colony, long now) {
        if (!enabled()) {
            return false;
        }
        final FestivalData.Fair fair = FestivalData.get(server).fair(colony);
        return fair != null && fair.ends() > now;
    }

    // What the colony's counter prices are multiplied by at `now`: 1 except during a fair.
    public static double multiplier(MinecraftServer server, Settlement colony, long now) {
        return holding(server, colony.id(), now) ? 1.0D + bonus() : 1.0D;
    }

    // ---- noticing a new level ----------------------------------------------------------------

    public static void tick(MinecraftServer server) {
        final long now = server.overworld().getGameTime();
        if (now % CHECK_EVERY_TICKS != 0L) {
            return;
        }
        check(server, now);
    }

    // Looks at every colony's Town Hall once. Returns the colonies that started a fair.
    public static List<Settlement> check(MinecraftServer server, long now) {
        final SettlementData data = SettlementData.get(server);
        final FestivalData book = FestivalData.get(server);
        if (book.prune(data, now)) {
            FestivalNetwork.broadcast(server);
        }
        final List<Settlement> started = new ArrayList<>();
        for (Settlement colony : List.copyOf(data.all())) {
            final int level;
            try {
                level = townHallLevel(data, colony);
            } catch (RuntimeException | LinkageError failed) {
                continue;
            }
            if (level < 0) {
                continue;
            }
            // The HIGHEST level ever seen, not the last: with the last, picking up a level-3 Town
            // Hall (level 0 while it is gone) and building it back up held three more fairs.
            final Integer seen = book.level(colony.id());
            book.setLevel(colony.id(), seen == null ? level : Math.max(seen, level));
            if (seen != null && level > seen && enabled()) {
                start(server, book, colony, level, now);
                started.add(colony);
            }
        }
        if (!started.isEmpty()) {
            FestivalNetwork.broadcast(server);
        }
        return started;
    }

    // The colony's Town Hall level, or -1 when it has none we can read (an outpost, no
    // Minecolonies, a colony that has gone).
    public static int townHallLevel(SettlementData data, Settlement settlement) {
        if (townHallOverride != null) {
            return townHallOverride.applyAsInt(settlement);
        }
        if (!ColonyIntegration.isAvailable()) {
            return -1;
        }
        final StationLedger ledger = data.ledgerForSettlement(settlement.id());
        if (ledger == null || ledger.isOutpost()) {
            return -1;
        }
        final ColonyIntegration.ColonyStanding standing =
                ColonyIntegration.standing(new ColonyIntegration.ColonyRef(ledger.colonyId(), ledger.dimension()));
        return standing.exists() ? standing.townHallLevel() : -1;
    }

    private static void start(MinecraftServer server, FestivalData book, Settlement colony, int level, long now) {
        book.start(colony.id(), colony.name(), level, now + LENGTH_TICKS);
        final String text = line(colony.name());
        lastLine = text;
        theE.LOGGER.info("[{}] {} reached Town Hall level {} and is holding a fair", theE.MODID, colony.name(),
                level);
        com.thee.the_e.gazette.Gazette.fair(server, colony.name());
        final Component message = Component.literal(text).withStyle(ChatFormatting.GOLD);
        for (ServerPlayer player : nearby(server, SettlementData.get(server), colony)) {
            player.sendSystemMessage(message);
        }
    }

    // "Banana is holding a fair for its new Town Hall - its counter pays more today."
    public static String line(String colony) {
        return colony + " is holding a fair for its new Town Hall - its counter pays more today.";
    }

    // Players standing in the colony, or near its borders.
    private static List<ServerPlayer> nearby(MinecraftServer server, SettlementData data, Settlement colony) {
        final StationLedger ledger = data.ledgerForSettlement(colony.id());
        final int radius = (ledger == null ? 64 : ClaimService.radiusBlocks(ledger.colonyId(), ledger.dimension()))
                + NEARBY_BLOCKS;
        final long reach = (long) radius * radius;
        final List<ServerPlayer> out = new ArrayList<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.level().dimension() != colony.dimension()) {
                continue;
            }
            final double dx = player.getX() - colony.center().getX();
            final double dz = player.getZ() - colony.center().getZ();
            if (dx * dx + dz * dz <= reach) {
                out.add(player);
            }
        }
        return out;
    }
}
