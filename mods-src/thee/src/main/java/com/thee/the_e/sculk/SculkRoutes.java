package com.thee.the_e.sculk;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.settlement.ClaimService;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

// THE SCULK CUTS THE WAYS BETWEEN TOWNS (thee 1.68.0 roads, 1.69.0 sea lanes and railways). Dark
// with the rest of it: nothing here answers "yes" while `sculk.enabled` is off.
//
// A caravan walks a real signposted road, a boat sails a surveyed lane and a train runs on laid
// track, and each of those is a line on the ground. Where a city's sculk has spread across that
// line the way is cut: nothing sets out along it, the trade network stops counting it as a link,
// and both towns go without until somebody clears the city the sculk came from. That is the
// point of the whole antagonist - it never touches what anybody built, so what it costs is the
// WAY BETWEEN what they built, and that cost falls on everyone who trades through the corridor.
//
// HELD GROUND IS THE NODES' ANSWER, not a look at the world: SculkData.strongestAt, the same
// distance check against a short list that everything else about the Sculk runs on. So a way is
// cut or open with no chunk loaded, and it opens again the moment its city falls or shrinks.
//
// A COLONY'S OWN GROUND IS NEVER HELD. A node's reach is a square drawn on a grid and can lie
// over a town; the sculk still does not grow there. So the stretch of a way inside any colony's
// borders is not looked at - otherwise a city growing near a town would cut every road the town
// has, including the ones leading away from it.
//
//   ROADS AND SEA LANES are one line each: cut() walks it.
//   A RAILWAY is a network, and a train takes whichever way round is open: open() asks whether
//   ANY way is left from one end to the other over track the Sculk does not hold. The Nether
//   has no ancient cities, so track there is never held - a line through the Nether is the one
//   that cannot be cut.
//
// ANSWERS ARE KEPT while the Sculk has not changed (SculkData.stamp) and, for a railway, for
// half a minute besides, since track can be laid or broken without the Sculk moving at all.
public final class SculkRoutes {

    // A line is checked every this many blocks, which is half a chunk: nothing a chunk wide slips
    // between two looks.
    private static final double STEP = 8.0D;
    private static final long RAIL_TTL_TICKS = 600L;

    // One step along a network: to `to`, over the straight line from (ax, az) to (bx, bz) in
    // `dimension`. A null dimension is a step the Sculk cannot hold (through a portal).
    public record Leg<N>(N to, @Nullable ResourceKey<Level> dimension, double ax, double az, double bx, double bz) {
    }

    // {the Sculk's stamp, the tick asked, the answer as 0 or 1}
    private static final Map<String, long[]> KEPT = new HashMap<>();

    private SculkRoutes() {
    }

    // Is there any Sculk that could hold ground in this dimension? The quick way out for every
    // question here, and the reason all of this costs nothing while the Sculk is off.
    public static boolean active(MinecraftServer server, ResourceKey<Level> dimension) {
        return SculkSwitch.enabled() && !SculkData.get(server).in(dimension).isEmpty();
    }

    // Has the Sculk spread across this line? `route` is the road or the lane, end to end.
    public static boolean cut(MinecraftServer server, SettlementData data, ResourceKey<Level> dimension,
            List<BlockPos> route) {
        if (route == null || route.size() < 2 || !active(server, dimension)) {
            return false;
        }
        final SculkData sculk = SculkData.get(server);
        final BlockPos first = route.get(0);
        final BlockPos last = route.get(route.size() - 1);
        final String key = dimension.location() + "|" + first.asLong() + "|" + last.asLong() + "|" + route.size();
        final long stamp = sculk.stamp();
        final long[] kept = KEPT.get(key);
        if (kept != null && kept[0] == stamp) {
            return kept[2] != 0L;
        }
        boolean cut = false;
        for (int i = 0; i + 1 < route.size() && !cut; i++) {
            final BlockPos a = route.get(i);
            final BlockPos b = route.get(i + 1);
            cut = held(sculk, data, dimension, a.getX(), a.getZ(), b.getX(), b.getZ());
        }
        keep(key, stamp, 0L, cut);
        return cut;
    }

    // Is there still a way from any of `starts` to a node `goal` accepts, over legs the Sculk
    // does not hold? `key` names the question, so the answer can be kept; `now` is the game tick.
    public static <N> boolean open(MinecraftServer server, SettlementData data, String key, long now,
            Collection<N> starts, Predicate<N> goal, Function<N, List<Leg<N>>> legs) {
        final SculkData sculk = SculkData.get(server);
        final long stamp = sculk.stamp();
        final long[] kept = KEPT.get(key);
        if (kept != null && kept[0] == stamp && now >= kept[1] && now - kept[1] < RAIL_TTL_TICKS) {
            return kept[2] != 0L;
        }
        boolean open = false;
        final Set<N> seen = new HashSet<>(starts);
        final ArrayDeque<N> queue = new ArrayDeque<>(starts);
        while (!queue.isEmpty() && !open) {
            final N at = queue.poll();
            if (goal.test(at)) {
                open = true;
                break;
            }
            for (Leg<N> leg : legs.apply(at)) {
                if (seen.contains(leg.to())) {
                    continue;
                }
                if (leg.dimension() != null
                        && held(sculk, data, leg.dimension(), leg.ax(), leg.az(), leg.bx(), leg.bz())) {
                    continue;
                }
                seen.add(leg.to());
                queue.add(leg.to());
            }
        }
        keep(key, stamp, now, open);
        return open;
    }

    private static void keep(String key, long stamp, long now, boolean answer) {
        // A few hundred pairs at most; cleared wholesale rather than tracked, since every entry
        // can be worked out again.
        if (KEPT.size() > 4_096) {
            KEPT.clear();
        }
        KEPT.put(key, new long[] {stamp, now, answer ? 1L : 0L});
    }

    // Does the Sculk hold any of the straight line from (ax, az) to (bx, bz), outside every
    // colony's borders?
    private static boolean held(SculkData sculk, SettlementData data, ResourceKey<Level> dimension, double ax,
            double az, double bx, double bz) {
        final double dx = bx - ax;
        final double dz = bz - az;
        final int steps = Math.max(1, (int) Math.ceil(Math.sqrt(dx * dx + dz * dz) / STEP));
        long lastChunk = Long.MIN_VALUE;
        for (int s = 0; s <= steps; s++) {
            final int x = (int) Math.floor(ax + dx * s / steps);
            final int z = (int) Math.floor(az + dz * s / steps);
            final long chunk = ChunkPos.asLong(x >> 4, z >> 4);
            if (chunk == lastChunk) {
                continue;
            }
            lastChunk = chunk;
            if (sculk.strongestAt(dimension, new ChunkPos(x >> 4, z >> 4)) != null
                    && !insideAColony(data, dimension, x, z)) {
                return true;
            }
        }
        return false;
    }

    // Borders as the trade map draws them: a square of the colony's claim radius about its
    // centre. Read off the ledger, so it answers with the colony unloaded.
    private static boolean insideAColony(SettlementData data, ResourceKey<Level> dimension, int x, int z) {
        for (Settlement settlement : data.all()) {
            if (!settlement.dimension().equals(dimension)) {
                continue;
            }
            final StationLedger ledger = data.ledgerForSettlement(settlement.id());
            final int radius = ledger == null ? 48 : ClaimService.radiusBlocks(ledger.colonyId(), ledger.dimension());
            if (Math.abs(x - settlement.center().getX()) <= radius && Math.abs(z - settlement.center().getZ()) <= radius) {
                return true;
            }
        }
        return false;
    }
}
