package com.thee.the_e.freight;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import com.simibubi.create.Create;
import com.simibubi.create.content.trains.entity.Carriage;
import com.simibubi.create.content.trains.entity.Train;
import com.simibubi.create.content.trains.graph.EdgePointType;
import com.simibubi.create.content.trains.graph.TrackGraph;
import com.simibubi.create.content.trains.schedule.Schedule;
import com.simibubi.create.content.trains.schedule.ScheduleEntry;
import com.simibubi.create.content.trains.schedule.destination.DestinationInstruction;
import com.simibubi.create.content.trains.station.GlobalStation;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.items.IItemHandler;

// Touches real Create classes. Reached ONLY through FreightService after RailLinks.isAvailable(),
// the same lazy-class-loading guard as rail/RailBridge.
//
// Every member used here was read off create-1.21.1-6.0.10.jar with javap before it was written:
//
//   GlobalRailwayManager.trains                  -> Map<UUID, Train>       (public field)
//   Train.id / name / carriages / runtime        -> public fields
//   Train.getCurrentStation()                    -> GlobalStation, null while moving
//   Carriage.storage                             -> TrainCargoManager      (public field)
//   MountedStorageManager.getAllItems()          -> CombinedInvWrapper (an IItemHandler)
//   ScheduleRuntime.getSchedule().entries        -> List<ScheduleEntry>
//   ScheduleEntry.instruction                    -> ScheduleInstruction
//   DestinationInstruction.getFilterForRegex()   -> the station-name filter as a regex
//
// THE WHOLE POINT, AND WHY THIS NEEDS NO CHUNK LOADING: Carriage.storage is the carriage's cargo,
// held on the Carriage (global train data), not on the in-world CarriageContraptionEntity.
// CarriageContraption.swapStorageAfterAssembly points it at the contraption's storage and
// DimensionalCarriageEntity saves and restores it with the carriage. Create's own train mail
// (GlobalStation.runMailTransfer, called from Train.tick and Train.arriveAt) moves packages in and
// out of exactly this field for any train present at a station, loaded or not. Freight does the
// same, so an offline colony trades by rail and nothing here force-loads a chunk.
final class FreightBridge {

    private FreightBridge() {
    }

    // A train standing at a station, with what freight needs to know about it.
    record Stop(UUID trainId, String trainName, String stationName, BlockPos stationPos,
            ResourceKey<Level> dimension, List<Pattern> destinations, List<IItemHandler> holds) {
    }

    // A Create station, by name and position.
    record Platform(String name, BlockPos pos, ResourceKey<Level> dimension) {
    }

    static List<Stop> stoppedTrains(MinecraftServer server) {
        List<Stop> stops = new ArrayList<>();
        for (Train train : Create.RAILWAYS.sided(server.overworld()).trains.values()) {
            if (train.derailed) {
                continue;
            }
            GlobalStation station = train.getCurrentStation();
            if (station == null || station.getBlockEntityPos() == null) {
                continue;
            }
            List<IItemHandler> holds = new ArrayList<>();
            for (Carriage carriage : train.carriages) {
                // Null between Carriage.setContraption and swapStorageAfterAssembly, i.e. for the
                // instant a train is being assembled. Create's own mail transfer skips it too.
                if (carriage.storage != null && carriage.storage.getAllItems() != null) {
                    holds.add(carriage.storage.getAllItems());
                }
            }
            stops.add(new Stop(train.id, train.name == null ? "" : train.name.getString(),
                    station.name == null ? "" : station.name, station.getBlockEntityPos(),
                    station.getBlockEntityDimension(), destinations(train), holds));
        }
        return stops;
    }

    // Every train's id and the stations its schedule names, for "does any train serve this route".
    static List<List<Pattern>> allSchedules(MinecraftServer server) {
        List<List<Pattern>> all = new ArrayList<>();
        for (Train train : Create.RAILWAYS.sided(server.overworld()).trains.values()) {
            List<Pattern> destinations = destinations(train);
            if (!destinations.isEmpty()) {
                all.add(destinations);
            }
        }
        return all;
    }

    static boolean trainExists(MinecraftServer server, UUID trainId) {
        return Create.RAILWAYS.sided(server.overworld()).trains.containsKey(trainId);
    }

    // The Create stations within `range` blocks of `pos`.
    static List<Platform> platformsNear(MinecraftServer server, ResourceKey<Level> dimension, BlockPos pos,
            int range) {
        List<Platform> found = new ArrayList<>();
        long rangeSq = (long) range * (long) range;
        for (TrackGraph graph : Create.RAILWAYS.sided(server.overworld()).trackNetworks.values()) {
            for (GlobalStation station : graph.getPoints(EdgePointType.STATION)) {
                BlockPos at = station.getBlockEntityPos();
                if (at == null || station.getBlockEntityDimension() != dimension) {
                    continue;
                }
                if (at.distSqr(pos) <= rangeSq) {
                    found.add(new Platform(station.name == null ? "" : station.name, at, dimension));
                }
            }
        }
        return found;
    }

    // The station filters in a train's schedule, compiled. A schedule with no destinations, or a
    // train with no schedule at all (driven by hand), serves no route as far as freight knows:
    // loading cargo for a destination nothing says it will visit is how goods get stranded.
    private static List<Pattern> destinations(Train train) {
        List<Pattern> out = new ArrayList<>();
        if (train.runtime == null) {
            return out;
        }
        Schedule schedule = train.runtime.getSchedule();
        if (schedule == null || schedule.entries == null) {
            return out;
        }
        for (ScheduleEntry entry : schedule.entries) {
            if (entry.instruction instanceof DestinationInstruction destination) {
                try {
                    out.add(Pattern.compile(destination.getFilterForRegex()));
                } catch (PatternSyntaxException | NullPointerException e) {
                    // A filter Create itself cannot match either; skip it rather than the train.
                }
            }
        }
        return out;
    }
}
