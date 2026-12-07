package com.gonk.atlas.content;

import com.mojang.serialization.Codec;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

// Deep Chitin mounds on the floor of the Abyssal Chasm (#89). The same mound as the open sea's
// (ChitinDepositFeature), without that one's rule that the sea must be one the depth cut deepened:
// a chasm is deep water wherever it opens, explored sea above it or not. Placed only in the chasm
// biome (data/atlas/neoforge/biome_modifier/add_chasm_chitin.json), more often than at sea, so the
// chasm is the richer place to mine it and the more dangerous.
public final class ChasmChitinFeature extends Feature<NoneFeatureConfiguration> {

    public ChasmChitinFeature(Codec<NoneFeatureConfiguration> codec) {
        super(codec);
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> ctx) {
        final BlockPos origin = ctx.origin();
        if (ctx.level().getSeaLevel() - origin.getY() < ChitinDepositFeature.MIN_WATER
                || !ctx.level().getFluidState(origin).is(FluidTags.WATER)) {
            return false;
        }
        return ChitinDepositFeature.mound(ctx.level(), origin, ctx.random());
    }
}
