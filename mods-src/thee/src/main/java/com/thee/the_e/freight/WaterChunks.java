package com.thee.the_e.freight;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;

// Which columns of a chunk a boat can sail, as 256 bits, for the long sea survey (#79).
//
// A crossing between continents passes thousands of chunks nobody is near. Loading each one
// (terrain, entities, block entities, light) to look at its top few blocks is far too heavy, so
// an unloaded chunk is read straight from its saved NBT: the MOTION_BLOCKING heightmap gives the
// top of every column and the section palettes give the blocks under it. The rule for "navigable"
// is WaterSurvey.column's own, so a loaded chunk and its saved copy give the same answer.
//
// REMEMBERED UNTIL THE CHUNK IS NEXT UNLOADED. A chunk that is not loaded cannot change, so what
// was read from disk stays true until the chunk has been loaded and unloaded again (forget, from
// ChunkEvent.Unload). That makes the daily resurvey of a long route cost no disk at all after
// the first one. A loaded chunk is always read live and never remembered. Lost on restart.
//
// Server thread only.
final class WaterChunks {
    static final long[] NONE = new long[4];
    static final long[] ALL = {-1L, -1L, -1L, -1L};

    private static final Map<ResourceKey<Level>, Long2ObjectOpenHashMap<long[]>> SAVED = new HashMap<>();

    private WaterChunks() {
    }

    static final class Budget {
        int reads;
        int spent;

        Budget(int reads) {
            this.reads = reads;
        }
    }

    // The chunk's navigable columns (index z * 16 + x), or null when the read budget is spent.
    // A chunk never generated is all land: a survey never generates terrain.
    static long[] bits(ServerLevel level, int cx, int cz, Budget budget) {
        ServerChunkCache source = level.getChunkSource();
        LevelChunk live = source.getChunkNow(cx, cz);
        if (live != null) {
            return scan(live, cx, cz);
        }
        Long2ObjectOpenHashMap<long[]> saved = SAVED.computeIfAbsent(level.dimension(),
                key -> new Long2ObjectOpenHashMap<>());
        long key = ChunkPos.asLong(cx, cz);
        long[] known = saved.get(key);
        if (known != null) {
            return known;
        }
        if (budget.reads <= 0) {
            return null;
        }
        budget.reads--;
        budget.spent++;
        long[] read = fromDisk(level, source, cx, cz);
        saved.put(key, read);
        return read;
    }

    static void forget(ServerLevel level, ChunkPos pos) {
        Long2ObjectOpenHashMap<long[]> saved = SAVED.get(level.dimension());
        if (saved != null) {
            saved.remove(pos.toLong());
        }
    }

    static void clear() {
        SAVED.clear();
    }

    private static long[] fromDisk(ServerLevel level, ServerChunkCache source, int cx, int cz) {
        Optional<CompoundTag> tag;
        try {
            tag = source.chunkMap.read(new ChunkPos(cx, cz)).join();
        } catch (RuntimeException e) {
            return NONE;
        }
        if (tag.isEmpty() || !tag.get().getString("Status").endsWith("full")) {
            return NONE;
        }
        long[] decoded = decode(level, tag.get());
        if (decoded != null) {
            return decoded;
        }
        // Saved in a shape this reader does not know (an older data version, a missing
        // heightmap): load the chunk the ordinary way for this one.
        ChunkAccess chunk = level.getChunk(cx, cz, ChunkStatus.FULL, true);
        return chunk == null ? NONE : scan(chunk, cx, cz);
    }

    static long[] scan(ChunkAccess chunk, int cx, int cz) {
        long[] bits = new long[4];
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int lz = 0; lz < 16; lz++) {
            for (int lx = 0; lx < 16; lx++) {
                if (WaterSurvey.column(chunk, (cx << 4) + lx, (cz << 4) + lz, pos)) {
                    int index = (lz << 4) | lx;
                    bits[index >> 6] |= 1L << (index & 63);
                }
            }
        }
        return canonical(bits);
    }

    // The same answer as scan(), from a chunk's saved NBT. Null when the tag is not in the
    // shape written by this game version, so the caller can fall back to loading the chunk.
    static long[] decode(ServerLevel level, CompoundTag tag) {
        try {
            int minY = level.getMinBuildHeight();
            int minSection = level.getMinSection();
            SimpleBitStorage heights = new SimpleBitStorage(Mth.ceillog2(level.getHeight() + 1), 256,
                    tag.getCompound("Heightmaps").getLongArray(Heightmap.Types.MOTION_BLOCKING.getSerializationKey()));
            Section[] sections = new Section[level.getSectionsCount()];
            ListTag list = tag.getList("sections", Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) {
                CompoundTag section = list.getCompound(i);
                int index = section.getByte("Y") - minSection;
                if (index >= 0 && index < sections.length && section.contains("block_states", Tag.TAG_COMPOUND)) {
                    sections[index] = new Section(section.getCompound("block_states"));
                }
            }
            HolderGetter<Block> blocks = level.holderLookup(Registries.BLOCK);
            WaterSurvey.States states = (x, y, z) -> {
                int index = (y >> 4) - minSection;
                Section section = index < 0 || index >= sections.length ? null : sections[index];
                return section == null ? Blocks.AIR.defaultBlockState() : section.get(blocks, x & 15, y & 15, z & 15);
            };
            long[] bits = new long[4];
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    // Stored as the first free y above the column, counted from the world's bottom.
                    int top = minY + heights.get(lx + lz * 16) - 1;
                    if (WaterSurvey.column(states, lx, lz, top, minY)) {
                        int index = (lz << 4) | lx;
                        bits[index >> 6] |= 1L << (index & 63);
                    }
                }
            }
            return canonical(bits);
        } catch (RuntimeException e) {
            return null;
        }
    }

    // All-land and all-water chunks, which is nearly every chunk of a crossing, share one array.
    private static long[] canonical(long[] bits) {
        if ((bits[0] | bits[1] | bits[2] | bits[3]) == 0L) {
            return NONE;
        }
        if ((bits[0] & bits[1] & bits[2] & bits[3]) == -1L) {
            return ALL;
        }
        return bits;
    }

    // One saved chunk section's blocks: a palette and, when it has more than one entry, 4096
    // indices packed at max(4, ceil(log2(palette size))) bits each, index (y * 16 + z) * 16 + x.
    private static final class Section {
        private final CompoundTag tag;
        private BlockState[] palette;
        private SimpleBitStorage data;

        Section(CompoundTag tag) {
            this.tag = tag;
        }

        BlockState get(HolderGetter<Block> blocks, int x, int y, int z) {
            if (palette == null) {
                ListTag list = tag.getList("palette", Tag.TAG_COMPOUND);
                BlockState[] parsed = new BlockState[Math.max(1, list.size())];
                parsed[0] = Blocks.AIR.defaultBlockState();
                for (int i = 0; i < list.size(); i++) {
                    parsed[i] = NbtUtils.readBlockState(blocks, list.getCompound(i));
                }
                if (parsed.length > 1) {
                    data = new SimpleBitStorage(Math.max(4, Mth.ceillog2(parsed.length)), 4096,
                            tag.getLongArray("data"));
                }
                palette = parsed;
            }
            return data == null ? palette[0] : palette[data.get((y << 8) | (z << 4) | x)];
        }
    }
}
