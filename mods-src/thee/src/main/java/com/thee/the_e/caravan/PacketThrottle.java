package com.thee.the_e.caravan;

import java.util.HashMap;
import java.util.Map;

import com.thee.the_e.stock.StationLedger;

import net.minecraft.server.level.ServerPlayer;

// How often a player may ask for the network-wide work behind a quote, a price or an order
// (thee 1.73.0). The panels already wait for typing to stop, but the server took every packet as
// it came: a quote runs a route search from each reachable seller, so a client that sent them in
// a loop could stall the server, and orders had no limit at all.
//
// A small bucket per player and kind: BURST at once, refilled at PER_SECOND. A real panel never
// comes near it; a packet over the limit is dropped, and the next one that fits is answered.
// Server thread only (every caller is inside enqueueWork).
public final class PacketThrottle {
    public static final String QUOTE = "quote";
    public static final String ORDER = "order";
    // Open orders one colony may hold; each is saved and walked on every order pass.
    public static final int MAX_OPEN_ORDERS = 64;

    private static final double BURST = 8.0D;
    private static final double PER_SECOND = 4.0D;
    private static final Map<String, double[]> BUCKETS = new HashMap<>();

    private PacketThrottle() {
    }

    // True when `player` may have one more `kind` now, and takes it.
    public static boolean allow(ServerPlayer player, String kind) {
        final long now = System.nanoTime();
        final String key = player.getUUID() + "/" + kind;
        final double[] b = BUCKETS.computeIfAbsent(key, k -> new double[] {BURST, now});
        b[0] = Math.min(BURST, b[0] + (now - b[1]) / 1.0e9D * PER_SECOND);
        b[1] = now;
        if (b[0] < 1.0D) {
            return false;
        }
        b[0] -= 1.0D;
        return true;
    }

    // True when `ledger` has room for one more open order.
    public static boolean roomForOrder(StationLedger ledger) {
        return ledger.orders().size() < MAX_OPEN_ORDERS;
    }
}
