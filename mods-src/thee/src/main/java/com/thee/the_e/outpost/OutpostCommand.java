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
                                .executes(context -> trust(context, false)))));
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
        source.sendSuccess(() -> Component.literal((count == 0 ? "You hold no outposts. " : "")
                + "Your next one costs " + Outposts.price(source.getServer(), player.getUUID()) + " spurs."), false);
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
