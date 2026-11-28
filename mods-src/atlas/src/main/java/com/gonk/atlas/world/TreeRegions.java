package com.gonk.atlas.world;

import java.util.ArrayList;
import java.util.List;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.geo.Hash;
import com.gonk.atlas.roll.RegionRolls;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;

// Region trees. Called from ConfiguredFeatureMixin at the head of ConfiguredFeature#place, which
// every tree goes through however it was reached: a biome's tree selector, a bonus tree, a
// placed feature inside a random_selector.
//
// A tree is recognised by its trunk block (WorldgenHooks#indexTrees), so "birch" covers vanilla
// birch, BOP aspen and rainbow birch alike. Then:
//
//   universal type (oak)             grows as normal, everywhere
//   type the region rolled           grows as normal
//   type the region did not roll     a tree of a type the region DOES have grows in its place,
//                                    picked from the universal and rolled types by position
//   ...and it was a bush             nothing grows (a bush swapped for a full tree would make
//                                    jungle undergrowth into a second canopy)
//   type not in either list          left alone (Thaumaturge greatwood/silverwood, mushrooms)
//
// Swapping rather than dropping keeps a forest a forest: a maple forest in a region that rolled
// fir and birch becomes a fir, birch and oak forest of the same density, which is also what keeps
// Tree Physics and the Minecolonies lumberjack fed. Oak is universal so every region has basic
// wood and oak saplings.
//
// Worldgen only. Saplings and /place grow through a ServerLevel, never a WorldGenRegion, so a
// player can carry any sapling anywhere and it grows.
public final class TreeRegions {
    public record Tree(RegionRolls.TreeDef def, boolean bush) {
    }

    private static final ThreadLocal<Boolean> SUBSTITUTING = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final ThreadLocal<Boolean> DENSITY = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private TreeRegions() {
    }

    // null: let the feature place as normal. Otherwise: the result to return instead.
    public static Boolean gate(ConfiguredFeature<?, ?> feature, WorldGenLevel level, ChunkGenerator generator,
            RandomSource random, BlockPos origin) {
        final Tree tree = WorldgenHooks.treeFor(feature);
        if (tree == null || SUBSTITUTING.get() || !(level instanceof WorldGenRegion region)
                || region.getLevel().dimension() != Level.OVERWORLD) {
            return null;
        }
        final AtlasGeometry geometry = WorldgenState.geometry();
        final RegionRolls rolls = WorldgenState.rolls();
        if (geometry == null || rolls == null) {
            return null;
        }
        final boolean universal = containsSame(rolls.universalTrees(), tree.def());
        final AtlasGeometry.Sample s = RegionLookup.chunk(geometry, origin.getX() >> 4, origin.getZ() >> 4);
        if (s.plate() == null) {
            return null;
        }
        final RegionRolls.Roll roll = rolls.roll(s.plate(), s.region());
        // TREE DENSITY (#41). Below 1 some trees are skipped; above 1 extra copies go in at nearby
        // spots inside the chunk, each through this same gate (so a type the region did not roll
        // is still swapped), but never densified again. Bushes are left at their own density.
        final double density = roll.effects().treeDensity();
        if (density != 1 && !tree.bush() && !DENSITY.get()) {
            final long h = Hash.of(geometry.seed, origin.getX(), origin.getZ(), 0xDE5);
            if (density < 1) {
                if (Hash.unit(h) >= density) {
                    RegionStats.count("tree thinned");
                    return Boolean.FALSE;
                }
            } else {
                final double more = density - 1;
                final int extra = (int) more + (Hash.unit(h) < more - (int) more ? 1 : 0);
                final int minX = origin.getX() & ~15;
                final int minZ = origin.getZ() & ~15;
                DENSITY.set(Boolean.TRUE);
                try {
                    for (int k = 0; k < extra; k++) {
                        final long hk = Hash.mix(h + k * 0x9E37L);
                        final int x = minX + (int) Math.floorMod(hk, 16L);
                        final int z = minZ + (int) Math.floorMod(hk >>> 8, 16L);
                        final int y = level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z);
                        feature.place(level, generator, random, new BlockPos(x, y, z));
                    }
                    RegionStats.count("tree densified");
                } finally {
                    DENSITY.set(Boolean.FALSE);
                }
            }
        }
        // A preset with "oak": false takes the universal tree away too: it is gated like any other.
        if (universal && roll.universalTrees()) {
            RegionStats.count("tree " + tree.def().name() + " kept (universal)");
            return null;
        }
        if (containsSame(roll.trees(), tree.def())) {
            RegionStats.count("tree " + tree.def().name() + " kept (rolled)");
            return null;
        }
        if (tree.bush()) {
            RegionStats.count("tree " + tree.def().name() + " bush dropped");
            return Boolean.FALSE;
        }
        final ConfiguredFeature<?, ?> substitute = substitute(rolls, roll, geometry.seed, origin);
        if (substitute == null) {
            RegionStats.count("tree " + tree.def().name() + " dropped (no substitute)");
            return Boolean.FALSE;
        }
        RegionStats.count("tree " + tree.def().name() + " swapped");
        SUBSTITUTING.set(Boolean.TRUE);
        try {
            return substitute.place(level, generator, random, origin);
        } finally {
            SUBSTITUTING.set(Boolean.FALSE);
        }
    }

    // By identity: the defs are the same instances throughout one server run, and record
    // equality would compare their lists on every tree.
    private static boolean containsSame(List<RegionRolls.TreeDef> list, RegionRolls.TreeDef def) {
        for (RegionRolls.TreeDef d : list) {
            if (d == def) {
                return true;
            }
        }
        return false;
    }

    // Chosen by position, not by the decoration random, so the swap does not shift the rest of
    // the chunk's decoration.
    private static ConfiguredFeature<?, ?> substitute(RegionRolls rolls, RegionRolls.Roll roll, long seed,
            BlockPos origin) {
        final List<ConfiguredFeature<?, ?>> options = new ArrayList<>(4);
        if (roll.universalTrees()) {
            for (RegionRolls.TreeDef d : rolls.universalTrees()) {
                add(options, d);
            }
        }
        for (RegionRolls.TreeDef d : roll.trees()) {
            add(options, d);
        }
        if (options.isEmpty()) {
            return null;
        }
        final long h = Hash.of(seed, origin.getX(), origin.getZ(), 0x7EE);
        return options.get((int) Math.floorMod(h, (long) options.size()));
    }

    private static void add(List<ConfiguredFeature<?, ?>> options, RegionRolls.TreeDef def) {
        final ConfiguredFeature<?, ?> f = WorldgenHooks.substituteFor(def);
        if (f != null) {
            options.add(f);
        }
    }
}
