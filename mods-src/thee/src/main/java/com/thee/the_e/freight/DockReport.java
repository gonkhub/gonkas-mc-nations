package com.thee.the_e.freight;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.items.IItemHandler;

// What docking did, told to the crew (#62). A ship's chests are filled and emptied by the
// colonies it docks at, and before this nobody aboard was told: goods appeared in the hold, and
// a player who took them out cost the sale. Everyone standing on or in the ship hears:
//   on settling at a dock: "Sea Swallow docked at Northgate." (action bar)
//   when cargo moved:      what came off, what was missing from the hold, and what went aboard
//                          for where (chat)
//   with no hold aboard:   that the ship has nothing to carry cargo in (once per docking)
//
// The dock exchange runs every check while a ship sits docked, and a colony drawing down a full
// shelf takes a few items each time, so movements are gathered per ship and told at most once
// every REPORT_TICKS; whatever is still untold when the ship leaves is told then.
final class DockReport {
    private static final long REPORT_TICKS = 200L;

    record Line(UUID destination, Item item) {
    }

    // Movements not yet told, and when this ship's crew was last told anything.
    private static final class Pending {
        final Map<Item, Integer> off = new LinkedHashMap<>();
        final Map<Item, Integer> missing = new LinkedHashMap<>();
        final Map<Line, Integer> on = new LinkedHashMap<>();
        String name = "";
        String here = "";
        long lastTold = Long.MIN_VALUE / 2;

        boolean empty() {
            return off.isEmpty() && missing.isEmpty() && on.isEmpty();
        }
    }

    private static final Map<UUID, Pending> PENDING = new HashMap<>();

    private DockReport() {
    }

    // What a carrier holds on waybills: destination and item -> count, in a stable order.
    static Map<Line, Integer> manifest(FreightData freight, UUID carrier) {
        Map<Line, Integer> out = new LinkedHashMap<>();
        for (Waybill waybill : freight.aboard()) {
            if (waybill.trainId().equals(carrier) && waybill.count() > 0) {
                out.merge(new Line(waybill.destinationId(), waybill.item()), waybill.count(), Integer::sum);
            }
        }
        return out;
    }

    // Every item in the holds, by item.
    static Map<Item, Integer> hold(List<IItemHandler> holds) {
        Map<Item, Integer> out = new HashMap<>();
        for (IItemHandler hold : holds) {
            for (int slot = 0; slot < hold.getSlots(); slot++) {
                ItemStack stack = hold.getStackInSlot(slot);
                if (!stack.isEmpty()) {
                    out.merge(stack.getItem(), stack.getCount(), Integer::sum);
                }
            }
        }
        return out;
    }

    static void settled(MinecraftServer server, VesselBridge.Seen vessel, String name, Settlement here,
            boolean hasHolds) {
        for (ServerPlayer player : crew(server, vessel)) {
            player.displayClientMessage(Component.literal("⚓ " + name + " docked at " + here.name() + ".")
                    .withStyle(ChatFormatting.AQUA), true);
            if (!hasHolds) {
                player.sendSystemMessage(Component.literal("⚓ " + name + " has no chest, barrel or item vault"
                        + " aboard, so it cannot carry cargo.").withStyle(ChatFormatting.GRAY));
            }
        }
    }

    // One dock exchange: manifest and hold before unloading, after unloading, and after loading.
    // A waybill shrinks both for goods delivered and for goods a player had already taken out of
    // the hold; only the first leave the hold during the unload, which tells them apart.
    static void exchanged(UUID vessel, String name, String here, Map<Line, Integer> manifestBefore,
            Map<Item, Integer> holdBefore, Map<Line, Integer> manifestUnloaded, Map<Item, Integer> holdUnloaded,
            Map<Line, Integer> manifestAfter) {
        Map<Item, Integer> settled = new LinkedHashMap<>();
        for (Map.Entry<Line, Integer> entry : manifestBefore.entrySet()) {
            int left = manifestUnloaded.getOrDefault(entry.getKey(), 0);
            if (left < entry.getValue()) {
                settled.merge(entry.getKey().item(), entry.getValue() - left, Integer::sum);
            }
        }
        Pending pending = PENDING.computeIfAbsent(vessel, id -> new Pending());
        pending.name = name;
        pending.here = here;
        settled.forEach((item, n) -> {
            int left = holdBefore.getOrDefault(item, 0) - holdUnloaded.getOrDefault(item, 0);
            int delivered = Math.max(0, Math.min(n, left));
            if (delivered > 0) {
                pending.off.merge(item, delivered, Integer::sum);
            }
            if (n > delivered) {
                pending.missing.merge(item, n - delivered, Integer::sum);
            }
        });
        for (Map.Entry<Line, Integer> entry : manifestAfter.entrySet()) {
            int had = manifestUnloaded.getOrDefault(entry.getKey(), 0);
            if (entry.getValue() > had) {
                pending.on.merge(entry.getKey(), entry.getValue() - had, Integer::sum);
            }
        }
    }

    // Tell the crew what is pending, if they have not been told anything for REPORT_TICKS, or at
    // once when `leaving`.
    static void tell(MinecraftServer server, SettlementData data, VesselBridge.Seen vessel, long now,
            boolean leaving) {
        Pending pending = PENDING.get(vessel.id());
        if (pending == null || pending.empty() || !leaving && now - pending.lastTold < REPORT_TICKS) {
            return;
        }
        String text = describe(id -> {
            Settlement to = data.byId(id);
            return to == null ? "another colony" : to.name();
        }, pending.name, pending.here, pending.off, pending.missing, pending.on);
        pending.off.clear();
        pending.missing.clear();
        pending.on.clear();
        pending.lastTold = now;
        if (text == null) {
            return;
        }
        for (ServerPlayer player : crew(server, vessel)) {
            player.sendSystemMessage(Component.literal(text).withStyle(ChatFormatting.AQUA));
        }
    }

    // What the crew would be told now, without telling or clearing it (the self-test).
    static String preview(UUID vessel, Function<UUID, String> colony) {
        Pending pending = PENDING.get(vessel);
        return pending == null ? null
                : describe(colony, pending.name, pending.here, pending.off, pending.missing, pending.on);
    }

    static void forget(UUID vessel) {
        PENDING.remove(vessel);
    }

    static void forgetAllBut(Set<UUID> present) {
        PENDING.keySet().retainAll(present);
    }

    // The chat line for what moved, or null when nothing did.
    static String describe(Function<UUID, String> colony, String name, String here, Map<Item, Integer> off,
            Map<Item, Integer> missing, Map<Line, Integer> on) {
        if (off.isEmpty() && missing.isEmpty() && on.isEmpty()) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        if (!off.isEmpty()) {
            parts.add("unloaded " + goods(off));
        }
        if (!missing.isEmpty()) {
            parts.add(goods(missing) + " for here was missing from the hold, so that part of the sale is lost");
        }
        if (!on.isEmpty()) {
            List<String> loaded = new ArrayList<>();
            on.forEach((line, n) -> loaded.add(n + " " + line.item().getDescription().getString() + " for "
                    + colony.apply(line.destination())));
            parts.add("loaded " + String.join(", ", loaded) + ". Leave it in the hold until you dock there");
        }
        return "⚓ " + name + " at " + here + ": " + String.join("; ", parts) + ".";
    }

    private static String goods(Map<Item, Integer> counts) {
        List<String> out = new ArrayList<>();
        counts.forEach((item, n) -> out.add(n + " " + item.getDescription().getString()));
        return String.join(", ", out);
    }

    // Players standing on or inside the vessel: within its hull's box, with room above for a
    // deck. Sable's box is axis-aligned, so it is not grown sideways at all: a player on the quay
    // beside a moored ship is outside it.
    private static List<ServerPlayer> crew(MinecraftServer server, VesselBridge.Seen vessel) {
        AABB box = vessel.box().expandTowards(0.0D, 2.0D, 0.0D);
        List<ServerPlayer> out = new ArrayList<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (Objects.equals(player.level().dimension(), vessel.dimension()) && box.contains(player.position())) {
                out.add(player);
            }
        }
        return out;
    }
}
