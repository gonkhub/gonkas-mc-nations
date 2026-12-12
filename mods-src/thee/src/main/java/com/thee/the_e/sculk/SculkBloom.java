package com.thee.the_e.sculk;

import java.util.HashMap;
import java.util.Map;

import com.thee.the_e.market.MarketConfig;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.SculkSpreader;
import net.minecraft.world.level.levelgen.Heightmap;

// Turning the ground, at the scale the map claims.
//
// THE PROBLEM THIS SOLVES, stated plainly because it has been got wrong twice. A node's
// stage draws a purple square 4 to 48 chunks across. Catalysts convert within about eight
// blocks of a death. So the map promised a region and the ground delivered a few patches,
// and no density of catalysts closes that gap - they are block entities with game-event
// listeners, so thousands of them buys a tick cost and still not a sculk field.
//
// Vanilla already solves this and we use its answer unchanged:
//
//   SculkSpreader.createWorldGenSpreader()        // the aggressive variant
//     .addCursors(pos, charge)                    // MAX_CHARGE is 1,000
//     .updateCursors(level, pos, random, true)    // true = worldgen rules
//
// That is the same code, in the same shape, that lays the sculk floor of a deep dark at
// worldgen (see vanilla's SculkPatchFeature). The look, the shapes and the block choices
// are vanilla's; only the budget is ours.
//
// WHY THIS IS NOT THE THING THAT WENT WRONG BEFORE. The version removed on 2026-11-21
// rewrote the top block of all 256 columns of every held chunk the moment it loaded -
// instant, total, and everywhere at once, which read in play as "it claims entire chunks
// at a time". This is the opposite in every dimension that mattered: it grows OUTWARD from
// seed points, over many passes, only in chunks that are loaded and near a player, capped
// at a handful of seeds per pass, and only on blocks vanilla itself considers natural
// ground - never cobblestone, planks, glass or anything else a person placed.
public final class SculkBloom {

    private SculkBloom() {
    }

    // Chunks already bloomed, and the stage they were bloomed AT.
    //
    // Re-running a finished bloom is close to free (every cursor dies on its first step,
    // because the ground is already sculk) but it is not free, and it would spend the
    // per-pass budget on nothing while real ground waits. Keyed by stage rather than a
    // plain "done" flag so a chunk bloomed when its city was stage 1 blooms AGAIN, bigger,
    // when the city reaches stage 3 - which is what makes a growing city visibly take more
    // ground rather than just a wider ring on the map.
    //
    // DELIBERATELY NOT SAVED. It is an optimisation, not state: losing it on restart costs
    // one wasted pass over ground that is already sculk, and saving it would mean a
    // per-chunk table growing forever for a benefit measured in microseconds.
    private static final Map<ResourceKey<Level>, Map<Long, Integer>> bloomed = new HashMap<>();

    public static void clear() {
        bloomed.clear();
    }

    public static void tick(MinecraftServer server) {
        final MarketConfig.SculkBloom config = MarketData.config().sculkBloom();
        if (config.intervalTicks() <= 0) {
            return;
        }
        if (server.overworld().getGameTime() % config.intervalTicks() != 0L) {
            return;
        }
        final SculkData data = SculkData.get(server);
        if (data.all().isEmpty()) {
            return;
        }

        int budget = Math.max(0, config.seedsPerPass());
        if (budget <= 0) {
            return;
        }
        final int radius = Math.max(0, config.radiusChunks());

        for (ServerLevel level : server.getAllLevels()) {
            if (budget <= 0) {
                return;
            }
            if (level.players().isEmpty()) {
                continue;
            }
            final var nodes = data.in(level.dimension());
            if (nodes.isEmpty()) {
                continue;
            }
            final Map<Long, Integer> done =
                    bloomed.computeIfAbsent(level.dimension(), key -> new HashMap<>());

            for (ServerPlayer player : level.players()) {
                if (budget <= 0) {
                    break;
                }
                final ChunkPos centre = player.chunkPosition();
                for (int dx = -radius; dx <= radius && budget > 0; dx++) {
                    for (int dz = -radius; dz <= radius && budget > 0; dz++) {
                        final ChunkPos pos = new ChunkPos(centre.x + dx, centre.z + dz);
                        if (bloom(level, pos, nodes, done, config)) {
                            budget--;
                        }
                    }
                }
            }
        }
    }

    // One chunk. Returns true only when a seed was actually grown, so the per-pass budget
    // is spent on work rather than on chunks that were skipped.
    private static boolean bloom(ServerLevel level, ChunkPos pos,
            Iterable<SculkNode> nodes, Map<Long, Integer> done,
            MarketConfig.SculkBloom config) {
        // The strongest city holding this chunk decides how hard the ground turns.
        int stage = 0;
        for (SculkNode node : nodes) {
            stage = Math.max(stage, SculkService.stageAt(node, pos));
        }
        if (stage <= 0) {
            return false;
        }
        final int charge = config.chargeFor(stage);
        if (charge <= 0) {
            return false;
        }
        final Integer already = done.get(pos.toLong());
        if (already != null && already >= stage) {
            return false;
        }
        // Deterministic from the chunk coordinate, so a bloom site is a property of the
        // world rather than of who happened to walk past first.
        final int spacing = Math.max(1, config.chunksPerBloom());
        final long hash = mix(pos.x, pos.z);
        if (Math.floorMod(hash, spacing) != 0L) {
            return false;
        }
        if (!level.hasChunk(pos.x, pos.z)) {
            return false;
        }

        final int x = pos.getMinBlockX() + (int) Math.floorMod(hash >> 8, 16L);
        final int z = pos.getMinBlockZ() + (int) Math.floorMod(hash >> 16, 16L);
        final int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        // One below the heightmap: the spreader wants to start ON ground, not in the air
        // above it, and a cursor that starts in air dies immediately.
        final BlockPos at = new BlockPos(x, Math.max(level.getMinBuildHeight() + 1, y - 1), z);

        // THE SAFEGUARD, same one the catalysts obey: the sculk can be pushed right up to a
        // town and never into it. Checked per seed, so no path into this class can skip it.
        if (SculkTerrain.tooCloseToSettlement(level, at)) {
            return false;
        }
        final int iterations = Math.max(1, config.iterationsPerSeed());
        // CLAIMED GROUND IS NEVER TURNED (1.68.0; the rule is the pack's, not the Sculk's: nothing
        // touches a claim). A bloom is a spreader walked `iterations` steps from its seed, one
        // block a step, so no seed is started closer to a claim than it could walk.
        if (com.thee.the_e.settlement.Claims.near(level, at, iterations + 2)) {
            return false;
        }

        final SculkSpreader spreader = SculkSpreader.createWorldGenSpreader();
        spreader.addCursors(at, charge);
        for (int i = 0; i < iterations && !spreader.getCursors().isEmpty(); i++) {
            spreader.updateCursors(level, at, level.getRandom(), true);
        }
        done.put(pos.toLong(), stage);
        theE.LOGGER.debug("[{}] sculk: bloom at {} {} {} (stage {}, charge {})",
                theE.MODID, x, at.getY(), z, stage, charge);
        return true;
    }

    // The same mixer SculkTerrain uses, so the two agree about what a chunk is worth
    // looking at and neither depends on world seed or load order.
    private static long mix(int x, int z) {
        long h = x * 0x9E3779B97F4A7C15L ^ z * 0xC2B2AE3D27D4EB4FL;
        h ^= h >>> 33;
        h *= 0xFF51AFD7ED558CCDL;
        h ^= h >>> 33;
        return h;
    }
}
