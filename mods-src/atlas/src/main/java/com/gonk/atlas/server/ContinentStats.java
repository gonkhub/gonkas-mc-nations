package com.gonk.atlas.server;

import java.util.ArrayList;
import java.util.List;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.net.AtlasNetwork;
import com.gonk.atlas.world.AtlasNames;
import com.gonk.atlas.world.WorldgenState;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.fml.ModList;

// The numbers on the continent card (#18), worked out when a player opens it - each is a walk
// over a list the server already holds, not over the world:
//
//   colonies, citizens   Minecolonies' colony list, by each colony's centre
//   enemy levels         LevelRange over the whole continent (#42)
//   deaths, foes         DeathRecords (#42), counted from atlas 1.6.0 on
//   regions found        how many of its regions someone has set foot in
//   players here         who is on it right now
//
// A mod that is not installed counts -1, and the card leaves that row out.
public final class ContinentStats {
    private ContinentStats() {
    }

    public static AtlasNetwork.Stats of(MinecraftServer server, int i, int j) {
        final AtlasGeometry g = WorldgenState.geometry();
        final AtlasGeometry.Plate plate = g.plate(i, j);
        final AtlasNames names = AtlasNames.get(server);
        int colonies = -1;
        int citizens = -1;
        if (ModList.get().isLoaded("minecolonies")) {
            try {
                final int[] c = ColonyCount.count(server, pos -> on(g, plate, pos));
                colonies = c[0];
                citizens = c[1];
            } catch (Throwable t) {
                Atlas.LOGGER.warn("[atlas] could not count colonies: {}", t.toString());
            }
        }
        int players = 0;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p.level().dimension() == Level.OVERWORLD && on(g, plate, p.blockPosition())) {
                players++;
            }
        }
        final LevelRange.Range range = LevelRange.of(server, plate, -1);
        final DeathRecords.Continent deaths = DeathRecords.get(server).of(i, j);
        final java.util.Map.Entry<String, Integer> foe = DeathRecords.deadliest(deaths);
        return new AtlasNetwork.Stats(i, j, colonies, citizens, names.regionsFound(i, j, plate.regionCount()),
                plate.regionCount(), players, (int) (2 * plate.a()), (int) (2 * plate.b()),
                range == null ? -1 : range.min(), range == null ? -1 : range.max(), DeathRecords.deaths(deaths),
                DeathRecords.champions(deaths), foe == null ? "" : foe.getKey(), foe == null ? 0 : foe.getValue(),
                DeathRecords.top(deaths));
    }

    static boolean on(AtlasGeometry g, AtlasGeometry.Plate plate, BlockPos pos) {
        final AtlasGeometry.Sample s = g.sample(pos.getX(), pos.getZ());
        return s.plate() == plate || (s.plate() != null && s.plate().i() == plate.i() && s.plate().j() == plate.j());
    }

    // Kept apart so a server without the mod never loads its classes.
    static final class ColonyCount {
        static int[] count(MinecraftServer server, java.util.function.Predicate<BlockPos> on) {
            int colonies = 0;
            int citizens = 0;
            for (var colony : com.minecolonies.api.IMinecoloniesAPI.getInstance().getColonyManager()
                    .getAllColonies()) {
                if (colony.getDimension() == Level.OVERWORLD && on.test(colony.getCenter())) {
                    colonies++;
                    citizens += colony.getCitizenManager().getCurrentCitizenCount();
                }
            }
            return new int[] {colonies, citizens};
        }
    }

}
