package com.thee.the_e.colony.station;

import javax.annotation.Nullable;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;

import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;

// The four station trade tabs all start the same way: from the hut to the server, the colony's
// ledger and the settlement it trades as (thee 1.51.0, #33). One place for that lookup, so a tab
// for a colony with no settlement yet behaves the same in all of them: it sends empty lists.
final class StationTabs {

    private StationTabs() {
    }

    record Context(MinecraftServer server, SettlementData data, StationLedger ledger, @Nullable Settlement settlement) {
    }

    @Nullable
    static Context of(IBuilding building) {
        final IColony colony = building.getColony();
        final Level level = colony.getWorld();
        if (level == null || level.getServer() == null) {
            return null;
        }
        final MinecraftServer server = level.getServer();
        final SettlementData data = SettlementData.get(server);
        final StationLedger ledger = data.ledgerForColony(colony.getID(), colony.getDimension());
        if (ledger == null) {
            return null;
        }
        return new Context(server, data, ledger, ledger.settlementId().map(data::byId).orElse(null));
    }

    // "1h 4m", "3m 20s", "12s" from ticks.
    static String eta(long ticks) {
        final long seconds = Math.max(0L, ticks) / 20L;
        final long minutes = seconds / 60L;
        final long hours = minutes / 60L;
        if (hours > 0) {
            return hours + "h " + (minutes % 60L) + "m";
        }
        if (minutes > 0) {
            return minutes + "m " + (seconds % 60L) + "s";
        }
        return seconds + "s";
    }
}
