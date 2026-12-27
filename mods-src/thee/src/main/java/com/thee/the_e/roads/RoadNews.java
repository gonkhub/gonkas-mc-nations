package com.thee.the_e.roads;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

import com.mojang.brigadier.context.CommandContext;
import com.thee.the_e.caravan.TradeNetwork;
import com.thee.the_e.market.MarketData;

import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

// ROAD OPENINGS (thee 1.73.0, gonkhub/gonkas-mc-nations#126).
//
// The first time two places are joined on the trade network, everyone online is told at once, and
// the route gets a name from its two ends and what carries goods along it. Once, ever: a road that
// is cut and rebuilt was already news. `/roads` lists the newest.
//
// What is left of the Gazette, the daily dispatch the user scrapped on 2026-12-15 ("most of these
// stats are just going to be big fat zeros each day"): an opening is only ever said when one
// happens, so a quiet server says nothing.
//
// CHAT ONLY. No packet, no registry entry: a client without this build sees the same lines.
// `road_news.enabled` in prices.json turns the announcements off.
public final class RoadNews {

    private RoadNews() {
    }

    private static final int ROADS_LISTED = 10;
    // Real dates, by UTC: the server's day is nobody's in particular, and the game's own day
    // stands still when an operator stops the sun (#144).
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.ENGLISH)
            .withZone(ZoneOffset.UTC);
    private static final String DASH = "–";

    public static boolean enabled() {
        return MarketData.config().roadNews().enabled();
    }

    // The trade network has just worked out who is joined to whom (TradeNetwork.graph). Any pair
    // never joined before is a route opening. The first time this runs on a world, every route it
    // already has is learned without a word.
    public static void linksBuilt(MinecraftServer server, List<TradeNetwork.Link> links) {
        final RoadNewsData record = RoadNewsData.get(server);
        final boolean news = record.seeded() && enabled();
        final long now = System.currentTimeMillis();
        for (TradeNetwork.Link link : links) {
            if (record.knows(link.a().id(), link.b().id())) {
                continue;
            }
            final RoadNewsData.Route route = record.open(link.a().id(), link.a().name(), link.b().id(),
                    link.b().name(), link.mode(), news ? now : 0L);
            if (news && route != null) {
                server.getPlayerList().broadcastSystemMessage(announcement(route), false);
            }
        }
        if (!record.seeded()) {
            record.markSeeded();
        }
    }

    // "the Banana–Subwayn road", "... sea lane", "... railway".
    public static String routeName(RoadNewsData.Route route) {
        return "the " + route.a() + DASH + route.b() + " " + carrier(route.mode());
    }

    private static String carrier(String mode) {
        return switch (mode) {
            case "rail" -> "railway";
            case "water" -> "sea lane";
            default -> "road";
        };
    }

    public static Component announcement(RoadNewsData.Route route) {
        final String noun = carrier(route.mode());
        return Component.literal("The " + noun + " from " + route.a() + " to " + route.b() + " is open. ")
                .withStyle(ChatFormatting.GOLD)
                .append(Component.literal("Folk are calling it " + routeName(route) + ".")
                        .withStyle(ChatFormatting.GRAY));
    }

    // When it opened, as `/roads` says it.
    public static String opened(RoadNewsData.Route route) {
        if (route.at() > 0L) {
            return "opened " + DATE.format(Instant.ofEpochMilli(route.at()));
        }
        return route.day() < 0L ? "open before anyone wrote it down" : "opened day " + (route.day() + 1L);
    }

    // ---- /roads -----------------------------------------------------------------------------

    public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("roads").executes(RoadNews::roads));
    }

    private static int roads(CommandContext<CommandSourceStack> context) {
        final CommandSourceStack source = context.getSource();
        final List<RoadNewsData.Route> routes = RoadNewsData.get(source.getServer()).routes();
        if (routes.isEmpty()) {
            source.sendSuccess(() -> Component.literal("No routes on record yet.").withStyle(ChatFormatting.GRAY),
                    false);
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Routes opened, newest first:").withStyle(ChatFormatting.GOLD),
                false);
        int listed = 0;
        for (int i = routes.size() - 1; i >= 0 && listed < ROADS_LISTED; i--, listed++) {
            final RoadNewsData.Route route = routes.get(i);
            final String name = routeName(route);
            source.sendSuccess(() -> Component.literal(Character.toUpperCase(name.charAt(0)) + name.substring(1)
                    + ", " + opened(route)).withStyle(ChatFormatting.GRAY), false);
        }
        return routes.size();
    }
}
