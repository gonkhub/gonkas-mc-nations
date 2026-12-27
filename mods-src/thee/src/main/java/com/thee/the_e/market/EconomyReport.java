package com.thee.the_e.market;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.thee.the_e.market.EconomyBook.Flow;

import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

// /economy [days] (thee 1.74.0, gonkhub/gonkas-mc-nations#145): EconomyBook, read out. Operators
// only, and it names nobody: totals and head counts.
public final class EconomyReport {

    private static final int DEFAULT_DAYS = 7;
    private static final int MOST_DAYS = 365;
    // Longer away than this and a player's money is not in use.
    public static final int AWAY_DAYS = 30;

    private EconomyReport() {
    }

    static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("economy")
                .requires(source -> source.hasPermission(2))
                .executes(context -> print(context.getSource(), DEFAULT_DAYS))
                .then(Commands.argument("days", IntegerArgumentType.integer(1, MOST_DAYS))
                        .executes(context -> print(context.getSource(),
                                IntegerArgumentType.getInteger(context, "days")))));
    }

    private static int print(CommandSourceStack source, int days) {
        final MinecraftServer server = source.getServer();
        final EconomyBook book = EconomyBook.get(server);
        final List<String> lines = lines(book, book.look(server), NumismaticsIntegration.balances(false).size(),
                NumismaticsIntegration.balances(true), days, System.currentTimeMillis());
        source.sendSuccess(() -> Component.literal(lines.get(0)).withStyle(ChatFormatting.GOLD), false);
        for (String line : lines.subList(1, lines.size())) {
            source.sendSuccess(() -> Component.literal(line).withStyle(ChatFormatting.GRAY), false);
        }
        return 1;
    }

    // The report in words. `accounts` counts every bank account; `own` is the balance of each
    // player's own, by player. A shared account is nobody's, so it is never called idle.
    public static List<String> lines(EconomyBook book, EconomyBook.Holdings now, int accounts,
            Map<UUID, Long> own, int days, long time) {
        final EconomyBook.Day sum = book.total(days, time);
        final List<String> out = new ArrayList<>();
        final long known = time / EconomyBook.DAY_MS - book.started() / EconomyBook.DAY_MS + 1L;
        out.add("Economy, last " + (days == 1 ? "day" : days + " days") + " in spurs"
                + (known < days ? " (records go back " + known + (known == 1L ? " day)" : " days)") : ""));

        out.add("Made: " + n(sum.spurs(Flow.GRANT) + sum.spurs(Flow.MINT) + sum.spurs(Flow.OPERATOR))
                + " (founding grants " + n(sum.spurs(Flow.GRANT)) + ", on sales " + n(sum.spurs(Flow.MINT))
                + ", by operators " + n(sum.spurs(Flow.OPERATOR)) + ")");
        out.add("Destroyed: " + n(sum.spurs(Flow.FEE) + sum.spurs(Flow.OUTPOST) + sum.spurs(Flow.LOST))
                + " (market fee " + n(sum.spurs(Flow.FEE)) + ", outposts " + n(sum.spurs(Flow.OUTPOST))
                + ", with colonies removed " + n(sum.spurs(Flow.LOST)) + ")");
        out.add("Net: " + (sum.net() > 0L ? "+" : "") + n(sum.net()));
        out.add("Between colonies: " + n(sum.spurs(Flow.TRADE)) + " in " + n(sum.times(Flow.TRADE))
                + " deliveries, freight " + n(sum.spurs(Flow.FREIGHT)) + ", passing fees "
                + n(sum.spurs(Flow.TRANSIT)));
        out.add("Players sold: " + n(sum.spurs(Flow.COUNTER)) + " in " + n(sum.times(Flow.COUNTER))
                + " counter sales, " + n(sum.spurs(Flow.BROKER_SOLD)) + " in " + n(sum.times(Flow.BROKER_SOLD))
                + " broker sales; bought " + n(sum.spurs(Flow.BROKER_BOUGHT)) + " in "
                + n(sum.times(Flow.BROKER_BOUGHT)) + " broker purchases");
        out.add("Outposts bought: " + n(sum.times(Flow.OUTPOST)) + "; paid in " + n(sum.spurs(Flow.OUTPOST_IN))
                + ", drawn " + n(sum.spurs(Flow.OUTPOST_OUT)) + ". Gifts sent: " + n(sum.times(Flow.GIFT)));

        final EconomyBook.Holdings then = book.before(days, time);
        out.add("Held now: " + n(now.total()) + " (colonies " + n(now.colonies()) + ", sales on the way "
                + n(now.moving()) + ", " + accounts + " bank accounts " + n(now.banks()) + ", carried "
                + n(now.carried()) + ")" + (then == null ? "" : ", from " + n(then.total())));

        final long cutoff = time - AWAY_DAYS * EconomyBook.DAY_MS;
        final java.util.Set<UUID> away = new java.util.HashSet<>();
        long idle = 0L;
        for (Map.Entry<UUID, EconomyBook.Wallet> entry : book.wallets().entrySet()) {
            if (entry.getValue().seen() < cutoff && entry.getValue().spurs() > 0L) {
                idle += entry.getValue().spurs();
                away.add(entry.getKey());
            }
        }
        for (Map.Entry<UUID, Long> entry : own.entrySet()) {
            if (book.lastSeen(entry.getKey()) < cutoff && entry.getValue() > 0L) {
                idle += entry.getValue();
                away.add(entry.getKey());
            }
        }
        out.add("Of that, " + n(idle) + " belongs to " + away.size() + (away.size() == 1 ? " player" : " players") + " not seen in " + AWAY_DAYS
                + " days. Coins in chests are not counted.");
        return out;
    }

    private static String n(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }
}
