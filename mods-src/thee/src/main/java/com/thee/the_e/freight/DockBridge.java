package com.thee.the_e.freight;

import java.util.ArrayList;
import java.util.List;

import com.minecolonies.api.IMinecoloniesAPI;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

// The ONLY freight class that touches Minecolonies. Reached solely through Docks, after
// ColonyIntegration.isAvailable(); the lazy-class-loading arrangement every bridge here uses.
//
// A DOCK IS A FISHERMAN'S HUT (#9). The Colonial style ships its fisherman's hut AS a dock
// (blueprints/minecolonies/colonial/agriculture/husbandry/dock1..5 are fisherman huts), and
// every other style's fisherman's hut is the same building: Minecolonies only lets one stand
// where its fisherman can reach water. So "a colony has a dock" is "a colony has a built
// fisherman's hut", which is a thing players already build and the colony already validates.
//
// Matched on the schematic name ("fisherman", read off BuildingFisherman in
// minecolonies-1.1.1420-1.21.1), which is API, rather than on BuildingFisherman, which is core -
// the same rule ColonyBridge.stableAreas follows for #7's stables. Level 1+ only: a hut block
// somebody placed but never had built is not a dock.
//
//   IColonyManager.getColonyByDimension(int, ResourceKey<Level>) -> IColony
//   IColony.getServerBuildingManager().getBuildings()             -> Map<BlockPos, IBuilding>
//   IBuilding.getSchematicName() / getBuildingLevel() / getID()
final class DockBridge {
    static final String DOCK_SCHEMATIC = "fisherman";
    // The Decoration Controller block (seen in the Nordic/Acacia/Cavern dock blueprints).
    static final net.minecraft.resources.ResourceLocation CONTROLLER =
            net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("minecolonies", "decorationcontroller");

    private DockBridge() {
    }

    // Every built dock this colony has, as the position of its hut block. Empty when the colony
    // is gone. Works with nothing loaded: the building manager is colony data, not terrain.
    static List<BlockPos> docks(int colonyId, ResourceKey<Level> dimension) {
        IColony colony = IMinecoloniesAPI.getInstance().getColonyManager().getColonyByDimension(colonyId, dimension);
        if (colony == null) {
            return List.of();
        }
        List<BlockPos> out = new ArrayList<>();
        for (IBuilding building : colony.getServerBuildingManager().getBuildings().values()) {
            if (building == null || building.getBuildingLevel() <= 0
                    || !DOCK_SCHEMATIC.equals(building.getSchematicName())) {
                continue;
            }
            out.add(building.getID().immutable());
        }
        out.sort(java.util.Comparator.comparingLong(BlockPos::asLong));
        return out;
    }

    // DOCK DECORATIONS. Some styles ship docks as decorations, not huts: Nordic
    // (infrastructure/roads/waterfront/dock1..3), Acacia (infrastructure/boardwalk/dock*, pier*)
    // and Cavern (decorations/large_deco/maingatedock). A decoration is not a colony building -
    // Minecolonies keeps no list of them - but one built from a blueprint carrying a Decoration
    // Controller leaves that controller behind, and the controller remembers the blueprint it
    // came from. So a dock decoration is found by looking at the world:
    //
    //   IColonyManager.getClaimData(ResourceKey<Level>)  -> Map<ChunkPos, IChunkClaimData>
    //   IChunkClaimData.getOwningColony()                -> int (0 = nobody)
    //   IBlueprintDataProviderBE.getBlueprintPath()      -> the blueprint the block came from
    //                                                       (Structurize API; implemented by
    //                                                       TileEntityDecorationController)
    //
    // Only LOADED claimed chunks are read (getChunkNow): nothing is loaded to look. The caller
    // (WaterRoutes) remembers what it found, so a dock in a chunk nobody is near still counts;
    // `scanned` says which chunks were actually looked at, so a dock torn down is forgotten the
    // next time its chunk is loaded. Decorations without a controller (Shire jetties, Ancient
    // Athens piers) leave nothing in the world that says what they were, and cannot count.
    record Scan(java.util.Map<Integer, List<BlockPos>> found, java.util.Set<net.minecraft.world.level.ChunkPos> scanned) {
    }

    static Scan decorations(net.minecraft.server.level.ServerLevel level) {
        java.util.Map<Integer, List<BlockPos>> found = new java.util.HashMap<>();
        java.util.Set<net.minecraft.world.level.ChunkPos> scanned = new java.util.HashSet<>();
        java.util.Map<net.minecraft.world.level.ChunkPos, com.minecolonies.api.colony.claim.IChunkClaimData> claims =
                IMinecoloniesAPI.getInstance().getColonyManager().getClaimData(level.dimension());
        if (claims == null) {
            return new Scan(found, scanned);
        }
        for (java.util.Map.Entry<net.minecraft.world.level.ChunkPos,
                com.minecolonies.api.colony.claim.IChunkClaimData> entry : claims.entrySet()) {
            int owner = entry.getValue() == null ? 0 : entry.getValue().getOwningColony();
            if (owner == 0) {
                continue;
            }
            net.minecraft.world.level.ChunkPos pos = entry.getKey();
            net.minecraft.world.level.chunk.LevelChunk chunk = level.getChunkSource().getChunkNow(pos.x, pos.z);
            if (chunk == null) {
                continue;
            }
            scanned.add(pos);
            for (net.minecraft.world.level.block.entity.BlockEntity blockEntity : chunk.getBlockEntities().values()) {
                // Controllers only: a hut's block entity carries a blueprint path too (Colonial's
                // dock1 is a fisherman's hut), and huts are counted above, built ones only.
                if (blockEntity instanceof com.ldtteam.structurize.blockentities.interfaces.IBlueprintDataProviderBE provider
                        && !blockEntity.isRemoved() && CONTROLLER.equals(net.minecraft.core.registries.BuiltInRegistries
                                .BLOCK.getKey(blockEntity.getBlockState().getBlock()))
                        && WaterRoutes.isDockBlueprint(provider.getBlueprintPath())) {
                    found.computeIfAbsent(owner, k -> new ArrayList<>()).add(blockEntity.getBlockPos().immutable());
                }
            }
        }
        return new Scan(found, scanned);
    }
}
