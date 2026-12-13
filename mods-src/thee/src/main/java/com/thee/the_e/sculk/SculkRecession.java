package com.thee.the_e.sculk;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;

import com.thee.the_e.market.MarketData;
import com.thee.the_e.settlement.Claims;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;

// WHEN A HEART DIES, THE GROUND IT TOOK GOES BACK (thee 1.71.0, gonkhub/gonkas-mc-nations#118).
// Dark with the rest of the Sculk: nothing here runs while `sculk.enabled` is off.
//
// What the Sculk HOLDS was always the nodes' answer, so that went back the moment a city fell:
// its reach is no longer anybody's, and the roads across it open. This is the other half - the
// sculk BLOCKS the catalysts and blooms left on the ground, which would otherwise sit on a
// cleared hillside for ever and make winning look exactly like losing.
//
// LAZY, LIKE EVERYTHING THE SCULK DOES TO THE WORLD: a chunk is put right when it loads, or when
// a player is standing near it, a few chunks a tick. A dead city thirty thousand blocks away
// costs nothing until somebody goes to look, and by the time they can see the ground it is clean.
//
// NO RECORD OF WHAT WAS TURNED IS KEPT, on purpose. A list of every block the Sculk ever changed
// is exactly the per-block state the whole design refuses to hold. Instead:
//
//   WHERE: inside the reach a dead city had at its LARGEST (SculkNode.peakMass, the same history
//          the old bounty was priced on), and not inside the reach of any city still alive.
//   WHAT:  sculk within SURFACE_DEPTH blocks of the top of each column. Blooms and catalysts
//          work at the surface; an Ancient City and the deep dark around it lie far below that,
//          and they are the world's own and stay.
//   NOT:   anything on claimed ground. The Sculk never put any there, so any that is there is
//          somebody's, and nothing touches a claim.
//
// WHAT IT PUTS BACK IS A GUESS AT WHAT WAS THERE, read off what the sculk sits on: grass over
// dirt where it is open to the sky, dirt where it is not, sand on sand, deepslate low down and
// stone otherwise. Veins, catalysts, sensors and shriekers go. A hillside comes back looking like
// a hillside; it does not come back block for block, and a sculk farm built in the open inside a
// dead city's old reach is taken with the rest - build those on claimed ground.
//
// AND IT LEAVES DEPOSITS (thee 1.72.0): about one sculk block in `sculk_terrain.deposit_one_in`
// comes back as a Sculk Deposit, the Sculk's reward material. See SculkDeposits.
public final class SculkRecession {

    // How far below the top of a column sculk counts as the Sculk's doing.
    private static final int SURFACE_DEPTH = 12;
    private static final int CHUNKS_PER_TICK = 2;
    private static final long SWEEP_EVERY_TICKS = 200L;
    private static final int SWEEP_RADIUS_CHUNKS = 4;

    private record Pending(ResourceKey<Level> dimension, long chunk) {
    }

    private static final Deque<Pending> queue = new ArrayDeque<>();
    private static final Set<Pending> queued = new HashSet<>();
    // Chunks put right this session. Not saved: looking again after a restart finds nothing to
    // do in one cheap look, and is how a chunk that was skipped while claimed gets its turn.
    private static final Set<Pending> done = new HashSet<>();

    private SculkRecession() {
    }

    public static void reset() {
        queue.clear();
        queued.clear();
        done.clear();
    }

    // Is this chunk ground a dead city once held and no live one holds now?
    public static boolean abandoned(SculkData data, ResourceKey<Level> dimension, ChunkPos pos) {
        boolean dead = false;
        for (SculkNode node : data.in(dimension)) {
            if (!node.dormant()) {
                if (SculkService.stageAt(node, pos) >= 1) {
                    return false;
                }
                continue;
            }
            if (dead || node.peakMass() <= 0L) {
                continue;
            }
            final int stage = SculkService.stageOf(node, node.peakMass());
            if (stage <= 0) {
                continue;
            }
            final int radius = MarketData.config().sculk().radiusFor(stage);
            final ChunkPos centre = new ChunkPos(node.pos());
            dead = Math.max(Math.abs(pos.x - centre.x), Math.abs(pos.z - centre.z)) <= radius;
        }
        return dead;
    }

    public static void onChunkLoad(ServerLevel level, ChunkPos pos) {
        offer(SculkData.get(level.getServer()), level.dimension(), pos);
    }

    private static void offer(SculkData data, ResourceKey<Level> dimension, ChunkPos pos) {
        final Pending pending = new Pending(dimension, pos.toLong());
        if (done.contains(pending) || queued.contains(pending) || !abandoned(data, dimension, pos)) {
            return;
        }
        queued.add(pending);
        queue.addLast(pending);
    }

    public static void tick(MinecraftServer server) {
        if (!SculkSwitch.enabled()) {
            return;
        }
        final SculkData data = SculkData.get(server);
        if (data.all().isEmpty()) {
            return;
        }
        // Chunks already loaded when a city fell never load again while somebody stands in them,
        // so the ground round each player is offered as well.
        if (server.overworld().getGameTime() % SWEEP_EVERY_TICKS == 0L) {
            for (ServerLevel level : server.getAllLevels()) {
                for (ServerPlayer player : level.players()) {
                    final ChunkPos centre = player.chunkPosition();
                    for (int dx = -SWEEP_RADIUS_CHUNKS; dx <= SWEEP_RADIUS_CHUNKS; dx++) {
                        for (int dz = -SWEEP_RADIUS_CHUNKS; dz <= SWEEP_RADIUS_CHUNKS; dz++) {
                            offer(data, level.dimension(), new ChunkPos(centre.x + dx, centre.z + dz));
                        }
                    }
                }
            }
        }
        for (int budget = CHUNKS_PER_TICK; budget > 0 && !queue.isEmpty(); budget--) {
            final Pending pending = queue.pollFirst();
            queued.remove(pending);
            final ServerLevel level = server.getLevel(pending.dimension());
            final ChunkPos pos = new ChunkPos(pending.chunk());
            if (level == null || !level.hasChunk(pos.x, pos.z) || !abandoned(data, pending.dimension(), pos)) {
                continue;
            }
            recede(level, pos);
            done.add(pending);
        }
    }

    // Puts one loaded chunk right, now, and says how many blocks it changed. The whole of the
    // work, and what the scenario calls.
    public static int recede(ServerLevel level, ChunkPos pos) {
        final LevelChunk chunk = level.getChunk(pos.x, pos.z);
        boolean any = false;
        for (LevelChunkSection section : chunk.getSections()) {
            if (!section.hasOnlyAir() && section.maybeHas(SculkRecession::sculk)) {
                any = true;
                break;
            }
        }
        if (!any) {
            return 0;
        }
        int changed = 0;
        final BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int x = pos.getMinBlockX(); x <= pos.getMaxBlockX(); x++) {
            for (int z = pos.getMinBlockZ(); z <= pos.getMaxBlockZ(); z++) {
                final int top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x & 15, z & 15);
                final int bottom = Math.max(level.getMinBuildHeight(), top - SURFACE_DEPTH);
                for (int y = top; y >= bottom; y--) {
                    at.set(x, y, z);
                    final BlockState state = chunk.getBlockState(at);
                    if (!sculk(state) || Claims.covers(level, at)) {
                        continue;
                    }
                    // What a dead city leaves to dig up (#118): the same sculk always leaves the
                    // same deposits, so putting a chunk right twice cannot leave twice as many.
                    final BlockState back = state.is(Blocks.SCULK) && SculkDeposits.at(level.getSeed(), at)
                            ? SculkDeposits.BLOCK.get().defaultBlockState() : restored(level, at, state);
                    level.setBlock(at, back, Block.UPDATE_CLIENTS);
                    changed++;
                }
            }
        }
        if (changed > 0) {
            final int count = changed;
            theE.LOGGER.debug("[{}] sculk: {} block(s) went back in chunk {} {}", theE.MODID, count, pos.x, pos.z);
        }
        return changed;
    }

    private static boolean sculk(BlockState state) {
        return state.is(Blocks.SCULK) || state.is(Blocks.SCULK_VEIN) || state.is(Blocks.SCULK_CATALYST)
                || state.is(Blocks.SCULK_SENSOR) || state.is(Blocks.SCULK_SHRIEKER);
    }

    // What goes where this sculk is. Everything but the solid block is simply gone, leaving water
    // where it stood in water.
    private static BlockState restored(ServerLevel level, BlockPos at, BlockState was) {
        if (!was.is(Blocks.SCULK)) {
            return was.hasProperty(BlockStateProperties.WATERLOGGED) && was.getValue(BlockStateProperties.WATERLOGGED)
                    ? Blocks.WATER.defaultBlockState() : Blocks.AIR.defaultBlockState();
        }
        final BlockState below = level.getBlockState(at.below());
        if (below.is(BlockTags.SAND)) {
            return below.getBlock().defaultBlockState();
        }
        if (below.is(BlockTags.DIRT) || below.is(Blocks.SCULK)) {
            final BlockState above = level.getBlockState(at.above());
            // Open to the sky read off the heightmap, never the light: sky light lags a block
            // change, so a vein taken off this block a moment ago still shades it, and sculk that
            // had one came back as dirt. The heightmap moves with the block.
            final boolean open = at.getY() + 1 >= level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, at.getX(), at.getZ())
                    && (above.isAir() || sculk(above) || above.canBeReplaced());
            return open ? Blocks.GRASS_BLOCK.defaultBlockState() : Blocks.DIRT.defaultBlockState();
        }
        return at.getY() < 0 ? Blocks.DEEPSLATE.defaultBlockState() : Blocks.STONE.defaultBlockState();
    }
}
