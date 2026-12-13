package com.thee.the_e.colony;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.jetbrains.annotations.Nullable;

import com.minecolonies.api.IMinecoloniesAPI;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.api.colony.buildings.registry.BuildingEntry;
import com.minecolonies.api.colony.workorders.IServerWorkOrder;
import com.thee.the_e.mayor.MayorPlan;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

// The puppet mayor's hands in Minecolonies (#121, docs/PUPPET-MAYOR.md). Reached only through
// ColonyIntegration, after isAvailable(), like every other bridge here.
//
// Read off minecolonies-1.1.1420-1.21.1 with javap:
//   IColony.isActive(), getPackageManager().getCloseSubscribers(): Set<ServerPlayer>
//   IColony.getServerBuildingManager().getBuildings(): Map<BlockPos, IBuilding>
//   ICommonBuilding.getBuildingType().getRegistryName(), getBuildingLevel(), getPosition()
//   ISchematicProvider.getMaxBuildingLevel(); IBuilding.getAllAssignedCitizen()
//   ICitizenManager.getCurrentCitizenCount(), getMaxCitizens()
//   IWorkManager.getWorkOrders(): Map<Integer, IServerWorkOrder>; IWorkOrder.getLocation(),
//     getTargetLevel(), getWorkOrderType()
//   IBuilding.requestUpgrade(Player, BlockPos builder): BUILD at level 0, else UPGRADE. It returns
//     nothing and only chats its refusals, so success is read back from the work manager.
//   AbstractBuilding.requestUpgrade's research gate, copied for the census:
//     IResearchManager.getResearchEffectIdFrom(block); IGlobalResearchTree.hasResearchEffect(id);
//     IResearchEffectManager.getEffectStrength(id). Locked below 1; level n needs strength >= n.
final class MayorBridge {

    private MayorBridge() {
    }

    // Is a real player in the colony now? Minecolonies has it awake (isActive: ACTIVE or
    // UNLOADED) AND one of its close subscribers is a player who is really there: not a
    // FakePlayer, not a spectator. Forced chunks, a train or pre-generation never count.
    static boolean present(ColonyIntegration.ColonyRef ref) {
        final IColony colony = ColonyBridge.byId(ref);
        if (colony == null || !colony.isActive()) {
            return false;
        }
        for (ServerPlayer player : colony.getPackageManager().getCloseSubscribers()) {
            if (!(player instanceof net.neoforged.neoforge.common.util.FakePlayer) && !player.isSpectator()) {
                return true;
            }
        }
        return false;
    }

    @Nullable
    static MayorPlan.Census census(ColonyIntegration.ColonyRef ref) {
        final IColony colony = ColonyBridge.byId(ref);
        if (colony == null || !colony.getServerBuildingManager().hasTownHall()) {
            return null;
        }
        final List<MayorPlan.Hut> huts = new ArrayList<>();
        for (IBuilding building : colony.getServerBuildingManager().getBuildings().values()) {
            final String type = typeOf(building);
            if (type == null) {
                continue;
            }
            huts.add(new MayorPlan.Hut(type, building.getPosition(), building.getBuildingLevel(),
                    building.getMaxBuildingLevel(), !building.getAllAssignedCitizen().isEmpty()));
        }
        final Map<String, Integer> unlocked = new HashMap<>();
        for (String type : MayorPlan.types()) {
            final int gate = unlockedTo(colony, type);
            if (gate != Integer.MAX_VALUE) {
                unlocked.put(type, gate);
            }
        }
        return new MayorPlan.Census(huts, colony.getCitizenManager().getCurrentCitizenCount(),
                colony.getCitizenManager().getMaxCitizens(), project(colony), unlocked,
                colony.getServerBuildingManager().getTownHall().getPosition());
    }

    // The build or upgrade under way, described, or null. Any work order the builders would
    // take counts, the owner's own included ("one project at a time" is about the colony, not
    // about who asked). A miner's shaft orders are his, not a builder's, and do not.
    @Nullable
    static String project(IColony colony) {
        for (IServerWorkOrder order : colony.getWorkManager().getWorkOrders().values()) {
            if (order.getClass().getSimpleName().contains("Miner")) {
                continue;
            }
            return order.getWorkOrderType() + " " + order.getTranslationKey() + " at "
                    + order.getLocation().toShortString() + " to level " + order.getTargetLevel();
        }
        return null;
    }

    @Nullable
    static String project(ColonyIntegration.ColonyRef ref) {
        final IColony colony = ColonyBridge.byId(ref);
        return colony == null ? null : project(colony);
    }

    // Asks for the building at `pos` to be raised one level, as a player's "build/upgrade"
    // click does. True when a work order for it now exists.
    static boolean requestUpgrade(ColonyIntegration.ColonyRef ref, BlockPos pos) {
        final IColony colony = ColonyBridge.byId(ref);
        if (colony == null || !(colony.getWorld() instanceof ServerLevel level)) {
            return false;
        }
        if (!(colony.getServerBuildingManager().getBuilding(pos) instanceof IBuilding building)) {
            return false;
        }
        building.requestUpgrade(net.neoforged.neoforge.common.util.FakePlayerFactory.getMinecraft(level),
                BlockPos.ZERO);
        for (IServerWorkOrder order : colony.getWorkManager().getWorkOrders().values()) {
            if (pos.equals(order.getLocation())) {
                return true;
            }
        }
        return false;
    }

    // RIG ONLY. A work order for the building at `pos` with none of requestUpgrade's checks, as
    // if an owner had queued one with a builder at work: the rig's villages have no citizens, so
    // no builder is ever staffed there. Never called in play.
    static boolean addWorkOrderForTest(ColonyIntegration.ColonyRef ref, BlockPos pos) {
        final IColony colony = ColonyBridge.byId(ref);
        if (colony == null || !(colony.getServerBuildingManager().getBuilding(pos) instanceof IBuilding building)) {
            return false;
        }
        colony.getWorkManager().addWorkOrder(com.minecolonies.core.colony.workorders.WorkOrderBuilding.create(
                com.minecolonies.api.colony.workorders.WorkOrderType.UPGRADE, building), false);
        return project(colony) != null;
    }

    @Nullable
    private static String typeOf(IBuilding building) {
        final BuildingEntry entry = building.getBuildingType();
        return entry == null || entry.getRegistryName() == null ? null : entry.getRegistryName().toString();
    }

    // The research gate AbstractBuilding.requestUpgrade applies: MAX_VALUE for a hut with none,
    // else the highest level research lets it be built to.
    private static int unlockedTo(IColony colony, String type) {
        final BuildingEntry entry = IMinecoloniesAPI.getInstance().getBuildingRegistry()
                .get(ResourceLocation.parse(type));
        if (entry == null || entry.getBuildingBlock() == null) {
            return Integer.MAX_VALUE;
        }
        final ResourceLocation effect = colony.getResearchManager().getResearchEffectIdFrom(entry.getBuildingBlock());
        if (effect == null || !IMinecoloniesAPI.getInstance().getGlobalResearchTree().hasResearchEffect(effect)) {
            return Integer.MAX_VALUE;
        }
        return (int) Math.floor(colony.getResearchManager().getResearchEffects().getEffectStrength(effect));
    }
}
