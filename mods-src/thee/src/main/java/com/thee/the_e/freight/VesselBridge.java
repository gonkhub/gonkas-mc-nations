package com.thee.the_e.freight;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;

import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.plot.PlotChunkHolder;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.items.IItemHandler;

// The ONLY class that touches Sable. Reached solely through Vessels, after
// ModList.isLoaded("sable"); a Sable type anywhere else would fail at link time on a server
// without it - the arrangement FreightBridge has for Create and ColonyBridge for Minecolonies.
//
// API verified with javap against sable-neoforge-1.21.1-2.0.6 (2026-11-22):
//   SubLevelContainer.getContainer(ServerLevel) -> ServerSubLevelContainer, null if none
//   ServerSubLevelContainer.getAllSubLevels()   -> List<ServerSubLevel> (loaded vehicles)
//   SubLevel.boundingBox() (BoundingBox3dc, world space), getUniqueId(), getName(), isRemoved()
//   ServerSubLevel.latestLinearVelocity          (Vector3d, blocks per second)
//   SubLevel.getPlot().getLoadedChunks()         -> PlotChunkHolder.getChunk() -> LevelChunk
//
// A vehicle's blocks live in a "plot": real chunks of the same ServerLevel, parked far from the
// playable area, that Sable renders and simulates at the vehicle's pose. So a chest on a boat is
// an ordinary block entity in an ordinary chunk, and the ordinary item-handler capability reads
// it. A sub-level is in getAllSubLevels() only while it is loaded, and then its plot is too:
// thee only ever sees a vessel that somebody is near, which is the only time one moves anyway.
final class VesselBridge {
    private VesselBridge() {
    }

    // One loaded vehicle. `holds` is computed on demand: most vehicles in the world are not
    // docked anywhere, and walking a plot's block entities is the only part of this that costs.
    record Seen(java.util.UUID id, String name, net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimension,
            AABB box, double speed, Supplier<String> kind, Supplier<List<IItemHandler>> holds) {
    }

    static List<Seen> loaded(MinecraftServer server, TagKey<Block> cargo) {
        List<Seen> out = new ArrayList<>();
        for (ServerLevel level : server.getAllLevels()) {
            ServerSubLevelContainer container = SubLevelContainer.getContainer(level);
            if (container == null) {
                continue;
            }
            for (ServerSubLevel vehicle : container.getAllSubLevels()) {
                if (vehicle == null || vehicle.isRemoved()) {
                    continue;
                }
                AABB box = vehicle.boundingBox().toMojang();
                String name = vehicle.getName() == null ? "" : vehicle.getName();
                out.add(new Seen(vehicle.getUniqueId(), name, level.dimension(), box,
                        vehicle.latestLinearVelocity.length(),
                        () -> kind(level, box), () -> holds(level, vehicle, cargo)));
            }
        }
        return out;
    }

    // Every storage block aboard that is in the cargo tag, as item handlers. Deduplicated by
    // identity; a double chest answering for both halves is harmless either way, because
    // extraction counts what it really took.
    private static List<IItemHandler> holds(ServerLevel level, ServerSubLevel vehicle, TagKey<Block> cargo) {
        Set<IItemHandler> found = Collections.newSetFromMap(new IdentityHashMap<>());
        List<IItemHandler> out = new ArrayList<>();
        for (PlotChunkHolder holder : vehicle.getPlot().getLoadedChunks()) {
            LevelChunk chunk = holder.getChunk();
            if (chunk == null) {
                continue;
            }
            for (BlockEntity blockEntity : new ArrayList<>(chunk.getBlockEntities().values())) {
                BlockState state = blockEntity.getBlockState();
                if (blockEntity.isRemoved() || !state.is(cargo)) {
                    continue;
                }
                IItemHandler handler = level.getCapability(Capabilities.ItemHandler.BLOCK,
                        blockEntity.getBlockPos(), state, blockEntity, null);
                if (handler != null && found.add(handler)) {
                    out.add(handler);
                }
            }
        }
        return out;
    }

    // What the vehicle is resting on, read from the world around (not under) its hull: Sable
    // occludes water inside a hull, so the probes sit one block outside the box's sides.
    //   water beside the hull's bottom        -> "ship"
    //   solid ground just below it            -> "cart"
    //   neither                               -> "airship"
    // Only a label for players and logs. It changes nothing about how goods move.
    private static String kind(ServerLevel level, AABB box) {
        int bottom = Mth.floor(box.minY);
        int cx = Mth.floor((box.minX + box.maxX) / 2.0D);
        int cz = Mth.floor((box.minZ + box.maxZ) / 2.0D);
        int[][] sides = {
                {Mth.floor(box.minX) - 1, cz}, {Mth.floor(box.maxX) + 1, cz},
                {cx, Mth.floor(box.minZ) - 1}, {cx, Mth.floor(box.maxZ) + 1}};
        for (int[] side : sides) {
            for (int dy = -1; dy <= 1; dy++) {
                BlockPos pos = new BlockPos(side[0], bottom + dy, side[1]);
                if (level.isLoaded(pos) && level.getFluidState(pos).is(FluidTags.WATER)) {
                    return Vessels.SHIP;
                }
            }
        }
        // The block the hull stands on is the one half a block under its bottom face. Sable's
        // physics leaves a resting hull a hair below the block boundary (minY 199.997 on a floor
        // whose top is 200 - seen live), so flooring minY itself lands INSIDE the floor and the
        // probe below it finds air: a cart on stone came out as an airship.
        int ground = Mth.floor(box.minY - 0.5D);
        for (int dy = 0; dy >= -1; dy--) {
            BlockPos pos = new BlockPos(cx, ground + dy, cz);
            if (!level.isLoaded(pos)) {
                return Vessels.VESSEL;
            }
            BlockState below = level.getBlockState(pos);
            if (!below.isAir() && below.getFluidState().isEmpty()) {
                return Vessels.CART;
            }
        }
        return Vessels.AIRSHIP;
    }
}
