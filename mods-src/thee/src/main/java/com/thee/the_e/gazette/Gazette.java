package com.thee.the_e.gazette;

import java.util.ArrayList;
import java.util.List;

import com.mojang.brigadier.context.CommandContext;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.settlement.Settlement;

import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

// THE GAZETTE (thee 1.73.0, gonkhub/gonkas-mc-nations#126).
//
// The world has a history and nobody hears about it. Each dawn in the overworld, everyone online is
// told what happened the day before, in a few lines: roads, sea lanes and railways that opened, the
// biggest delivery, the good most asked for, new colonies and outposts. Nothing is printed after a
// day when none of that happened. `/gazette` reads the latest dispatch again; a player who logs in
// with one unread is given its first line.
//
// The first time two places are joined on the trade network, everyone online is told at once, and
// the route gets a name from the two ends and what carries goods along it. Once, ever: a road that
// is cut and rebuilt was already news.
//
// CHAT ONLY. No packet, no registry entry: a client without this build sees the same lines.
// `gazette.enabled` in prices.json turns all of it off.
public final class Gazette {

    private Gazette() {
    }

    private static final long TICKS_PER_DAY = 24_000L;
    // How often the overworld clock is looked at for a new day.
    private static final long CHECK_EVERY_TICKS = 20L;
    private static final int ROADS_LISTED = 10;
    private static final String DASH = "–";

    public static boolean enabled() {
        return MarketData.config().gazette().enabled();
    }

    // ---- what feeds it ----------------------------------------------------------------------

    // The trade network has just worked out who is joined to whom (TradeNetwork.graph). Any pair
    // never joined before is a route opening. The first time this runs on a world, every route it
    // already has is learned without a word.
    public static void linksBuilt(MinecraftServer server, List<com.thee.the_e.caravan.TradeNetwork.Link> links) {
        final GazetteData gazette = GazetteData.get(server);
        final boolean news = gazette.seeded() && enabled();
        for (com.thee.the_e.caravan.TradeNetwork.Link link : links) {
            if (gazette.knows(link.a().id(), link.b().id())) {
                continue;
            }
            final GazetteData.Route route = gazette.open(link.a().id(), link.a().name(), link.b().id(),
                    link.b().name(), link.mode(), news);
            if (news && route != null) {
                server.getPlayerList().broadcastSystemMessage(announcement(route), false);
            }
        }
        if (!gazette.seeded()) {
            gazette.markSeeded();
        }
    }

    // `count` of `item` reached `to` from `from`.
    public static void delivered(MinecraftServer server, Item item, int count, Settlement from, Settlement to) {
        if (count <= 0 || from == null || to == null || !enabled()) {
            return;
        }
        GazetteData.get(server).delivered(BuiltInRegistries.ITEM.getKey(item).toString(), count, from.name(),
                to.name());
    }

    // Every colony's wanted board, freshly worked out (CounterNetwork). The day keeps the single
    // biggest ask it saw.
    public static void boards(MinecraftServer server, List<com.thee.the_e.caravan.CounterNetwork.Board> boards) {
        if (!enabled()) {
            return;
        }
        com.thee.the_e.caravan.CounterNetwork.Board where = null;
        com.thee.the_e.caravan.Counter.Wanted most = null;
        for (com.thee.the_e.caravan.CounterNetwork.Board board : boards) {
            for (com.thee.the_e.caravan.Counter.Wanted line : board.wanted()) {
                if (most == null || line.units() > most.units()) {
                    most = line;
                    where = board;
                }
            }
        }
        if (most != null) {
            GazetteData.get(server).wanted(BuiltInRegistries.ITEM.getKey(most.item()).toString(), most.units(),
                    where.name());
        }
    }

    // `from`, a colony that runs itself, sent `to` a gift and it arrived (#131).
    public static void gifted(MinecraftServer server, String from, String to) {
        if (from != null && to != null && enabled()) {
            GazetteData.get(server).gifted(from, to);
        }
    }

    // "Banana sent a gift to Subwayn."
    public static String giftLine(GazetteData.Gift gift) {
        return gift.from() + " sent a gift to " + gift.to() + ".";
    }

    // `colony` reached a new Town Hall level and started a fair (#133).
    public static void fair(MinecraftServer server, String colony) {
        if (colony != null && enabled()) {
            GazetteData.get(server).fair(colony);
        }
    }

    // "Banana is holding a fair for its new Town Hall - its counter pays more today."
    public static String fairLine(String colony) {
        return com.thee.the_e.festival.Festivals.line(colony);
    }

    // `camp`: blocks out, for an outpost that is a frontier camp (#130); 0 otherwise.
    public static void founded(MinecraftServer server, String name, boolean outpost, int camp) {
        if (enabled()) {
            GazetteData.get(server).founded(name, outpost, camp);
        }
    }

    // "A frontier camp went up 34,200 blocks out: Gonk's outpost." The distance rounded down to
    // the hundred, as Outposts.campDistance gives it on the map.
    public static String foundingLine(GazetteData.Founding founding) {
        if (!founding.outpost()) {
            return "A new colony was founded: " + founding.name() + ".";
        }
        if (founding.camp() > 0) {
            return "A frontier camp went up " + com.thee.the_e.outpost.Outposts.campDistance(founding.camp())
                    + " blocks out: " + founding.name() + ".";
        }
        return founding.name() + " went up in the wilds.";
    }

    // ---- dawn -------------------------------------------------------------------------------

    public static void tick(MinecraftServer server) {
        if (server.overworld().getGameTime() % CHECK_EVERY_TICKS != 0L || !enabled()) {
            return;
        }
        final GazetteData gazette = GazetteData.get(server);
        final GazetteData.Day issue = gazette.dawn(server.overworld().getDayTime() / TICKS_PER_DAY);
        if (issue == null) {
            return;
        }
        final List<Component> lines = dispatch(issue);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            lines.forEach(player::sendSystemMessage);
            gazette.markRead(player.getUUID());
        }
    }

    public static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || !enabled()) {
            return;
        }
        final GazetteData gazette = GazetteData.get(player.server);
        final GazetteData.Day latest = gazette.latest();
        if (latest != null && gazette.unread(player.getUUID())) {
            player.sendSystemMessage(headline(latest));
        }
    }

    // ---- the words --------------------------------------------------------------------------

    // "the Banana–Subwayn road", "... sea lane", "... railway".
    public static String routeName(GazetteData.Route route) {
        return "the " + route.a() + DASH + route.b() + " " + carrier(route.mode());
    }

    private static String carrier(String mode) {
        return switch (mode) {
            case "rail" -> "railway";
            case "water" -> "sea lane";
            default -> "road";
        };
    }

    public static Component announcement(GazetteData.Route route) {
        final String noun = carrier(route.mode());
        return Component.literal("The " + noun + " from " + route.a() + " to " + route.b() + " is open. ")
                .withStyle(ChatFormatting.GOLD)
                .append(Component.literal("Folk are calling it " + routeName(route) + ".")
                        .withStyle(ChatFormatting.GRAY));
    }

    // The whole dispatch, a line each. Empty for a day with no news.
    public static List<Component> dispatch(GazetteData.Day day) {
        final List<Component> lines = new ArrayList<>();
        if (!day.newsworthy()) {
            return lines;
        }
        lines.add(Component.literal("The Gazette, day " + shown(day.day()))
                .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        for (GazetteData.Route route : day.routes()) {
            lines.add(line(capital(routeName(route)) + " opened."));
        }
        if (day.moreRoutes() > 0) {
            lines.add(line("...and " + day.moreRoutes() + " more routes besides."));
        }
        for (GazetteData.Founding founding : day.founded()) {
            lines.add(line(foundingLine(founding)));
        }
        for (GazetteData.Gift gift : day.gifts()) {
            lines.add(line(giftLine(gift)));
        }
        for (String fair : day.fairs()) {
            lines.add(line(fairLine(fair)));
        }
        final GazetteData.Delivery biggest = day.biggest();
        if (biggest != null) {
            lines.add(line("The biggest delivery: " + biggest.count() + " ").append(item(biggest.item()))
                    .append(", from " + biggest.from() + " to " + biggest.to() + "."));
        }
        final GazetteData.Wanted wanted = day.wanted();
        if (wanted != null) {
            lines.add(line("Most wanted: ").append(item(wanted.item()))
                    .append(" - " + wanted.units() + " asked for around " + wanted.where() + "."));
        }
        return lines;
    }

    // One line for a player who logs in with the dispatch unread.
    public static Component headline(GazetteData.Day day) {
        final MutableComponent out = Component.literal("The Gazette, day " + shown(day.day()) + ": ")
                .withStyle(ChatFormatting.GOLD);
        if (!day.routes().isEmpty()) {
            out.append(line(capital(routeName(day.routes().get(0))) + " opened."));
        } else if (!day.founded().isEmpty()) {
            final GazetteData.Founding founding = day.founded().get(0);
            out.append(line(!founding.outpost() ? "a new colony, " + founding.name() + ", was founded."
                    : founding.camp() > 0 ? "a frontier camp went up "
                            + com.thee.the_e.outpost.Outposts.campDistance(founding.camp()) + " blocks out."
                    : founding.name() + " went up."));
        } else if (!day.gifts().isEmpty()) {
            out.append(line(giftLine(day.gifts().get(0))));
        } else if (!day.fairs().isEmpty()) {
            out.append(line(fairLine(day.fairs().get(0))));
        } else if (day.biggest() != null) {
            out.append(line(day.biggest().count() + " ").append(item(day.biggest().item()))
                    .append(" delivered to " + day.biggest().to() + "."));
        }
        return out.append(Component.literal(" /gazette to read it.").withStyle(ChatFormatting.DARK_GRAY));
    }

    // Days counted from one, as a player would count them.
    private static long shown(long day) {
        return day + 1L;
    }

    private static MutableComponent line(String text) {
        return Component.literal(text).withStyle(ChatFormatting.GRAY);
    }

    private static String capital(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    // The item's own name, in the reader's language.
    private static Component item(String id) {
        final ResourceLocation key = ResourceLocation.tryParse(id);
        final Item item = key == null ? Items.AIR : BuiltInRegistries.ITEM.get(key);
        return item == Items.AIR ? Component.literal(id) : item.getDescription();
    }

    // ---- /gazette ---------------------------------------------------------------------------

    public static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("gazette")
                .executes(Gazette::read)
                .then(Commands.literal("roads").executes(Gazette::roads)));
    }

    private static int read(CommandContext<CommandSourceStack> context) {
        final CommandSourceStack source = context.getSource();
        if (!enabled()) {
            source.sendFailure(Component.literal("The Gazette is not being printed on this server."));
            return 0;
        }
        final GazetteData gazette = GazetteData.get(source.getServer());
        final GazetteData.Day latest = gazette.latest();
        if (latest == null) {
            source.sendSuccess(() -> Component.literal("No news yet. The Gazette prints at dawn after a day "
                    + "when something happens.").withStyle(ChatFormatting.GRAY), false);
            return 0;
        }
        for (Component line : dispatch(latest)) {
            source.sendSuccess(() -> line, false);
        }
        if (source.getEntity() instanceof ServerPlayer player) {
            gazette.markRead(player.getUUID());
        }
        return 1;
    }

    private static int roads(CommandContext<CommandSourceStack> context) {
        final CommandSourceStack source = context.getSource();
        final List<GazetteData.Route> routes = GazetteData.get(source.getServer()).routes();
        if (routes.isEmpty()) {
            source.sendSuccess(() -> Component.literal("No routes on record yet.").withStyle(ChatFormatting.GRAY),
                    false);
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Routes opened, newest first:").withStyle(ChatFormatting.GOLD),
                false);
        int listed = 0;
        for (int i = routes.size() - 1; i >= 0 && listed < ROADS_LISTED; i--, listed++) {
            final GazetteData.Route route = routes.get(i);
            source.sendSuccess(() -> line(capital(routeName(route))
                    + (route.day() < 0L ? ", open before the Gazette" : ", opened day " + shown(route.day()))),
                    false);
        }
        return routes.size();
    }
}
