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
    record Net(UUID vehicle, BlockPos plot, Vec3 world, TrawlNetBlockEntity entity) {
    }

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
                    out.add(new Net(vehicle.getUniqueId(), plot,
                            vehicle.logicalPose().transformPosition(Vec3.atCenterOf(plot)), be));
                }
            }
        }
        if (SCANS.size() > 4096) {
            SCANS.clear();
        }
        return out;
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
