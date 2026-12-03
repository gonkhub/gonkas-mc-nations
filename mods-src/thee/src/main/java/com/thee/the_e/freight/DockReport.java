package com.thee.the_e.freight;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.phys.AABB;

// What docking did, told to the crew (#62). A ship's chests are filled and emptied by the
// colonies it docks at, and before this nobody aboard was told: goods appeared in the hold, and
// a player who took them out cost the sale. Everyone standing on or in the ship hears:
//   on settling at a dock: "Sea Swallow docked at Northgate." (action bar)
//   when cargo moved:      what came off, and what went aboard for where (chat)
//   with no hold aboard:   that the ship has nothing to carry cargo in (once per docking)
final class DockReport {
    private DockReport() {
    }

    // What a carrier holds on waybills: destination and item -> count, in a stable order.
    record Line(UUID destination, Item item) {
    }

    static Map<Line, Integer> manifest(FreightData freight, UUID carrier) {
        Map<Line, Integer> out = new LinkedHashMap<>();
        for (Waybill waybill : freight.aboard()) {
            if (waybill.trainId().equals(carrier) && waybill.count() > 0) {
                out.merge(new Line(waybill.destinationId(), waybill.item()), waybill.count(), Integer::sum);
            }
        }
        return out;
    }

    static void settled(MinecraftServer server, VesselBridge.Seen vessel, String name, Settlement here,
            boolean hasHolds) {
        List<ServerPlayer> crew = crew(server, vessel);
        for (ServerPlayer player : crew) {
            player.displayClientMessage(Component.literal("⚓ " + name + " docked at " + here.name() + ".")
                    .withStyle(ChatFormatting.AQUA), true);
            if (!hasHolds) {
                player.sendSystemMessage(Component.literal("⚓ " + name + " has no chest, barrel or item vault"
                        + " aboard, so it cannot carry cargo.").withStyle(ChatFormatting.GRAY));
            }
        }
    }

    static void moved(MinecraftServer server, SettlementData data, VesselBridge.Seen vessel, String name,
            Settlement here, Map<Line, Integer> before, Map<Line, Integer> after) {
        String text = describe(id -> {
            Settlement to = data.byId(id);
            return to == null ? "another colony" : to.name();
        }, name, here.name(), before, after);
        if (text == null) {
            return;
        }
        for (ServerPlayer player : crew(server, vessel)) {
            player.sendSystemMessage(Component.literal(text).withStyle(ChatFormatting.AQUA));
        }
    }

    // The chat line for what moved between two manifests, or null when nothing did.
    static String describe(java.util.function.Function<UUID, String> colony, String name, String here,
            Map<Line, Integer> before, Map<Line, Integer> after) {
        Map<Item, Integer> off = new LinkedHashMap<>();
        Map<Line, Integer> on = new LinkedHashMap<>();
        for (Map.Entry<Line, Integer> entry : before.entrySet()) {
            int left = after.getOrDefault(entry.getKey(), 0);
            if (left < entry.getValue()) {
                off.merge(entry.getKey().item(), entry.getValue() - left, Integer::sum);
            }
        }
        for (Map.Entry<Line, Integer> entry : after.entrySet()) {
            int had = before.getOrDefault(entry.getKey(), 0);
            if (entry.getValue() > had) {
                on.put(entry.getKey(), entry.getValue() - had);
            }
        }
        if (off.isEmpty() && on.isEmpty()) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        if (!off.isEmpty()) {
            List<String> goods = new ArrayList<>();
            off.forEach((item, n) -> goods.add(n + " " + item.getDescription().getString()));
            parts.add("unloaded " + String.join(", ", goods));
        }
        if (!on.isEmpty()) {
            List<String> goods = new ArrayList<>();
            on.forEach((line, n) -> goods.add(n + " " + line.item().getDescription().getString() + " for "
                    + colony.apply(line.destination())));
            parts.add("loaded " + String.join(", ", goods) + ". Leave it in the hold until you dock there");
        }
        return "⚓ " + name + " at " + here + ": " + String.join("; ", parts) + ".";
    }

    // Players standing on or inside the vessel: within its hull's box, grown a little for a deck.
    private static List<ServerPlayer> crew(MinecraftServer server, VesselBridge.Seen vessel) {
        AABB box = vessel.box().inflate(1.5D);
        List<ServerPlayer> out = new ArrayList<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (Objects.equals(player.level().dimension(), vessel.dimension()) && box.contains(player.position())) {
                out.add(player);
            }
        }
        return out;
    }
}
