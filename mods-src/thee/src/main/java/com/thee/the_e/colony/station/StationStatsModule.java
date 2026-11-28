package com.thee.the_e.colony.station;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.modules.AbstractBuildingModule;

import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.stock.StationStats;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;

// The station's Trade Stats tab (thee 1.45.0): lifetime figures from StationStats, which lives
// on the colony's station ledger. Persists nothing itself, like StationModule.
//
// TOUCHES MINECOLONIES TYPES — same guard as the rest of this package.
public class StationStatsModule extends AbstractBuildingModule {

    public static final String KEY = "thee_station_stats";

    @Override
    public void serializeToView(final RegistryFriendlyByteBuf buf) {
        final IColony colony = building.getColony();
        final Level level = colony.getWorld();
        final StationLedger ledger = level == null || level.getServer() == null ? null
                : SettlementData.get(level.getServer()).ledgerForColony(colony.getID(), colony.getDimension());
        final StationStats stats = ledger == null ? new StationStats() : ledger.stats();

        buf.writeVarLong(stats.earned());
        buf.writeVarLong(stats.spent());
        buf.writeVarInt(stats.departed());
        buf.writeVarInt(stats.arrived());

        // Every item traded either way, busiest first, so the goods that matter are at the top.
        final Set<Item> items = new HashSet<>(stats.sent().keySet());
        items.addAll(stats.received().keySet());
        final List<Item> rows = new ArrayList<>(items);
        rows.sort((a, b) -> {
            final long ta = stats.sent().getOrDefault(a, 0L) + stats.received().getOrDefault(a, 0L);
            final long tb = stats.sent().getOrDefault(b, 0L) + stats.received().getOrDefault(b, 0L);
            return ta != tb ? Long.compare(tb, ta)
                    : BuiltInRegistries.ITEM.getKey(a).compareTo(BuiltInRegistries.ITEM.getKey(b));
        });
        buf.writeVarInt(rows.size());
        for (Item item : rows) {
            buf.writeResourceLocation(BuiltInRegistries.ITEM.getKey(item));
            buf.writeVarLong(stats.sent().getOrDefault(item, 0L));
            buf.writeVarLong(stats.received().getOrDefault(item, 0L));
        }
    }
}
