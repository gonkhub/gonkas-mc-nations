package com.thee.the_e.sculk;

import java.util.List;

import com.thee.the_e.settlement.ClaimService;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;

// THE SCULK CUTS ROADS (thee 1.68.0). Dark with the rest of it: nothing here answers "yes" while
// `sculk.enabled` is off.
//
// A caravan walks a real signposted road, and that road is a line on the ground. Where a city's
// sculk has spread across that line the road is cut: no caravan sets out along it, the trade
// network stops counting it as a link, and both towns go without until somebody clears the city
// the sculk came from. That is the point of the whole antagonist - it never touches what anybody
// built, so what it costs is the WAY BETWEEN what they built, and that cost falls on everyone who
// trades through the corridor at once.
//
// HELD GROUND IS THE NODES' ANSWER, not a look at the world: SculkData.strongestAt, the same
// distance check against a short list that everything else about the Sculk runs on. So a road is
// cut or open with no chunk loaded, and it opens again the moment its city falls or shrinks.
//
// A COLONY'S OWN GROUND IS NEVER HELD. A node's reach is a square drawn on a grid and can lie
// over a town; the sculk still does not grow there. So the stretch of a road inside any colony's
// borders is not looked at - otherwise a city growing near a town would cut every road the town
// has, including the ones leading away from it.
//
// ROADS ONLY. Rail and sea links are not cut yet: a railway's line on the ground is a walk over
// Create's track graph and a sea lane's is its surveyed path, and each needs its own reading.
public final class SculkRoutes {

    // A road is checked every this many blocks, which is half a chunk: nothing a chunk wide
    // slips between two looks.
    private static final double STEP = 8.0D;

    private SculkRoutes() {
    }

    // Has the Sculk spread across this road? `route` is the road's line, end to end.
    public static boolean cut(MinecraftServer server, SettlementData data, ResourceKey<Level> dimension,
            List<BlockPos> route) {
        if (!SculkSwitch.enabled() || route == null || route.size() < 2) {
            return false;
        }
        final SculkData sculk = SculkData.get(server);
        if (sculk.in(dimension).isEmpty()) {
            return false;
        }
        long lastChunk = Long.MIN_VALUE;
        for (int i = 0; i + 1 < route.size(); i++) {
            final BlockPos a = route.get(i);
            final BlockPos b = route.get(i + 1);
            final double dx = b.getX() - a.getX();
            final double dz = b.getZ() - a.getZ();
            final int steps = Math.max(1, (int) Math.ceil(Math.sqrt(dx * dx + dz * dz) / STEP));
            for (int s = 0; s <= steps; s++) {
                final int x = (int) Math.floor(a.getX() + dx * s / steps);
                final int z = (int) Math.floor(a.getZ() + dz * s / steps);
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
