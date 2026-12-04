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
//   cache   a chest half sunk in the floor, ringed with four sea lanterns, beside a Deep Chitin
//           mound; holds a hoard
//
// LOOT (#70). Most chests are mid-tier (chests/trench_treasure): good, but no tridents, diamond gear
// or mending. The best of the trench is kept for two sights worth hunting (chests/trench_hoard): the
// treasure chest of a wreck whose mast still stands, and a lit cache - rare on its own, and what
// every trench map leads to (TrenchMaps). A wreck that cannot settle on level floor leaves a plain
// unlit chest of ordinary treasure instead.
//
// A third of them also raise a Deep Chitin mound nearby. Everything stays inside the chunk the
// feature runs in and the ring around it, as a feature must.
public final class TrenchFeature extends Feature<NoneFeatureConfiguration> {
    public static final int TRENCH_WATER = 85;

    static final ResourceKey<LootTable> TREASURE = loot("chests/trench_treasure");
    static final ResourceKey<LootTable> SUPPLY = loot("chests/trench_supply");
    static final ResourceKey<LootTable> HOARD = loot("chests/trench_hoard");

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
        final boolean placed = roll < 0.47f ? template(level, origin, rand, "shipwreck/" + pick(WRECKS, rand), true)
                : roll < 0.92f ? template(level, origin, rand, "underwater_ruin/" + pick(RUINS, rand), false)
                : cache(level, origin, rand, true);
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
        final int cx = origin.getX() >> 4 << 4;
        final int cz = origin.getZ() >> 4 << 4;
        // The 3x3 chunks a feature may write, less one block: placing a template also updates the
        // shape of the blocks just outside it.
        final StructurePlaceSettings settings = new StructurePlaceSettings().setRotation(rotation)
                .setRotationPivot(pivot).setRandom(rand)
                .setBoundingBox(new BoundingBox(cx - 15, level.getMinBuildHeight(), cz - 15, cx + 30,
                        level.getMaxBuildHeight(), cz + 30))
                .addProcessor(BlockIgnoreProcessor.STRUCTURE_AND_AIR);
        if (!wreck) {
            settings.addProcessor(new BlockRotProcessor(0.85f));
        }
        // Only on level floor: a footprint across a ravine wall would bury half the wreck in rock
        // and leave the rest hanging. Settled into the lowest point: a wreck two blocks, a ruin one.
        final BlockPos start = origin.offset(-pivot.getX(), 0, -pivot.getZ());
        final BoundingBox foot = template.getBoundingBox(settings, start);
        int low = Integer.MAX_VALUE;
        int high = Integer.MIN_VALUE;
        for (int[] c : new int[][] {{foot.minX(), foot.minZ()}, {foot.maxX(), foot.minZ()}, {foot.minX(), foot.maxZ()},
                {foot.maxX(), foot.maxZ()}, {origin.getX(), origin.getZ()}}) {
            final int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.OCEAN_FLOOR_WG, c[0], c[1]);
            low = Math.min(low, y);
            high = Math.max(high, y);
        }
        if (high - low > 3) {
            return cache(level, origin, rand, false);
        }
        final BlockPos at = new BlockPos(start.getX(), low - (wreck ? 2 : 1), start.getZ());
        template.placeInWorld(level, at, at, settings, rand, 2);
        // The template's data markers say where its chests go; ruins also mark drowned, left out.
        // A shipwreck's chests are part of the template, each one block under its marker; a ruin's
        // marker is the chest's own place.
        int stocked = 0;
        for (StructureTemplate.StructureBlockInfo info : template.filterBlocks(at, settings, Blocks.STRUCTURE_BLOCK)) {
            if (info.nbt() == null) {
                continue;
            }
            final String mark = info.nbt().getString("metadata");
            if (!mark.contains("chest")) {
                continue;
            }
            // The mast wreck's treasure chest is a hoard; its map and supply chests are not.
            final ResourceKey<LootTable> table = mark.contains("supply") ? SUPPLY
                    : wreck && id.endsWith("/with_mast") && mark.contains("treasure") ? HOARD : TREASURE;
            if (wreck) {
                final BlockPos below = info.pos().below();
                if (settings.getBoundingBox().isInside(below)
                        && level.getBlockEntity(below) instanceof net.minecraft.world.level.block.entity.ChestBlockEntity) {
                    RandomizableContainer.setBlockEntityLootTable(level, rand, below, table);
                    stocked++;
                }
            } else if (settings.getBoundingBox().isInside(info.pos())) {
                chest(level, info.pos(), rand, table);
                stocked++;
            }
        }
        final int chests = stocked;
        Atlas.LOGGER.debug("[atlas] trench spoils: {} at {} ({} chests stocked)", id, at, chests);
        return true;
    }

    // A hoard is lit by all four lanterns; a plain cache has none, so the two are told apart at a
    // glance.
    static boolean cache(WorldGenLevel level, BlockPos origin, RandomSource rand, boolean hoard) {
        final BlockPos chest = origin.below();
        chest(level, chest, rand, hoard ? HOARD : TREASURE);
        if (hoard) {
            for (Direction d : Direction.Plane.HORIZONTAL) {
                level.setBlock(chest.relative(d, 2), Blocks.SEA_LANTERN.defaultBlockState(), 2);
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
