package com.gonk.atlas.content;

import java.util.ArrayList;
import java.util.List;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.world.SeaFloor;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.maps.MapDecorationTypes;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

// Trench maps (#66). A trawl net in deep water can bring up a map to a trench a few hundred blocks
// off. The X is always worth the trip: a hoard like the trench floor's lit caches (TrenchFeature.cache)
// is laid there the first time its chunk is loaded, whether or not the trench was generated
// before trench spoils existed. A spot that got its cache is spent; later maps look elsewhere.
public final class TrenchMaps {
    // Where the search starts: this far from the net in a random direction, so maps vary.
    static final int AWAY_MIN = 250;
    static final int AWAY_MAX = 600;
    static final int STEP = 48;
    static final int RADIUS = 2048;
    // Two marked spots are never closer than this.
    static final int APART = 96;
    static final int CHECK_TICKS = 100;
    private static final String DATA = "atlas_trench_maps";

    private TrenchMaps() {
    }

    // A trench map, or EMPTY when there is no trench in reach (or this is not the overworld).
    public static ItemStack make(ServerLevel level, BlockPos at, RandomSource rand) {
        if (level.dimension() != Level.OVERWORLD) {
            return ItemStack.EMPTY;
        }
        final Marks marks = marks(level);
        final double angle = rand.nextDouble() * Math.PI * 2;
        final int away = Mth.nextInt(rand, AWAY_MIN, AWAY_MAX);
        final int sx = at.getX() + (int) (Math.cos(angle) * away);
        final int sz = at.getZ() + (int) (Math.sin(angle) * away);
        final BlockPos found = find(level.getSeaLevel(), sx, sz, marks);
        if (found == null) {
            return ItemStack.EMPTY;
        }
        marks.pending.add(found.asLong());
        marks.setDirty();
        // No biome preview: rendering one samples 16,000 biomes on the server thread (about 400 ms).
        // The map fills in as its holder sails into it, like a fresh map.
        final ItemStack map = MapItem.create(level, found.getX(), found.getZ(), (byte) 1, true, true);
        MapItemSavedData.addTargetDecoration(map, found, "+", MapDecorationTypes.RED_X);
        map.set(net.minecraft.core.component.DataComponents.ITEM_NAME, Component.translatable("item.atlas.trench_map"));
        Atlas.LOGGER.debug("[atlas] trench map from {} to {}", at, found);
        return map;
    }

    // The nearest trench column to (sx, sz), ring by ring, that no other mark is near.
    static BlockPos find(int seaLevel, int sx, int sz, Marks marks) {
        final double deep = seaLevel - TrenchFeature.TRENCH_WATER - 4;
        for (int ring = 0; ring * STEP <= RADIUS; ring++) {
            BlockPos best = null;
            double bestFloor = Double.POSITIVE_INFINITY;
            for (int i = -ring; i <= ring; i++) {
                for (int j = -ring; j <= ring; j++) {
                    if (Math.max(Math.abs(i), Math.abs(j)) != ring) {
                        continue;
                    }
                    final int x = sx + i * STEP;
                    final int z = sz + j * STEP;
                    final double floor = SeaFloor.at(x, z);
                    if (floor <= deep && floor < bestFloor && !marks.near(x, z)) {
                        best = new BlockPos(x, 0, z);
                        bestFloor = floor;
                    }
                }
            }
            if (best != null) {
                return best;
            }
        }
        return null;
    }

    // Lays the cache at each marked spot whose chunk is loaded.
    public static void onLevelTick(LevelTickEvent.Post e) {
        if (!(e.getLevel() instanceof ServerLevel level) || level.dimension() != Level.OVERWORLD
                || level.getGameTime() % CHECK_TICKS != 0) {
            return;
        }
        lay(level);
    }

    // Lays the waiting caches whose chunks are loaded; how many it laid.
    public static int lay(ServerLevel level) {
        final Marks marks = marks(level);
        int laid = 0;
        for (int i = marks.pending.size() - 1; i >= 0; i--) {
            final BlockPos spot = BlockPos.of(marks.pending.get(i));
            if (!level.hasChunk(spot.getX() >> 4, spot.getZ() >> 4)) {
                continue;
            }
            final BlockPos floor = seabed(level, spot);
            TrenchFeature.cache(level, floor, level.getRandom(), true);
            marks.pending.remove(i);
            marks.spent.add(spot.asLong());
            marks.setDirty();
            laid++;
            Atlas.LOGGER.debug("[atlas] trench map cache laid at {}", floor);
        }
        return laid;
    }

    // The water just over the sea bed at a spot: under an iceberg, not on top of it.
    public static BlockPos seabed(ServerLevel level, BlockPos spot) {
        final BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos(spot.getX(), level.getSeaLevel(), spot.getZ());
        while (p.getY() > level.getMinBuildHeight() + 1) {
            final net.minecraft.world.level.block.state.BlockState below = level.getBlockState(p.below());
            if (below.isSolid() && !below.is(net.minecraft.tags.BlockTags.ICE)
                    && !below.is(net.minecraft.world.level.block.Blocks.SNOW_BLOCK)) {
                break;
            }
            p.move(0, -1, 0);
        }
        return p.immutable();
    }

    // How many marks wait for their cache and how many were laid, for /atlas and the selftest.
    public static int[] counts(ServerLevel level) {
        final Marks marks = marks(level);
        return new int[] {marks.pending.size(), marks.spent.size()};
    }

    // The spots still waiting for their cache, for the selftest.
    public static List<BlockPos> waiting(ServerLevel level) {
        final List<BlockPos> out = new ArrayList<>();
        for (long l : marks(level).pending) {
            out.add(BlockPos.of(l));
        }
        return out;
    }

    // Drops marks the selftest made, so repeated runs do not use up the trench near its test spot.
    public static void forget(ServerLevel level, List<Long> keep) {
        final Marks marks = marks(level);
        marks.pending.retainAll(keep);
        marks.spent.retainAll(keep);
        marks.setDirty();
    }

    // Every mark, waiting or spent, for the selftest to restore afterwards.
    public static List<Long> all(ServerLevel level) {
        final Marks marks = marks(level);
        final List<Long> out = new ArrayList<>(marks.pending);
        out.addAll(marks.spent);
        return out;
    }

    static Marks marks(ServerLevel level) {
        return level.getServer().overworld().getDataStorage()
                .computeIfAbsent(new SavedData.Factory<>(Marks::new, Marks::load, null), DATA);
    }

    static final class Marks extends SavedData {
        final List<Long> pending = new ArrayList<>();
        final List<Long> spent = new ArrayList<>();

        boolean near(int x, int z) {
            return near(pending, x, z) || near(spent, x, z);
        }

        private static boolean near(List<Long> list, int x, int z) {
            for (long l : list) {
                final BlockPos p = BlockPos.of(l);
                if (Math.abs(p.getX() - x) < APART && Math.abs(p.getZ() - z) < APART) {
                    return true;
                }
            }
            return false;
        }

        static Marks load(CompoundTag tag, HolderLookup.Provider registries) {
            final Marks m = new Marks();
            for (long l : tag.getLongArray("pending")) {
                m.pending.add(l);
            }
            for (long l : tag.getLongArray("spent")) {
                m.spent.add(l);
            }
            return m;
        }

        @Override
        public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
            tag.put("pending", new LongArrayTag(pending));
            tag.put("spent", new LongArrayTag(spent));
            return tag;
        }
    }
}
