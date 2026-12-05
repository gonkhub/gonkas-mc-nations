package com.gonk.atlas.content;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.plot.PlotChunkHolder;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.Vec3;

// The only class of the trawl net that touches Sable (#59); reached through TrawlNet only after
// ModList.isLoaded("sable"). A vehicle's blocks live in a "plot" of real chunks parked far from
// play, which Sable simulates at the vehicle's pose: a net aboard is an ordinary block entity
// there, and the pose maps its plot position to where it really is in the world.
// API checked with javap against sable-neoforge-1.21.1-2.0.6 (and thee's VesselBridge).
final class TrawlSable {
    // `faces`: where in the world each OPEN face of the net looks out (TrawlNet tests those for
    // water). Empty when every face is covered.
    record Net(UUID vehicle, BlockPos plot, Vec3 world, TrawlNetBlockEntity entity, List<Vec3> faces) {
    }

    // A face is open when the space in front of it leads out of the vehicle: this far from the
    // net, or through this many blocks of open space, counts as outside.
    private static final int OUTSIDE = 24;
    private static final int OPEN_CELLS = 2000;

    private record Spot(BlockPos pos, List<net.minecraft.core.Direction> open) {
    }

    private record Scan(long at, List<Spot> nets) {
    }

    private static final Map<UUID, Scan> SCANS = new ConcurrentHashMap<>();
    private static final long RESCAN = 200;

    private TrawlSable() {
    }

    static List<Net> nets(ServerLevel level) {
        final List<Net> out = new ArrayList<>();
        final ServerSubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container == null) {
            return out;
        }
        final long now = level.getGameTime();
        for (ServerSubLevel vehicle : container.getAllSubLevels()) {
            if (vehicle == null || vehicle.isRemoved()) {
                continue;
            }
            Scan scan = SCANS.get(vehicle.getUniqueId());
            if (scan == null || now - scan.at() > RESCAN) {
                scan = new Scan(now, find(level, vehicle));
                SCANS.put(vehicle.getUniqueId(), scan);
            }
            for (Spot spot : scan.nets()) {
                final BlockPos plot = spot.pos();
                // Only a plot chunk that is already loaded: never load one to read a net.
                final LevelChunk chunk = level.getChunkSource().getChunkNow(plot.getX() >> 4, plot.getZ() >> 4);
                if (chunk != null && chunk.getBlockEntity(plot) instanceof TrawlNetBlockEntity be && !be.isRemoved()) {
                    final List<Vec3> faces = new ArrayList<>();
                    for (net.minecraft.core.Direction side : spot.open()) {
                        {
                            faces.add(vehicle.logicalPose().transformPosition(Vec3.atCenterOf(plot.relative(side))));
                        }
                    }
                    out.add(new Net(vehicle.getUniqueId(), plot,
                            vehicle.logicalPose().transformPosition(Vec3.atCenterOf(plot)), be, faces));
                }
            }
        }
        if (SCANS.size() > 4096) {
            SCANS.clear();
        }
        return out;
    }

    // Does this face of the net open onto the outside of the vehicle? Sable keeps the sea in
    // place under a hull, so the world has "water" inside a dry cabin below the waterline too. A
    // face counts only when the space in front of it is not shut in: flood through the vehicle's
    // open blocks from the face; getting OUTSIDE blocks away, or through OPEN_CELLS blocks, is
    // out. A sealed hold is shut in; a net in the hull's skin, in an open well or hung outside is
    // not. Another net is a solid block, so nets packed side by side cover each other's faces.
    // Worked out on the rescan (every RESCAN ticks), not every second.
    private static boolean open(ServerLevel level, BlockPos plot, net.minecraft.core.Direction side) {
        final BlockPos first = plot.relative(side);
        final java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>();
        final java.util.Set<Long> seen = new java.util.HashSet<>();
        if (solid(level, first) != 0) {
            return false;
        }
        queue.add(first);
        seen.add(first.asLong());
        while (!queue.isEmpty()) {
            final BlockPos at = queue.poll();
            if (seen.size() > OPEN_CELLS || Math.abs(at.getX() - plot.getX()) > OUTSIDE
                    || Math.abs(at.getY() - plot.getY()) > OUTSIDE || Math.abs(at.getZ() - plot.getZ()) > OUTSIDE) {
                return true;
            }
            for (net.minecraft.core.Direction step : net.minecraft.core.Direction.values()) {
                final BlockPos next = at.relative(step);
                if (next.equals(plot) || !seen.add(next.asLong())) {
                    continue;
                }
                final int there = solid(level, next);
                if (there < 0) {
                    return true;
                }
                if (there == 0) {
                    queue.add(next);
                }
            }
        }
        return false;
    }

    // 1 a block of the vehicle stands here, 0 open space, -1 off the edge of the vehicle's plot.
    private static int solid(ServerLevel level, BlockPos at) {
        if (level.isOutsideBuildHeight(at)) {
            return -1;
        }
        final LevelChunk chunk = level.getChunkSource().getChunkNow(at.getX() >> 4, at.getZ() >> 4);
        if (chunk == null) {
            return -1;
        }
        return chunk.getBlockState(at).blocksMotion() ? 1 : 0;
    }

    private static List<Spot> find(ServerLevel level, ServerSubLevel vehicle) {
        final List<Spot> out = new ArrayList<>();
        for (PlotChunkHolder holder : vehicle.getPlot().getLoadedChunks()) {
            final LevelChunk chunk = holder.getChunk();
            if (chunk == null) {
                continue;
            }
            for (BlockEntity be : new ArrayList<>(chunk.getBlockEntities().values())) {
                if (be instanceof TrawlNetBlockEntity && !be.isRemoved()) {
                    final BlockPos pos = be.getBlockPos().immutable();
                    final List<net.minecraft.core.Direction> open = new ArrayList<>();
                    for (net.minecraft.core.Direction side : net.minecraft.core.Direction.values()) {
                        if (open(level, pos, side)) {
                            open.add(side);
                        }
                    }
                    out.add(new Spot(pos, open));
                }
            }
        }
        return out;
    }
}
