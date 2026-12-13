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
        final List<net.minecraft.world.phys.AABB> occupied = new ArrayList<>();
        for (IBuilding building : colony.getServerBuildingManager().getBuildings().values()) {
            final var corners = building.getCorners();
            if (corners != null && corners.getA() != null && corners.getB() != null) {
                occupied.add(net.minecraft.world.phys.AABB.encapsulatingFullBlocks(corners.getA(), corners.getB()));
            }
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
                colony.getServerBuildingManager().getTownHall().getPosition(), occupied);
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

    // ---- a new hut (docs/PUPPET-MAYOR.md 4.3, 5.2) ------------------------------------------
    //
    // Read off SurvivalHandler.handle (minecolonies 1.1.1420), which is what the build tool's
    // placement runs on the server: the hut block is the blueprint's own block at its primary
    // offset, after rotation; then Level.destroyBlock(pos, true), Level.setBlockAndUpdate(pos,
    // hut), AbstractBlockHut.onBlockPlacedByBuildTool(level, pos, hut, player, null, rotation,
    // pack, path), and one hut item out of the player's inventory. The mayor's "inventory" is the
    // Town Hall's: the item is asked for there as an ordinary request and taken from there.

    private static final com.ldtteam.structurize.api.RotationMirror[] ROTATIONS = {
            com.ldtteam.structurize.api.RotationMirror.NONE, com.ldtteam.structurize.api.RotationMirror.R90,
            com.ldtteam.structurize.api.RotationMirror.R180, com.ldtteam.structurize.api.RotationMirror.R270};

    private record Found(String pack, String path, com.ldtteam.structurize.blueprints.v1.Blueprint blueprint) {
    }

    // The level-1 blueprint for a hut type: in the colony's own style first, then any pack that
    // has one (the caravan station's is in thee's own pack).
    @Nullable
    private static Found blueprint(IColony colony, String type) {
        final String name = ResourceLocation.parse(type).getPath() + "1";
        final List<String> packs = new ArrayList<>();
        packs.add(colony.getStructurePack());
        for (var meta : com.ldtteam.structurize.storage.StructurePacks.getPackMetas()) {
            if (!packs.contains(meta.getName())) {
                packs.add(meta.getName());
            }
        }
        for (String pack : packs) {
            if (pack == null || !com.ldtteam.structurize.storage.StructurePacks.hasPack(pack)) {
                continue;
            }
            final java.nio.file.Path file = com.ldtteam.structurize.storage.StructurePacks.findBlueprint(pack, name);
            if (file == null) {
                continue;
            }
            final var blueprint = com.ldtteam.structurize.storage.StructurePacks.getBlueprint(pack, file,
                    colony.getWorld().registryAccess());
            if (blueprint != null) {
                return new Found(pack, com.ldtteam.structurize.storage.StructurePacks.getStructurePack(pack)
                        .getSubPath(file), blueprint);
            }
        }
        return null;
    }

    // The hut's footprint in each of the four rotations, or null when no style has its blueprint.
    @Nullable
    static List<com.thee.the_e.mayor.MayorSites.Footprint> footprints(ColonyIntegration.ColonyRef ref, String type) {
        final IColony colony = ColonyBridge.byId(ref);
        final Found found = colony == null ? null : blueprint(colony, type);
        if (found == null) {
            return null;
        }
        final List<com.thee.the_e.mayor.MayorSites.Footprint> out = new ArrayList<>();
        for (int rotation = 0; rotation < ROTATIONS.length; rotation++) {
            final var blueprint = found.blueprint();
            blueprint.setRotationMirror(ROTATIONS[rotation], colony.getWorld());
            final BlockPos offset = blueprint.getPrimaryBlockOffset();
            out.add(new com.thee.the_e.mayor.MayorSites.Footprint(rotation, blueprint.getSizeX(), blueprint.getSizeY(),
                    blueprint.getSizeZ(), offset.getX(), offset.getY(), offset.getZ(),
                    com.ldtteam.structurize.blueprints.v1.BlueprintTagUtils.getNumberOfGroundLevels(blueprint,
                            offset.getY())));
        }
        return out;
    }

    public enum HutItem {
        // In the Town Hall, ready to place.
        HAVE,
        // Asked for (now or before); the colony's couriers bring it when there is one.
        ASKED,
        FAILED
    }

    // Is the hut item for `type` in the Town Hall? If not, asks for one there, once.
    static HutItem hutItem(ColonyIntegration.ColonyRef ref, String type) {
        final IColony colony = ColonyBridge.byId(ref);
        final BuildingEntry entry = IMinecoloniesAPI.getInstance().getBuildingRegistry().get(ResourceLocation.parse(type));
        if (colony == null || entry == null || entry.getBuildingBlock() == null) {
            return HutItem.FAILED;
        }
        final IBuilding hall = (IBuilding) colony.getServerBuildingManager().getTownHall();
        final net.minecraft.world.item.Item item = entry.getBuildingBlock().asItem();
        final var inventory = hall.getItemHandlerCap();
        if (inventory != null && com.minecolonies.api.util.InventoryUtils.getItemCountInItemHandler(inventory, item) > 0) {
            return HutItem.HAVE;
        }
        final net.minecraft.world.item.ItemStack one = new net.minecraft.world.item.ItemStack(item);
        if (!hall.isItemStackInRequest(one)) {
            hall.createRequest(new com.minecolonies.api.colony.requestsystem.requestable.Stack(one, 1, 1), false);
        }
        return HutItem.ASKED;
    }

    // Places the hut for `type` at `hut` in rotation `rotation`, takes its item from the Town
    // Hall, and asks for it to be built. Null when done, else why not.
    @Nullable
    static String place(ColonyIntegration.ColonyRef ref, String type, BlockPos hut, int rotation) {
        final IColony colony = ColonyBridge.byId(ref);
        if (colony == null || !(colony.getWorld() instanceof ServerLevel level)) {
            return "no colony";
        }
        final Found found = blueprint(colony, type);
        if (found == null) {
            return "no blueprint for " + type;
        }
        final var mirror = ROTATIONS[Math.floorMod(rotation, ROTATIONS.length)];
        found.blueprint().setRotationMirror(mirror, level);
        final net.minecraft.world.level.block.state.BlockState state =
                found.blueprint().getBlockState(found.blueprint().getPrimaryBlockOffset());
        if (state == null || !(state.getBlock() instanceof com.minecolonies.api.blocks.AbstractBlockHut<?> block)) {
            return "the blueprint for " + type + " has no hut block at its anchor";
        }
        final IBuilding hall = (IBuilding) colony.getServerBuildingManager().getTownHall();
        final var inventory = hall.getItemHandlerCap();
        final net.minecraft.world.item.Item item = state.getBlock().asItem();
        if (inventory == null || com.minecolonies.api.util.InventoryUtils.getItemCountInItemHandler(inventory, item) < 1) {
            return "no " + item + " in the Town Hall";
        }
        final var player = net.neoforged.neoforge.common.util.FakePlayerFactory.getMinecraft(level);
        level.destroyBlock(hut, true);
        level.setBlockAndUpdate(hut, state);
        block.onBlockPlacedByBuildTool(level, hut, state, player, null, mirror, found.pack(), found.path());
        if (!(colony.getServerBuildingManager().getBuilding(hut) instanceof IBuilding building)) {
            return "the colony did not take the hut at " + hut.toShortString();
        }
        com.minecolonies.api.util.InventoryUtils.removeStackFromItemHandler(inventory,
                new net.minecraft.world.item.ItemStack(item), 1);
        building.requestUpgrade(player, BlockPos.ZERO);
        return null;
    }

    // RIG ONLY: the blueprint path the mayor would store for `type`, and the one a building of
    // the village stores, to check they are the same shape.
    @Nullable
    static String blueprintPathForTest(ColonyIntegration.ColonyRef ref, String type) {
        final IColony colony = ColonyBridge.byId(ref);
        final Found found = colony == null ? null : blueprint(colony, type);
        return found == null ? null : found.pack() + "|" + found.path();
    }

    @Nullable
    static String buildingPathForTest(ColonyIntegration.ColonyRef ref, BlockPos pos) {
        final IColony colony = ColonyBridge.byId(ref);
        return colony == null || !(colony.getServerBuildingManager().getBuilding(pos) instanceof IBuilding building) ? null
                : building.getStructurePack() + "|" + building.getBlueprintPath();
    }

    // RIG ONLY: puts a stack in the Town Hall, as a courier delivering a request would.
    static boolean stockTownHallForTest(ColonyIntegration.ColonyRef ref, net.minecraft.world.item.ItemStack stack) {
        final IColony colony = ColonyBridge.byId(ref);
        if (colony == null) {
            return false;
        }
        final var inventory = ((IBuilding) colony.getServerBuildingManager().getTownHall()).getItemHandlerCap();
        return inventory != null && net.neoforged.neoforge.items.ItemHandlerHelper.insertItem(inventory, stack, false).isEmpty();
    }

    // RIG ONLY: the hut item for a type.
    @Nullable
    static net.minecraft.world.item.Item hutItemForTest(String type) {
        final BuildingEntry entry = IMinecoloniesAPI.getInstance().getBuildingRegistry().get(ResourceLocation.parse(type));
        return entry == null || entry.getBuildingBlock() == null ? null : entry.getBuildingBlock().asItem();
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
