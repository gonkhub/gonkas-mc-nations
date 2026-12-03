package com.gonk.atlas.content;

import java.util.List;

import com.mojang.serialization.Codec;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.world.SeaFloor;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.RandomizableContainer;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockIgnoreProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockRotProcessor;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.core.Vec3i;

// The trench floor's spoils (#64). The deepest water collects what sank: on the floor of a trench
// (TRENCH_WATER and more of water over it, in a trench the depth cut made) about one chunk in three
// holds a wreck, a ruin or a buried cache:
//
//   wreck   a vanilla shipwreck, settled into the floor at a random turn; its map, supply and
//           treasure chests hold the trench's loot instead of a beach wreck's
//   ruin    a vanilla ocean ruin, big or small, crumbled; its chests hold trench treasure
//   cache   a chest half sunk in the floor, ringed with sea lanterns, beside a Deep Chitin mound
//
// A third of them also raise a Deep Chitin mound nearby. Everything stays inside the chunk the
// feature runs in and the ring around it, as a feature must.
public final class TrenchFeature extends Feature<NoneFeatureConfiguration> {
    public static final int TRENCH_WATER = 85;

    static final ResourceKey<LootTable> TREASURE = loot("chests/trench_treasure");
    static final ResourceKey<LootTable> SUPPLY = loot("chests/trench_supply");

    private static final List<String> WRECKS = List.of(
            "with_mast", "with_mast_degraded", "rightsideup_full", "rightsideup_full_degraded",
            "rightsideup_fronthalf", "rightsideup_backhalf", "sideways_full", "sideways_full_degraded",
            "sideways_fronthalf", "sideways_backhalf", "upsidedown_full", "upsidedown_full_degraded",
            "upsidedown_fronthalf", "upsidedown_backhalf");
    private static final List<String> RUINS = List.of(
            "big_brick_1", "big_brick_2", "big_brick_3", "big_cracked_1", "big_cracked_2", "big_cracked_3",
            "big_mossy_1", "big_mossy_2", "big_mossy_3", "brick_1", "brick_4", "brick_6", "cracked_2",
            "cracked_5", "cracked_8", "mossy_3", "mossy_6", "mossy_7");

    public TrenchFeature(Codec<NoneFeatureConfiguration> codec) {
        super(codec);
    }

    private static ResourceKey<LootTable> loot(String path) {
        return ResourceKey.create(Registries.LOOT_TABLE, ResourceLocation.fromNamespaceAndPath(Atlas.MODID, path));
    }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> ctx) {
        final WorldGenLevel level = ctx.level();
        final BlockPos origin = ctx.origin();
        final RandomSource rand = ctx.random();
        if (level.getSeaLevel() - origin.getY() < TRENCH_WATER || !level.getFluidState(origin).is(FluidTags.WATER)
                || SeaFloor.at(origin.getX(), origin.getZ()) >= SeaFloor.OFF) {
            return false;
        }
        final float roll = rand.nextFloat();
        final boolean placed = roll < 0.45f ? template(level, origin, rand, "shipwreck/" + pick(WRECKS, rand), true)
                : roll < 0.8f ? template(level, origin, rand, "underwater_ruin/" + pick(RUINS, rand), false)
                : cache(level, origin, rand);
        if (rand.nextFloat() < 0.33f) {
            final BlockPos near = origin.offset(rand.nextInt(13) - 6, 0, rand.nextInt(13) - 6);
            ChitinDepositFeature.mound(level, level.getHeightmapPos(
                    net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR_WG, near), rand);
        }
        return placed;
    }

    private static String pick(List<String> from, RandomSource rand) {
        return from.get(rand.nextInt(from.size()));
    }

    private static boolean template(WorldGenLevel level, BlockPos origin, RandomSource rand, String id, boolean wreck) {
        final var manager = level.getLevel().getStructureManager();
        final var found = manager.get(ResourceLocation.withDefaultNamespace(id));
        if (found.isEmpty()) {
            return false;
        }
        final StructureTemplate template = found.get();
        final Rotation rotation = Rotation.getRandom(rand);
        final Vec3i size = template.getSize();
        final BlockPos pivot = new BlockPos(size.getX() / 2, 0, size.getZ() / 2);
        // Settled into the floor: a wreck sinks two blocks, a ruin one.
        final BlockPos at = origin.offset(-pivot.getX(), wreck ? -2 : -1, -pivot.getZ());
        final int cx = origin.getX() >> 4 << 4;
        final int cz = origin.getZ() >> 4 << 4;
        final StructurePlaceSettings settings = new StructurePlaceSettings().setRotation(rotation)
                .setRotationPivot(pivot).setRandom(rand)
                .setBoundingBox(new BoundingBox(cx - 16, level.getMinBuildHeight(), cz - 16, cx + 31,
                        level.getMaxBuildHeight(), cz + 31))
                .addProcessor(BlockIgnoreProcessor.STRUCTURE_AND_AIR);
        if (!wreck) {
            settings.addProcessor(new BlockRotProcessor(0.85f));
        }
        template.placeInWorld(level, at, at, settings, rand, 2);
        // The template's data markers say where its chests go; ruins also mark drowned, left out.
        for (StructureTemplate.StructureBlockInfo info : template.filterBlocks(at, settings, Blocks.STRUCTURE_BLOCK)) {
            if (info.nbt() == null || !settings.getBoundingBox().isInside(info.pos())) {
                continue;
            }
            final String mark = info.nbt().getString("metadata");
            if (mark.contains("chest")) {
                chest(level, info.pos(), rand, mark.contains("supply") ? SUPPLY : TREASURE);
            }
        }
        return true;
    }

    private static boolean cache(WorldGenLevel level, BlockPos origin, RandomSource rand) {
        final BlockPos chest = origin.below();
        chest(level, chest, rand, TREASURE);
        for (Direction d : Direction.Plane.HORIZONTAL) {
            if (rand.nextFloat() < 0.75f) {
                final BlockPos lamp = chest.relative(d, 2);
                level.setBlock(lamp, Blocks.SEA_LANTERN.defaultBlockState(), 2);
            }
        }
        ChitinDepositFeature.mound(level, origin.offset(rand.nextBoolean() ? 5 : -5, 0, rand.nextInt(7) - 3), rand);
        return true;
    }

    private static void chest(WorldGenLevel level, BlockPos pos, RandomSource rand, ResourceKey<LootTable> table) {
        final BlockState state = Blocks.CHEST.defaultBlockState()
                .setValue(ChestBlock.FACING, Direction.Plane.HORIZONTAL.getRandomDirection(rand))
                .setValue(ChestBlock.WATERLOGGED, level.getFluidState(pos).is(FluidTags.WATER)
                        || level.getFluidState(pos.above()).is(FluidTags.WATER));
        level.setBlock(pos, state, 2);
        RandomizableContainer.setBlockEntityLootTable(level, rand, pos, table);
    }
}
