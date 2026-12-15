package com.gonk.atlas.proto;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.gonk.atlas.AtlasConfig;
import com.gonk.atlas.net.RegionInfo;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.server.level.ServerPlayer;

// PROTOTYPE - REGION TITLES (gonkhub/gonkas-mc-nations#142). Switched by [prototypes]
// regionTitles in atlas-common.toml.
//
// Crossing into a region you have not been in for a while puts its name up as a title, the
// way a game names a place when you arrive, with the continent and the preset (or the sea's
// kind) under it. The world has hundreds of named places and until now the only way to learn
// where you stood was the map. Vanilla title packets only: no client code, nothing registered.
//
// Not shown for the same region again within `regionTitleCooldown` seconds, so walking along a
// border does not flash the screen; the memory is per player and forgotten on logout.
// RegionTicker calls entered() each time the player's region changes; that one line is the
// only thing outside this package that knows about it.
public final class RegionTitles {
    private RegionTitles() {
    }

    private static final Map<UUID, Map<Long, Long>> SEEN = new ConcurrentHashMap<>();

    public static void entered(ServerPlayer p, long key, RegionInfo info) {
        if (!AtlasConfig.REGION_TITLES.get() || info == null || info.name().isEmpty()) {
            return;
        }
        final long now = p.level().getGameTime();
        final Map<Long, Long> seen = SEEN.computeIfAbsent(p.getUUID(), u -> new ConcurrentHashMap<>());
        final Long last = seen.get(key);
        if (!due(last, now, AtlasConfig.REGION_TITLE_COOLDOWN.get() * 20L)) {
            return;
        }
        seen.put(key, now);
        if (seen.size() > 64) {
            seen.entrySet().removeIf(e -> now - e.getValue() > AtlasConfig.REGION_TITLE_COOLDOWN.get() * 20L);
        }
        p.connection.send(new ClientboundSetTitlesAnimationPacket(15, 50, 25));
        p.connection.send(new ClientboundSetSubtitleTextPacket(Component.literal(subtitle(info))
                .withStyle(ChatFormatting.GRAY)));
        p.connection.send(new ClientboundSetTitleTextPacket(Component.literal(info.name())
                .withStyle(info.sea() ? ChatFormatting.AQUA : ChatFormatting.GOLD)));
    }

    // Whether a region last titled at `last` (null: never) may be titled again at `now`.
    public static boolean due(Long last, long now, long cooldownTicks) {
        return last == null || now - last >= cooldownTicks || now < last;
    }

    // "Essolea - Great Desert (Rare)", "Fishing Banks - warm water", or just the continent.
    public static String subtitle(RegionInfo info) {
        final StringBuilder b = new StringBuilder(info.continent());
        if (!info.preset().isEmpty()) {
            b.append(b.isEmpty() ? "" : " - ").append(info.preset());
            if (!info.tier().isEmpty()) {
                b.append(" (").append(info.tier()).append(')');
            }
        }
        if (info.sea() && !info.kind().isEmpty()) {
            b.append(b.isEmpty() ? "" : ", ").append(info.kind().toLowerCase()).append(" water");
        }
        return b.toString();
    }

    public static void forget(UUID player) {
        SEEN.remove(player);
    }
}
