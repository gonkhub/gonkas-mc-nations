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

    // How far a face must see through the vehicle's own blocks to count as looking outside.
    private static final int OPEN_RUN = 32;

    private record Scan(long at, List<BlockPos> nets) {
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
                scan = new Scan(now, find(vehicle));
                SCANS.put(vehicle.getUniqueId(), scan);
            }
            for (BlockPos plot : scan.nets()) {
                // Only a plot chunk that is already loaded: never load one to read a net.
                final LevelChunk chunk = level.getChunkSource().getChunkNow(plot.getX() >> 4, plot.getZ() >> 4);
                if (chunk != null && chunk.getBlockEntity(plot) instanceof TrawlNetBlockEntity be && !be.isRemoved()) {
                    final List<Vec3> faces = new ArrayList<>();
                    for (net.minecraft.core.Direction side : net.minecraft.core.Direction.values()) {
                        if (open(level, plot, side)) {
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

    // Does this face of the net look out of the vehicle? Sable keeps the sea in place under a
    // hull, so the world has "water" inside a dry cabin below the waterline too. A face counts
    // only when nothing of the vehicle stands in front of it: a net in the side or bottom of the
    // hull, or hung outside it, sees out; one in the hold faces the far wall and does not.
    private static boolean open(ServerLevel level, BlockPos plot, net.minecraft.core.Direction side) {
        final BlockPos.MutableBlockPos at = plot.mutable();
        for (int i = 0; i < OPEN_RUN; i++) {
            at.move(side);
            if (level.isOutsideBuildHeight(at)) {
                return true;
            }
            final LevelChunk chunk = level.getChunkSource().getChunkNow(at.getX() >> 4, at.getZ() >> 4);
            if (chunk == null) {
                return true;
            }
            if (chunk.getBlockState(at).blocksMotion()) {
                return false;
            }
        }
        return true;
    }

    private static List<BlockPos> find(ServerSubLevel vehicle) {
        final List<BlockPos> out = new ArrayList<>();
        for (PlotChunkHolder holder : vehicle.getPlot().getLoadedChunks()) {
            final LevelChunk chunk = holder.getChunk();
            if (chunk == null) {
                continue;
            }
            for (BlockEntity be : new ArrayList<>(chunk.getBlockEntities().values())) {
                if (be instanceof TrawlNetBlockEntity && !be.isRemoved()) {
                    out.add(be.getBlockPos().immutable());
                }
            }
        }
        return out;
    }
}
