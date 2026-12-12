package com.thee.the_e.outpost;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Codec;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;

// Every outpost in the world (thee 1.72.0, gonkhub/gonkas-mc-nations#116).
//
// GLOBAL SAVE DATA, NOT STATE ON THE BLOCK, for the reason the station ledger gives: "is this
// ground claimed" is asked of chunks nobody has loaded - by the Sculk, by a fire one block over a
// border, by the next player trying to place an outpost 400 blocks away. A block entity cannot
// answer any of them. The block is what you place and what you break; this is what is true.
//
// `byChunk` is every chunk of every claim, so "whose ground is this" is one map lookup. It is
// rebuilt from the list whenever the list changes or the claim radius in the config does, and is
// never saved: the list is the save.
public final class OutpostData extends SavedData {
    public static final String ID = "thee_outposts";

    private static final Codec<List<Outpost>> LIST = Outpost.CODEC.listOf();

    private final Map<UUID, Outpost> byId = new LinkedHashMap<>();
    private final Map<ResourceKey<Level>, Map<Long, UUID>> byChunk = new HashMap<>();
    private int indexedRadius = -1;
    // The next made-up colony id for an outpost's station ledger (StationLedger.OUTPOST_IDS_FROM).
    // Counts down and is never reused, so a ledger left behind by a broken outpost is never
    // picked up by the next one.
    private int nextLedgerId = com.thee.the_e.stock.StationLedger.OUTPOST_IDS_FROM;

    public static OutpostData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(OutpostData::new, OutpostData::load, null), ID);
    }

    // How far a claim reaches from its block's chunk, in chunks.
    public static int radiusChunks() {
        return Math.max(0, Math.min(8, MarketData.config().claims().outpostRadiusChunks()));
    }

    public Collection<Outpost> all() {
        return Collections.unmodifiableCollection(byId.values());
    }

    @Nullable
    public Outpost byId(UUID id) {
        return byId.get(id);
    }

    // The outpost whose block stands exactly here.
    @Nullable
    public Outpost at(ResourceKey<Level> dimension, BlockPos pos) {
        for (Outpost outpost : byId.values()) {
            if (outpost.dimension() == dimension && outpost.pos().equals(pos)) {
                return outpost;
            }
        }
        return null;
    }

    // The outpost whose claim holds this block, or null.
    @Nullable
    public Outpost covering(ResourceKey<Level> dimension, BlockPos pos) {
        return covering(dimension, pos.getX() >> 4, pos.getZ() >> 4);
    }

    @Nullable
    public Outpost covering(ResourceKey<Level> dimension, int chunkX, int chunkZ) {
        if (byId.isEmpty()) {
            return null;
        }
        if (indexedRadius != radiusChunks()) {
            index();
        }
        final Map<Long, UUID> chunks = byChunk.get(dimension);
        final UUID id = chunks == null ? null : chunks.get(ChunkPos.asLong(chunkX, chunkZ));
        return id == null ? null : byId.get(id);
    }

    public int heldBy(UUID owner) {
        int held = 0;
        for (Outpost outpost : byId.values()) {
            if (outpost.owner().equals(owner)) {
                held++;
            }
        }
        return held;
    }

    public int takeLedgerId() {
        setDirty();
        return nextLedgerId--;
    }

    public void put(Outpost outpost) {
        byId.put(outpost.id(), outpost);
        indexedRadius = -1;
        setDirty();
    }

    public boolean remove(UUID id) {
        if (byId.remove(id) == null) {
            return false;
        }
        indexedRadius = -1;
        setDirty();
        return true;
    }

    private void index() {
        byChunk.clear();
        final int radius = radiusChunks();
        for (Outpost outpost : byId.values()) {
            final Map<Long, UUID> chunks = byChunk.computeIfAbsent(outpost.dimension(), key -> new HashMap<>());
            final int cx = outpost.pos().getX() >> 4;
            final int cz = outpost.pos().getZ() >> 4;
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    // First come keeps it. Two claims cannot overlap while the spacing rule
                    // stands, so this only matters if somebody shrinks the spacing in the config.
                    chunks.putIfAbsent(ChunkPos.asLong(cx + dx, cz + dz), outpost.id());
                }
            }
        }
        indexedRadius = radius;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        LIST.encodeStart(NbtOps.INSTANCE, new ArrayList<>(byId.values()))
                .resultOrPartial(error -> theE.LOGGER.error("[{}] could not save outposts: {}", theE.MODID, error))
                .ifPresent(encoded -> tag.put("outposts", encoded));
        tag.putInt("next_ledger_id", nextLedgerId);
        return tag;
    }

    private static OutpostData load(CompoundTag tag, HolderLookup.Provider registries) {
        final OutpostData data = new OutpostData();
        if (tag.contains("outposts")) {
            LIST.parse(NbtOps.INSTANCE, tag.get("outposts"))
                    .resultOrPartial(error -> theE.LOGGER.error("[{}] outposts partially unreadable: {}",
                            theE.MODID, error))
                    .ifPresent(list -> list.forEach(outpost -> data.byId.put(outpost.id(), outpost)));
        }
        if (tag.contains("next_ledger_id")) {
            data.nextLedgerId = Math.min(com.thee.the_e.stock.StationLedger.OUTPOST_IDS_FROM,
                    tag.getInt("next_ledger_id"));
        }
        return data;
    }
}
