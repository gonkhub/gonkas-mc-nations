package com.thee.the_e.test;

import com.minecolonies.api.IMinecoloniesAPI;
import com.minecolonies.api.colony.IColony;
import com.minecolonies.api.colony.buildings.IBuilding;

import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;

// Creating and destroying real Minecolonies colonies, for the test harness.
//
// SEPARATE FROM `ColonyBridge` ON PURPOSE. That class is the production facade and should hold
// nothing that exists only for tests. This one holds the two calls no shipping feature has any
// business making — `createColony` and `deleteColonyByWorld` — so the production bridge stays
// readable as a list of things the mod actually does.
//
// SAME GUARD DISCIPLINE AS EVERY OTHER BRIDGE: this class references Minecolonies types
// directly, so it must never be loaded when Minecolonies is absent. Every caller goes through
// `TestFixtures`, which checks `ColonyIntegration.isAvailable()` first.
//
// WHY A HARNESS NEEDS THIS AT ALL: almost everything unverified depends on a colony — the claim
// radius, the station ledger binding, the Empire permission rank, mercenaries, invasion
// exposure. Asking a human to hand-place four town halls before every run is how a test suite
// stops being used.
final class FixtureColonyBridge {

    private FixtureColonyBridge() {
    }

    // A style pack every Minecolonies jar ships, by the name in its pack.json.
    private static final String STYLE_PACK = "Medieval Oak";

    private static final ResourceLocation TOWN_HALL =
            ResourceLocation.fromNamespaceAndPath("minecolonies", "blockhuttownhall");

    // Makes a colony at `pos`, owned by `player`. Returns its ref, or null.
    //
    // THE TOWN HALL BLOCK GOES DOWN FIRST. `createColony` records a colony around a town hall;
    // without the block there is nothing for the colony to be centred on and nothing for
    // `getTownHall()` to return later, which is what `ColonyLevel` reads. Looked up by registry
    // id rather than compiled against `ModBlocks`, so a Minecolonies refactor of that class
    // cannot break the harness.
    static ColonyIntegration.ColonyRef create(ServerLevel level, BlockPos pos, ServerPlayer player) {
        final Block hut = BuiltInRegistries.BLOCK.getOptional(TOWN_HALL).orElse(null);
        if (hut == null) {
            theE.LOGGER.warn("[{}] test: no {} block - cannot create a colony",
                    theE.MODID, TOWN_HALL);
            return null;
        }
        // A floor under it, so the hut is not floating in air where a Builder could never work.
        level.setBlockAndUpdate(pos.below(), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(pos, hut.defaultBlockState());

        final IColony colony = IMinecoloniesAPI.getInstance().getColonyManager()
                // The last argument is the STYLE PACK by its display name. It used to be handed the
                // dimension id, which no pack is called; nothing noticed until a building was
                // registered and asked its colony for a style that did not exist.
                .createColony(level, pos, player, "theetest", STYLE_PACK);
        if (colony == null) {
            return null;
        }
        // createColony records the colony and nothing else: the hut it was founded on is not yet
        // one of its buildings, so getTownHall() was null and setTownHallLevel did nothing. In play
        // the message that founds a colony registers the hut straight after; so does this. Found
        // the first time Minecolonies was in the rig (#121).
        if (colony.getServerBuildingManager().getTownHall() == null && level.getBlockEntity(pos)
                instanceof com.minecolonies.api.tileentities.AbstractTileEntityColonyBuilding townHall) {
            colony.getServerBuildingManager().addNewBuilding(townHall, level);
        }
        return new ColonyIntegration.ColonyRef(colony.getID(), level.dimension());
    }

    // Sets the town hall's level, which is what `ColonyLevel` reads and therefore what drives
    // the claim radius, passive income, shipment size and the resale gate.
    //
    // `AbstractSchematicProvider.setBuildingLevel(int)` is public — checked, not assumed. A
    // colony created by the call above has a level-0 town hall, and every table in the pack
    // gives level 0 nothing, so without this a fixture colony would test only the zero case.
    static boolean setTownHallLevel(ColonyIntegration.ColonyRef ref, int level) {
        final IColony colony = IMinecoloniesAPI.getInstance().getColonyManager()
                .getColonyByDimension(ref.id(), ref.dimension());
        if (colony == null) {
            return false;
        }
        final IBuilding townHall = colony.getServerBuildingManager().getTownHall();
        if (!(townHall instanceof com.minecolonies.core.colony.buildings.AbstractBuilding building)) {
            return false;
        }
        building.setBuildingLevel(Math.max(0, Math.min(level, building.getMaxBuildingLevel())));
        colony.markDirty();
        return true;
    }

    // Deletes a colony and its claims. `false` for "do not drop the buildings as items", since
    // a fixture's huts are rubbish the harness put there, not loot.
    static boolean delete(ServerLevel level, int colonyId) {
        IMinecoloniesAPI.getInstance().getColonyManager()
                .deleteColonyByWorld(colonyId, false, level);
        return IMinecoloniesAPI.getInstance().getColonyManager()
                .getColonyByDimension(colonyId, level.dimension()) == null;
    }

    // Puts a player in Minecolonies' OFFICER rank by hand, which is the fixture for the most
    // important single assertion in the suite: that `SeatRights`' reconcile pass never touches
    // a rank a colony's owner granted themselves.
    static boolean makeOfficer(ColonyIntegration.ColonyRef ref, java.util.UUID player, String name) {
        final IColony colony = IMinecoloniesAPI.getInstance().getColonyManager()
                .getColonyByDimension(ref.id(), ref.dimension());
        if (colony == null || colony.getPermissions() == null) {
            return false;
        }
        return colony.getPermissions().addPlayer(player, name,
                colony.getPermissions().getRankOfficer());
    }

    // Which rank a player holds, by name, or null. Used to prove the Officer survived.
    static String rankOf(ColonyIntegration.ColonyRef ref, java.util.UUID player) {
        final IColony colony = IMinecoloniesAPI.getInstance().getColonyManager()
                .getColonyByDimension(ref.id(), ref.dimension());
        if (colony == null || colony.getPermissions() == null) {
            return null;
        }
        final var rank = colony.getPermissions().getRank(player);
        return rank == null ? null : rank.getName();
    }
}
