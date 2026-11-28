package com.thee.the_e.colony.station;

import com.minecolonies.api.colony.IColonyView;
import com.minecolonies.core.colony.buildings.views.AbstractBuildingView;

import net.minecraft.core.BlockPos;

// The client-side view of a caravan station.
//
// TOUCHES MINECOLONIES TYPES — same guard as BlockHutCaravanStation. Reached only through
// the Supplier handed to BuildingEntry.Builder.setBuildingViewProducer, which is why that
// setter takes a Supplier at all: the view is produced on a client and never on a dedicated
// server, so the class need not load there.
//
// NO getWindow() OVERRIDE, and that is checked rather than assumed. AbstractBuildingView
// already implements it:
//
//   getWindow() -> getModuleViews(WorkerBuildingModuleView.class).isEmpty()
//                      ? new WindowHutMinPlaceholder(this)
//                      : new WindowHutWorkerModulePlaceholder(this)
//
// A building with no worker module takes the first branch, which is a real working GUI
// (gui/layouthuts/layouthutpageactionsmin.xml) with the build/repair/move actions on it.
// So a worker-less hut gets a correct window for free, and writing one of our own would be
// a BlockUI layout to maintain for no gain.
//
// It will want replacing the moment the station has anything to show a player — exports,
// imports, in-flight caravans. That is a trade screen, and SettlementMarketScreen is already
// slated to become one; this view is the place that screen will hang off.
public class CaravanStationBuildingView extends AbstractBuildingView {

    public CaravanStationBuildingView(final IColonyView colony, final BlockPos pos) {
        super(colony, pos);
    }
}
