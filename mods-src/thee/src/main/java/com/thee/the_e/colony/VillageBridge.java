package com.thee.the_e.colony;

import java.util.ArrayList;
import java.util.List;

import org.jetbrains.annotations.Nullable;

import com.minecolonies.api.IMinecoloniesAPI;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.IColonyManager;
import com.minecolonies.api.colony.buildings.IBuilding;
import com.minecolonies.core.tileentities.TileEntityColonyBuilding;

import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;

// WAKING A VILLAGE MINECOLONIES GENERATED (thee 1.72.0, gonkhub/gonkas-mc-nations#121).
//
// Minecolonies puts ready-built villages in the world (structure set minecolonies:empty_colony).
// Every hut in one is ASLEEP: its block entity carries the tag "deactivated" at its own position,
// no colony exists, and nothing happens there until a player right-clicks the town hall and
// claims it. The user's ruling is that such a colony is ALIVE before anybody takes it, so
// settlement.StandingColonies wakes it when a player comes near; this class is the half of that
// which touches Minecolonies. Same guard as ColonyBridge: reached only through ColonyIntegration,
// after isAvailable().
//
// EVERYTHING HERE IS MINECOLONIES' OWN CLAIM FLOW WITH THE PLAYER TAKEN OUT, read from the
// 1.1.1420 jar's bytecode:
//
//   CreateColonyMessage.onExecute (a town hall):  te.reactivate(); createColony(level, pos,
//       player, name, pack); getServerBuildingManager().addNewBuilding(te, level); post
//       ColonyCreatedModEvent.
//   ReactivateBuildingMessage.onExecute (any other hut, inside a colony the player may manage):
//       te.reactivate(); getServerBuildingManager().addNewBuilding(te, level).
//
// NOTHING ABOUT STYLE OR LEVEL IS WORKED OUT HERE, because Minecolonies already does it. A
// generated hut carries a second tag beside "deactivated" naming its style ("medievaloak",
// "medievaloakalternative", ...) and its schematic name ("townhall1", "builder2").
// TileEntityColonyBuilding.reactivate() turns the tag into a style pack and a blueprint path
// through its own table (BlueprintMapping), and addNewBuilding sets the building's level from
// the last digit of the schematic name (upgradeBuildingLevelToSchematicData). The client sends
// nothing the server does not already have: its message carries an empty pack and the hut's own
// path back.
//
// THE "deactivated" TAG OUTLIVES THE CALL. reactivate() loads the blueprint on another thread and
// the hut swaps its tags for the blueprint's when it next ticks. Until then the hut is a
// registered building that still reads as deactivated, which is why `dormant` asks the colony
// whether it has a building there and does not trust the tag alone.
final class VillageBridge {

    private static final String DEACTIVATED = "deactivated";
    private static final String ABANDONED = "[abandoned]";

    private VillageBridge() {
    }

    private static boolean tagged(BlockEntity entity) {
        if (!(entity instanceof TileEntityColonyBuilding hut)) {
            return false;
        }
        final List<String> tags = hut.getPositionedTags().get(BlockPos.ZERO);
        return tags != null && tags.contains(DEACTIVATED);
    }

    private static boolean townHall(TileEntityColonyBuilding hut) {
        return hut.getBlockState().getBlock() instanceof com.minecolonies.core.blocks.huts.BlockHutTownHall;
    }

    // The huts in this chunk that carry the tag. Cheap on purpose: it runs for every chunk that
    // loads, and all it does is look at the block entities already in hand. Whether one is really
    // still asleep is `dormant`'s question, asked later and off the load path.
    static List<BlockPos> taggedHuts(LevelChunk chunk) {
        List<BlockPos> out = null;
        for (BlockEntity entity : chunk.getBlockEntities().values()) {
            if (tagged(entity)) {
                if (out == null) {
                    out = new ArrayList<>();
                }
                out.add(entity.getBlockPos().immutable());
            }
        }
        return out == null ? List.of() : out;
    }

    // What stands at `pos` in a loaded chunk: a town hall still asleep, another hut still asleep,
    // or nothing of ours to do.
    static ColonyIntegration.Dormant dormant(ServerLevel level, BlockPos pos) {
        final BlockEntity entity = level.getBlockEntity(pos);
        if (!tagged(entity)) {
            return ColonyIntegration.Dormant.NO;
        }
        final TileEntityColonyBuilding hut = (TileEntityColonyBuilding) entity;
        // A hut that ticks inside a colony's border takes that colony's id whether or not it is
        // one of its buildings, so the id alone says nothing; the colony's own list does.
        final IColony colony = IColonyManager.getInstance().getColonyByPosFromWorld(level, pos);
        if (colony != null && colony.getServerBuildingManager().getBuilding(pos) != null) {
            return ColonyIntegration.Dormant.NO;
        }
        final IColony named = hut.getColonyId() == 0 ? null
                : IColonyManager.getInstance().getColonyByWorld(hut.getColonyId(), level);
        if (named != null && named.getServerBuildingManager().getBuilding(pos) != null) {
            return ColonyIntegration.Dormant.NO;
        }
        return townHall(hut) ? ColonyIntegration.Dormant.TOWN_HALL : ColonyIntegration.Dormant.HUT;
    }

    // Makes the sleeping town hall at `pos` a colony called `name`, with no mayor.
    //
    // REFUSES WHERE MINECOLONIES' OWN CLAIM WOULD: on ground a colony already holds, and nearer
    // another colony than its settings allow (isFarEnoughFromColonies, the check
    // CreateColonyMessage makes). It does NOT apply the distance-from-world-spawn limits or the
    // one-colony-per-player rule; those are rules about a player founding, and nobody is.
    //
    // A COLONY NEEDS A PLAYER TO BE MADE FOR. `standIn` is a FakePlayer; it owns the colony for
    // the length of this method, and setOwnerAbandoned() then writes it out of the permissions.
    // createColony also tries to list its player as a subscriber, where a player counts toward
    // the colony being ACTIVE (Colony.updateState); Minecolonies refuses a FakePlayer there by
    // itself, and says so with two warnings and stack traces in the log ("Adding fakeplayer as
    // ... subscriber: this should not happen"). They are the price of using its own door, once
    // per village, and mean nothing went wrong.
    @Nullable
    static ColonyIntegration.ColonyRef wake(ServerLevel level, BlockPos pos, String name, ServerPlayer standIn) {
        if (!(level.getBlockEntity(pos) instanceof TileEntityColonyBuilding hut) || !tagged(hut) || !townHall(hut)) {
            return null;
        }
        final IColonyManager manager = IColonyManager.getInstance();
        if (manager.getColonyByPosFromWorld(level, pos) != null || !manager.isFarEnoughFromColonies(level, pos)) {
            return null;
        }
        hut.reactivate();
        // Null when the hut's style names a pack this server does not have. Minecolonies' own
        // claim would throw on it; a village in a style nobody shipped stays asleep instead.
        if (hut.getStructurePack() == null) {
            theE.LOGGER.warn("[{}] the village town hall at {} names no style pack this server has ({}); left asleep",
                    theE.MODID, pos.toShortString(), hut.getPackName());
            return null;
        }
        final IColony colony = manager.createColony(level, pos, standIn, name, hut.getStructurePack().getName());
        if (colony == null) {
            return null;
        }
        final IBuilding hall = colony.getServerBuildingManager().addNewBuilding(hut, level);
        colony.getPermissions().setOwnerAbandoned();
        colony.markDirty();
        IMinecoloniesAPI.getInstance().getEventBus().post(
                new com.minecolonies.api.eventbus.events.colony.ColonyCreatedModEvent(colony));
        if (hall == null) {
            theE.LOGGER.warn("[{}] colony {} was made at {} but its town hall would not register",
                    theE.MODID, colony.getID(), pos.toShortString());
        }
        return new ColonyIntegration.ColonyRef(colony.getID(), colony.getDimension());
    }

    // The colony a sleeping hut at `pos` belongs to: the nearest one WITH NO MAYOR whose town hall
    // is within `reach` blocks on the ground, unless the hut stands on some other colony's land.
    //
    // BY DISTANCE, NOT BY BORDER. A village is wider than a new colony's claim, and a hut past the
    // border is still that village's hut. Villages generate hundreds of blocks apart, so "the
    // town hall within a village's width" is never ambiguous.
    //
    // ONLY A COLONY NOBODY OWNS. Once somebody is mayor, their colony is theirs to arrange: a hut
    // still asleep on their land is woken the Minecolonies way, by right-clicking it.
    @Nullable
    static ColonyIntegration.ColonyRef standingColonyFor(ServerLevel level, BlockPos pos, int reach) {
        final IColonyManager manager = IColonyManager.getInstance();
        IColony best = null;
        long bestDistance = (long) reach * reach;
        for (IColony colony : manager.getColonies(level)) {
            if (colony == null || colony.getPermissions() == null
                    || !ABANDONED.equals(colony.getPermissions().getOwnerName())) {
                continue;
            }
            final BlockPos centre = colony.getCenter();
            final long dx = centre.getX() - pos.getX();
            final long dz = centre.getZ() - pos.getZ();
            final long distance = dx * dx + dz * dz;
            if (distance <= bestDistance) {
                bestDistance = distance;
                best = colony;
            }
        }
        if (best == null) {
            return null;
        }
        final IColony here = manager.getColonyByPosFromWorld(level, pos);
        if (here != null && here.getID() != best.getID()) {
            return null;
        }
        return new ColonyIntegration.ColonyRef(best.getID(), best.getDimension());
    }

    // Makes the sleeping hut at `pos` a building of `ref`, at the level its schematic name says.
    // ReactivateBuildingMessage without the player; the question it asks the player's rank
    // (MANAGE_HUTS) is answered by `standingColonyFor` instead.
    static boolean join(ServerLevel level, BlockPos pos, ColonyIntegration.ColonyRef ref) {
        if (!(level.getBlockEntity(pos) instanceof TileEntityColonyBuilding hut) || !tagged(hut)) {
            return false;
        }
        final IColony colony = IColonyManager.getInstance().getColonyByDimension(ref.id(), ref.dimension());
        if (colony == null || colony.getServerBuildingManager().getBuilding(pos) != null) {
            return false;
        }
        hut.reactivate();
        return colony.getServerBuildingManager().addNewBuilding(hut, level) != null;
    }

    // The level the hut at `pos` was generated at, which is the digit its schematic name ends in
    // ("builder2" is 2) and what Minecolonies makes the building's level; 0 when it says none.
    static int schematicLevel(ServerLevel level, BlockPos pos) {
        if (!(level.getBlockEntity(pos) instanceof TileEntityColonyBuilding hut)) {
            return 0;
        }
        final String name = hut.getSchematicName();
        if (name == null || name.isEmpty()) {
            return 0;
        }
        final char last = name.charAt(name.length() - 1);
        return Character.isDigit(last) ? last - '0' : 0;
    }

    // The level of the building this colony has at `pos`, or -1 when it has none there.
    static int buildingLevelAt(ColonyIntegration.ColonyRef ref, BlockPos pos) {
        final IColony colony = IColonyManager.getInstance().getColonyByDimension(ref.id(), ref.dimension());
        if (colony == null) {
            return -1;
        }
        final IBuilding building = colony.getServerBuildingManager().getBuilding(pos);
        return building == null ? -1 : building.getBuildingLevel();
    }
}
