package com.thee.the_e.colony.station;

import com.minecolonies.api.blocks.AbstractBlockHut;
import com.minecolonies.api.colony.buildings.registry.BuildingEntry;
import com.minecolonies.core.tileentities.TileEntityColonyBuilding;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

// The caravan station's anchor block: `thee:blockhutcaravanstation`.
//
// TOUCHES MINECOLONIES TYPES. Loaded only from StationBuildings, which is only reached
// through ColonyIntegration after its isAvailable() guard — the same rule ColonyBridge
// records for itself. Nothing outside this package may name this class.
//
// The id is not a free choice. `blueprints/thee/gonk/infrastructure/caravanstation1.blueprint`
// already names `thee:blockhutcaravanstation` in its palette and uses that cell as its
// primary offset, which is how Minecolonies finds a building's origin. Renaming the block
// means regenerating the blueprint.
//
// Every signature below was read off the shipped jar with javap before it was written:
//
//   AbstractBlockHut()                                    // sets the standard hut properties
//   AbstractColonyBlock.getHutName()                      // abstract
//   AbstractColonyBlock.getBuildingEntry()                // abstract
//   AbstractBlockHut.getBlueprintName() = getBuildingEntry().getRegistryName().getPath()
//   TileEntityColonyBuilding(BlockEntityType<? extends AbstractTileEntityColonyBuilding>,
//                            BlockPos, BlockState)        // public
//   TileEntityColonyBuilding.registryName                 // public field
public class BlockHutCaravanStation extends AbstractBlockHut<BlockHutCaravanStation> {

    @Override
    public String getHutName() {
        return "blockhutcaravanstation";
    }

    @Override
    public BuildingEntry getBuildingEntry() {
        return StationBuildings.CARAVAN_STATION.get();
    }

    // A NULL GUARD OVER A MINECOLONIES BUG THAT CRASHED THE BUILD TOOL.
    //
    // AbstractBlockHut.isVisible is declared @Nullable on its parameter and then dereferences
    // it anyway:
    //
    //     public boolean isVisible(@Nullable CompoundTag beData) {
    //         Map<BlockPos, List<String>> data =
    //             IBlueprintDataProviderBE.readTagPosMapFrom(beData.getCompound("..."));
    //
    // The caller is Structurize, and it passes exactly what the blueprint holds:
    //
    //     BlueprintTagUtils.isInvisible(blueprint)
    //         -> anchor.getTileEntityData()           // null when the anchor has no BE data
    //         -> ((IInvisibleBlueprintAnchorBlock) block).isVisible(that)
    //
    // Every blueprint Minecolonies ships carries hut block entity data on its anchor, so the
    // null branch never runs for them. Ours did not, and opening the build tool to the
    // category holding it crashed the client on the tick the row was drawn — NOT on click,
    // which is why it looked like the menu itself was broken (crash-2026-11-21_22.05.37).
    //
    // The blueprint now carries that data, so this override is the second line of defence
    // rather than the fix: re-exporting the blueprint from a scan is the obvious way to lose
    // the anchor's tile entity again, and the failure mode is a hard client crash rather than
    // a missing building. Visible-by-default is also the right answer for a hut that has no
    // "invisible" tag to read.
    @Override
    public boolean isVisible(final CompoundTag beData) {
        return beData == null || super.isVisible(beData);
    }

    // THE ONE OVERRIDE THAT IS NOT BOILERPLATE, and it is here to avoid a silent failure
    // rather than to add behaviour.
    //
    // AbstractColonyBlock.newBlockEntity hands back Minecolonies' own `colonybuilding`
    // BlockEntityType. That type is built with `BlockEntityType.Builder.of(..., ModBlocks
    // .getHuts())` — a HARD-CODED array of Minecolonies' 54 hut blocks. A third-party hut is
    // not in it and cannot be added to it: getHuts() constructs the array fresh each call
    // from static fields.
    //
    // Reusing that type would therefore leave `validBlocks` not containing this block, and
    // vanilla checks that in two places that matter:
    //
    //   LevelChunk$RebindableTickingBlockEntityWrapper.tick()
    //       -> if (!type.isValid(state)) { warn once; DO NOT TICK }
    //   LevelChunk.setBlockEntity(be)
    //       -> if (!type.isValid(state)) { warn; return }   // on a state change
    //
    // So the station would place, render and save, and then never tick. TileEntityColonyBuilding
    // is where a hut registers itself with its colony and keeps its building in sync, so the
    // breakage would be total and would announce itself only as one WARN line in the log.
    //
    // Registering our own BlockEntityType over the same TileEntityColonyBuilding class costs
    // one registry entry and removes the whole failure mode. Serialization is unaffected: the
    // BE saves under our type's id and BlockEntity.loadStatic resolves it back by that id.
    //
    // Rejected: reflecting into BlockEntityType.validBlocks to add this block. It mutates
    // another mod's registered object after registration, it would break the moment NeoForge
    // makes that set immutable, and it buys nothing over a second type.
    @Override
    public BlockEntity newBlockEntity(final BlockPos pos, final BlockState state) {
        final TileEntityColonyBuilding building =
                new TileEntityColonyBuilding(StationBuildings.STATION_TILE_ENTITY.get(), pos, state);
        // AbstractColonyBlock.newBlockEntity sets this too. It is what getBuildingName()
        // answers with, and the colony uses it to look the BuildingEntry back up when it
        // rebuilds a building from a loaded chunk, so a BE without it is an orphan.
        building.registryName = getBuildingEntry().getRegistryName();
        return building;
    }
}
