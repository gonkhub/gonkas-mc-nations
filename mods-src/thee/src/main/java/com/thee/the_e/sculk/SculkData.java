package com.thee.the_e.sculk;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.HashMap;
import java.util.Map;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.market.MarketData;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;

// Every Sculk node in the world.
//
// ITS OWN SavedData, NOT PART OF SettlementData, which is a deliberate departure from how
// nations and caravans were handled. Those live inside SettlementData for atomicity: a caravan
// holds goods that have left a settlement's shelves, so a save where one wrote and the other
// did not would lose or duplicate items. **The Sculk owns nothing a settlement owns.** It is
// a separate authority over the same map, and the only thing crossing between them is a spur
// payment, which is applied immediately in one tick rather than reconciled later.
//
// Keyed by dimension and position, because the Ancient City's origin IS a node's identity.
// SCULK.md: *"Every Ancient City is a Node. Nodes are the only authoritative objects."* So
// discovery is idempotent — finding the same city twice cannot create a second node — and
// there is no uuid to keep in step with a structure that already has a fixed address.
public class SculkData extends SavedData {

    private static final String ID = theE.MODID + "_sculk";

    private static final Codec<List<SculkNode>> NODES = SculkNode.CODEC.listOf();

    private final Map<String, SculkNode> nodes = new LinkedHashMap<>();

    public SculkData() {
    }

    public static SavedData.Factory<SculkData> factory() {
        return new SavedData.Factory<>(SculkData::new, SculkData::load, null);
    }

    // Always the overworld's storage, for the same reason SettlementData uses it:
    // DimensionDataStorage is per-level, so resolving against the caller's level would
    // silently fragment one registry into several. Nodes record their own dimension.
    public static SculkData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(factory(), ID);
    }

    private static String key(ResourceKey<Level> dimension, BlockPos pos) {
        return dimension.location() + "@" + pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    // ---- reading ---------------------------------------------------------------------

    public List<SculkNode> all() {
        return new ArrayList<>(nodes.values());
    }

    @Nullable
    public SculkNode at(ResourceKey<Level> dimension, BlockPos pos) {
        return nodes.get(key(dimension, pos));
    }

    public boolean has(ResourceKey<Level> dimension, BlockPos pos) {
        return nodes.containsKey(key(dimension, pos));
    }

    public List<SculkNode> in(ResourceKey<Level> dimension) {
        final List<SculkNode> out = new ArrayList<>();
        for (SculkNode node : nodes.values()) {
            if (node.dimension() == dimension) {
                out.add(node);
            }
        }
        return out;
    }

    // The node whose field covers this chunk most strongly, or null for clean ground.
    //
    // A DISTANCE TEST AGAINST A SHORT LIST, which is the performance claim SCULK.md makes for
    // every query in this system: *"Claim check | distance test against the node list."* No
    // chunk needs loading, nothing is cached, and a stage-4 node 30,000 blocks out costs the
    // same to ask about as a dormant one.
    @Nullable
    // dimension -> {minChunkX, minChunkZ, maxChunkX, maxChunkZ}, already padded.
    private final Map<ResourceKey<Level>, int[]> envelopes = new HashMap<>();
    private boolean envelopesStale = true;

    private boolean withinEnvelope(ResourceKey<Level> dimension, ChunkPos chunk) {
        if (nodes.isEmpty()) {
            return false;
        }
        if (envelopesStale) {
            rebuildEnvelopes();
        }
        final int[] box = envelopes.get(dimension);
        if (box == null) {
            return false;
        }
        return chunk.x >= box[0] && chunk.z >= box[1]
                && chunk.x <= box[2] && chunk.z <= box[3];
    }

    private void rebuildEnvelopes() {
        envelopes.clear();
        int pad = 0;
        for (int stage = 1; stage <= 4; stage++) {
            pad = Math.max(pad, MarketData.config().sculk().radiusFor(stage));
        }
        for (SculkNode node : nodes.values()) {
            if (node.dormant()) {
                continue;
            }
            final ChunkPos centre = new ChunkPos(node.pos());
            final int[] box = envelopes.computeIfAbsent(node.dimension(), key ->
                    new int[] {Integer.MAX_VALUE, Integer.MAX_VALUE,
                               Integer.MIN_VALUE, Integer.MIN_VALUE});
            box[0] = Math.min(box[0], centre.x - pad);
            box[1] = Math.min(box[1], centre.z - pad);
            box[2] = Math.max(box[2], centre.x + pad);
            box[3] = Math.max(box[3], centre.z + pad);
        }
        envelopesStale = false;
    }

    // A number that changes whenever what the Sculk holds can have changed: a city found, gone,
    // grown, shrunk, woken or put to sleep. For keeping an answer about held ground until it
    // might be wrong (SculkRoutes), without this class having to know who is asking.
    public long stamp() {
        long stamp = nodes.size();
        for (SculkNode node : nodes.values()) {
            stamp = stamp * 31L + node.mass() * 2L + (node.dormant() ? 1L : 0L) + node.pos().asLong();
        }
        return stamp * 31L + MarketData.config().sculk().radiusFor(4);
    }

    public SculkNode strongestAt(ResourceKey<Level> dimension, ChunkPos chunk) {
        // O(1) REJECT FOR THE COMMON CASE. Called from SculkService.onDeath, which
        // fires on EVERY living death on the server - a mob farm is hundreds a second
        // - and the loop below is O(nodes) with stageOf doing a config lookup and
        // formatting integers into map keys for each one. Nearly every one of those
        // deaths is nowhere near sculk, so the whole scan is thrown away.
        //
        // The envelope covers every node in the dimension, padded by the LARGEST
        // radius any node could ever have. That padding is what makes a stale
        // envelope safe: a node that grew since the last rebuild still cannot have
        // reached outside it, so this never produces a false negative - only, rarely,
        // a false positive, which costs one ordinary scan.
        if (!withinEnvelope(dimension, chunk)) {
            return null;
        }
        SculkNode best = null;
        int bestStage = 0;
        for (SculkNode node : nodes.values()) {
            if (node.dimension() != dimension || node.dormant()) {
                continue;
            }
            final int stage = SculkService.stageAt(node, chunk);
            if (stage > bestStage) {
                bestStage = stage;
                best = node;
            }
        }
        return best;
    }

    // The node a death here should feed, INCLUDING a city that has not woken yet.
    //
    // `strongestAt` answers "whose territory is this chunk", and a stage-0 node holds no
    // territory by design - it is meant to look like scenery until something wakes it. But
    // feeding is how it wakes, so asking the territory question to decide who gets fed made
    // a fresh city unfeedable and therefore permanently asleep.
    //
    // So: held ground first, and only if nothing holds this chunk, the nearest unwoken city
    // within `seed_reach_chunks`. One pass, same envelope reject, so a death far from any
    // sculk still costs one bounds check - which matters, because this runs on every death
    // on the server.
    public SculkNode feedableAt(ResourceKey<Level> dimension, ChunkPos chunk) {
        if (!withinEnvelope(dimension, chunk)) {
            return null;
        }
        final int seedReach = Math.max(0, MarketData.config().sculk().seedReachChunks());
        SculkNode held = null;
        int heldStage = 0;
        SculkNode seedling = null;
        int seedlingDistance = Integer.MAX_VALUE;
        for (SculkNode node : nodes.values()) {
            if (node.dimension() != dimension || node.dormant()) {
                continue;
            }
            final int stage = SculkService.stageAt(node, chunk);
            if (stage > heldStage) {
                heldStage = stage;
                held = node;
                continue;
            }
            if (seedReach <= 0 || SculkService.stage(node) > 0) {
                continue;
            }
            final ChunkPos centre = new ChunkPos(node.pos());
            final int distance = Math.max(Math.abs(chunk.x - centre.x),
                    Math.abs(chunk.z - centre.z));
            if (distance <= seedReach && distance < seedlingDistance) {
                seedlingDistance = distance;
                seedling = node;
            }
        }
        return held != null ? held : seedling;
    }

    // ---- writing ---------------------------------------------------------------------

    // Records a city as a node, or returns the one already there.
    //
    // IDEMPOTENT ON PURPOSE. Discovery runs off chunk loads, so the same Ancient City will be
    // offered over and over for the life of a world; the position key is what makes that
    // free. A node starts at zero mass and is therefore stage 0 — *"Dormant. Ancient City as
    // vanilla."* — so simply finding a city changes nothing a player would notice.
    public SculkNode discover(ResourceKey<Level> dimension, BlockPos pos, long gameTime) {
        final String id = key(dimension, pos);
        final SculkNode existing = nodes.get(id);
        if (existing != null) {
            return existing;
        }
        // A CITY IS ALREADY LOST WHEN YOU FIND IT.
        //
        // This used to be mass 0, i.e. stage 0, i.e. "Ancient City as vanilla" - discovery
        // was invisible by design and the node grew into a threat over days. The problem
        // with that in play is that a city you walk into looks like scenery, so nothing
        // about the surface tells you the ground is held before you are standing in it.
        // Starting at the configured stage is what lets SculkTerrain convert the surface
        // immediately, and it keeps the world and the map agreeing: the stage that draws
        // the square on BlueMap is the same number that blackens the ground under it.
        // Mass 0 unless somebody deliberately configures otherwise: SCULK.md calls a
        // stage-0 node "Ancient City as vanilla", and discovery is meant to change
        // nothing about the world you walk into.
        return create(dimension, pos, startingMass(), gameTime);
    }

    // The mass a city is found at. Read through a method rather than inlined because
    // force() must NOT use it - see there.
    public static long startingMass() {
        final int stage = MarketData.config().sculkTerrain().startingStage();
        // massFor returns Long.MAX_VALUE for a stage with no threshold, which stage 0
        // deliberately has none of - so guard rather than creating an instantly
        // maximal node out of a missing table entry.
        if (stage <= 0) {
            return 0L;
        }
        return MarketData.config().sculk().massFor(stage);
    }

    private SculkNode create(ResourceKey<Level> dimension, BlockPos pos, long mass, long gameTime) {
        final SculkNode node = new SculkNode(dimension, pos, mass, mass, false, gameTime, 0L, Map.of());
        nodes.put(key(dimension, pos), node);
        // A new node can be anywhere, including far outside the current envelope,
        // so this invalidation is not optional: without it a node discovered in a
        // fresh area would be invisible to strongestAt and never fed by a death.
        envelopesStale = true;
        setDirty();
        theE.LOGGER.info("[{}] sculk: discovered {}", theE.MODID, node.describe());
        return node;
    }

    // Brings a city discovered under the OLD rule up to the starting stage.
    //
    // Every world that existed before this change has its visited cities sitting at mass 0,
    // and they would stay there: discovery only fires once, so nothing would ever revisit
    // them. Without this, the new rule would apply to cities you have not found yet and not
    // to the ones you have - the opposite of what someone asking for it would expect.
    //
    // GUARDED ON PEAK MASS, WHICH IS THE WHOLE SUBTLETY. Current mass cannot tell "never
    // grew" from "players ground it down", and bumping the second case would quietly undo a
    // siege somebody fought. peakMass only ever records the highest this node reached, so a
    // node whose PEAK is still below the starting mass has provably never been fought.
    //
    // Dormant nodes are left alone: a dormant node is a killed one, and reviving it because
    // a rule changed would be the same mistake in a louder form.
    public boolean raiseToStartingStage(ResourceKey<Level> dimension, BlockPos pos, long startingMass) {
        final SculkNode node = nodes.get(key(dimension, pos));
        if (startingMass <= 0L) {
            return false;
        }
        if (node == null || node.dormant() || node.peakMass() >= startingMass) {
            return false;
        }
        node.setMass(startingMass);
        setDirty();
        theE.LOGGER.info("[{}] sculk: {} brought up to the starting stage (was mass {})",
                theE.MODID, node.describe(), node.peakMass());
        return true;
    }

    // Used by `/sculk seed` for testing, and by nothing else. A node that was never an
    // Ancient City is a lie about the world, so this is deliberately not reachable in play.
    // MUST NOT GO THROUGH discover(). Since cities are discovered at the starting mass, a
    // discover-then-setMass would leave `peakMass` stuck at that starting mass however low
    // the caller asked for - and peakMass is what the kill bounty is priced on, so seeding a
    // mass-0 node for a test would quietly make it worth a stage-2 lump to kill. Caught by
    // the sculk-terrain scenario the first time it ran.
    public SculkNode force(ResourceKey<Level> dimension, BlockPos pos, long mass, long gameTime) {
        final SculkNode existing = nodes.get(key(dimension, pos));
        if (existing == null) {
            return create(dimension, pos, mass, gameTime);
        }
        existing.setMass(mass);
        existing.setDormant(false);
        setDirty();
        return existing;
    }

    public boolean remove(ResourceKey<Level> dimension, BlockPos pos) {
        envelopesStale = true;
        if (nodes.remove(key(dimension, pos)) == null) {
            return false;
        }
        setDirty();
        return true;
    }

    // Marked dirty by SculkService after it mutates a node, since the node itself cannot
    // reach its owner.
    public void touch() {
        envelopesStale = true;
        setDirty();
    }

    // ---- persistence -----------------------------------------------------------------

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        final DataResult<Tag> encoded = NODES.encodeStart(NbtOps.INSTANCE, all());
        encoded.resultOrPartial(error ->
                theE.LOGGER.error("[{}] could not save sculk nodes: {}", theE.MODID, error))
                .ifPresent(nodeTag -> tag.put("nodes", nodeTag));
        return tag;
    }

    private static SculkData load(CompoundTag tag, HolderLookup.Provider registries) {
        final SculkData data = new SculkData();
        if (!tag.contains("nodes")) {
            return data;
        }
        // PARTIAL RESULTS ARE KEPT, not discarded. One node referencing a dimension a pack no
        // longer has must not take every other node with it — the same tolerance the price
        // table decodes with, and for the same reason: this is a years-long save.
        NODES.parse(NbtOps.INSTANCE, tag.get("nodes"))
                .resultOrPartial(error ->
                        theE.LOGGER.error("[{}] sculk nodes partially unreadable: {}",
                                theE.MODID, error))
                .ifPresent(list -> {
                    for (SculkNode node : list) {
                        data.nodes.put(key(node.dimension(), node.pos()), node);
                        data.envelopesStale = true;
                    }
                });
        theE.LOGGER.info("[{}] sculk: loaded {} node(s)", theE.MODID, data.nodes.size());
        return data;
    }

    // Only for the JSON dump in `/sculk list` — kept out of save() so a formatting choice
    // there cannot affect the save format.
    static Codec<List<SculkNode>> codec() {
        return NODES;
    }

    static com.mojang.serialization.DynamicOps<com.google.gson.JsonElement> json() {
        return JsonOps.INSTANCE;
    }
}
