package com.thee.the_e.outpost;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

// `/outpost` - for every player, like the outpost itself.
//
//   /outpost list              your outposts, and what the next one costs
//   /outpost here              whose ground you are standing on
//   /outpost trust <player>    let somebody build at the outpost you are standing in
//   /outpost untrust <player>  and take it back
//   /outpost deposit <spurs>   put your coins in the bank of the outpost you are standing in,
//                              which is what its orders are paid from
//   /outpost withdraw <spurs>  take what it has earned out as coins
//   /outpost budget <spurs>    open its counter: the most it spends a day buying what people
//                              walk up and sell. 0 shuts it, which is how it starts
//   /outpost margin <percent>  what it keeps back from the price; `/outpost margin auto` for the
//                              pack's own
public final class OutpostCommand {

    private OutpostCommand() {
    }

    public static void register(final RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("outpost")
                .then(Commands.literal("list").executes(OutpostCommand::list))
                .then(Commands.literal("here").executes(OutpostCommand::here))
                .then(Commands.literal("trust")
                        .then(Commands.argument("player", EntityArgument.player())
                                .executes(context -> trust(context, true))))
                .then(Commands.literal("untrust")
                        .then(Commands.argument("player", EntityArgument.player())
                                .executes(context -> trust(context, false))))
                .then(Commands.literal("deposit")
                        .then(Commands.argument("spurs", com.mojang.brigadier.arguments.LongArgumentType.longArg(1L))
                                .executes(context -> bank(context, true))))
                .then(Commands.literal("withdraw")
                        .then(Commands.argument("spurs", com.mojang.brigadier.arguments.LongArgumentType.longArg(1L))
                                .executes(context -> bank(context, false))))
                .then(Commands.literal("budget")
                        .executes(context -> counter(context, false, false))
                        .then(Commands.argument("spurs", com.mojang.brigadier.arguments.LongArgumentType.longArg(0L))
                                .executes(context -> counter(context, true, false))))
                .then(Commands.literal("margin")
                        .then(Commands.literal("auto").executes(context -> counter(context, false, true)))
                        .then(Commands.argument("percent",
                                com.mojang.brigadier.arguments.IntegerArgumentType.integer(0, 95))
                                .executes(context -> counter(context, false, true)))));
    }

    // The outpost's counter (caravan.Counter): what a colony's owner sets in the station window,
    // set here because an outpost has no window. With no figure given, says where it stands.
    private static int counter(CommandContext<CommandSourceStack> context, boolean budget, boolean margin)
            throws CommandSyntaxException {
        final CommandSourceStack source = context.getSource();
        final ServerPlayer player = source.getPlayerOrException();
        final Outpost outpost = OutpostData.get(source.getServer()).covering(player.serverLevel().dimension(),
                player.blockPosition());
        final com.thee.the_e.stock.StationLedger shelf = outpost == null ? null
                : com.thee.the_e.settlement.SettlementData.get(source.getServer()).ledgerForSettlement(outpost.id());
        if (shelf == null || !outpost.owner().equals(player.getUUID())) {
            source.sendFailure(Component.literal("Stand in an outpost of your own"));
            return 0;
        }
        if (budget) {
            shelf.setCounterBudget(com.mojang.brigadier.arguments.LongArgumentType.getLong(context, "spurs"));
        }
        if (margin) {
            int percent = -1;
            try {
                percent = com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(context, "percent");
            } catch (IllegalArgumentException auto) {
                // `/outpost margin auto` carries no figure.
            }
            shelf.setCounterMargin(percent);
        }
        final long spends = com.thee.the_e.caravan.Counter.budget(shelf);
        final String keeps = shelf.counterMargin() < 0 ? "the usual margin" : "a margin of " + shelf.counterMargin() + "%";
        source.sendSuccess(() -> Component.literal(spends <= 0L
                ? "This outpost's counter is shut. /outpost budget <spurs> opens it."
                : "This outpost buys up to " + spends + " spurs a day of what people sell it, at " + keeps
                        + ", out of its bank."), false);
        return 1;
    }

    // The owner's own money, in or out. Trusted players build; they do not bank.
    private static int bank(CommandContext<CommandSourceStack> context, boolean deposit) throws CommandSyntaxException {
        final CommandSourceStack source = context.getSource();
        final ServerPlayer player = source.getPlayerOrException();
        final long spurs = com.mojang.brigadier.arguments.LongArgumentType.getLong(context, "spurs");
        final Outpost outpost = OutpostData.get(source.getServer()).covering(player.serverLevel().dimension(),
                player.blockPosition());
        final com.thee.the_e.settlement.Settlement record = outpost == null ? null
                : com.thee.the_e.settlement.SettlementData.get(source.getServer()).byId(outpost.id());
        if (record == null || !outpost.owner().equals(player.getUUID())) {
            source.sendFailure(Component.literal("Stand in an outpost of your own"));
            return 0;
        }
        if (deposit) {
            if (!com.thee.the_e.market.NumismaticsIntegration.charge(player, spurs)) {
                source.sendFailure(Component.literal("You are not carrying " + spurs + " spurs"));
                return 0;
            }
            record.addTreasury(spurs);
            com.thee.the_e.market.EconomyBook.note(com.thee.the_e.market.EconomyBook.Flow.OUTPOST_IN, spurs);
        } else {
            final long paying = Math.min(spurs, record.treasury());
            if (paying <= 0L || !com.thee.the_e.market.NumismaticsIntegration.isAvailable()) {
                source.sendFailure(Component.literal("This outpost has no money to draw"));
                return 0;
            }
            record.addTreasury(-paying);
            com.thee.the_e.market.EconomyBook.note(com.thee.the_e.market.EconomyBook.Flow.OUTPOST_OUT, paying);
            com.thee.the_e.market.NumismaticsIntegration.payPlayer(player, paying);
        }
        source.sendSuccess(() -> Component.literal("This outpost now holds " + record.treasury() + " spurs"), false);
        return 1;
    }

    private static int list(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        final CommandSourceStack source = context.getSource();
        final ServerPlayer player = source.getPlayerOrException();
        int held = 0;
        for (Outpost outpost : OutpostData.get(source.getServer()).all()) {
            if (!outpost.owner().equals(player.getUUID())) {
                continue;
            }
            held++;
            source.sendSuccess(() -> Component.literal("Outpost at " + outpost.pos().toShortString() + " in "
                    + outpost.dimension().location().getPath()
                    + (outpost.trusted().isEmpty() ? "" : ", " + outpost.trusted().size() + " trusted")), false);
        }
        final int count = held;
        final long next = Outposts.price(source.getServer(), player.getUUID());
        if (count == 0 || next > 0L) {
            source.sendSuccess(() -> Component.literal((count == 0 ? "You hold no outposts. " : "")
                    + (next > 0L ? "Your next one costs " + next + " spurs." : "Outposts are free.")), false);
        }
        return held;
    }

    private static int here(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        final CommandSourceStack source = context.getSource();
        final ServerPlayer player = source.getPlayerOrException();
        final Outpost outpost = OutpostData.get(source.getServer()).covering(player.serverLevel().dimension(),
                player.blockPosition());
        if (outpost == null) {
            source.sendSuccess(() -> Component.literal("No outpost claims this ground."), false);
            return 0;
        }
        source.sendSuccess(() -> Component.literal("This is " + outpost.ownerName() + "'s outpost, at "
                + outpost.pos().toShortString() + "."), false);
        return 1;
    }

    private static int trust(CommandContext<CommandSourceStack> context, boolean trusted) throws CommandSyntaxException {
        final CommandSourceStack source = context.getSource();
        final ServerPlayer player = source.getPlayerOrException();
        final ServerPlayer other = EntityArgument.getPlayer(context, "player");
        final OutpostData data = OutpostData.get(source.getServer());
        final Outpost outpost = data.covering(player.serverLevel().dimension(), player.blockPosition());
        if (outpost == null || !outpost.owner().equals(player.getUUID())) {
            source.sendFailure(Component.literal("Stand in an outpost of your own"));
            return 0;
        }
        final List<UUID> next = new ArrayList<>(outpost.trusted());
        final boolean changed = trusted ? !next.contains(other.getUUID()) && next.add(other.getUUID())
                : next.remove(other.getUUID());
        if (changed) {
            data.put(outpost.withTrusted(next));
        }
        final String name = other.getGameProfile().getName();
        source.sendSuccess(() -> Component.literal(trusted ? name + " may build at this outpost"
                : name + " may no longer build at this outpost"), false);
        return 1;
    }
}
