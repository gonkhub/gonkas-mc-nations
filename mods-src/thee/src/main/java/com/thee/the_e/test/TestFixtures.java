package com.thee.the_e.test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.nation.Nation;
import com.thee.the_e.sculk.SculkData;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

// Building and demolishing the late-game states the scenarios need.
//
// THE POINT OF THE WHOLE HARNESS IS IN HERE. The features that went unverified are late ones —
// an empire with vassals, a colony bordered by sculk, an invasion, a leased squad — and reaching
// any of them by playing takes hours. These fixtures reach them in milliseconds, with real
// colonies, real ledgers, real nations and real nodes rather than mocks, because the risk in
// this codebase has always been in the seams between `thee` and another mod and a mock tests
// precisely the wrong side of a seam.
//
// EVERYTHING IS TRACKED AND REVERSIBLE. A scenario running on somebody's live world must leave
// nothing behind, so every object this class creates is recorded and `cleanUp` removes it. That
// is also why fixtures never reuse a player's real settlements: they only ever delete their own.
//
// WHAT IT DELIBERATELY BYPASSES, and why that is not cheating:
//
//   - `/nation found`'s readiness gate (8 citizens, town hall 3). Spawning eight citizens and
//     levelling a town hall to test SEAT RIGHTS would be testing the gate, not the rights. The
//     gate gets its own scenario that asserts the refusal directly.
//   - `/nation invite`'s road requirement. A colony connection needs a real walkable road and a
//     pathfinding job; there is no API to fake one. Membership is therefore created through
//     `NationService.join`, and the road GATE gets its own scenario asserting that
//     `areConnected` is false and the command refuses.
//
// Both bypasses are at the data layer, so everything downstream — the empire graph, the ranks,
// the leases, the invasions — is exercised exactly as it would be in play.
public final class TestFixtures {

    private TestFixtures() {
    }

    // A tag on every name the harness invents, so `cleanUp` can find its own litter even after
    // a crash mid-scenario, and so a human looking at `/settlement list` knows what it is.
    public static final String TAG = "theetest_";

    // Fixed, derived uuids for the stand-in players. FIXED rather than random because the
    // offline-owner path has to be testable: an owner who has never logged in and is not online
    // is exactly the case `SeatRights.ownerNames` falls back for, and a stable uuid means a
    // failure can be investigated afterwards rather than evaporating with the run.
    public static final UUID ALICE = UUID.nameUUIDFromBytes("theetest:alice".getBytes());
    public static final UUID BOB = UUID.nameUUIDFromBytes("theetest:bob".getBytes());

    private static final List<Integer> COLONIES = new ArrayList<>();
    private static final List<BlockPos> NODES = new ArrayList<>();
    // Blocks the harness put in the world, and what was there before, so teardown can put the
    // ground back. Without this, `/theetest all` on a live world would leave a town hall hut
    // and a stone block at every fixture position - litter in somebody's landscape, which is
    // precisely what a test suite must never do.
    private static final java.util.Map<BlockPos, net.minecraft.world.level.block.state.BlockState>
            PLACED = new java.util.LinkedHashMap<>();
    private static ResourceKey<Level> dimension;

    // ---- settlements and colonies ----------------------------------------------------

    // A settlement with a real colony under it, bound, at a position offset from the player.
    //
    // SPREAD FAR APART BY DEFAULT. `minColonyDistance` is 8 chunks and two fixture colonies
    // inside that would fail to create for a reason that has nothing to do with the scenario —
    // a test failing for its own setup's reasons is the fastest way to lose trust in a suite.
    // A PLAYER IS OPTIONAL. With one, fixtures are built around where they are standing, and
    // a real colony can be created because `createColony` needs a Player to own it. Without one
    // — a dedicated server console, which is the only place this suite can run automatically —
    // fixtures are built at world spawn and colonies are skipped. Every scenario that needs a
    // colony then reports SKIP with the reason rather than failing for want of a body.
    @Nullable
    public static Fixture settlement(MinecraftServer server, @Nullable ServerPlayer near,
            String name, int chunkOffsetX, @Nullable UUID owner, int townHallLevel) {
        final ServerLevel level = near == null ? server.overworld() : near.serverLevel();
        dimension = level.dimension();
        final BlockPos origin = near == null ? level.getSharedSpawnPos() : near.blockPosition();
        final BlockPos centre = origin.offset(chunkOffsetX * 16, 0, 0);
        final BlockPos surface = new BlockPos(centre.getX(),
                level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING,
                        centre.getX(), centre.getZ()) + 1,
                centre.getZ());

        final SettlementData data = SettlementData.get(server);
        final Settlement settlement = data.create(TAG + name, level.dimension(), surface);
        if (settlement == null) {
            return null;
        }
        if (owner != null) {
            settlement.setOwner(owner);
        }

        ColonyIntegration.ColonyRef colony = null;
        if (ColonyIntegration.isAvailable() && near != null) {
            // Recorded BEFORE the hut goes down, so teardown restores whatever was there.
            PLACED.putIfAbsent(surface, level.getBlockState(surface));
            PLACED.putIfAbsent(surface.below(), level.getBlockState(surface.below()));
            colony = FixtureColonyBridge.create(level, surface, near);
            if (colony != null) {
                COLONIES.add(colony.id());
                if (townHallLevel > 0) {
                    FixtureColonyBridge.setTownHallLevel(colony, townHallLevel);
                }
                final StationLedger ledger = data.bindColony(server, settlement);
                if (ledger == null) {
                    theE.LOGGER.warn("[{}] test: created a colony for {} but could not bind it",
                            theE.MODID, settlement.name());
                }
            }
        }
        return new Fixture(settlement, colony);
    }

    // A settlement and the colony under it, if there is one.
    public record Fixture(Settlement settlement, @Nullable ColonyIntegration.ColonyRef colony) {
        public boolean bound() {
            return colony != null;
        }
    }

    // ---- nations ---------------------------------------------------------------------

    @Nullable
    public static Nation nation(MinecraftServer server, String name, Settlement seat,
            @Nullable UUID founder) {
        return SettlementData.get(server).createNation(TAG + name, seat.id(), founder,
                server.overworld().getGameTime());
    }

    // Membership at the data layer, skipping the invite handshake and the road gate. See the
    // class comment. (Was `vassalise`, nation under nation; since the 2026-11-22 membership
    // rework a colony joins a nation directly.)
    public static boolean join(MinecraftServer server, Nation nation, Settlement colony) {
        final SettlementData data = SettlementData.get(server);
        final var result = com.thee.the_e.nation.NationService.join(
                data.nations(), nation, colony.id());
        data.setDirty();
        return result == com.thee.the_e.nation.NationService.Result.OK;
    }

    // ---- sculk ------------------------------------------------------------------------

    // A node at a chunk offset from a settlement, at a chosen mass.
    //
    // POSITIONED RELATIVE TO A COLONY, because "bordered up against it" is the condition the
    // invasion scenario exists to test, and the only way to produce it reliably is to place the
    // node a known number of chunks from a known colony.
    public static com.thee.the_e.sculk.SculkNode node(MinecraftServer server,
            ResourceKey<Level> dim, BlockPos near, int chunkOffsetX, long mass) {
        final BlockPos pos = near.offset(chunkOffsetX * 16, 0, 0);
        final var node = SculkData.get(server).force(dim, pos, mass,
                server.overworld().getGameTime());
        NODES.add(pos);
        dimension = dim;
        return node;
    }

    // ---- teardown --------------------------------------------------------------------

    // Removes everything the harness made. Returns how many objects went.
    //
    // ORDER MATTERS: settlements before colonies, because a settlement's ledger refers to a
    // colony id and removing the colony first would leave a ledger pointing at nothing — which
    // is a state a real world can reach, but not one a teardown should create on purpose.
    //
    // TOLERANT OF EVERY STEP FAILING. This runs in a `finally`, after a scenario that may have
    // thrown half-way through its setup, so nothing here may assume anything was created.
    public static int cleanUp(MinecraftServer server) {
        int removed = 0;
        final SettlementData data = SettlementData.get(server);

        // Nations first: dissolving frees vassals and drops offers, and a nation whose seat
        // settlement has already been deleted is harder to reason about than one whose has not.
        for (Nation nation : new ArrayList<>(data.nations())) {
            if (nation.name().startsWith(TAG) && data.dissolveNation(nation.id())) {
                removed++;
            }
        }
        for (Settlement settlement : new ArrayList<>(data.all())) {
            if (settlement.name().startsWith(TAG) && data.remove(settlement.id())) {
                removed++;
            }
        }
        if (ColonyIntegration.isAvailable() && dimension != null) {
            final ServerLevel level = server.getLevel(dimension);
            if (level != null) {
                for (Integer colony : new ArrayList<>(COLONIES)) {
                    try {
                        if (FixtureColonyBridge.delete(level, colony)) {
                            removed++;
                        }
                    } catch (Throwable error) {
                        theE.LOGGER.warn("[{}] test: could not delete fixture colony {}",
                                theE.MODID, colony, error);
                    }
                }
            }
        }
        COLONIES.clear();

        final SculkData sculk = SculkData.get(server);
        for (BlockPos pos : new ArrayList<>(NODES)) {
            if (dimension != null && sculk.remove(dimension, pos)) {
                removed++;
            }
        }
        NODES.clear();

        // PUT THE GROUND BACK. Last, because deleting a colony can itself touch blocks, and a
        // restore that ran first would be undone by it.
        if (dimension != null) {
            final ServerLevel level = server.getLevel(dimension);
            if (level != null) {
                for (var entry : PLACED.entrySet()) {
                    try {
                        level.setBlockAndUpdate(entry.getKey(), entry.getValue());
                        removed++;
                    } catch (Throwable error) {
                        theE.LOGGER.warn("[{}] test: could not restore the block at {}",
                                theE.MODID, entry.getKey(), error);
                    }
                }
            }
        }
        PLACED.clear();

        // Cached rings and invasion cooldowns both key on colony ids that have just stopped
        // existing. Left in place they would make the NEXT run reason about dead colonies.
        com.thee.the_e.settlement.ClaimService.clear();
        com.thee.the_e.sculk.SculkInvasion.clear();
        return removed;
    }

    // Lets a scenario that made a colony some other way have teardown delete it.
    public static void rememberColony(ServerLevel level, int colonyId) {
        dimension = level.dimension();
        COLONIES.add(colonyId);
    }

    // Lets a scenario put a block down and have teardown restore the ground.
    public static void rememberBlock(ServerLevel level, BlockPos pos) {
        dimension = level.dimension();
        PLACED.putIfAbsent(pos, level.getBlockState(pos));
    }

    // Officer-by-hand, for the one assertion that matters most.
    public static boolean makeOfficer(ColonyIntegration.ColonyRef colony, UUID player, String name) {
        return ColonyIntegration.isAvailable()
                && FixtureColonyBridge.makeOfficer(colony, player, name);
    }

    @Nullable
    public static String rankOf(ColonyIntegration.ColonyRef colony, UUID player) {
        return ColonyIntegration.isAvailable() ? FixtureColonyBridge.rankOf(colony, player) : null;
    }
}
