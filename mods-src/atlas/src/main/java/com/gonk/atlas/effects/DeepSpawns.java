package com.gonk.atlas.effects;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;

// What lives down there (#59). The deep seas and trenches have their own monsters, whatever sea
// they are in, spawned near the floor around a player who has actually gone down (more than
// DOWN blocks under sea level, swimming or in a submarine) - never around a boat on the surface.
// Wanderer entries (see Wanderers); mobs from mods that are not installed are skipped. Each second
// there is a RATE/60 chance of one attempt, 24-48 blocks away, a few blocks off the floor, out of
// sight of every player, not in lit water (block light 8+, so lamps around a seafloor base keep it
// clear) or a colony, and only while fewer than the entry's max are within 64 blocks.
public final class DeepSpawns {
    public static final int DEEPS_WATER = 45;
    public static final int TRENCH_WATER = 95;
    private static final int DOWN = 15;
    private static final double DEEPS_RATE = 0.8;
    private static final double TRENCH_RATE = 1.5;

    static final List<String> DEEPS = List.of(
            "minecraft:drowned,6,4",
            "minecraft:guardian,4,3",
            "cataclysm:deepling,4,3",
            "cataclysm:deepling_angler,2,2",
            "alexscaves:deep_one,2,2");
    static final List<String> TRENCH = List.of(
            "cataclysm:deepling_brute,3,2",
            "cataclysm:deepling_angler,4,3",
            "cataclysm:deepling_priest,1,1",
            "alexscaves:deep_one_knight,2,1",
            "alexscaves:deep_one_mage,1,1",
            // No elder guardian: vanilla makes every one persistent, so each would stay for good
            // and fatigue every crew passing within 50 blocks.
            "minecraft:guardian,3,3");

    private DeepSpawns() {
    }

    static void tick(ServerPlayer p, ServerLevel level) {
        if (p.isSpectator() || level.dimension() != Level.OVERWORLD || p.getY() > level.getSeaLevel() - DOWN) {
            return;
        }
        final int here = water(level, p.getBlockX(), p.getBlockZ());
        if (here < DEEPS_WATER) {
            return;
        }
        final boolean trench = here >= TRENCH_WATER;
        final RandomSource r = p.getRandom();
        if (r.nextDouble() >= (trench ? TRENCH_RATE : DEEPS_RATE) / 60.0) {
            return;
        }
        final Wanderers.Entry entry = pick(trench ? TRENCH : DEEPS, r);
        if (entry == null || level.getEntities(entry.type(), p.getBoundingBox().inflate(64), x -> true).size()
                >= entry.max()) {
            return;
        }
        final double angle = r.nextDouble() * Math.PI * 2;
        final double dist = 24 + r.nextDouble() * 24;
        final int x = (int) (p.getX() + Math.cos(angle) * dist);
        final int z = (int) (p.getZ() + Math.sin(angle) * dist);
        if (!level.hasChunkAt(new BlockPos(x, 0, z)) || water(level, x, z) < DEEPS_WATER) {
            return;
        }
        final int floor = level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z);
        final BlockPos pos = new BlockPos(x, floor + 2 + r.nextInt(6), z);
        // Lit water is claimed water: a seafloor base ringed with lamps is left alone, and so is
        // anything inside a colony's borders.
        if (!level.getFluidState(pos).is(FluidTags.WATER)
                || level.getBrightness(net.minecraft.world.level.LightLayer.BLOCK, pos) >= 8
                || net.neoforged.fml.ModList.get().isLoaded("minecolonies") && Wanderers.inColony(level, pos)
                || level.getNearestPlayer(pos.getX(), pos.getY(), pos.getZ(), 20, false) != null
                || !level.noCollision(entry.type().getSpawnAABB(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5))) {
            return;
        }
        final Entity entity = entry.type().create(level);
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

    // Blocks of water over the floor at a column, counted from sea level.
    static int water(ServerLevel level, int x, int z) {
        return level.getSeaLevel() - level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z);
    }

    private static Wanderers.Entry pick(List<String> list, RandomSource r) {
        final List<Wanderers.Entry> entries = new ArrayList<>();
        int total = 0;
        for (String w : list) {
            final Wanderers.Entry e = Wanderers.parse(w);
            if (e != null && e.weight() > 0) {
                entries.add(e);
                total += e.weight();
            }
        }
        if (total <= 0) {
            return null;
        }
        int pick = r.nextInt(total);
        for (Wanderers.Entry e : entries) {
            pick -= e.weight();
            if (pick < 0) {
                return e;
            }
        }
        return null;
    }
}
