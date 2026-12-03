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

// A Deep Chitin mound (#59): a rounded hump of dark rock studded with chitin ore, standing 4 to 7
// blocks proud of the sea floor so a submarine's lights pick it out from a distance. The outside
// is about a third ore, the inside a sixth. Only where there is more than MIN_WATER of water over
// the floor - deeper than a stone hull holds - and only in seas the depth cut deepened, so none
// ever appears in explored seas or home waters.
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
        if (com.gonk.atlas.world.SeaFloor.at(origin.getX(), origin.getZ()) >= com.gonk.atlas.world.SeaFloor.OFF) {
            return false;
        }
        return mound(level, origin, ctx.random());
    }

    // One mound around `origin`, on the floor wherever the floor is deep enough. Also raised among
    // the wrecks of trench floors (TrenchFeature).
    static boolean mound(WorldGenLevel level, BlockPos origin, RandomSource rand) {
        final int sea = level.getSeaLevel();
        final BlockState ore = OceanContent.DEEP_CHITIN_ORE.get().defaultBlockState();
        final BlockState rock = Blocks.DEEPSLATE.defaultBlockState();
        final int height = 4 + rand.nextInt(4);
        final double radius = 2.5 + rand.nextDouble();
        boolean placed = false;
        final BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
        final int reach = (int) Math.ceil(radius);
        for (int dx = -reach; dx <= reach; dx++) {
            for (int dz = -reach; dz <= reach; dz++) {
                final double dist = Math.sqrt(dx * dx + dz * dz) + rand.nextDouble() * 0.6;
                if (dist > radius) {
                    continue;
                }
                // A dome: full height in the middle, falling away to one block at the rim.
                final double t = 1 - dist / radius;
                final int column = Math.max(1, (int) Math.round(height * Math.sqrt(t)));
                final int x = origin.getX() + dx;
                final int z = origin.getZ() + dz;
                final int floor = level.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x, z);
                if (sea - floor < MIN_WATER) {
                    continue;
                }
                // From one block into the floor, so the mound sits in it rather than on it.
                for (int y = floor - 1; y < floor + column; y++) {
                    p.set(x, y, z);
                    final BlockState was = level.getBlockState(p);
                    if (was.is(Blocks.BEDROCK) || was.is(BlockTags.FEATURES_CANNOT_REPLACE)
                            || !(was.getFluidState().is(FluidTags.WATER) || y < floor)) {
                        continue;
                    }
                    final boolean outside = y == floor + column - 1 || dist > radius - 1.2;
                    final boolean isOre = rand.nextFloat() < (outside ? 0.35f : 0.15f);
                    level.setBlock(p, isOre ? ore : rock, 2);
                    placed = true;
                }
            }
        }
        return placed;
    }
}
