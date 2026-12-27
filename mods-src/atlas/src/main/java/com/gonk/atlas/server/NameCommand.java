package com.gonk.atlas.server;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.world.AtlasNames;
import com.gonk.atlas.world.WorldgenState;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;

import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

// /atlas names, for operators (1.40.0, gonkhub/gonkas-mc-nations#146):
//
//   log [player]     the newest renames: when, who, where, from what and to what
//   revert <player>  every place whose name that player gave goes back to its generated name
//   bar <player>     that player can no longer name places; allow <player> undoes it
//
// A player is looked up among those this world knows of, never asked of Mojang: that is a web
// request on the server thread.
final class NameCommand {
    private static final int SHOWN = 15;
    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("d MMM uuuu HH:mm", Locale.ENGLISH)
            .withZone(ZoneOffset.UTC);

    private NameCommand() {
    }

    static LiteralArgumentBuilder<CommandSourceStack> tree() {
        return Commands.literal("names").requires(s -> s.hasPermission(2))
                .then(Commands.literal("log").executes(c -> log(c, null))
                        .then(player().executes(c -> log(c, StringArgumentType.getString(c, "player")))))
                .then(Commands.literal("revert").then(player().executes(NameCommand::revert)))
                .then(Commands.literal("bar").then(player().executes(c -> bar(c, true))))
                .then(Commands.literal("allow").then(player().executes(c -> bar(c, false))));
    }

    private static RequiredArgumentBuilder<CommandSourceStack, String> player() {
        return Commands.argument("player", StringArgumentType.word()).suggests((c, builder) ->
                SharedSuggestionProvider.suggest(known(c.getSource().getServer()).keySet(), builder));
    }

    // Everyone who has found or named a place, or been stopped, and everyone online. The latest
    // name seen for a player wins.
    private static Map<String, UUID> known(MinecraftServer server) {
        final Map<String, UUID> out = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        final AtlasNames names = AtlasNames.get(server);
        final List<AtlasNames.Finder> finders = new ArrayList<>(names.continentFinders().values());
        finders.addAll(names.regionFinders().values());
        finders.addAll(names.seaFinders().values());
        finders.addAll(names.seaRegionFinders().values());
        for (AtlasNames.Finder f : finders) {
            out.put(f.name(), f.id());
        }
        final NameLog log = NameLog.get(server);
        for (NameLog.Entry e : log.entries()) {
            if (e.id() != null) {
                out.put(e.name(), e.id());
            }
        }
        log.barred().forEach((id, name) -> out.put(name, id));
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            out.put(p.getGameProfile().getName(), p.getUUID());
        }
        return out;
    }

    private static UUID find(CommandContext<CommandSourceStack> c, String name) {
        final UUID id = known(c.getSource().getServer()).get(name);
        if (id == null) {
            c.getSource().sendFailure(Component.literal("Nobody called " + name + " has found or named a place here"));
        }
        return id;
    }

    private static int log(CommandContext<CommandSourceStack> c, String name) {
        final UUID only = name == null ? null : find(c, name);
        if (name != null && only == null) {
            return 0;
        }
        final List<NameLog.Entry> all = NameLog.get(c.getSource().getServer()).entries();
        int shown = 0;
        for (int n = all.size() - 1; n >= 0 && shown < SHOWN; n--) {
            final NameLog.Entry e = all.get(n);
            if (only == null || only.equals(e.id())) {
                shown++;
                c.getSource().sendSuccess(() -> Component.literal(line(e)).withStyle(ChatFormatting.GRAY), false);
            }
        }
        if (shown == 0) {
            c.getSource().sendSuccess(() -> Component.literal("No renames on record" + (name == null ? "" : " by "
                    + name)), false);
        }
        return shown;
    }

    static String line(NameLog.Entry e) {
        return WHEN.format(Instant.ofEpochMilli(e.at())) + " UTC, " + e.name() + (e.id() == null ? " (operator)" : "")
                + ": " + e.kind() + " " + e.from() + " to " + e.to() + ", at " + e.x() + " " + e.z();
    }

    private static int revert(CommandContext<CommandSourceStack> c) {
        final AtlasGeometry g = WorldgenState.geometry();
        if (g == null) {
            c.getSource().sendFailure(Component.literal("Atlas is not running on this server"));
            return 0;
        }
        final String name = StringArgumentType.getString(c, "player");
        final UUID id = find(c, name);
        if (id == null) {
            return 0;
        }
        final List<String> gone = Renames.revert(c.getSource().getServer(), g, id,
                Renames.By.operator(c.getSource().getTextName()));
        c.getSource().sendSuccess(() -> Component.literal(gone.isEmpty() ? "No place has a name " + name + " gave"
                : gone.size() + (gone.size() == 1 ? " name " : " names ") + "given by " + name + " put back: "
                        + String.join(", ", gone)), true);
        return gone.size();
    }

    private static int bar(CommandContext<CommandSourceStack> c, boolean on) {
        final String name = StringArgumentType.getString(c, "player");
        final UUID id = find(c, name);
        if (id == null) {
            return 0;
        }
        final boolean changed = NameLog.get(c.getSource().getServer()).bar(id, name, on);
        c.getSource().sendSuccess(() -> Component.literal(name + (on
                ? changed ? " can no longer name places" : " was already stopped from naming places"
                : changed ? " can name places again" : " was not stopped from naming places")), true);
        return changed ? 1 : 0;
    }
}
