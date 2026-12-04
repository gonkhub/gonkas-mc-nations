package com.gonk.atlas.world;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.geo.Hash;
import com.gonk.atlas.geo.Noise;
import com.gonk.atlas.roll.DepthBook;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;

// Seabeds (#70): each sea cell rolls the floor it is made of - sand, gravel, clay, mud and rarer
// ones - and its card shows it. Runs after RegionSurface at the end of buildSurface, so the surface
// rules have laid the biome's floor and nothing is decorated yet. The top DEPTH blocks of floor
// become the bed, bare rock included: a deep sea's floor is cut below where the surface rules lay
// any sand, so it was plain deepslate. Ice and bedrock stay.
//
// Only water past the shelf, in a sea that is not the starter continent's home waters and that the
// depth book does not record as settled (chunks on disk when this arrived). "Mixed" keeps the
// biome's own floor. Where two seas meet, the cell is looked up a little off each column, so the
// border between two seabeds is ragged rather than a straight line.
public final class SeaBed {
    public record Bed(String id, String name, int weight) {
    }

    // The roll, by weight. Appending changes no existing sea; reordering or reweighting does.
    static final Bed[] BEDS = {
        new Bed("", "Mixed", 8),
        new Bed("minecraft:sand", "Sand", 26),
        new Bed("minecraft:gravel", "Gravel", 22),
        new Bed("minecraft:clay", "Clay", 14),
        new Bed("minecraft:mud", "Mud", 10),
        new Bed("minecraft:red_sand", "Red sand", 8),
        new Bed("minecraft:calcite", "Calcite", 6),
        new Bed("minecraft:tuff", "Tuff", 6),
    };
    static final int DEPTH = 3;
    static final double RAGGED = 20;

    private static volatile Noise noiseX;
    private static volatile Noise noiseZ;
    private static volatile long noiseSeed;

    private SeaBed() {
    }

    // The sea cell's bed, by the seed alone.
    public static Bed roll(long seed, int i, int j) {
        int total = 0;
        for (Bed b : BEDS) {
            total += b.weight();
        }
        int pick = (int) (Hash.unit(Hash.of(seed, 216, i, j)) * total);
        for (Bed b : BEDS) {
            pick -= b.weight();
            if (pick < 0) {
                return b;
            }
        }
        return BEDS[0];
    }

    // The block the cell's floor is made of, or "" where the floor is the biome's own: home waters,
    // settled cells and "Mixed". For the sea's card.
    public static String shown(AtlasGeometry g, AtlasGeometry.Sea cell) {
        final DepthBook book = WorldgenState.depth();
        if (cell.home() || book == null || book.settled(cell.i(), cell.j())) {
            return "";
        }
        return roll(g.seed, cell.i(), cell.j()).id();
    }

    public static void apply(WorldGenLevel level, ChunkAccess chunk) {
        final AtlasGeometry g = WorldgenState.geometry();
        final DepthBook book = WorldgenState.depth();
        if (g == null || book == null || level.getLevel().dimension() != Level.OVERWORLD) {
            return;
        }
        final int x0 = chunk.getPos().getMinBlockX();
        final int z0 = chunk.getPos().getMinBlockZ();
        boolean any = false;
        for (int[] p : new int[][] {{8, 8}, {0, 0}, {15, 0}, {0, 15}, {15, 15}}) {
            if (AtlasGeometry.atSea(g.sample(x0 + p[0], z0 + p[1]))) {
                any = true;
                break;
            }
        }
        if (!any) {
            return;
        }
        if (noiseX == null || noiseSeed != g.seed) {
            noiseX = new Noise(Hash.of(g.seed, 217));
            noiseZ = new Noise(Hash.of(g.seed, 218));
            noiseSeed = g.seed;
        }
        final BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int dz = 0; dz < 16; dz++) {
            for (int dx = 0; dx < 16; dx++) {
                final int x = x0 + dx;
                final int z = z0 + dz;
                final AtlasGeometry.Sample s = g.sample(x, z);
                if (s.keep() > 0 || g.sea(x, z, s) == null) {
                    continue;
                }
                final double jx = x + RAGGED * noiseX.sample(x / 9.0, z / 9.0);
                final double jz = z + RAGGED * noiseZ.sample(x / 9.0, z / 9.0);
                final AtlasGeometry.Sea cell = g.seaCellAt(jx, jz);
                if (cell.home() || book.settled(cell.i(), cell.j())) {
                    continue;
                }
                final BlockState block = state(roll(g.seed, cell.i(), cell.j()));
                if (block == null) {
                    continue;
                }
                // Down through the water to the first solid block. The WG heightmaps are not to be
                // trusted at this stage (they can sit below the floor the surface rules just laid).
                pos.set(x, level.getSeaLevel() - 1, z);
                if (chunk.getFluidState(pos).isEmpty()) {
                    continue;
                }
                while (pos.getY() > chunk.getMinBuildHeight() && !chunk.getFluidState(pos).isEmpty()) {
                    pos.move(0, -1, 0);
                }
                final int y = pos.getY();
                for (int d = 0; d < DEPTH; d++) {
                    pos.setY(y - d);
                    final BlockState here = chunk.getBlockState(pos);
                    if (!floor(here)) {
                        break;
                    }
                    chunk.setBlockState(pos, block, false);
                }
            }
        }
    }

    // Floor the bed may replace: anything solid but ice and bedrock. Nothing is decorated yet, so
    // it is all terrain.
    private static boolean floor(BlockState s) {
        return !s.isAir() && s.getFluidState().isEmpty() && !s.is(BlockTags.ICE) && !s.is(Blocks.BEDROCK);
    }

    private static final BlockState[] STATES = new BlockState[BEDS.length];

    private static BlockState state(Bed bed) {
        if (bed.id().isEmpty()) {
            return null;
        }
        for (int k = 0; k < BEDS.length; k++) {
            if (BEDS[k] == bed) {
                if (STATES[k] == null) {
                    final ResourceLocation rl = ResourceLocation.tryParse(bed.id());
                    STATES[k] = rl != null && BuiltInRegistries.BLOCK.containsKey(rl)
                            ? BuiltInRegistries.BLOCK.get(rl).defaultBlockState() : Blocks.AIR.defaultBlockState();
                }
                return STATES[k].isAir() ? null : STATES[k];
            }
        }
        return null;
    }
}
