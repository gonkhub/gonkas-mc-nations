package com.thee.the_e.mayor;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;

// WHERE THE PUPPET MAYOR PUTS A NEW HUT (#121, docs/PUPPET-MAYOR.md 4.2 and 4.4). Simple on
// purpose: anchor points on a square spiral out from the town hall, nearest first, each tried in
// the four rotations; the first that passes every test wins. The town grows in rings.
//
// A site passes when its footprint, plus a margin:
//   - LAND: lies in chunks this colony already claims. Minecolonies itself refuses a hut whose
//     blueprint leaves the colony (SurvivalHandler.isBlueprintInColony); the border then creeps
//     outward as each new hut claims the chunks round it (the user's "border may creep"). Never
//     within reach of an outpost.
//   - LOADED: every chunk is loaded. Nothing is ever loaded or generated for this.
//   - CLEAR: overlaps no building.
//   - NATURAL: every surface block is ground nature made (dirt, grass, sand, stone, snow, logs,
//     plants, a little water). Anything else is a player's work, a road or a path, and the
//     mayor never builds over it.
//   - FLAT: surface heights differ by no more than MAX_SLOPE, or a fifth of a big building's
//     longer side. The builder clears and fills the rest.
//   - NEAR A BUILDER: within Minecolonies' builder reach.
//
// THE FISHERMAN (Q2) also needs water: a pool his own AI can fish (Pond.checkPond: a 5x5 square
// of water source blocks two deep) near his hut, and open water beside it, so that thee counts his
// hut as a dock on real water (freight/WaterSurvey enters the water within
// freight.vessel_dock_range of a dock). Of the sites that pass, the one beside the most open
// water wins.
public final class MayorSites {

    // A rotated footprint, read off the hut's blueprint: its size, where the hut block sits in it
    // (`offX/Y/Z`, Blueprint.getPrimaryBlockOffset after the rotation), and how many of its layers
    // are at or under the ground (the blueprint's groundlevel tag).
    public record Footprint(int rotation, int sizeX, int sizeY, int sizeZ, int offX, int offY, int offZ,
            int groundLevels) {
    }

    // A site: where the hut block goes, in which rotation, and the box the building will take.
    public record Site(BlockPos hut, int rotation, AABB box) {
    }

    // How the colony's land and its neighbours are asked about, so a test can stand in for them.
    public interface Land {
        boolean ours(int chunkX, int chunkZ);

        boolean outpostNear(BlockPos pos);
    }

    public static final int MAX_SLOPE = 4;
    public static final int MARGIN = 2;
    // Anchor spacing and the furthest anchor from the town hall.
    public static final int STEP = 3;
    public static final int RADIUS = 96;
    // Share of the surface that may be water: a little for any hut, more for a shore hut.
    public static final double WATER_SHARE = 0.10D;
    public static final double SHORE_WATER_SHARE = 0.40D;
    // The fisherman's water (4.4).
    public static final int POND_REACH = 24;
    public static final int OPEN_WATER_NEAR = 16;
    public static final int OPEN_WATER_REACH = 48;
    public static final int OPEN_WATER_MIN = 256;
    // Fisherman sites gathered before the one beside the most water is chosen.
    private static final int SHORE_CANDIDATES = 12;

    private MayorSites() {
    }

    @Nullable
    public static Site find(ServerLevel level, MayorPlan.Census census, List<Footprint> footprints, Land land,
            boolean fisherman) {
        final BlockPos centre = census.townHall();
        final List<AABB> taken = new ArrayList<>();
        for (AABB box : census.occupied()) {
            taken.add(box.inflate(MARGIN));
        }
        final List<BlockPos> builders = new ArrayList<>();
        for (MayorPlan.Hut hut : census.huts()) {
            if (MayorPlan.BUILDER.equals(hut.type()) && hut.staffed()) {
                builders.add(hut.pos());
            }
        }
        Site best = null;
        int bestWater = -1;
        int shore = 0;
        for (int[] step : spiral(RADIUS / STEP)) {
            final int x = centre.getX() + step[0] * STEP;
            final int z = centre.getZ() + step[1] * STEP;
            if (!nearBuilder(builders, x, z)) {
                continue;
            }
            for (Footprint print : footprints) {
                final Site site = test(level, x, z, print, taken, land, fisherman);
                if (site == null) {
                    continue;
                }
                if (!fisherman) {
                    return site;
                }
                final int water = openWater(level, site.hut(), OPEN_WATER_REACH);
                if (water < OPEN_WATER_MIN || openWater(level, site.hut(), OPEN_WATER_NEAR) == 0
                        || !pondNear(level, site.hut())) {
                    continue;
                }
                if (water > bestWater) {
                    best = site;
                    bestWater = water;
                }
                if (++shore >= SHORE_CANDIDATES) {
                    return best;
                }
                break;
            }
        }
        return best;
    }

    private static boolean nearBuilder(List<BlockPos> builders, int x, int z) {
        final double reach = (double) (MayorPlan.BUILDER_REACH - 4) * (MayorPlan.BUILDER_REACH - 4);
        for (BlockPos builder : builders) {
            final double dx = builder.getX() - x;
            final double dz = builder.getZ() - z;
            if (dx * dx + dz * dz <= reach) {
                return true;
            }
        }
        return false;
    }

    // The site with the hut block at column (x, z) in this rotation, or null.
    @Nullable
    public static Site test(ServerLevel level, int x, int z, Footprint print, List<AABB> taken, Land land, boolean shore) {
        final int x0 = x - print.offX();
        final int z0 = z - print.offZ();
        final int x1 = x0 + print.sizeX() - 1;
        final int z1 = z0 + print.sizeZ() - 1;
        // Land and loaded, chunk by chunk, before reading a single block.
        for (int cx = (x0 - MARGIN) >> 4; cx <= (x1 + MARGIN) >> 4; cx++) {
            for (int cz = (z0 - MARGIN) >> 4; cz <= (z1 + MARGIN) >> 4; cz++) {
                if (!level.getChunkSource().hasChunk(cx, cz) || !land.ours(cx, cz)) {
                    return null;
                }
            }
        }
        // Clear of every building, at any height.
        final AABB columns = new AABB(x0, level.getMinBuildHeight(), z0, x1 + 1, level.getMaxBuildHeight(), z1 + 1);
        for (AABB box : taken) {
            if (box.intersects(columns)) {
                return null;
            }
        }
        // Natural and flat.
        final int count = print.sizeX() * print.sizeZ();
        final int[] heights = new int[count];
        int water = 0;
        int i = 0;
        final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int bx = x0; bx <= x1; bx++) {
            for (int bz = z0; bz <= z1; bz++) {
                final int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz) - 1;
                final BlockState state = level.getBlockState(at.set(bx, top, bz));
                if (state.getFluidState().is(FluidTags.WATER)) {
                    water++;
                } else if (!natural(state)) {
                    return null;
                }
                heights[i++] = top;
            }
        }
        if (water > count * (shore ? SHORE_WATER_SHARE : WATER_SHARE)) {
            return null;
        }
        final int[] sorted = heights.clone();
        Arrays.sort(sorted);
        if (sorted[count - 1] - sorted[0] > slope(print)) {
            return null;
        }
        final int ground = sorted[count / 2];
        // The blueprint's ground layer sits on the median surface; the hut block is where the
        // blueprint has it above that.
        final int y = ground + print.offY() - (print.groundLevels() - 1);
        final int y0 = y - print.offY();
        final int y1 = y0 + print.sizeY() - 1;
        if (y0 < level.getMinBuildHeight() || y1 >= level.getMaxBuildHeight()) {
            return null;
        }
        final BlockPos hut = new BlockPos(x, y, z);
        if (land.outpostNear(hut)) {
            return null;
        }
        return new Site(hut, print.rotation(), new AABB(x0, y0, z0, x1 + 1, y1 + 1, z1 + 1));
    }

    // How uneven a footprint's ground may be: MAX_SLOPE for an ordinary hut, more for a big one
    // (a fifth of its longer side), which no stretch of real land is ever flat across. The
    // builder clears and fills the difference either way.
    public static int slope(Footprint print) {
        return Math.max(MAX_SLOPE, Math.max(print.sizeX(), print.sizeZ()) / 5);
    }

    // Ground nature made, or something growing on it. Anything else at the surface is somebody's.
    static boolean natural(BlockState state) {
        return state.is(BlockTags.DIRT) || state.is(BlockTags.SAND) || state.is(BlockTags.BASE_STONE_OVERWORLD)
                || state.is(Blocks.GRAVEL) || state.is(Blocks.CLAY) || state.is(Blocks.SNOW) || state.is(Blocks.SNOW_BLOCK)
                || state.is(Blocks.POWDER_SNOW) || state.is(Blocks.ICE) || state.is(BlockTags.TERRACOTTA)
                || state.is(BlockTags.LOGS) || state.is(BlockTags.LEAVES) || state.is(BlockTags.REPLACEABLE)
                || state.is(BlockTags.FLOWERS) || state.is(BlockTags.SAPLINGS) || state.is(Blocks.SUGAR_CANE)
                || state.is(Blocks.CACTUS) || state.is(Blocks.PUMPKIN) || state.is(Blocks.MELON)
                || state.is(Blocks.MOSS_BLOCK) || state.is(Blocks.MUD) || state.is(Blocks.SANDSTONE)
                || state.is(Blocks.RED_SANDSTONE) || state.is(Blocks.SWEET_BERRY_BUSH) || state.is(Blocks.BAMBOO);
    }

    // Columns within `reach` (every other block, so a quarter of them) whose top is open water.
    // Times four, it estimates the open water near `pos` in blocks.
    public static int openWater(ServerLevel level, BlockPos pos, int reach) {
        int open = 0;
        final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int dx = -reach; dx <= reach; dx += 2) {
            for (int dz = -reach; dz <= reach; dz += 2) {
                if (dx * dx + dz * dz > reach * reach) {
                    continue;
                }
                final int x = pos.getX() + dx;
                final int z = pos.getZ() + dz;
                if (!level.getChunkSource().hasChunk(x >> 4, z >> 4)) {
                    continue;
                }
                final int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) - 1;
                if (level.getFluidState(at.set(x, top, z)).is(FluidTags.WATER) && level.getBlockState(at.above()).isAir()) {
                    open++;
                }
            }
        }
        return open * 4;
    }

    // Is there water within POND_REACH of `pos` that Minecolonies' fisherman would fish: a 5x5
    // square of water source blocks, each with water under it (Pond.checkPond,
    // WATER_POOL_WIDTH_REQUIREMENT 5, WATER_DEPTH_REQUIREMENT 2)?
    public static boolean pondNear(ServerLevel level, BlockPos pos) {
        final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int dx = -POND_REACH; dx <= POND_REACH; dx += 3) {
            for (int dz = -POND_REACH; dz <= POND_REACH; dz += 3) {
                final int x = pos.getX() + dx;
                final int z = pos.getZ() + dz;
                if (!level.getChunkSource().hasChunk(x >> 4, z >> 4)) {
                    continue;
                }
                final int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) - 1;
                if (pond(level, at, x, top, z)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean pond(ServerLevel level, BlockPos.MutableBlockPos at, int x, int y, int z) {
        for (int px = -2; px <= 2; px++) {
            for (int pz = -2; pz <= 2; pz++) {
                if (!level.getChunkSource().hasChunk((x + px) >> 4, (z + pz) >> 4)) {
                    return false;
                }
                for (int depth = 0; depth < 2; depth++) {
                    final var fluid = level.getFluidState(at.set(x + px, y - depth, z + pz));
                    if (!fluid.is(FluidTags.WATER) || !fluid.isSource()) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    // (0,0), then rings outward: every offset with max(|dx|,|dz|) = r, for r up to `rings`.
    static List<int[]> spiral(int rings) {
        final List<int[]> out = new ArrayList<>();
        out.add(new int[] {0, 0});
        for (int r = 1; r <= rings; r++) {
            for (int d = -r; d <= r; d++) {
                out.add(new int[] {d, -r});
                out.add(new int[] {d, r});
            }
            for (int d = -r + 1; d <= r - 1; d++) {
                out.add(new int[] {-r, d});
                out.add(new int[] {r, d});
            }
        }
        return out;
    }
}
