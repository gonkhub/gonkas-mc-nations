package com.thee.the_e.debug;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import com.thee.the_e.theE;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

// Opt-in running commentary on everything the mod does off its own back
// (ECONOMY_DESIGN.md §12.6).
//
// Almost all of this economy is invisible while it works. A caravan is dispatched, a
// project rolls over, a villager helps itself to a pickaxe, a treasury quietly empties —
// none of it announces itself, and the only evidence is a number that looks different next
// time you open a screen. That is a genuinely bad property for a system this stateful: the
// caravan scan was missing entirely for a whole session and presented as "settlements just
// never trade", which one line of output would have answered immediately.
//
// Design points that matter:
//   - **Opt-in, per player, per channel.** Nobody gets this unless they ask, and a player
//     debugging caravans is not made to read villager chatter.
//   - **Nothing is formatted unless somebody is listening.** Every call takes a Supplier,
//     so a disabled channel costs one set lookup and no string building. These fire on
//     server ticks, and the cost of eager formatting would be paid forever.
//   - **Everything also goes to the server log**, at DEBUG, so a session that nobody was
//     watching can still be reconstructed afterwards.
public final class DebugLog {
    // One channel per subsystem that acts on its own. Anything a player directly triggers
    // already tells them what happened, so there is no channel for it.
    public enum Channel {
        CARAVAN("caravan", ChatFormatting.AQUA),
        PROJECT("project", ChatFormatting.GREEN),
        VILLAGER("villager", ChatFormatting.LIGHT_PURPLE),
        TREASURY("treasury", ChatFormatting.GOLD),
        MARKET("market", ChatFormatting.YELLOW),
        SETTLEMENT("settlement", ChatFormatting.WHITE),
        PRODUCTION("production", ChatFormatting.DARK_GREEN),
        HALL("hall", ChatFormatting.DARK_AQUA),
        BROKER("broker", ChatFormatting.DARK_PURPLE),
        FREIGHT("freight", ChatFormatting.BLUE);

        private final String id;
        private final ChatFormatting colour;

        Channel(String id, ChatFormatting colour) {
            this.id = id;
            this.colour = colour;
        }

        public String id() {
            return id;
        }
    }

    // Session-scoped on purpose: this is a debugging aid, not a preference. A restart
    // clears it, which is the right default for something that talks in chat.
    private static final Map<UUID, Set<Channel>> LISTENERS = new HashMap<>();

    private DebugLog() {
    }

    public static boolean toggle(ServerPlayer player, Channel channel, boolean on) {
        Set<Channel> channels = LISTENERS.computeIfAbsent(player.getUUID(), id -> EnumSet.noneOf(Channel.class));
        if (on) {
            channels.add(channel);
        } else {
            channels.remove(channel);
        }
        return on;
    }

    public static void setAll(ServerPlayer player, boolean on) {
        LISTENERS.put(player.getUUID(), on ? EnumSet.allOf(Channel.class) : EnumSet.noneOf(Channel.class));
    }

    public static Set<Channel> enabledFor(ServerPlayer player) {
        return LISTENERS.getOrDefault(player.getUUID(), EnumSet.noneOf(Channel.class));
    }

    public static void forget(UUID player) {
        LISTENERS.remove(player);
    }

    // The main entry point. `message` is a Supplier because these are called from tick
    // paths — building a string for a channel nobody is listening to, every tick, forever,
    // is exactly the kind of cost that does not show up until it is everywhere.
    public static void log(MinecraftServer server, Channel channel, Supplier<String> message) {
        if (server == null) {
            return;
        }
        boolean anyListener = false;
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (enabledFor(player).contains(channel)) {
                anyListener = true;
                break;
            }
        }
        if (!anyListener && !theE.LOGGER.isDebugEnabled()) {
            return;
        }

        // Rendering is wrapped because a debug message must NEVER be able to crash the
        // game. It already did once: a stray "%+s" (an illegal flag for a string, on a
        // value that was already formatted) threw FormatFlagsConversionMismatchException
        // out of the treasury accrual and killed the server tick loop. The branch had
        // simply never fired during testing, which is exactly how a format bug survives —
        // so the defence has to be structural, not another round of proof-reading.
        String text;
        try {
            text = message.get();
        } catch (RuntimeException failure) {
            theE.LOGGER.error("[{}] debug channel {} failed to render its message; "
                    + "the message is broken, not the thing it was reporting",
                    theE.MODID, channel.id(), failure);
            return;
        }
        theE.LOGGER.debug("[{}] [{}] {}", theE.MODID, channel.id(), text);
        if (!anyListener) {
            return;
        }
        Component line = Component.literal("[" + channel.id() + "] ").withStyle(channel.colour)
                .append(Component.literal(text).withStyle(ChatFormatting.GRAY));
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (enabledFor(player).contains(channel)) {
                player.sendSystemMessage(line);
            }
        }
    }

    // Fires only when the situation CHANGES, keyed by `key`.
    //
    // A running commentary that repeats itself is worse than none: the first version logged
    // every stalled project every game hour, so three settlements produced three identical
    // paragraphs every 1000 ticks and the genuinely new lines — a caravan dispatching, a
    // project completing — were buried in them within seconds.
    //
    // `signature` is what "the same situation" means, and it deliberately is NOT the
    // message. A stall report names amounts that grow every hour, so keying on the rendered
    // text would make every repeat look new; the signature is the set of starved items
    // instead. Pass a stable, coarse identity and let the message carry the detail.
    private static final Map<String, String> LAST_SEEN = new HashMap<>();

    public static void logOnChange(MinecraftServer server, Channel channel, String key,
            String signature, Supplier<String> message) {
        String previous = LAST_SEEN.put(channel.id() + "/" + key, signature);
        if (signature.equals(previous)) {
            return;
        }
        log(server, channel, message);
    }

    // Forgets a situation so the next occurrence reports afresh — used when a settlement
    // stops stalling, so that stalling again is news rather than a suppressed repeat.
    public static void clearChange(Channel channel, String key) {
        LAST_SEEN.remove(channel.id() + "/" + key);
    }

    // Thousands separators throughout: spur figures run to six digits since the x10
    // rescale, and "420000" is genuinely hard to read at a glance in chat.
    public static String spurs(long amount) {
        return String.format(Locale.ROOT, "%,d", amount);
    }

    // Explicit sign, because "passive 1,000 spurs" and "passive -1,000 spurs" are very
    // different news. Built into the string rather than via a '%+' flag, which is illegal
    // for %s and is what crashed the server the first time round.
    public static String signedSpurs(long amount) {
        return (amount >= 0L ? "+" : "") + spurs(amount);
    }

    public static String ticksAsTime(long ticks) {
        if (ticks <= 0L) {
            return "now";
        }
        long hours = ticks / 1000L;
        return hours < 24L ? hours + "h" : String.format(Locale.ROOT, "%.1fd", hours / 24.0D);
    }
}
