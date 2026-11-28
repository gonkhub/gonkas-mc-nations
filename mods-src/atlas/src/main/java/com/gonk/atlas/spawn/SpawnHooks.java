package com.gonk.atlas.spawn;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.roll.RegionRolls;
import com.gonk.atlas.world.WorldgenState;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.random.WeightedRandomList;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.MobSpawnSettings;
import net.neoforged.neoforge.event.level.LevelEvent;

// Region mob rolls. Each region allows only the monsters and animals it rolled, out of the pools
// in the config; abundant ones get their spawn weight multiplied.
//
// Two spawn paths, both covered:
//   natural spawning      LevelEvent.PotentialSpawns, NeoForge's hook in NaturalSpawner#mobsAt
//   chunk generation      the animals placed when a chunk is first generated - most of a
//                         region's animals, since they do not despawn. NaturalSpawnerMixin routes
//                         NaturalSpawner#spawnMobsForChunkGeneration's list through filter().
//
// What is NOT touched: mobs outside the pools (modded mobs, mooshrooms, axolotls, fish), every
// category but MONSTER and CREATURE, structure spawn lists (witch huts, monuments, fortresses -
// recognised because they differ from the biome's own list), the nether and the end, spawners,
// and anything a mod spawns itself. And a biome with no monsters at all (mushroom fields, the
// deep dark) still gets none.
//
// SAME OBJECTS EVERY TIME (#46). NaturalSpawner picks a mob from the list, then re-checks the
// pick against a second lookup with List#contains - and SpawnerData has no equals, so that is an
// identity check. A list rebuilt per call never contains the pick, and every region-rolled mob
// was silently refused. So the region's list is built once per (biome list, region, category)
// and the same SpawnerData objects come back on every lookup.
public final class SpawnHooks {
    private static final Map<Key, List<MobSpawnSettings.SpawnerData>> CACHE = new ConcurrentHashMap<>();
    // The rolls the cache was built from; a new world or config reload brings new rolls.
    private static volatile RegionRolls cachedFor;

    private SpawnHooks() {
    }

    // The biome's list is compared by identity: biome spawn lists are fixed objects for the
    // server's life, and comparing them element by element on every lookup would cost more than
    // the rebuild it saves.
    private static final class Key {
        final List<MobSpawnSettings.SpawnerData> source;
        final int plateI, plateJ, region;
        final MobCategory category;

        Key(List<MobSpawnSettings.SpawnerData> source, AtlasGeometry.Plate plate, int region, MobCategory category) {
            this.source = source;
            this.plateI = plate.i();
            this.plateJ = plate.j();
            this.region = region;
            this.category = category;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && k.source == source && k.plateI == plateI && k.plateJ == plateJ
                    && k.region == region && k.category == category;
        }

        @Override
        public int hashCode() {
            return ((System.identityHashCode(source) * 31 + plateI) * 31 + plateJ) * 31 + region * 7
                    + category.ordinal();
        }
    }

    public static void onPotentialSpawns(LevelEvent.PotentialSpawns event) {
        if (!(event.getLevel() instanceof ServerLevel level) || level.dimension() != Level.OVERWORLD) {
            return;
        }
        final MobCategory category = event.getMobCategory();
        if (category != MobCategory.MONSTER && category != MobCategory.CREATURE) {
            return;
        }
        final BlockPos pos = event.getPos();
        final List<MobSpawnSettings.SpawnerData> biomeList =
                level.getBiome(pos).value().getMobSettings().getMobs(category).unwrap();
        final List<MobSpawnSettings.SpawnerData> current = event.getSpawnerDataList();
        if (!current.equals(biomeList)) {
            return;
        }
        final List<MobSpawnSettings.SpawnerData> replaced = replace(biomeList, category, pos.getX(), pos.getZ());
        if (replaced == null) {
            return;
        }
        for (MobSpawnSettings.SpawnerData d : List.copyOf(current)) {
            event.removeSpawnerData(d);
        }
        replaced.forEach(event::addSpawnerData);
    }

    // For chunk generation. Returns the list unchanged when the region does not apply.
    public static WeightedRandomList<MobSpawnSettings.SpawnerData> filter(
            WeightedRandomList<MobSpawnSettings.SpawnerData> list, MobCategory category, int x, int z) {
        final List<MobSpawnSettings.SpawnerData> replaced = replace(list.unwrap(), category, x, z);
        return replaced == null ? list : WeightedRandomList.create(replaced);
    }

    // The region's version of a biome spawn list, or null to leave it alone.
    private static List<MobSpawnSettings.SpawnerData> replace(List<MobSpawnSettings.SpawnerData> list,
            MobCategory category, int x, int z) {
        final AtlasGeometry geometry = WorldgenState.geometry();
        final RegionRolls all = WorldgenState.rolls();
        if (geometry == null || all == null || list.isEmpty()) {
            return null;
        }
        final AtlasGeometry.Sample s = geometry.sample(x, z);
        if (s.plate() == null) {
            return null;
        }
        if (all != cachedFor) {
            CACHE.clear();
            cachedFor = all;
        }
        return CACHE.computeIfAbsent(new Key(list, s.plate(), s.region(), category),
                k -> build(all, s, list, category));
    }

    private static List<MobSpawnSettings.SpawnerData> build(RegionRolls all, AtlasGeometry.Sample s,
            List<MobSpawnSettings.SpawnerData> list, MobCategory category) {
        // A frozen continent's own rules version, for its pools and multiplier as well as its roll.
        final RegionRolls rolls = all.forPlate(s.plate());
        final boolean monsters = category == MobCategory.MONSTER;
        final RegionRolls.Roll roll = rolls.roll(s.plate(), s.region());
        // A preset with onlyMobs keeps nothing of the biome's own list: its mobs are the whole list.
        final boolean only = roll.preset() != null && roll.preset().onlyMobs()
                && !(monsters ? roll.preset().monsters() : roll.preset().creatures()).isEmpty();
        final List<MobSpawnSettings.SpawnerData> out = new ArrayList<>();
        for (MobSpawnSettings.SpawnerData d : list) {
            final ResourceLocation id = BuiltInRegistries.ENTITY_TYPE.getKey(d.type);
            if (!only && !(monsters ? rolls.managesMonster(id) : rolls.managesCreature(id))) {
                out.add(d);
            }
        }
        final int mult = rolls.mobAbundantMultiplier(s.plate());
        for (RegionRolls.MobPick pick : monsters ? roll.monsters() : roll.creatures()) {
            final EntityType<?> type = BuiltInRegistries.ENTITY_TYPE.getOptional(pick.mob().entity()).orElse(null);
            if (type == null || type.getCategory() != category) {
                continue;
            }
            final int weight = Math.max(1, pick.mob().weight() * (pick.abundant() ? mult : 1));
            out.add(new MobSpawnSettings.SpawnerData(type, weight, pick.mob().min(), pick.mob().max()));
        }
        return List.copyOf(out);
    }
}
