package com.gonk.atlas.effects;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.roll.Effects;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.level.levelgen.Heightmap;

// Region wanderers (#41): mobs atlas spawns itself near players - a preset's signature creatures
// (Foliaath in the Overgrowth, dinosaurs in the Lost World) and an ordinary region's rare intruder.
// They go through atlas rather than the biome spawn lists because most of them are modded mobs
// whose own spawn rules tie them to their home biome or a cave, and would never pass anywhere else.
//
// Entry: "entity,weight,maxNearby[,night|day][,climate tags...]". Each second, a player in the region
// gets one spawn attempt with chance wanderRate/60. The attempt picks an entry by weight, and gives
// up unless:
//   - it is the right time of day for the entry
//   - fewer than maxNearby of that mob are within 64 blocks
//   - a spot 24 to 48 blocks away has solid ground, room for the mob, and is not under water
//   - no player is within 20 blocks of that spot, and it is not inside a colony
// So a wanderer never pops up in view, never in a base, and never piles up.
public final class Wanderers {
    // `water`: spawned in open water at least four deep; `air`: eight blocks above open water (#58).
    record Entry(EntityType<?> type, int weight, int max, boolean night, boolean day, boolean water, boolean air) {
    }

    private static final Map<String, Entry> PARSED = new ConcurrentHashMap<>();
    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

    private Wanderers() {
    }

    static Entry parse(String raw) {
        return PARSED.computeIfAbsent(raw, k -> {
            final String[] p = k.split(",");
            try {
                final ResourceLocation id = ResourceLocation.parse(p[0].trim());
                final EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getOptional(id).orElse(null);
                if (type == null) {
                    if (WARNED.add(k)) {
                        Atlas.LOGGER.info("[atlas] wanderer {} is not installed - skipped", id);
                    }
                    return null;
                }
                boolean night = false;
                boolean day = false;
                boolean water = false;
                boolean air = false;
                for (int n = 3; n < p.length; n++) {
                    night |= p[n].trim().equals("night");
                    day |= p[n].trim().equals("day");
                    water |= p[n].trim().equals("water");
                    air |= p[n].trim().equals("air");
                }
                return new Entry(type, p.length > 1 ? Integer.parseInt(p[1].trim()) : 1,
                        p.length > 2 ? Integer.parseInt(p[2].trim()) : 1, night, day, water, air);
            } catch (RuntimeException e) {
                if (WARNED.add(k)) {
                    Atlas.LOGGER.warn("[atlas] bad wanderer entry '{}' - ignored", k);
                }
                return null;
            }
        });
    }

    // The entity ids a region's wanderers spawn, for its card.
    public static List<ResourceLocation> ids(Effects e) {
        final List<ResourceLocation> out = new ArrayList<>();
        for (String w : e.wanderers()) {
            final Entry en = parse(w);
            if (en != null) {
                out.add(BuiltInRegistries.ENTITY_TYPE.getKey(en.type()));
            }
        }
        return out;
    }

    static void tick(ServerPlayer p, ServerLevel level, Effects e) {
        if (e.wanderers().isEmpty() || e.wanderRate() <= 0 || p.isSpectator()) {
            return;
        }
        final RandomSource r = p.getRandom();
        if (r.nextDouble() >= e.wanderRate() / 60.0) {
            return;
        }
        final List<Entry> entries = new ArrayList<>();
        int total = 0;
        for (String w : e.wanderers()) {
            final Entry en = parse(w);
            if (en != null && en.weight() > 0) {
                entries.add(en);
                total += en.weight();
            }
        }
        if (total <= 0) {
            return;
        }
        int pick = r.nextInt(total);
        Entry entry = entries.get(0);
        for (Entry en : entries) {
            pick -= en.weight();
            if (pick < 0) {
                entry = en;
                break;
            }
        }
        final boolean day = Hazards.day(level);
        if ((entry.night() && day) || (entry.day() && !day)) {
            return;
        }
        final EntityType<?> type = entry.type();
        if (level.getEntities(type, p.getBoundingBox().inflate(64), x -> true).size() >= entry.max()) {
            return;
        }
        final double angle = r.nextDouble() * Math.PI * 2;
        final double dist = 24 + r.nextDouble() * 24;
        final int x = (int) (p.getX() + Math.cos(angle) * dist);
        final int z = (int) (p.getZ() + Math.sin(angle) * dist);
        if (!level.hasChunkAt(new BlockPos(x, 0, z))) {
            return;
        }
        final BlockPos pos;
        if (entry.water() || entry.air()) {
            pos = openWater(level, x, z, r, entry.air());
            if (pos == null) {
                return;
            }
        } else {
            pos = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, new BlockPos(x, 0, z));
            if (!level.getFluidState(pos).isEmpty() || !level.getFluidState(pos.below()).isEmpty()
                    || !level.getBlockState(pos.below()).isSolidRender(level, pos.below())) {
                return;
            }
        }
        if (level.getNearestPlayer(pos.getX(), pos.getY(), pos.getZ(), 20, false) != null) {
            return;
        }
        if (!level.noCollision(type.getSpawnAABB(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5))) {
            return;
        }
        if (net.neoforged.fml.ModList.get().isLoaded("minecolonies") && inColony(level, pos)) {
            return;
        }
        final Entity entity = type.create(level);
        if (!(entity instanceof Mob mob)) {
            if (entity != null) {
                entity.discard();
            }
            return;
        }
        mob.moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, r.nextFloat() * 360, 0);
        mob.finalizeSpawn(level, level.getCurrentDifficultyAt(pos), MobSpawnType.NATURAL, null);
        mob.getPersistentData().putBoolean("atlas:wanderer", true);
        level.addFreshEntityWithPassengers(mob);
    }

    // A spot in open water at (x, z), at least four blocks deep: somewhere in the water column, or
    // with `air` eight blocks above the surface. null where there is no such water.
    private static BlockPos openWater(ServerLevel level, int x, int z, RandomSource r, boolean air) {
        final int top = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
        final int floor = level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z);
        final BlockPos surface = new BlockPos(x, top - 1, z);
        if (top - floor < 4 || !level.getFluidState(surface).is(net.minecraft.tags.FluidTags.WATER)) {
            return null;
        }
        if (air) {
            return surface.above(9);
        }
        return new BlockPos(x, floor + 1 + r.nextInt(Math.max(1, top - floor - 3)), z);
    }

    private static boolean inColony(ServerLevel level, BlockPos pos) {
        try {
            return com.minecolonies.api.IMinecoloniesAPI.getInstance().getColonyManager()
                    .isCoordinateInAnyColony(level, pos);
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }
}
