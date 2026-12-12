package com.thee.the_e.sculk;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;

import com.thee.the_e.market.MarketConfig;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;

// Where the sculk touches the ground: it plants CATALYSTS, and lets vanilla do the rest.
//
// WHAT THIS REPLACED, AND WHY. The first version of this class converted the top blocks of
// every one of a chunk's 256 columns the moment the chunk loaded. Two things were wrong
// with that, both reported from play within hours:
//
//   1. It claimed whole chunks at once. Sculk arrived as a hard-edged 16x16 slab, which
//      reads as a bug rather than as something growing.
//   2. Combined with cities starting at stage 2 (also now gone), walking into an Ancient
//      City blackened several chunks in minutes.
//
// The replacement is the vanilla mechanic, which is better than anything hand-rolled here:
// a `sculk_catalyst` converts blocks around it when something dies nearby, spreading along
// the actual surface through `SculkSpreader` with vanilla's own charge and decay rules. The
// sculk therefore grows where things die, in the shape the terrain allows, at a rate set by
// how much is dying - which is exactly the pressure model the design wants.
//
// SO THIS CLASS PLANTS SEEDS AND NOTHING ELSE. It never converts a block to sculk itself.
// Growth is a consequence of deaths near a catalyst, handled by vanilla, and extended by
// SculkEvents when a kill happens inside a node's reach.
//
// Placement is SPARSE and DETERMINISTIC: one candidate per `chunks_per_catalyst` chunks,
// positioned from a hash of the chunk coordinate, so the same world always grows the same
// way and a chunk that has been visited is not re-seeded on every load.
public final class SculkTerrain {
    private static final Deque<Pending> queue = new ArrayDeque<>();
    private static final Set<Pending> queued = new HashSet<>();

    private record Pending(ResourceKey<Level> dimension, long chunk) {
    }

    private static long lastSweep = Long.MIN_VALUE;

    private SculkTerrain() {
    }

    public static void reset() {
        queue.clear();
        queued.clear();
        lastSweep = Long.MIN_VALUE;
    }

    // Queues a chunk if it is inside a live node's reach. One Chebyshev comparison per node
    // for the overwhelming majority of chunks, which are nowhere near one.
    public static void onChunkLoad(ServerLevel level, ChunkPos pos) {
        final SculkData data = SculkData.get(level.getServer());
        if (data.all().isEmpty()) {
            return;
        }
        boolean held = false;
        for (SculkNode node : data.in(level.dimension())) {
            if (SculkService.stageAt(node, pos) >= 1) {
                held = true;
                break;
            }
        }
        if (!held) {
            return;
        }
        final Pending pending = new Pending(level.dimension(), pos.toLong());
        if (queued.add(pending)) {
            queue.addLast(pending);
        }
    }

    // Plants at most `catalysts_per_tick` seeds, then stops. Cheap by construction: most
    // queued chunks are not candidates at all and cost one modulo.
    public static void tick(MinecraftServer server) {
        if (!SculkSwitch.enabled()) {
            return;
        }
        final MarketConfig.SculkTerrain config = MarketData.config().sculkTerrain();
        final long now = server.overworld().getGameTime();
        if (now - lastSweep >= Math.max(20, config.sweepIntervalTicks())) {
            lastSweep = now;
            sweep(server, config);
        }
        if (queue.isEmpty()) {
            return;
        }
        int budget = Math.max(1, config.catalystsPerTick());
        while (budget > 0 && !queue.isEmpty()) {
            final Pending pending = queue.pollFirst();
            queued.remove(pending);
            final ServerLevel level = server.getLevel(pending.dimension());
            if (level == null) {
                continue;
            }
            final ChunkPos pos = new ChunkPos(pending.chunk());
            if (!level.hasChunk(pos.x, pos.z)) {
                continue;
            }
            if (plant(level, pos, config)) {
                budget--;
            }
        }
    }

    // Plants every catalyst a region is owed, right now, and says how many.
    //
    // For `/sculk catalysts`. The ordinary paths are deliberately lazy and bounded -
    // they wait for a chunk to load, or for the once-a-minute sweep - which makes the
    // feature nearly impossible to watch working, and impossible to test headless,
    // because the sweep only looks around players and a server console is not one.
    //
    // Bypasses the per-tick budget on purpose: an operator asking for this has accepted
    // the cost, and the radius is theirs to choose.
    public static int plantNow(ServerLevel level, ChunkPos centre, int radius) {
        final SculkData data = SculkData.get(level.getServer());
        final MarketConfig.SculkTerrain config = MarketData.config().sculkTerrain();
        final var nodes = data.in(level.dimension());
        int planted = 0;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                final ChunkPos pos = new ChunkPos(centre.x + dx, centre.z + dz);
                boolean held = false;
                for (SculkNode node : nodes) {
                    if (SculkService.stageAt(node, pos) >= 1) {
                        held = true;
                        break;
                    }
                }
                if (!held || !level.hasChunk(pos.x, pos.z)) {
                    continue;
                }
                if (plant(level, pos, config)) {
                    planted++;
                }
            }
        }
        return planted;
    }

    // Enqueues loaded chunks around players that fall inside a node.
    //
    // WHY THIS EXISTS AT ALL: onChunkLoad only fires when a chunk LOADS. A node that grows
    // while somebody is standing in it would seed nothing, because those chunks are
    // already loaded and are not going to load again. Without this the sculk appears to
    // stop growing exactly when a player is watching it, which is the worst possible time.
    //
    // AROUND PLAYERS, NOT AROUND NODES, and that is the whole performance argument: a
    // stage-2 node covers 625 chunks and a late-game world may hold dozens, so sweeping
    // node reach is a tens-of-thousands-of-chunks spike, nearly all of it unobserved.
    // Sweeping around players is bounded by who is online and costs nothing when nobody
    // is near sculk - and a catalyst nobody could see being planted does not need to exist
    // yet, because the chunk will go through onChunkLoad before anybody arrives.
    private static void sweep(MinecraftServer server, MarketConfig.SculkTerrain config) {
        final SculkData data = SculkData.get(server);
        if (data.all().isEmpty()) {
            return;
        }
        final int radius = Math.max(1, config.sweepRadiusChunks());
        for (ServerLevel level : server.getAllLevels()) {
            if (level.players().isEmpty()) {
                continue;
            }
            final var nodes = data.in(level.dimension());
            if (nodes.isEmpty()) {
                continue;
            }
            for (net.minecraft.server.level.ServerPlayer player : level.players()) {
                final ChunkPos centre = player.chunkPosition();
                for (int dx = -radius; dx <= radius; dx++) {
                    for (int dz = -radius; dz <= radius; dz++) {
                        final ChunkPos pos = new ChunkPos(centre.x + dx, centre.z + dz);
                        boolean held = false;
                        for (SculkNode node : nodes) {
                            if (SculkService.stageAt(node, pos) >= 1) {
                                held = true;
                                break;
                            }
                        }
                        if (!held || !level.hasChunk(pos.x, pos.z)) {
                            continue;
                        }
                        final Pending pending = new Pending(level.dimension(), pos.toLong());
                        if (queued.add(pending)) {
                            queue.addLast(pending);
                        }
                    }
                }
            }
        }
    }

    // One candidate position per chunk, and only every Nth chunk. Returns true if a seed was
    // actually planted, so the budget is spent on work rather than on skipped chunks.
    private static boolean plant(ServerLevel level, ChunkPos pos, MarketConfig.SculkTerrain config) {
        final int spacing = Math.max(1, config.chunksPerCatalyst());
        // Deterministic from the chunk coordinate: the same chunk is always either a
        // catalyst site or not, in every session and on every machine.
        final long hash = mix(pos.x, pos.z);
        if (Math.floorMod(hash, spacing) != 0L) {
            return false;
        }
        final int x = pos.getMinBlockX() + (int) Math.floorMod(hash >> 8, 16L);
        final int z = pos.getMinBlockZ() + (int) Math.floorMod(hash >> 16, 16L);
        final int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        final BlockPos at = new BlockPos(x, y, z);

        // THE SAFEGUARD: never seed inside somebody's town. Checked here rather than
        // in the caller because every planting path - chunk load, sweep, and the
        // operator command - goes through this one method, so none of them can skip it.
        if (tooCloseToSettlement(level, at)) {
            return false;
        }
        // And never on or beside claimed ground (1.68.0): a catalyst turns what dies within a
        // few blocks of it, so one planted against a border would reach across it.
        if (com.thee.the_e.settlement.Claims.near(level, at, CLAIM_MARGIN_BLOCKS)) {
            return false;
        }
        if (level.getBlockState(at).is(Blocks.SCULK_CATALYST)) {
            return false;
        }
        if (!plantable(level, at)) {
            return false;
        }
        level.setBlock(at, Blocks.SCULK_CATALYST.defaultBlockState(), Block.UPDATE_ALL);
        theE.LOGGER.debug("[{}] sculk: catalyst planted at {} {} {}", theE.MODID, x, y, z);
        return true;
    }

    // How far from claimed ground a catalyst is kept: a chunk, comfortably more than the eight
    // blocks a catalyst listens over plus what one death's charge can walk.
    static final int CLAIM_MARGIN_BLOCKS = 16;

    // Is this inside a settlement's safe radius?
    //
    // The hard floor under the whole invasion design: the sculk can be pushed right up
    // to a town and never into it, so there is no state an invasion can leave a nation
    // in that it cannot dig out of.
    // Package-private, not private: SculkBloom turns ground too and must obey exactly
    // the same floor. Two copies of this rule would be two chances to get it wrong.
    static boolean tooCloseToSettlement(ServerLevel level, BlockPos at) {
        final int safe = MarketData.config().sculkPressure().safeRadiusBlocks();
        if (safe <= 0) {
            return false;
        }
        final long safeSqr = (long) safe * safe;
        for (var settlement : com.thee.the_e.settlement.SettlementData
                .get(level.getServer()).all()) {
            if (!settlement.dimension().equals(level.dimension())) {
                continue;
            }
            if (settlement.center().distSqr(at) <= safeSqr) {
                return true;
            }
        }
        return false;
    }

    // Can a seed go here?
    //
    // A WHITELIST FOR THE GROUND UNDERNEATH, which is the whole answer to "do not touch
    // player builds". There is no reliable way to ask whether a block was placed by a
    // person, so a catalyst is only ever planted on ground that generates naturally. A
    // cobblestone road, a farm, a hut floor and a Create contraption are simply not on the
    // list, so nothing is seeded on top of them and none of it has to be detected.
    private static boolean plantable(ServerLevel level, BlockPos at) {
        final BlockState here = level.getBlockState(at);
        // Air or grass/snow layer is fine to replace; anything else is somebody's or
        // something's, including water - a catalyst in a lake bed looks like a mistake and
        // rewriting fluids schedules a tick for every neighbour.
        if (!here.isAir() && !here.canBeReplaced()) {
            return false;
        }
        if (!here.getFluidState().isEmpty()) {
            return false;
        }
        final BlockState below = level.getBlockState(at.below());
        if (below.hasBlockEntity() || !below.isSolidRender(level, at.below())) {
            return false;
        }
        return below.is(BlockTags.DIRT)
                || below.is(BlockTags.BASE_STONE_OVERWORLD)
                || below.is(BlockTags.SAND)
                || below.is(BlockTags.TERRACOTTA)
                || below.is(Blocks.GRAVEL)
                || below.is(Blocks.MOSS_BLOCK)
                || below.is(Blocks.SNOW_BLOCK)
                || below.is(Blocks.CLAY)
                || below.is(Blocks.SCULK);
    }

    // A cheap, well-mixed hash of a chunk coordinate. Deliberately not Random: the same
    // chunk must give the same answer forever, with no state to persist.
    private static long mix(int x, int z) {
        long h = x * 0x9E3779B97F4A7C15L ^ z * 0xC2B2AE3D27D4EB4FL;
        h ^= h >>> 29;
        h *= 0xBF58476D1CE4E5B9L;
        h ^= h >>> 32;
        return Math.abs(h);
    }
}
