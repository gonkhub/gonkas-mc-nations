package com.gonk.atlas.world;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

import com.mojang.datafixers.util.Pair;

import com.gonk.atlas.Atlas;

import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Climate;
import terrablender.api.Region;
import terrablender.api.RegionType;
import terrablender.api.Regions;
import terrablender.worldgen.IExtendedParameterList;

// Everything that touches TerraBlender's classes. Only ever reached from
// ClimateParameterListMixin, whose target method exists only when TerraBlender is installed, and
// from /atlas and PresetBiomes after checking TerraBlender is loaded - so without TerraBlender
// this class is never loaded and the missing classes never matter.
//
// NO GLOBAL CACHE OF LISTS. TerraBlender clones the overworld biome source and its parameter list
// for EVERY chunk it fills biomes for (its MixinNoiseBasedChunkGenerator), so "remember each list
// we have seen" grows by one list - search trees and all - per generated chunk, for the life of
// the server, and gets slower to search as it grows. Up to atlas 1.3.0 that is what happened
// (found in #10's testing: 588 cached tables after a few hundred chunks). The tables are cheap
// to build (a handful of regions), so each thread remembers only the last list it asked about,
// and /atlas keeps a weak reference to one overworld list.
final class TerraBlenderAccess {
    // The tables an overworld parameter list can choose between: their indices (as getUniqueness
    // returns them), their weights, and a fingerprint so a cached pick is never reused for a
    // different set of tables.
    record Tables(int[] index, int[] weight, int total, long fingerprint) {
    }

    private static final Tables EMPTY = new Tables(new int[0], new int[0], 0, 0);
    private static final ThreadLocal<Object[]> LAST = ThreadLocal.withInitial(() -> new Object[2]);
    private static volatile WeakReference<Object> overworld = new WeakReference<>(null);

    private TerraBlenderAccess() {
    }

    // null for a list that is not the overworld's, or not set up by TerraBlender yet.
    static Tables tables(Object list) {
        final Object[] last = LAST.get();
        if (last[0] == list && list != null) {
            final Tables t = (Tables) last[1];
            return t.total() > 0 ? t : null;
        }
        if (!(list instanceof IExtendedParameterList<?> p) || !p.isInitialized()) {
            return null;
        }
        final Tables t = build(p);
        last[0] = list;
        last[1] = t;
        if (t.total() > 0) {
            overworld = new WeakReference<>(list);
            return t;
        }
        return null;
    }

    private static Tables build(IExtendedParameterList<?> p) {
        final int n = p.getTreeCount();
        if (n <= 0) {
            return EMPTY;
        }
        final Region first = p.getRegion(0);
        if (first == null || first.getType() != RegionType.OVERWORLD) {
            return EMPTY;
        }
        final List<Integer> idx = new ArrayList<>();
        final List<Integer> wt = new ArrayList<>();
        long fp = 0;
        for (int i = 0; i < n; i++) {
            final Region r = p.getRegion(i);
            // A table with no biomes has no search tree; choosing it would crash the lookup.
            if (r == null || p.getTree(i) == null || r.getWeight() <= 0) {
                continue;
            }
            idx.add(i);
            wt.add(r.getWeight());
            fp = fp * 31 + r.getName().hashCode() * 17L + r.getWeight();
        }
        final int[] index = idx.stream().mapToInt(Integer::intValue).toArray();
        final int[] weight = wt.stream().mapToInt(Integer::intValue).toArray();
        int total = 0;
        for (int w : weight) {
            total += w;
        }
        return new Tables(index, weight, total, fp);
    }

    // Every overworld table's climate points, for PresetBiomes (reached only when TerraBlender is
    // loaded). A table that fails to list its biomes is skipped rather than failing the whitelist.
    static List<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> allPoints(Registry<Biome> registry) {
        final List<Pair<Climate.ParameterPoint, ResourceKey<Biome>>> out = new ArrayList<>();
        for (Region r : Regions.get(RegionType.OVERWORLD)) {
            try {
                r.addBiomes(registry, p -> {
                    if (p.getSecond() != Region.DEFERRED_PLACEHOLDER) {
                        out.add(p);
                    }
                });
            } catch (RuntimeException e) {
                Atlas.LOGGER.warn("[atlas] TerraBlender table {} could not list its biomes ({})", r.getName(),
                        e.toString());
            }
        }
        return out;
    }

    // TerraBlender's own answer for a biome lookup, or null when the list is not one it has set up.
    @SuppressWarnings("unchecked")
    static <T> T positional(Object list, Climate.TargetPoint target, int x, int y, int z) {
        if (list instanceof IExtendedParameterList<?> p && p.isInitialized()) {
            return ((IExtendedParameterList<T>) p).findValuePositional(target, x, y, z);
        }
        return null;
    }

    static Object overworldList() {
        return overworld.get();
    }

    static String name(Object list, int i) {
        if (list instanceof IExtendedParameterList<?> p) {
            final Region r = p.getRegion(i);
            return r == null ? null : r.getName().toString();
        }
        return null;
    }
}
