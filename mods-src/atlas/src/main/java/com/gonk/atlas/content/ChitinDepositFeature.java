package com.gonk.atlas.content;

import com.mojang.serialization.Codec;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

// A Deep Chitin deposit (#59): a ragged patch of ore set into the sea floor, open to the water so a
// submarine's lights find it. Only where there is more than MIN_WATER of water over the floor -
// deeper than a stone hull holds - which only the deep seas cut by SeaDepth have. Explored seas
// keep their old ~31-block floor, so no deposit ever appears near where anyone has been.
public final class ChitinDepositFeature extends Feature<NoneFeatureConfiguration> {
    public static final int MIN_WATER = 50;

    public ChitinDepositFeature(Codec<NoneFeatureConfiguration> codec) {
        super(codec);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> ctx) {
        final WorldGenLevel level = ctx.level();
        final BlockPos origin = ctx.origin();
        final int sea = level.getSeaLevel();
        if (sea - origin.getY() < MIN_WATER || !level.getFluidState(origin).is(FluidTags.WATER)) {
            return false;
        }
        // Only in a sea the depth cut deepened: never in explored seas or home waters, even
        // where natural terrain happens to run that deep.
        if (com.gonk.atlas.world.SeaFloor.at(origin.getX(), origin.getZ()) >= com.gonk.atlas.world.SeaFloor.OFF) {
            return false;
        }
        final RandomSource rand = ctx.random();
        final BlockState ore = OceanContent.DEEP_CHITIN_ORE.get().defaultBlockState();
        final int r = 2 + rand.nextInt(2);
        boolean placed = false;
        final BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                if (dx * dx + dz * dz > r * r + rand.nextInt(3)) {
                    continue;
                }
                final int x = origin.getX() + dx;
                final int z = origin.getZ() + dz;
                final int top = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z) - 1;
                if (sea - top < MIN_WATER) {
                    continue;
                }
                for (int depth = 0; depth < 2; depth++) {
                    if (rand.nextFloat() > (depth == 0 ? 0.75f : 0.35f)) {
                        continue;
                    }
                    p.set(x, top - depth, z);
                    final BlockState was = level.getBlockState(p);
                    if (was.isAir() || !was.getFluidState().isEmpty() || was.is(Blocks.BEDROCK)
                            || was.is(BlockTags.FEATURES_CANNOT_REPLACE)) {
                        continue;
                    }
                    level.setBlock(p, ore, 2);
                    placed = true;
                }
            }
        }
        return placed;
    }
}
