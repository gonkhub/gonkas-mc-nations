package com.gonk.atlas.world;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.roll.RegionRolls;

import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;

// Swaps the overworld's plain stone for the stone each region rolled. Called from
// NoiseBasedChunkGeneratorMixin at the end of buildSurface, so it runs:
//
//   after  the noise fill (which lays down the generator's default block, plain stone) and the
//          surface rules (grass, sand, deepslate below y 0..8 - none of which is touched here)
//   before carvers and features, so caves are cut through it and ores, dirt and gravel blobs
//          are placed into it.
//
// That ordering is why this is a chunk pass rather than a surface rule: a rule appended to the
// overworld's surface rules would sit behind whatever TerraBlender wraps around them per biome
// namespace, and would silently do nothing in Biomes O' Plenty biomes.
//
// Carvers and ore features only replace blocks in tags (overworld_carver_replaceables, via
// base_stone_overworld, and stone_ore_replaceables). Atlas's data pack adds every pooled stone to
// both, or caves would stop at a limestone wall and no ore would ever generate in it.
//
// LATE STONES (#10). A region preset's stone may be one those tags do not hold - sandstone,
// terracotta, packed ice, mud, wool. Adding them to the tags would change every chunk in the
// world, the starter continent included (ore and dirt blobs would start eating natural sandstone
// and mud there), so they stay out of the tags and are swapped in AFTER decoration instead
// (ChunkGeneratorMixin, applyBiomeDecoration TAIL): caves are cut and ores, dirt and gravel placed
// in plain stone first, then what plain stone is left becomes the preset's stone, around them.
// A stone the tags already hold is swapped early as before, so every 1.2.0 region is unchanged.
public final class RegionStone {
    private RegionStone() {
    }

    // Early pass, from buildSurface: stones the carver and ore tags already hold.
    public static void apply(WorldGenRegion region, ChunkAccess chunk, BlockState defaultBlock) {
        apply(region, chunk, defaultBlock, false);
    }

    // Late pass, after decoration: the stones they do not (see LATE STONES above).
    public static void applyLate(WorldGenLevel level, ChunkAccess chunk, BlockState defaultBlock) {
        apply(level, chunk, defaultBlock, true);
    }

    // Whether carvers and ores already work in this stone, so it can go in before them.
    private static boolean early(BlockState state) {
        return state.is(BlockTags.BASE_STONE_OVERWORLD)
                && (state.is(BlockTags.STONE_ORE_REPLACEABLES) || state.is(BlockTags.DEEPSLATE_ORE_REPLACEABLES));
    }

    private static void apply(WorldGenLevel region, ChunkAccess chunk, BlockState defaultBlock, boolean late) {
        final AtlasGeometry geometry = WorldgenState.geometry();
        final RegionRolls rolls = WorldgenState.rolls();
        if (geometry == null || rolls == null || region.getLevel().dimension() != Level.OVERWORLD) {
            return;
        }
        // One stone per column. A chunk straddling a region border takes each side's stone.
        final BlockState[] column = new BlockState[256];
        final int x0 = chunk.getPos().getMinBlockX();
        final int z0 = chunk.getPos().getMinBlockZ();
        boolean any = false;
        for (int dz = 0; dz < 16; dz++) {
            for (int dx = 0; dx < 16; dx++) {
                final AtlasGeometry.Sample s = geometry.sample(x0 + dx, z0 + dz);
                if (s.plate() == null) {
                    continue;
                }
                final RegionRolls.Roll roll = rolls.roll(s.plate(), s.region());
                final RegionRolls.StoneDef stone = roll.stone();
                if (stone == null) {
                    continue;
                }
                final BlockState state = stone.block().defaultBlockState();
                // Only a preset's own stone ever goes late; a pooled stone goes early as in 1.2.0.
                final boolean lateStone = roll.preset() != null && !roll.preset().stones().isEmpty() && !early(state);
                if (state != defaultBlock && lateStone == late) {
                    column[dz << 4 | dx] = state;
                    any = true;
                }
            }
        }
        if (!any) {
            return;
        }
        for (LevelChunkSection section : chunk.getSections()) {
            if (section.hasOnlyAir() || !section.maybeHas(st -> st == defaultBlock)) {
                continue;
            }
            section.acquire();
            try {
                for (int y = 0; y < 16; y++) {
                    for (int z = 0; z < 16; z++) {
                        for (int x = 0; x < 16; x++) {
                            final BlockState replacement = column[z << 4 | x];
                            if (replacement != null && section.getBlockState(x, y, z) == defaultBlock) {
                                section.setBlockState(x, y, z, replacement, false);
                            }
                        }
                    }
                }
            } finally {
                section.release();
            }
        }
    }
}
