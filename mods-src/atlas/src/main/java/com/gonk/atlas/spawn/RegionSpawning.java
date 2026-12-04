package com.gonk.atlas.spawn;

import com.gonk.atlas.AtlasConfig;
import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.roll.Effects;
import com.gonk.atlas.roll.RegionRolls;
import com.gonk.atlas.roll.SeaRolls;
import com.gonk.atlas.world.RegionLookup;
import com.gonk.atlas.world.WorldgenState;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;

// Region spawn pressure (#41): the monsterCap and danger effects.
//
// MONSTER CAP. NaturalSpawner asks SpawnState#canSpawnForCategory before spawning monsters in a
// chunk; SpawnStateMixin answers it with both caps (the world-wide one and the per-player one)
// scaled by the chunk's region monsterCap. Everywhere with no multiplier the vanilla check runs.
//
// DANGER. A monster that first joins the world in a region with a danger bonus gets the bonus
// written into its persistent data as "atlas:danger"; omnifix's Far From Home bands add it to the
// level they give the monster. Listened for at HIGHEST so it is there before omnifix scales it.
public final class RegionSpawning {
    public static final String DANGER_TAG = "atlas:danger";
    // The level NaturalSpawner#spawnForChunk is spawning in, set by NaturalSpawnerMixin around it:
    // SpawnState has no level of its own, and a Nether chunk must never get an overworld cap.
    public static final ThreadLocal<ServerLevel> SPAWNING_LEVEL = new ThreadLocal<>();

    private RegionSpawning() {
    }

    public static Effects at(Level level, int x, int z) {
        final AtlasGeometry g = WorldgenState.geometry();
        final RegionRolls rolls = WorldgenState.rolls();
        if (g == null || rolls == null || level.dimension() != Level.OVERWORLD) {
            return Effects.NONE;
        }
        final AtlasGeometry.Sample s = RegionLookup.chunk(g, x >> 4, z >> 4);
        if (!AtlasGeometry.atSea(s)) {
            return rolls.roll(s.plate(), s.region()).effects();
        }
        // Open water past the shelf belongs to a sea (#58).
        final AtlasGeometry.Sea sea = RegionLookup.sea(g, x >> 4, z >> 4);
        final SeaRolls seas = WorldgenState.seas();
        return sea == null || seas == null ? Effects.NONE : seas.roll(sea).effects();
    }

    // The region's multiplier times the pack-wide monsterCapScale (#72). Overworld only, so Nether
    // and End farms keep vanilla caps.
    public static double monsterCap(ServerLevel level, ChunkPos pos) {
        final double region = at(level, pos.getMiddleBlockX(), pos.getMiddleBlockZ()).monsterCap();
        return level.dimension() == Level.OVERWORLD ? region * AtlasConfig.MONSTER_CAP_SCALE.get() : region;
    }

    public static void onJoin(EntityJoinLevelEvent event) {
        if (event.loadedFromDisk() || !(event.getEntity() instanceof Monster monster)
                || !(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        final int danger = at(level, monster.getBlockX(), monster.getBlockZ()).danger();
        if (danger != 0 && !monster.getPersistentData().contains(DANGER_TAG)) {
            monster.getPersistentData().putInt(DANGER_TAG, danger);
        }
    }
}
