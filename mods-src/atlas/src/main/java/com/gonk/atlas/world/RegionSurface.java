package com.gonk.atlas.world;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.geo.Noise;
import com.gonk.atlas.roll.RegionRolls;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Heightmap;

// A region's surface layer (#41): the "surface" effect. Runs at the end of buildSurface, right after
// RegionStone, so the surface rules have laid grass, dirt and sand and nothing has been decorated
// yet - trees, plants and boulders are placed onto the new surface afterwards, as onto grass.
//
// Only the soil layer is replaced (see soft): stone peaks, ice and terracotta stay as they are,
// and nothing under water changes, so lake and river beds keep their sand and clay. Only land
// columns of the region (s.land()) take part; beaches past the coast do not.
// With more than one block the choice drifts in patches about ten blocks across, so a mixed
// surface reads as patches rather than noise.
public final class RegionSurface {
    private static final Map<String, BlockState> STATES = new ConcurrentHashMap<>();
    private static volatile Noise noise;
    private static volatile long noiseSeed;

    private RegionSurface() {
    }

    public static void apply(WorldGenLevel level, ChunkAccess chunk) {
        final AtlasGeometry geometry = WorldgenState.geometry();
        final RegionRolls rolls = WorldgenState.rolls();
        if (geometry == null || rolls == null || level.getLevel().dimension() != Level.OVERWORLD) {
            return;
        }
        final int cx0 = chunk.getPos().getMinBlockX();
        final int cz0 = chunk.getPos().getMinBlockZ();
        // Cheap early out for the vast majority of chunks: neither the centre nor a corner of the
        // chunk is in a region with a surface.
        boolean any = false;
        for (int[] p : new int[][] {{8, 8}, {0, 0}, {15, 0}, {0, 15}, {15, 15}}) {
            final AtlasGeometry.Sample s = geometry.sample(cx0 + p[0], cz0 + p[1]);
            if (s.plate() != null && !rolls.roll(s.plate(), s.region()).effects().surface().isEmpty()) {
                any = true;
                break;
            }
        }
        if (!any) {
            return;
        }
        if (noise == null || noiseSeed != geometry.seed) {
            noise = new Noise(geometry.seed ^ 0x5E5FACEL);
            noiseSeed = geometry.seed;
        }
        final int x0 = chunk.getPos().getMinBlockX();
        final int z0 = chunk.getPos().getMinBlockZ();
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dz = 0; dz < 16; dz++) {
            for (int dx = 0; dx < 16; dx++) {
                final int x = x0 + dx;
                final int z = z0 + dz;
                final AtlasGeometry.Sample s = geometry.sample(x, z);
                if (!s.land()) {
                    continue;
                }
                final RegionRolls.Roll roll = rolls.roll(s.plate(), s.region());
                final List<String> surface = roll.effects().surface();
                if (surface.isEmpty()) {
                    continue;
                }
                final BlockState block = pick(surface, x, z);
                if (block == null) {
                    continue;
                }
                int y = chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, dx, dz) - 1;
                pos.set(x, y, z);
                BlockState top = chunk.getBlockState(pos);
                if (top.is(Blocks.SNOW)) {
                    y--;
                    pos.setY(y);
                    top = chunk.getBlockState(pos);
                }
                if (!chunk.getFluidState(pos.above()).isEmpty()) {
                    continue;
                }
                for (int d = 0; d < roll.effects().surfaceDepth(); d++) {
                    pos.setY(y - d);
                    final BlockState here = chunk.getBlockState(pos);
                    if (!soft(here)) {
                        break;
                    }
                    chunk.setBlockState(pos, block, false);
                }
            }
        }
    }

    // Ground the surface may replace. This runs before any structure or feature is placed, so the
    // top of a column is always terrain: anything but bare stone, terracotta and ice is the soil
    // layer of some biome (grass, sand, gravel, snow, mud, and modded soils such as Biomes O'
    // Plenty's dried salt or black sand).
    private static boolean soft(BlockState s) {
        return !s.isAir() && s.getFluidState().isEmpty() && !s.is(BlockTags.BASE_STONE_OVERWORLD)
                && !s.is(BlockTags.TERRACOTTA) && !s.is(BlockTags.ICE) && !s.is(Blocks.BEDROCK);
    }

    private static BlockState pick(List<String> surface, int x, int z) {
        final int n = surface.size();
        int k = 0;
        if (n > 1) {
            final double v = (noise.sample(x / 11.0, z / 11.0) + 1) / 2;
            k = Math.max(0, Math.min(n - 1, (int) (v * n)));
        }
        final BlockState st = STATES.computeIfAbsent(surface.get(k), id -> {
            final ResourceLocation rl = ResourceLocation.tryParse(id);
            return rl != null && BuiltInRegistries.BLOCK.containsKey(rl)
                    ? BuiltInRegistries.BLOCK.get(rl).defaultBlockState() : Blocks.AIR.defaultBlockState();
        });
        return st.isAir() ? null : st;
    }
}
