package com.thee.the_e.test;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;

import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.colony.ColonyLevel;
import com.thee.the_e.market.MarketConfig;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.nation.Nation;
import com.thee.the_e.nation.NationCharter;
import com.thee.the_e.nation.NationService;
import com.thee.the_e.nation.SeatRights;
import com.thee.the_e.nation.TerritoryGeometry;
import com.thee.the_e.nation.TerritoryService;
import com.thee.the_e.sculk.SculkData;
import com.thee.the_e.sculk.SculkInvasion;
import com.thee.the_e.sculk.SculkNode;
import com.thee.the_e.sculk.SculkService;
import com.thee.the_e.settlement.ClaimService;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;

// The scenarios, in risk order.
//
// THE ORDER IS THE RISK ASSESSMENT. The first five are the things most likely to be wrong, named
// as such when each increment shipped without being run. Everything after them is coverage of
// the same increments from a different angle, and the last two are the cheap checks that catch a
// broken datapack or a codec change.
//
// WHAT EACH SCENARIO IS ALLOWED TO ASSUME: a server, a player, and nothing else. Minecolonies,
// Numismatics and deeperdarker are each checked for and produce a SKIP rather than a failure,
// because "this pack does not have that mod" is not a bug in `thee`.
final class TestScenarios {

    private TestScenarios() {
    }

    // MONEY SHELVED (#11): every scenario below was written for a world WITH money, and most
    // of them assert on prices, treasuries, tolls or leases. Shipped config now has the economy
    // off, so each runs with it forced ON - which is also what keeps the shelved code covered,
    // ready for the day `economy.enabled` comes back. The *-free scenarios at the end run the
    // same world with money OFF: #11's own acceptance test, plus the caravan (#7) and freight
    // (#9) suites, to show neither leans on money.
    static void registerAll(BiConsumer<String, TheeTest.Scenario> raw) {
        final BiConsumer<String, TheeTest.Scenario> register =
                (name, scenario) -> raw.accept(name, withSculk(true, withEconomy(true, scenario)));
        // ---- the five flagged risks, highest first --------------------------------
        register.accept("membership", TestScenarios::membership);
        register.accept("territory", TestScenarios::territory);
        register.accept("seat-rank", TestScenarios::seatRank);
        register.accept("fresh-treasury", TestScenarios::freshTreasury);
        register.accept("sculk-discovery", TestScenarios::sculkDiscovery);
        register.accept("lease", TestScenarios::lease);
        // ---- the rest of the unverified surface -----------------------------------
        register.accept("invasion", TestScenarios::invasion);
        register.accept("sculk-stages", TestScenarios::sculkStages);
        register.accept("sculk-assault", TestScenarios::sculkAssault);
        register.accept("kill-bounty", TestScenarios::killBounty);
        register.accept("claim-radius", TestScenarios::claimRadius);
        register.accept("road-gate", TestScenarios::roadGate);
        register.accept("founding-gate", TestScenarios::foundingGate);
        register.accept("persistence", TestScenarios::persistence);
        register.accept("caravan-transit", TestScenarios::caravanTransit);
        register.accept("caravan-walls", CaravanWallsScenario::run);
        register.accept("caravan-mount", CaravanMountScenario::run);
        register.accept("colony-order", ColonyOrderScenario::run);
        register.accept("imperial-supply", ImperialSupplyScenario::run);
        register.accept("freight", com.thee.the_e.freight.FreightScenario::run);
        register.accept("vessel", com.thee.the_e.freight.VesselScenario::run);
        register.accept("trade-network", TradeNetworkScenario::run);
        register.accept("trade-tabs", TradeTabsScenario::run);
        register.accept("counter", CounterScenario::run);
        register.accept("economy-book", EconomyBookScenario::run);
        register.accept("same-owner-sales", SameOwnerSalesScenario::run);
        register.accept("broker", BrokerScenario::run);
        register.accept("claim-fire", ClaimFireScenario::run);
        register.accept("claim-borders", ClaimBordersScenario::run);
        register.accept("hush", HushScenario::run);
        register.accept("resonant-heart", ResonantHeartScenario::run);
        register.accept("specialty-brewing", SpecialtyBrewingScenario::run);
        register.accept("cocktail-potions", CocktailScenario::run);
        register.accept("toast", ToastScenario::run);
        register.accept("heart-anchors", HeartAnchorsScenario::run);
        register.accept("sculk-routes", SculkRoutesScenario::run);
        register.accept("outpost", OutpostScenario::run);
        register.accept("frontier-camp", FrontierCampScenario::run);
        register.accept("standing-colony", StandingColonyScenario::run);
        register.accept("standing-village", StandingVillageScenario::run);
        register.accept("mayor-plan", MayorPlanScenario::run);
        register.accept("mayor", MayorScenario::run);
        register.accept("station-platform", StationPlatformScenario::run);
        register.accept("roads", RoadNewsScenario::run);
        register.accept("trade-goals", TradeGoalsScenario::run);
        register.accept("postcards", PostcardScenario::run);
        register.accept("caravan-bells", (source, report) -> {
            final int every = 50;
            int rang = 0;
            for (long now = 0; now < every * 10L; now += 10L) {
                rang += com.thee.the_e.proto.bells.CaravanBells.rings(7, now, every) ? 1 : 0;
            }
            report.equal("a porter rings once a beat", 10, rang);
            int together = 0;
            for (long now = 0; now < every; now += 10L) {
                together += com.thee.the_e.proto.bells.CaravanBells.rings(1, now, every)
                        && com.thee.the_e.proto.bells.CaravanBells.rings(2, now, every) ? 1 : 0;
            }
            report.equal("two porters side by side do not ring together", 0, together);
            report.check("the bells ship switched off until approved",
                    !com.thee.the_e.proto.Prototypes.on(com.thee.the_e.proto.bells.CaravanBells.NAME));
        });
        register.accept("envoys", EnvoysScenario::run);
        register.accept("sculk-terrain", TestScenarios::sculkTerrain);
        register.accept("config", TestScenarios::config);

        raw.accept("sculk-shelved", withSculk(false, TestScenarios::sculkShelved));
        raw.accept("free-trade", FreeTradeScenario::run);
        raw.accept("caravan-transit-free", withEconomy(false, TestScenarios::caravanTransit));
        raw.accept("freight-free", withEconomy(false, com.thee.the_e.freight.FreightScenario::run));
    }

    // The same for the Sculk switch (#80): every scenario written while the Sculk ran keeps
    // running with it on, and `sculk-shelved` runs with it off whatever config says.
    private static TheeTest.Scenario withSculk(boolean enabled, TheeTest.Scenario scenario) {
        return (source, report) -> {
            final Exception[] thrown = new Exception[1];
            com.thee.the_e.sculk.SculkSwitch.with(enabled, () -> {
                try {
                    scenario.run(source, report);
                } catch (Exception ex) {
                    thrown[0] = ex;
                }
            });
            if (thrown[0] != null) {
                throw thrown[0];
            }
        };
    }

    // Runs a scenario with the economy forced on or off (Economy.withEconomy), passing any
    // exception the scenario throws through unchanged.
    private static TheeTest.Scenario withEconomy(boolean enabled, TheeTest.Scenario scenario) {
        return (source, report) -> {
            final Exception[] thrown = new Exception[1];
            com.thee.the_e.market.Economy.withEconomy(enabled, () -> {
                try {
                    scenario.run(source, report);
                } catch (Exception ex) {
                    thrown[0] = ex;
                }
            });
            if (thrown[0] != null) {
                throw thrown[0];
            }
        };
    }

    // =============================================================================
    // 1. MEMBERSHIP: A NATION HOLDS COLONIES, AND NOTHING ELSE
    //
    // Replaces `empire-size` (2026-11-22). That scenario walked the overlord graph; the
    // membership rework removed the graph, so what needs pinning now is the set of rules a
    // join has to respect. Each one is a refusal a player will meet, and getting any of them
    // inverted would either trap a colony in a nation or let two nations hold one colony.
    // =============================================================================
    private static void membership(CommandSourceStack source, TheeTest.Report report)
            throws Exception {
        final MinecraftServer server = source.getServer();
        // POSITION ONLY: runs headless, using world spawn when there is no
        // player. Null is expected on a server console, not an error.
        final ServerPlayer player = source.getPlayer();
        final SettlementData data = SettlementData.get(server);

        final var capitalFixture = TestFixtures.settlement(server, player, "capital", 0, TestFixtures.ALICE, 0);
        final var memberFixture = TestFixtures.settlement(server, player, "member", 12, TestFixtures.BOB, 0);
        final var rivalFixture = TestFixtures.settlement(server, player, "rival", 24, TestFixtures.BOB, 0);
        if (capitalFixture == null || memberFixture == null || rivalFixture == null) {
            report.skip("could not create three settlements");
            return;
        }
        final Settlement capital = capitalFixture.settlement();
        final Settlement member = memberFixture.settlement();
        final Settlement rivalSeat = rivalFixture.settlement();
        final Nation nation = TestFixtures.nation(server, "Realm", capital, TestFixtures.ALICE);
        final Nation rival = TestFixtures.nation(server, "Rival", rivalSeat, TestFixtures.BOB);
        if (nation == null || rival == null) {
            report.skip("could not create two nations");
            return;
        }

        report.equal("a new nation holds only its capital", 1, nation.size());
        report.check("a colony can join", TestFixtures.join(server, nation, member));
        report.equal("and is then held", 2, nation.size());
        report.equal("holding() finds the nation from the colony",
                nation.id(), NationService.holding(data.nations(), member.id()).id());

        // ONE NATION PER COLONY. The rival cannot take a colony that is already a member.
        report.equal("a member cannot join a second nation",
                NationService.Result.ALREADY_MEMBER,
                NationService.join(data.nations(), rival, member.id()));
        // A CAPITAL DOES NOT NEST. The user's rule: dissolve first.
        report.equal("a capital cannot join another nation",
                NationService.Result.IS_SEAT,
                NationService.join(data.nations(), nation, rivalSeat.id()));
        report.equal("nor leave its own",
                NationService.Result.IS_SEAT, NationService.leave(rival, rivalSeat.id()));

        // THE TOLL WAIVER'S QUESTION, now one lookup.
        report.check("capital and member are the same nation",
                NationService.sameNation(data.nations(), capital.id(), member.id()));
        report.check("a rival colony is not",
                !NationService.sameNation(data.nations(), capital.id(), rivalSeat.id()));

        // INVITES are a pair, one per pair, whichever direction.
        data.putInvite(new com.thee.the_e.nation.MembershipInvite(rival.id(), capital.id(),
                com.thee.the_e.nation.MembershipInvite.Kind.INVITE, 0L));
        data.putInvite(new com.thee.the_e.nation.MembershipInvite(rival.id(), capital.id(),
                com.thee.the_e.nation.MembershipInvite.Kind.REQUEST, 0L));
        long pairs = data.invites().stream()
                .filter(i -> i.nation().equals(rival.id()) && i.colony().equals(capital.id()))
                .count();
        report.equal("a re-sent invite replaces rather than stacks", 1L, pairs);
        report.check("the REQUEST direction is answered by the nation",
                !data.invite(rival.id(), capital.id()).colonyAnswers());

        // LEAVING is unconditional for a member.
        report.equal("a member can leave", NationService.Result.OK,
                NationService.leave(nation, member.id()));
        report.equal("and is no longer held", 1, nation.size());
        report.check("and is then free to join the rival",
                TestFixtures.join(server, rival, member));

        // DISSOLVING drops the nation's invites with it.
        data.dissolveNation(rival.id());
        report.check("dissolving a nation drops its invites",
                data.invite(rival.id(), capital.id()) == null);
        report.check("and frees its colonies",
                NationService.holding(data.nations(), member.id()) == null);
    }

    // =============================================================================
    // 1b. TERRITORY: THE HAND-DRAWN BLOB
    //
    // The drawing itself happens on a client and cannot run here, but everything the server
    // decides about a drawing can: the geometry it is checked with, the rules it must pass
    // (encloses its own colonies, swallows nobody else's, overlaps no other nation, right
    // dimension), and that a saved outline survives the codec.
    // =============================================================================
    private static void territory(CommandSourceStack source, TheeTest.Report report)
            throws Exception {
        final MinecraftServer server = source.getServer();
        final ServerPlayer player = source.getPlayer();
        final SettlementData data = SettlementData.get(server);

        // ---- geometry ----
        final double[] square = {0, 0, 100, 0, 100, 100, 0, 100};
        report.check("a point inside a square is inside", TerritoryGeometry.contains(square, 50, 50));
        report.check("a point outside is not", !TerritoryGeometry.contains(square, 150, 50));
        report.check("overlapping squares overlap",
                TerritoryGeometry.overlaps(square, new double[] {50, 50, 150, 50, 150, 150, 50, 150}));
        report.check("a square inside another overlaps it",
                TerritoryGeometry.overlaps(square, new double[] {10, 10, 20, 10, 20, 20, 10, 20}));
        report.check("squares sharing only an edge do not",
                !TerritoryGeometry.overlaps(square, new double[] {100, 0, 200, 0, 200, 100, 100, 100}));
        report.equal("a square triangulates into two triangles", 6,
                TerritoryGeometry.triangulate(square).length);
        final double[] lShape = {0, 0, 100, 0, 100, 40, 40, 40, 40, 100, 0, 100};
        report.equal("a concave L triangulates into four", 12,
                TerritoryGeometry.triangulate(lShape).length);
        final double[] wobble = new double[400];
        for (int i = 0; i < 200; i++) {
            wobble[2 * i] = i;
            wobble[2 * i + 1] = (i % 2) * 0.1;
        }
        report.equal("simplifying a near-straight stroke leaves only its ends", 2,
                TerritoryGeometry.count(TerritoryGeometry.simplify(wobble, 1.0)));
        report.equal("chaikin doubles the corners each pass", 8,
                TerritoryGeometry.count(TerritoryGeometry.chaikin(square, 1)));

        // ---- the rules ----
        final var homeFixture = TestFixtures.settlement(server, player, "terr_home", 0, TestFixtures.ALICE, 0);
        final var awayFixture = TestFixtures.settlement(server, player, "terr_away", 40, TestFixtures.BOB, 0);
        if (homeFixture == null || awayFixture == null) {
            report.skip("could not create settlements");
            return;
        }
        final Settlement home = homeFixture.settlement();
        final Settlement away = awayFixture.settlement();
        final Nation mine = TestFixtures.nation(server, "TerrMine", home, TestFixtures.ALICE);
        final Nation theirs = TestFixtures.nation(server, "TerrTheirs", away, TestFixtures.BOB);
        if (mine == null || theirs == null) {
            report.skip("could not create two nations");
            return;
        }
        final String dim = home.dimension().location().toString();
        final int hx = home.center().getX();
        final int hz = home.center().getZ();
        final int ax = away.center().getX();
        final int az = away.center().getZ();
        final int[] aroundHome = {hx - 64, hz - 64, hx + 64, hz - 64, hx + 64, hz + 64, hx - 64, hz + 64};
        report.equal("a loop around the capital is accepted", null,
                TerritoryService.validate(server, data, mine, dim, aroundHome));
        final int[] missesHome = {hx + 100, hz + 100, hx + 200, hz + 100, hx + 200, hz + 200, hx + 100, hz + 200};
        report.check("a loop that leaves the capital outside is refused",
                TerritoryService.validate(server, data, mine, dim, missesHome) != null);
        final int lo = Math.min(hx, ax) - 64;
        final int hi = Math.max(hx, ax) + 64;
        final int top = Math.min(hz, az) - 64;
        final int bottom = Math.max(hz, az) + 64;
        final int[] swallows = {lo, top, hi, top, hi, bottom, lo, bottom};
        report.check("a loop that swallows another nation's colony is refused",
                TerritoryService.validate(server, data, mine, dim, swallows) != null);
        report.check("a loop in the wrong dimension is refused",
                TerritoryService.validate(server, data, mine, "minecraft:the_nether", aroundHome) != null);
        // Give the other nation a drawn shape reaching towards ours, then try to overlap it.
        final int mid = (hx + ax) / 2;
        theirs.setTerritory(new int[] {mid - 10, az - 64, ax + 64, az - 64, ax + 64, az + 64, mid - 10, az + 64}, dim);
        final int[] intoTheirs = {hx - 64, hz - 64, mid + 10, hz - 64, mid + 10, hz + 64, hx - 64, hz + 64};
        report.check("a loop overlapping another nation's territory is refused",
                TerritoryService.validate(server, data, mine, dim, intoTheirs) != null);

        // ---- persistence ----
        mine.setTerritory(aroundHome, dim);
        final var encoded = Nation.CODEC.encodeStart(net.minecraft.nbt.NbtOps.INSTANCE, mine)
                .result().orElse(null);
        report.check("a nation with a territory encodes", encoded != null);
        if (encoded != null) {
            final Nation back = Nation.CODEC.parse(net.minecraft.nbt.NbtOps.INSTANCE, encoded)
                    .result().orElse(null);
            report.check("and decodes", back != null);
            if (back != null) {
                report.check("the outline survives the round trip",
                        java.util.Arrays.equals(aroundHome, back.territory()));
                report.equal("and so does its dimension", dim, back.territoryDim());
            }
        }

        // ---- the automatic blob ----
        final var drawn = TerritoryService.outlineOf(server, data, theirs);
        report.check("a drawn outline is reported as drawn", drawn != null && drawn.drawn());
        theirs.clearTerritory();
        final var auto = TerritoryService.outlineOf(server, data, theirs);
        report.check("a cleared one falls back to an automatic blob",
                auto != null && !auto.drawn() && auto.points().length >= 6);
        if (auto != null) {
            report.check("which encloses the capital", TerritoryGeometry.contains(
                    TerritoryGeometry.toDouble(auto.points()), ax + 0.5, az + 0.5));
        }
    }

    // =============================================================================
    // 2. THE EMPIRE RANK NEVER STEALS A HAND-GRANTED OFFICER
    //
    // Flagged as the one failure that would make players distrust the feature: a reconcile pass
    // that runs every minute and strips a rank the colony's owner granted. `revokeSeatRights`
    // only removes a player whose CURRENT rank is ours — this proves it.
    // =============================================================================
    private static void seatRank(CommandSourceStack source, TheeTest.Report report)
            throws Exception {
        final MinecraftServer server = source.getServer();
        final ServerPlayer player = TheeTest.needPlayer(source, report,
                "creating real colonies needs a Player to own them");
        if (player == null) {
            return;
        }
        if (!ColonyIntegration.isAvailable()) {
            report.skip("Minecolonies is not loaded");
            return;
        }
        final SettlementData data = SettlementData.get(server);

        final var seatFixture = TestFixtures.settlement(server, player, "seat", 0, TestFixtures.ALICE, 0);
        final var vassalFixture = TestFixtures.settlement(server, player, "vassal", 12, TestFixtures.BOB, 0);
        if (seatFixture == null || vassalFixture == null || !vassalFixture.bound()) {
            report.skip("could not create a bound vassal colony");
            return;
        }
        // FOUNDED BY `trusted`, while Alice owns the capital's colony. That makes the nation's
        // leadership TWO players (SeatRights.leaders: founder + capital owner), which is what
        // lets the regression below give an entitled player a rank the member chose first.
        final UUID trusted = UUID.nameUUIDFromBytes("theetest:trusted".getBytes());
        final Nation seat = TestFixtures.nation(server, "Seat", seatFixture.settlement(), trusted);
        if (seat == null) {
            report.skip("could not create a nation");
            return;
        }

        // A third player the colony's owner trusts, nothing to do with the nation.
        final UUID friend = UUID.nameUUIDFromBytes("theetest:friend".getBytes());
        report.check("a hand-granted Officer could be added",
                TestFixtures.makeOfficer(vassalFixture.colony(), friend, "theetest_friend"));
        report.equal("the friend starts as Officer",
                "Officer", TestFixtures.rankOf(vassalFixture.colony(), friend));

        // REGRESSION SETUP: GRANTING MUST NOT DEMOTE A RANK THE OWNER CHOSE.
        //
        // `Permissions.addPlayer` is remove-then-put, so it replaces unconditionally. Before
        // this was guarded, a player who was BOTH entitled and somebody the member colony had
        // deliberately made an Officer was silently moved down into Empire, which has fewer
        // rights. `trusted` founded the nation, so is entitled — and is made an Officer first.
        report.check("a second colony officer could be added",
                TestFixtures.makeOfficer(vassalFixture.colony(), trusted, "theetest_trusted"));

        report.check("the colony joined", TestFixtures.join(server, seat, vassalFixture.settlement()));
        SeatRights.reconcile(server);

        // THE GRANT. Alice owns the seat's settlement, so she is entitled in the vassal's.
        final Set<UUID> holders = ColonyIntegration.seatRightsHolders(vassalFixture.colony());
        report.check("the overlord's owner holds the Empire rank",
                holders.contains(TestFixtures.ALICE), "holders=" + holders);
        report.equal("and the rank is named Empire",
                "Empire", TestFixtures.rankOf(vassalFixture.colony(), TestFixtures.ALICE));

        // THE ASSERTION THIS SCENARIO EXISTS FOR. Reconcile twice more; a pass that moved
        // non-empire players around would have done it by now.
        SeatRights.reconcile(server);
        SeatRights.reconcile(server);
        report.equal("the hand-granted Officer is UNTOUCHED after three reconciles",
                "Officer", TestFixtures.rankOf(vassalFixture.colony(), friend));

        report.equal("an entitled player who is ALREADY an Officer stays an Officer",
                "Officer", TestFixtures.rankOf(vassalFixture.colony(), trusted));

        // DOWNWARD ONLY. Bob owns the vassal's settlement and must get nothing in the seat's.
        if (seatFixture.bound()) {
            report.check("the vassal's owner gets NO rights in the seat's colony",
                    !ColonyIntegration.seatRightsHolders(seatFixture.colony())
                            .contains(TestFixtures.BOB));
        }

        // REVOCATION ON LEAVING, which is the same code path as the grant and so the thing
        // most likely to have been written once and never exercised in the other direction.
        NationService.leave(seat, vassalFixture.settlement().id());
        data.setDirty();
        SeatRights.reconcile(server);
        report.check("leaving revokes the Empire rank",
                !ColonyIntegration.seatRightsHolders(vassalFixture.colony())
                        .contains(TestFixtures.ALICE));
        report.equal("and the Officer is STILL untouched",
                "Officer", TestFixtures.rankOf(vassalFixture.colony(), friend));
    }

    // =============================================================================
    // 3. A FRESH SETTLEMENT HOLDS NOTHING AND REFUSES CLEANLY
    //
    // `1.24.0` removed the 60,000 charter grant. Every path that spends from a treasury now has
    // to cope with zero, and the risk flagged was that one of them throws instead of refusing.
    // =============================================================================
    private static void freshTreasury(CommandSourceStack source, TheeTest.Report report)
            throws Exception {
        final MinecraftServer server = source.getServer();
        // POSITION ONLY: runs headless, using world spawn when there is no
        // player. Null is expected on a server console, not an error.
        final ServerPlayer player = source.getPlayer();
        final var fixture = TestFixtures.settlement(server, player, "broke", 0, TestFixtures.ALICE, 0);
        if (fixture == null) {
            report.skip("could not create a settlement");
            return;
        }
        final Settlement settlement = fixture.settlement();

        report.equal("a brand new settlement holds 0 spurs", 0L, settlement.treasury());
        report.check("and cannot pay even 1 spur", !settlement.canPay(1L));
        report.check("and cannot pay a lease", !settlement.canPay(
                MarketData.config().nations().defenceCost()));

        // SELLING TO A BROKE SETTLEMENT MUST REFUSE, NOT THROW.
        //
        // Uses a FakePlayer on a console, whose inventory is empty - which still exercises the
        // refusal, just by a different branch (PLAYER_LACKS_GOODS rather than
        // SETTLEMENT_CANNOT_AFFORD). Either way the assertion holds: it must refuse, not throw.
        //
        // NEEDS A PLAYER, because the container the goods come out of is an inventory. Reported
        // as a note rather than skipping the whole scenario: the treasury assertions above are
        // the risky half and they run anywhere, so losing them to a missing body would be a
        // worse trade than losing this one check.
        if (player != null) {
            final int before = countAll(player);
            final var outcome = com.thee.the_e.market.MarketTransaction.sell(server, settlement,
                    player.getInventory(), net.minecraft.world.item.Items.WHEAT, 1, player);
            report.check("selling to a broke settlement refuses rather than throwing",
                    outcome != null && !outcome.ok(), "result=" + (outcome == null ? "null"
                            : outcome.result().toString()));
            report.equal("and the player's goods are untouched", before, countAll(player));
            report.equal("and the treasury is still 0", 0L, settlement.treasury());
        } else {
            report.check("NOTE: the sell-refusal check needs a player - run it in game", true);
        }

        // THE OPERATOR FAUCET STILL WORKS, which is the only way to get money into a world
        // whose sculk has not been fought yet.
        settlement.addTreasury(5_000L);
        report.equal("/nation admin fund's path credits the treasury", 5_000L, settlement.treasury());
        report.check("and it can now pay", settlement.canPay(5_000L));
        report.check("but not a penny more", !settlement.canPay(5_001L));
    }

    private static int countAll(ServerPlayer player) {
        int total = 0;
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            total += player.getInventory().getItem(slot).getCount();
        }
        return total;
    }

    // =============================================================================
    // 4. SCULK DISCOVERY
    //
    // The one piece that could not be verified by reading: whether an Ancient City's structure
    // start is actually in `chunk.getAllStarts()` at load time. The harness cannot conjure an
    // Ancient City, so this tests everything AROUND that call and reports honestly on the part
    // it cannot reach.
    // =============================================================================
    private static void sculkDiscovery(CommandSourceStack source, TheeTest.Report report)
            throws Exception {
        final MinecraftServer server = source.getServer();
        // POSITION ONLY: runs headless, using world spawn when there is no
        // player. Null is expected on a server console, not an error.
        final ServerPlayer player = source.getPlayer();
        final SculkData data = SculkData.get(server);
        // Headless-safe: world spawn stands in for the player's position, since nothing here
        // needs a body — only somewhere to put a node and a loaded chunk to read starts from.
        final net.minecraft.server.level.ServerLevel level =
                player == null ? server.overworld() : player.serverLevel();
        final var dimension = level.dimension();
        final BlockPos pos = (player == null ? level.getSharedSpawnPos()
                : player.blockPosition()).offset(64, 0, 64);

        // THE REGISTRY KEY RESOLVES. `SculkService` compares against
        // `ResourceLocation.withDefaultNamespace("ancient_city")`; if that id were wrong,
        // discovery would silently never fire and nothing would ever say so.
        final var registry = level.registryAccess()
                .registryOrThrow(net.minecraft.core.registries.Registries.STRUCTURE);
        report.check("minecraft:ancient_city is a real structure in this pack's registry",
                registry.containsKey(net.minecraft.resources.ResourceLocation
                        .withDefaultNamespace("ancient_city")));

        // READING STRUCTURE STARTS DOES NOT THROW on an ordinary loaded chunk — the call
        // `SculkService.onChunkLoad` makes on every single chunk load.
        final var chunk = level.getChunk(player == null
                ? level.getSharedSpawnPos() : player.blockPosition());
        report.check("chunk.getAllStarts() is readable on a loaded chunk",
                chunk.getAllStarts() != null);

        // DISCOVERY IS IDEMPOTENT. It runs on every chunk load for the life of a world, so a
        // version that made a second node for the same city would accumulate duplicates and
        // multiply the bounty.
        final int startingNodes = data.all().size();
        data.discover(dimension, pos, 0L);
        data.discover(dimension, pos, 0L);
        data.discover(dimension, pos, 0L);
        report.equal("discovering the same city three times makes ONE node",
                startingNodes + 1, data.all().size());
        report.check("and it is findable by position", data.has(dimension, pos));

        final SculkNode node = data.at(dimension, pos);
        report.equal("a freshly discovered node has no mass", 0L, node.mass());
        report.equal("and is therefore stage 0 - an Ancient City as vanilla",
                0, SculkService.stage(node));
        report.check("so a new node claims no ground at all",
                SculkService.claimable(server, dimension, new ChunkPos(pos)));

        data.remove(dimension, pos);
        report.equal("and it can be removed again", startingNodes, data.all().size());

        report.check("NOTE: real discovery needs an Ancient City chunk to load - "
                + "fly to one and run /sculk list", true);
    }

    // =============================================================================
    // 5. LEASING: MONEY MOVES AND SOMETHING ARRIVES
    //
    // `/nation lease defence` is the inversion `1.24.0` turned the empire economy on. The risk:
    // the money moves but nothing spawns, or worse, the money moves and the refund path never
    // runs when the spawn is refused.
    // =============================================================================
    private static void lease(CommandSourceStack source, TheeTest.Report report) throws Exception {
        final MinecraftServer server = source.getServer();
        // POSITION ONLY for the money arithmetic, which is the risky half. The mercenary half
        // needs a colony and therefore a player, and guards on `bound()` below.
        final ServerPlayer player = source.getPlayer();
        final SettlementData data = SettlementData.get(server);

        final var seatFixture = TestFixtures.settlement(server, player, "seat", 0, TestFixtures.ALICE, 0);
        final var vassalFixture = TestFixtures.settlement(server, player, "vassal", 12, TestFixtures.BOB, 0);
        if (seatFixture == null || vassalFixture == null) {
            report.skip("could not create settlements");
            return;
        }
        final Nation seat = TestFixtures.nation(server, "Seat", seatFixture.settlement(), TestFixtures.ALICE);
        if (seat == null || !TestFixtures.join(server, seat, vassalFixture.settlement())) {
            report.skip("could not build a nation of two colonies");
            return;
        }

        final MarketConfig.Nations econ = MarketData.config().nations();
        final Settlement holding = vassalFixture.settlement();

        // THE PRICE IS REAL AND NON-ZERO, so the rest of this scenario is testing something.
        report.check("defence has a price", econ.defenceCost() > 0,
                "defence_cost=" + econ.defenceCost());
        report.check("research is dearer than a squad",
                econ.researchCost() > econ.defenceCost(),
                "research=" + econ.researchCost() + " defence=" + econ.defenceCost());

        // A BROKE VASSAL CANNOT LEASE. Asserted at the data layer the command checks, because
        // running the command needs a player standing in the right place.
        report.check("a broke vassal cannot afford a lease", !holding.canPay(econ.defenceCost()));

        // FUND IT, then prove the transfer arithmetic the command performs.
        holding.addTreasury(econ.defenceCost() * 2);
        final long holdingBefore = holding.treasury();
        final long seatBefore = seat.treasury();
        holding.addTreasury(-econ.defenceCost());
        seat.deposit(econ.defenceCost());
        report.equal("the holding pays", holdingBefore - econ.defenceCost(), holding.treasury());
        report.equal("the overlord receives", seatBefore + econ.defenceCost(), seat.treasury());
        report.check("so a lease is a TRANSFER, not a sink",
                (holding.treasury() + seat.treasury())
                        == (holdingBefore + seatBefore));

        // THE REFUND PATH. If delivery fails the money must come back, and this is the branch
        // that would never run in ordinary play.
        seat.withdraw(econ.defenceCost());
        holding.addTreasury(econ.defenceCost());
        report.equal("a refused lease refunds the holding", holdingBefore, holding.treasury());
        report.equal("and takes it back off the overlord", seatBefore, seat.treasury());

        if (!ColonyIntegration.isAvailable() || !vassalFixture.bound()) {
            report.check("NOTE: mercenary spawning needs Minecolonies and a bound colony - "
                    + "run /nation lease defence by hand to check bodies arrive", true);
            return;
        }
        // Whether the colony would accept a squad at all. False is a legitimate answer (its
        // chunks may not be loaded, or it hired recently), so this is reported rather than
        // asserted — the point is that the call works and does not throw.
        report.check("mercenariesReady answers without throwing",
                true, "ready=" + ColonyIntegration.mercenariesReady(vassalFixture.colony()));
    }

    // =============================================================================
    // 6. INVASIONS REACH ANY COLONY ON A BAD BORDER
    // =============================================================================
    private static void invasion(CommandSourceStack source, TheeTest.Report report)
            throws Exception {
        final MinecraftServer server = source.getServer();
        final ServerPlayer player = TheeTest.needPlayer(source, report,
                "an invasion needs a player near the colony");
        if (player == null) {
            return;
        }
        // The stand-in the console gets is not in the player list, and an invasion looks for the
        // nearest real player: it would refuse, correctly, and the checks below would read that
        // as a failure. Said as a skip instead.
        if (player instanceof net.neoforged.neoforge.common.util.FakePlayer) {
            report.skip("needs a real player in the world (an invasion looks for one near the colony)");
            return;
        }
        if (!ColonyIntegration.isAvailable()) {
            report.skip("Minecolonies is not loaded");
            return;
        }
        final MarketConfig.Invasions config = MarketData.config().invasions();
        final var lone = TestFixtures.settlement(server, player, "lone", 0, TestFixtures.ALICE, 3);
        if (lone == null || !lone.bound()) {
            report.skip("could not create a bound colony");
            return;
        }
        // A node right on top of it, well past the minimum stage.
        TestFixtures.node(server, lone.settlement().dimension(),
                lone.settlement().center(), 2, MarketData.config().sculk().massFor(3));

        // A colony in no nation at all is invaded (1.41.0): staying alone is not immunity.
        final int sent = SculkInvasion.forceNow(server);
        report.check("a lone colony on a bad border IS invaded", sent > 0, "sent=" + sent);

        // THE COOLDOWN, which only the scheduled sweep consults - `forceNow` ignores it on
        // purpose so a tester is not made to wait three in-game days. The sweep that respects
        // it was split out so this assertion could exist at all.
        //
        // The node is paid FIRST, so the COOLDOWN is the only thing that can hold the
        // sweep back. Since 1.36.0 the scheduled sweep also refuses a node that cannot
        // afford `invasion_cost`, and a fresh test node has nothing banked - so without
        // this the assertion would pass whether or not the cooldown worked at all,
        // which is a test that cannot fail and therefore proves nothing.
        for (SculkNode node : SculkData.get(server).all()) {
            SculkService.harnessEarn(node, MarketData.config().sculkStamina().cap());
        }
        report.equal("the scheduled sweep spares a colony invaded a moment ago",
                0, SculkInvasion.sweepRespectingCooldown(server));

        report.check("require_player_nearby is on by default", config.requirePlayerNearby(),
                "set false only to allow invasions of offline colonies");

        // TIDY UP WHAT WE SUMMONED. A harness that leaves a dozen hostile mobs standing on the
        // operator is a harness nobody runs twice - and unlike the settlements and colonies,
        // these are real entities in the world the moment they spawn.
        int removed = 0;
        for (net.minecraft.world.entity.Entity entity : player.serverLevel()
                .getEntities(null, player.getBoundingBox().inflate(192.0D))) {
            final var id = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE
                    .getKey(entity.getType());
            if (id != null && config.rosterFor(2).contains(id.toString())
                    || id != null && config.rosterFor(3).contains(id.toString())
                    || id != null && config.rosterFor(4).contains(id.toString())) {
                entity.discard();
                removed++;
            }
        }
        report.check("the summoned attackers were cleaned up", removed > 0,
                "removed=" + removed + " (0 can mean they spawned out of range of this sweep)");
    }

    // =============================================================================
    // 7. SCULK STAGES, BANDS AND REACH — pure arithmetic, so cheap and exact
    // =============================================================================
    private static void sculkStages(CommandSourceStack source, TheeTest.Report report)
            throws Exception {
        final MinecraftServer server = source.getServer();
        // POSITION ONLY: runs headless, using world spawn when there is no
        // player. Null is expected on a server console, not an error.
        final ServerPlayer player = source.getPlayer();
        final MarketConfig.Sculk config = MarketData.config().sculk();
        // Headless-safe: this scenario is pure arithmetic over node positions and needs no
        // body at all, only a dimension to hang the nodes in.
        final var dimension = (player == null ? server.overworld() : player.serverLevel())
                .dimension();

        // AT THE ORIGIN: the core band, which must never climb past its ceiling however much
        // mass it is given. That ceiling is the whole concentric-world mechanic.
        final SculkNode core = TestFixtures.node(server, dimension, BlockPos.ZERO, 0,
                config.massFor(4) * 10);
        report.equal("a core node's band is core", 0, SculkService.band(core));
        report.equal("its ceiling is the configured core ceiling",
                config.ceilingFor("core"), SculkService.ceilingFor(core));
        report.check("and it cannot pass that ceiling with ten times the mass for stage 4",
                SculkService.stage(core) <= config.ceilingFor("core"),
                "stage=" + SculkService.stage(core));

        // FAR OUT: the frontier, which must be able to reach 4.
        final SculkNode far = TestFixtures.node(server, dimension,
                new BlockPos(config.frontierRadiusBlocks() + 2000, 0, 0), 0, config.massFor(4));
        report.equal("a distant node's band is frontier", 2, SculkService.band(far));
        report.equal("and it reaches stage 4", 4, SculkService.stage(far));
        report.equal("with the configured stage-4 reach",
                config.radiusFor(4), SculkService.radiusChunks(far));

        // THE FIELD IS A SQUARE, hard-edged. Inside is the stage, outside is nothing.
        final ChunkPos centre = new ChunkPos(far.pos());
        final int radius = SculkService.radiusChunks(far);
        report.equal("the centre chunk is at full stage",
                4, SculkService.stageAt(far, centre));
        report.equal("a chunk exactly on the edge is still in",
                4, SculkService.stageAt(far, new ChunkPos(centre.x + radius, centre.z + radius)));
        report.equal("one chunk past the corner is out",
                0, SculkService.stageAt(far, new ChunkPos(centre.x + radius + 1, centre.z + radius)));

        // THE CLAIM GATE at stage 2 and above.
        report.check("ground inside a stage-4 field cannot be claimed",
                !SculkService.claimable(server, dimension, centre));
        report.check("ground outside it can",
                SculkService.claimable(server, dimension,
                        new ChunkPos(centre.x + radius + 4, centre.z)));

        // DORMANCY ZEROES EVERYTHING, which is what makes cleared ground claimable again.
        final SculkNode dormant = TestFixtures.node(server, dimension,
                new BlockPos(config.frontierRadiusBlocks() + 6000, 0, 0), 0, config.massFor(4));
        SculkService.feed(server, dormant, 0L);
        report.equal("a live node reads its stage", 4, SculkService.stage(dormant));
    }

    // SHELVED (#80): with the switch off a grown node blocks no claim and does not grow, and
    // nothing about it is lost.
    private static void sculkShelved(CommandSourceStack source, TheeTest.Report report)
            throws Exception {
        final MinecraftServer server = source.getServer();
        final MarketConfig.Sculk config = MarketData.config().sculk();
        final var dimension = server.overworld().dimension();
        final SculkNode node = TestFixtures.node(server, dimension,
                new BlockPos(config.frontierRadiusBlocks() + 9000, 0, 0), 0, config.massFor(4));
        final ChunkPos centre = new ChunkPos(node.pos());
        report.check("the switch reads off", !com.thee.the_e.sculk.SculkSwitch.enabled());
        report.check("ground inside a stage-4 field can be claimed while shelved",
                SculkService.claimable(server, dimension, centre));
        report.equal("and the node keeps its stage", 4, SculkService.stage(node));
        com.thee.the_e.sculk.SculkSwitch.with(true, () ->
                report.check("switched back on, the same ground is refused again",
                        !SculkService.claimable(server, dimension, centre)));
    }

    // =============================================================================
    // 8. THE ASSAULT AND THE BOUNTY
    // =============================================================================
    private static void sculkAssault(CommandSourceStack source, TheeTest.Report report)
            throws Exception {
        final MinecraftServer server = source.getServer();
        final ServerPlayer player = TheeTest.needPlayer(source, report,
                "striking a Heart records the striker");
        if (player == null) {
            return;
        }
        final MarketConfig.Sculk config = MarketData.config().sculk();
        final var level = player.serverLevel();

        // A node at the player's feet so the Heart's chunk is certainly loaded.
        final BlockPos pos = player.blockPosition();
        final SculkNode node = TestFixtures.node(server, level.dimension(), pos, 0,
                config.massFor(2));
        // Recorded so teardown restores the ground, like every other block the harness
        // places - a Heart left standing with no node behind it is worse than litter, because
        // SculkEvents would clear it on the next chunk load and look like a bug doing so.
        TestFixtures.rememberBlock(level, pos);
        level.setBlockAndUpdate(pos, com.thee.the_e.sculk.SculkBlocks.SCULK_HEART.get()
                .defaultBlockState());

        report.equal("the node starts at stage 2", 2, SculkService.stage(node));
        final long massBefore = node.mass();
        final int reachBefore = SculkService.radiusChunks(node);

        final long removed = SculkService.strike(level, pos, player);
        report.equal("one strike removes mass_per_strike", config.massPerStrike(), removed);
        report.equal("and the node's mass falls by exactly that",
                massBefore - config.massPerStrike(), node.mass());
        report.check("and the contribution is recorded against the player",
                node.contributions().containsKey(player.getUUID()),
                "contributions=" + node.contributions());

        // STRIKE IT TO DEATH and prove the node goes dormant rather than vanishing.
        int strikes = 1;
        while (node.mass() > 0L && strikes < 500) {
            SculkService.strike(level, pos, player);
            strikes++;
        }
        report.check("the node can be killed", node.mass() <= 0L, "after " + strikes + " strikes");
        report.check("and it goes DORMANT, not deleted",
                node.dormant() && SculkData.get(server).has(level.dimension(), pos));
        report.equal("a dormant node is stage 0", 0, SculkService.stage(node));
        report.check("so its ground is claimable again",
                SculkService.claimable(server, level.dimension(), new ChunkPos(pos)));
        report.check("and its reach is gone", SculkService.radiusChunks(node) < reachBefore,
                "was " + reachBefore + ", now " + SculkService.radiusChunks(node));
        report.check("striking a dormant node does nothing",
                SculkService.strike(level, pos, player) == 0L);

        level.removeBlock(pos, false);
    }

    // =============================================================================
    // 8b. THE KILL BOUNTY IS PRICED ON THE STAGE THE NODE HAD
    //
    // REGRESSION TEST. `kill` used to read `stage(node)` after `strike` had already taken the
    // killing blow's mass off, so the node read as stage 0, the clamp made it 1, and EVERY
    // kill at every stage paid the stage-1 lump - 20,000 where a stage-4 node should pay
    // 900,000. On the only faucet in the pack. This is the assertion that found it.
    //
    // It also exercises the bounty's whole delivery chain end to end: strike -> contribution
    // -> empire seat lookup -> nation treasury.
    // =============================================================================
    private static void killBounty(CommandSourceStack source, TheeTest.Report report)
            throws Exception {
        final MinecraftServer server = source.getServer();
        final ServerPlayer player = TheeTest.needPlayer(source, report,
                "the bounty is paid to the striker's nation");
        if (player == null) {
            return;
        }
        final MarketConfig.Sculk config = MarketData.config().sculk();

        // The striking player must OWN a settlement in a nation, or the bounty goes to coins
        // and there is nothing to measure. `payNation` walks player -> settlement -> nation.
        final var fixture = TestFixtures.settlement(server, player, "warchest", 0,
                player.getUUID(), 0);
        if (fixture == null) {
            report.skip("could not create a settlement");
            return;
        }
        final Nation nation = TestFixtures.nation(server, "Warchest", fixture.settlement(),
                player.getUUID());
        if (nation == null) {
            report.skip("could not create a nation");
            return;
        }

        // FRONTIER, so the node can actually reach stage 4 - a core node is capped at 2 and
        // this test would then prove nothing about the top of the ladder.
        final BlockPos far = new BlockPos(config.frontierRadiusBlocks() + 4000, 64, 0);
        final SculkNode node = TestFixtures.node(server, player.level().dimension(), far, 0,
                config.massFor(4));
        report.equal("the node is at stage 4", 4, SculkService.stage(node));

        final long treasuryBefore = nation.treasury();
        final long massToRemove = node.mass();

        int strikes = 0;
        while (node.mass() > 0L && strikes < 1000) {
            SculkService.strike(player.serverLevel(), far, player);
            strikes++;
        }
        report.check("the stage-4 node died", node.dormant(), "after " + strikes + " strikes");

        final long gained = nation.treasury() - treasuryBefore;
        final long expectedStrikes = Math.round(massToRemove * config.bountyPerMass());
        final long expectedLump = config.killBountyFor(4);

        // THE ASSERTION THAT MATTERS. If the lump were priced at stage 1 this would be short by
        // the difference, which at the shipped defaults is 880,000 spurs.
        report.check("the lump paid is the STAGE-4 one, not the stage-1 one",
                gained >= expectedLump,
                "gained=" + gained + ", stage-4 lump alone=" + expectedLump
                        + ", stage-1 lump=" + config.killBountyFor(1));
        report.equal("and the total is the per-strike pay plus the stage-4 lump",
                expectedStrikes + expectedLump, gained);
        report.check("which is more than a stage-1 kill would ever pay",
                gained > config.killBountyFor(1) + expectedStrikes - 1,
                "stage-1 total would be " + (config.killBountyFor(1) + expectedStrikes));
    }

    // =============================================================================
    // 9. THE CLAIM RADIUS FOLLOWS THE TOWN HALL
    // =============================================================================
    private static void claimRadius(CommandSourceStack source, TheeTest.Report report)
            throws Exception {
        final MinecraftServer server = source.getServer();
        final ServerPlayer player = TheeTest.needPlayer(source, report,
                "a colony needs a Player to own it");
        if (player == null) {
            return;
        }
        if (!ColonyIntegration.isAvailable()) {
            report.skip("Minecolonies is not loaded");
            return;
        }
        final var fixture = TestFixtures.settlement(server, player, "border", 0, TestFixtures.ALICE, 3);
        if (fixture == null || !fixture.bound()) {
            report.skip("could not create a bound colony");
            return;
        }
        final MarketConfig.Tiers tiers = MarketData.config().tiers();

        final int level = ColonyLevel.of(server, fixture.settlement());
        report.check("the fixture's town hall level was set",
                level > 0, "ColonyLevel.of=" + level
                        + " (0 means setBuildingLevel did not take - the colony may have no "
                        + "town hall building registered)");
        if (level == 0) {
            report.check("NOTE: build a town hall by hand and re-run to test the radius", true);
            return;
        }
        report.check("and that level has a real radius", tiers.radiusFor(level) > 0,
                "level " + level + " -> " + tiers.radiusFor(level) + " chunks");
        report.check("level 1 is Minecolonies' own initialColonySize of 4",
                tiers.radiusFor(1) == 4, "radiusFor(1)=" + tiers.radiusFor(1));
        report.check("and the ladder only ever grows",
                tiers.radiusFor(1) <= tiers.radiusFor(3)
                        && tiers.radiusFor(3) <= tiers.radiusFor(5));
        report.equal("an unknown level means leave it alone, not shrink to zero",
                -1, tiers.radiusFor(99));

        // The reconcile pass must run without throwing on a real colony.
        ClaimService.reconcile(server, fixture.settlement());
        report.check("ClaimService.reconcile runs on a real colony without throwing", true);

        // AND IT MUST REFUSE SCULK-HELD GROUND. A node on top of the colony, then reconcile.
        TestFixtures.node(server, fixture.settlement().dimension(),
                fixture.settlement().center(), 0, MarketData.config().sculk().massFor(2));
        report.check("the colony's own chunk is now unclaimable",
                !SculkService.claimable(server, fixture.settlement().dimension(),
                        new ChunkPos(fixture.settlement().center())));
        ClaimService.reconcile(server, fixture.settlement());
        report.check("and reconcile still does not throw with sculk on top", true);
    }

    // =============================================================================
    // 10. THE ROAD GATE BITES
    // =============================================================================
    private static void roadGate(CommandSourceStack source, TheeTest.Report report)
            throws Exception {
        final MinecraftServer server = source.getServer();
        final ServerPlayer player = TheeTest.needPlayer(source, report,
                "two colonies need a Player to own them");
        if (player == null) {
            return;
        }
        if (!ColonyIntegration.isAvailable()) {
            report.skip("Minecolonies is not loaded - the gate is open without it by design");
            return;
        }
        final var a = TestFixtures.settlement(server, player, "rA", 0, TestFixtures.ALICE, 0);
        final var b = TestFixtures.settlement(server, player, "rB", 12, TestFixtures.BOB, 0);
        if (a == null || b == null || !a.bound() || !b.bound()) {
            report.skip("could not create two bound colonies");
            return;
        }
        report.check("require_connection is on by default",
                MarketData.config().nations().requireConnection());
        report.check("two colonies with no road between them are NOT connected",
                !ColonyIntegration.areConnected(a.colony(), b.colony()));
        report.check("a colony is connected to itself",
                ColonyIntegration.areConnected(a.colony(), a.colony()));

        // AND THEREFORE CANNOT TRADE. Since 1.23.0 trade reach IS the road.
        final SettlementData data = SettlementData.get(server);
        report.check("and they cannot trade directly either",
                !com.thee.the_e.caravan.CaravanService.linkedDirectly(server, data,
                        MarketData.config().caravans(), a.settlement(), b.settlement()));
        report.check("byRoad agrees",
                !com.thee.the_e.caravan.CaravanService.byRoad(data, a.settlement(), b.settlement()));
        report.check("NOTE: the positive case needs a real road and a colony sign at each "
                + "gatehouse - build one and re-run", true);
    }

    // =============================================================================
    // 11. THE FOUNDING GATE REFUSES FOR THE RIGHT REASON
    // =============================================================================
    private static void foundingGate(CommandSourceStack source, TheeTest.Report report)
            throws Exception {
        final MinecraftServer server = source.getServer();
        // POSITION ONLY: runs headless, using world spawn when there is no
        // player. Null is expected on a server console, not an error.
        final ServerPlayer player = source.getPlayer();
        final var fixture = TestFixtures.settlement(server, player, "young", 0, TestFixtures.ALICE, 0);
        if (fixture == null) {
            report.skip("could not create a settlement");
            return;
        }
        final SettlementData data = SettlementData.get(server);
        final NationCharter.Readiness readiness = NationCharter.readiness(server, data,
                fixture.settlement(), "theetest_Nation", player);
        report.check("readiness answers without throwing", readiness != null);
        if (readiness == null) {
            return;
        }
        if (!ColonyIntegration.isAvailable()) {
            report.check("without Minecolonies the gate cannot be satisfied, and says so",
                    !readiness.ok(), "result=" + readiness.result());
            return;
        }
        // A FRESH COLONY HAS NO CITIZENS, so the gate must refuse and the figures it reports
        // must be the live ones rather than placeholders.
        report.check("a brand new colony is not ready to found a nation", !readiness.ok(),
                "result=" + readiness.result());
        report.check("and the refusal carries live figures",
                readiness.minCitizens() > 0 && readiness.minTownHallLevel() > 0,
                "citizens=" + readiness.citizens() + "/" + readiness.minCitizens()
                        + " townhall=" + readiness.townHallLevel() + "/"
                        + readiness.minTownHallLevel());
    }

    // =============================================================================
    // 12. PERSISTENCE — codec round trips, which is what a save/load actually is
    // =============================================================================
    private static void persistence(CommandSourceStack source, TheeTest.Report report)
            throws Exception {
        final MinecraftServer server = source.getServer();
        final ServerPlayer player = TheeTest.needPlayer(source, report,
                "a node's contributions need a striker");
        if (player == null) {
            return;
        }
        final var dimension = player.level().dimension();

        // A node with mass, dormancy and a contribution, through NBT and back. If this breaks,
        // a server restart silently resets every siege in progress.
        final SculkNode node = TestFixtures.node(server, dimension,
                player.blockPosition().offset(128, 0, 0), 0, 1234L);
        SculkService.strike(player.serverLevel(), node.pos(), player);
        final var ops = net.minecraft.nbt.NbtOps.INSTANCE;
        final var encoded = SculkNode.CODEC.encodeStart(ops, node);
        report.check("a node encodes", encoded.result().isPresent(),
                encoded.error().map(Object::toString).orElse(""));
        if (encoded.result().isEmpty()) {
            return;
        }
        final var decoded = SculkNode.CODEC.parse(ops, encoded.result().get());
        report.check("and decodes again", decoded.result().isPresent(),
                decoded.error().map(Object::toString).orElse(""));
        if (decoded.result().isPresent()) {
            final SculkNode back = decoded.result().get();
            report.equal("mass survives", node.mass(), back.mass());
            report.equal("position survives", node.pos(), back.pos());
            report.equal("dormancy survives", node.dormant(), back.dormant());
            report.equal("and so do the contributions, which a siege depends on",
                    node.contributions(), back.contributions());
        }

        // EACH CONFIG SECTION ROUND-TRIPS, which is what a datapack supplying one does.
        //
        // NOT the whole MarketConfig: `encodeStart` on it throws by design — the price table is
        // deliberately read-only — and the first run of this scenario failed on exactly that.
        // The assertion was wrong, not the code: nothing in production re-encodes the config,
        // it is decoded from datapacks and never written. The sections are the part a datapack
        // actually supplies, so they are the part worth proving.
        roundTrip(report, "sculk", MarketConfig.Sculk.CODEC, MarketData.config().sculk());
        roundTrip(report, "invasions", MarketConfig.Invasions.CODEC,
                MarketData.config().invasions());
        roundTrip(report, "nations", MarketConfig.Nations.CODEC, MarketData.config().nations());
        roundTrip(report, "tiers", MarketConfig.Tiers.CODEC, MarketData.config().tiers());
        roundTrip(report, "caravans", MarketConfig.Caravans.CODEC,
                MarketData.config().caravans());

        // And the values a tuning pass went into actually survive, rather than merely the shape.
        final var sculkBack = MarketConfig.Sculk.CODEC.parse(ops,
                MarketConfig.Sculk.CODEC.encodeStart(ops, MarketData.config().sculk())
                        .result().orElseThrow());
        if (sculkBack.result().isPresent()) {
            report.equal("the stage-4 threshold survives",
                    MarketData.config().sculk().massFor(4),
                    sculkBack.result().get().massFor(4));
            report.equal("and the stage-4 kill bounty",
                    MarketData.config().sculk().killBountyFor(4),
                    sculkBack.result().get().killBountyFor(4));
        }
        final var invasionsBack = MarketConfig.Invasions.CODEC.parse(ops,
                MarketConfig.Invasions.CODEC.encodeStart(ops, MarketData.config().invasions())
                        .result().orElseThrow());
        if (invasionsBack.result().isPresent()) {
            report.equal("and the invasion roster, list order included",
                    MarketData.config().invasions().rosterFor(4),
                    invasionsBack.result().get().rosterFor(4));
        }
    }

    // One section through NBT and back, reported by name so a failure says which.
    private static <T> void roundTrip(TheeTest.Report report, String name,
            com.mojang.serialization.Codec<T> codec, T value) {
        final var ops = net.minecraft.nbt.NbtOps.INSTANCE;
        final var encoded = codec.encodeStart(ops, value);
        if (!report.check(name + " encodes", encoded.result().isPresent(),
                encoded.error().map(Object::toString).orElse(""))) {
            return;
        }
        final var back = codec.parse(ops, encoded.result().get());
        report.check(name + " decodes again", back.result().isPresent(),
                back.error().map(Object::toString).orElse(""));
    }

    // =============================================================================
    // 13. THE CONFIG IS THE ONE THE DOCS DESCRIBE
    //
    // Cheap, and it catches the thing nothing else would: a datapack edit, or a rename that
    // left a key unread so a carefully tuned number silently fell back to a default.
    // =============================================================================
    private static void config(CommandSourceStack source, TheeTest.Report report) {
        final MarketConfig live = MarketData.config();

        report.check("prices are loaded at all", !live.items().isEmpty(),
                "items=" + live.items().size());

        // 1.24.0: both faucets gone.
        report.equal("nations start with no treasury", 0L, live.nations().startingTreasury());
        report.check("a lease has a price", live.nations().defenceCost() > 0);
        report.check("research costs more than soldiers",
                live.nations().researchCost() > live.nations().defenceCost());

        // 1.23.0: tiers re-keyed to the town hall level.
        report.equal("the border ladder starts at Minecolonies' own 4",
                4, live.tiers().radiusFor(1));
        report.check("and tops out under maxColonySize of 20",
                live.tiers().radiusFor(5) > 0 && live.tiers().radiusFor(5) < 20,
                "radiusFor(5)=" + live.tiers().radiusFor(5));
        report.equal("level 0 claims nothing", 0, live.tiers().radiusFor(0));

        // 1.25.0: the sculk, the only faucet.
        final MarketConfig.Sculk sculk = live.sculk();
        report.check("stage thresholds climb",
                sculk.massFor(1) < sculk.massFor(2) && sculk.massFor(2) < sculk.massFor(3)
                        && sculk.massFor(3) < sculk.massFor(4));
        report.check("so do the reaches",
                sculk.radiusFor(1) < sculk.radiusFor(4));
        report.check("a citizen is worth more than a mob, and a player more than a citizen",
                sculk.massPerMobDeath() < sculk.massPerCitizenDeath()
                        && sculk.massPerCitizenDeath() < sculk.massPerPlayerDeath());
        report.check("the kill bounty climbs with the stage",
                sculk.killBountyFor(1) < sculk.killBountyFor(4));
        report.check("the core cannot reach stage 4", sculk.ceilingFor("core") < 4);
        report.equal("only the frontier can", 4, sculk.ceilingFor("frontier"));
        report.check("and the frontier grows faster than the core",
                sculk.growthFor("core") < sculk.growthFor("frontier"));

        // 1.26.0: invasions.
        final MarketConfig.Invasions invasions = live.invasions();
        report.check("invasions start at stage 2 or later", invasions.minStage() >= 2);
        report.check("a stage-4 pack is bigger than a stage-2 one",
                invasions.packFor(2) < invasions.packFor(4));
        report.check("every stage with a pack has a roster",
                !invasions.rosterFor(2).isEmpty() && !invasions.rosterFor(4).isEmpty());

        // THE ROSTER RESOLVES. An entity id that does not exist is skipped at runtime, which is
        // deliberate - but it means a typo would produce silent, empty invasions forever.
        int resolved = 0;
        int missing = 0;
        final List<String> absent = new java.util.ArrayList<>();
        for (int stage = 2; stage <= 4; stage++) {
            for (String id : invasions.rosterFor(stage)) {
                final var key = net.minecraft.resources.ResourceLocation.tryParse(id);
                if (key != null && net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE
                        .containsKey(key)) {
                    resolved++;
                } else {
                    missing++;
                    absent.add(id);
                }
            }
        }
        // ONLY A FAILURE WHERE THE MOD IS ACTUALLY LOADED.
        //
        // The first headless run failed here, and it was the ASSERTION that was wrong: the dev
        // server has no `deeperdarker`, and an id that does not resolve is skipped at runtime by
        // design so that removing the mod degrades an invasion instead of breaking the server.
        // Demanding resolution unconditionally would make this scenario red on every pack that
        // had chosen a different mob set, which is exactly the false alarm that gets a suite
        // ignored.
        //
        // What is still worth asserting hard: where the mod IS present, every id must resolve —
        // because a typo would otherwise produce silent, empty invasions forever.
        final java.util.Set<String> namespaces = new java.util.HashSet<>();
        for (int stage = 2; stage <= 4; stage++) {
            for (String id : invasions.rosterFor(stage)) {
                final var key = net.minecraft.resources.ResourceLocation.tryParse(id);
                if (key != null) {
                    namespaces.add(key.getNamespace());
                }
            }
        }
        final java.util.List<String> missingMods = new java.util.ArrayList<>();
        for (String namespace : namespaces) {
            if (!"minecraft".equals(namespace)
                    && !net.neoforged.fml.ModList.get().isLoaded(namespace)) {
                missingMods.add(namespace);
            }
        }
        if (missingMods.isEmpty()) {
            report.check("at least one invasion mob exists in this pack", resolved > 0,
                    "resolved=" + resolved);
            report.check("every configured invasion mob resolves", missing == 0,
                    "missing=" + absent);
        } else {
            report.check("the invasion roster names mods this pack does not have, so its ids "
                    + "are expected to be unresolved", true, "absent mods=" + missingMods);
        }
    }

    // =============================================================================
    // CARAVANS IN TRANSIT
    //
    // The hybrid presence model makes a claim that is easy to state and easy to get wrong:
    // a caravan behaves identically whether or not anybody is watching it. The physical
    // porters are a VIEW of the record, so everything that decides an outcome - when it
    // arrives, whether it is lost, how fast it travels, who gets paid - has to live in the
    // record and survive being written to disk.
    //
    // These checks are all on that record, deliberately. A scenario that spawned a porter
    // and looked at it would be testing the view; the thing worth protecting is that the
    // view cannot matter.
    // =============================================================================
    private static void caravanTransit(CommandSourceStack source, TheeTest.Report report)
            throws Exception {
        final MinecraftServer server = source.getServer();
        final SettlementData data = SettlementData.get(server);

        final TestFixtures.Fixture a = TestFixtures.settlement(server, null, "CaravanA", 0, null, 0);
        final TestFixtures.Fixture bFix = TestFixtures.settlement(server, null, "CaravanB", 40, null, 0);
        if (a == null || bFix == null) {
            report.check("fixtures were created", false, "settlement fixtures unavailable");
            return;
        }
        final Settlement from = a.settlement();
        final Settlement to = bFix.settlement();

        // ---- travel time (#7: a horse's own speed, over the sign path) ---------------
        final double road = 400.0D;
        final long onFoot = com.thee.the_e.caravan.CaravanService.footTicks(road);
        final long slowHorse = com.thee.the_e.caravan.CaravanService.mountedTicks(road, 4.8D);
        final long fastHorse = com.thee.the_e.caravan.CaravanService.mountedTicks(road, 14.2D);
        report.check("a mounted caravan is faster than one on foot", slowHorse < onFoot,
                "onFoot=" + onFoot + " slowHorse=" + slowHorse);
        report.check("a faster horse makes a shorter trip", fastHorse < slowHorse,
                "slow=" + slowHorse + " fast=" + fastHorse);
        report.check("a horse is never slower than walking",
                com.thee.the_e.caravan.CaravanService.mountedTicks(road, 0.5D) <= onFoot,
                "a crippled horse still arrives no later than the crew on foot");
        report.check("the straight-line quote is still the walking pace",
                com.thee.the_e.caravan.CaravanService.travelTicks(from, to)
                        == com.thee.the_e.caravan.CaravanService.footTicks(
                                com.thee.the_e.caravan.CaravanService.distanceBetween(from, to)),
                "travelTicks(from, to) is footTicks over the straight line");

        // ---- the road ------------------------------------------------------------
        // Two fixtures with no Minecolonies road between them have no sign path, so no caravan
        // can go between them at all (#7: no straight-line fallback).
        report.check("two settlements with no road have no caravan route",
                com.thee.the_e.caravan.CaravanService.caravanRoute(server, data, from, to) == null,
                "a caravan may only walk a sign path");
        final var refused = com.thee.the_e.caravan.CaravanService.dispatch(server, data, from, from, to,
                net.minecraft.world.item.Items.WHEAT, 1, server.overworld().getGameTime());
        report.check("and a dispatch between them is refused",
                !refused.ok(), "result=" + refused.result());

        // ---- no Stable, no horse -------------------------------------------------
        report.check("a settlement with no Stable has no mount room",
                com.thee.the_e.caravan.CaravanService.mountCapacity(server, data, from) == 0,
                "the saddle-on-the-shelf rule is gone");

        // ---- the record survives a restart --------------------------------------
        final var cargo = java.util.Map.<net.minecraft.world.item.Item, Integer>of(
                net.minecraft.world.item.Items.WHEAT, 17);
        final var horseTag = new net.minecraft.nbt.CompoundTag();
        horseTag.putString("id", "minecraft:horse");
        final var mount = new com.thee.the_e.caravan.Mount(horseTag, new net.minecraft.core.BlockPos(1, 64, 2),
                9.5D, 576, "Test Horse");
        final var road2 = java.util.List.of(new net.minecraft.core.BlockPos(0, 64, 0),
                new net.minecraft.core.BlockPos(30, 64, 0), new net.minecraft.core.BlockPos(30, 64, 40));
        final var doomed = com.thee.the_e.caravan.CaravanService.harnessCaravan(
                from.id(), to.id(), cargo, 1000L, 2000L, 500L, true,
                java.util.Optional.of(1500L), true, road2, java.util.Optional.of(mount));
        final var ops = net.minecraft.nbt.NbtOps.INSTANCE;
        final var encoded = com.thee.the_e.caravan.Caravan.CODEC.encodeStart(ops, doomed);
        report.check("a caravan encodes", encoded.result().isPresent(),
                encoded.error().map(Object::toString).orElse(""));
        if (encoded.result().isPresent()) {
            final var decoded = com.thee.the_e.caravan.Caravan.CODEC.parse(ops, encoded.result().get());
            report.check("and decodes", decoded.result().isPresent(),
                    decoded.error().map(Object::toString).orElse(""));
            if (decoded.result().isPresent()) {
                final var back = decoded.result().get();
                report.check("the rolled fate survives the round trip",
                        back.failsAtTick().equals(java.util.Optional.of(1500L)),
                        "failsAtTick=" + back.failsAtTick());
                report.check("so does the mount", back.mounted(), "mounted=" + back.mounted());
                report.check("the horse itself survives the round trip",
                        back.mount().map(m -> m.speed() == 9.5D && m.capacity() == 576
                                && m.home().equals(new net.minecraft.core.BlockPos(1, 64, 2))
                                && "minecraft:horse".equals(m.horse().getString("id"))).orElse(false),
                        "mount=" + back.mount());
                report.check("so does the sign path", back.route().equals(road2), "route=" + back.route());
                report.check("so does the return-leg flag", back.returnLeg(),
                        "returnLeg=" + back.returnLeg());
                report.check("and so does the cargo",
                        back.cargo().getOrDefault(net.minecraft.world.item.Items.WHEAT, 0) == 17,
                        "cargo=" + back.cargo());
            }
        }

        // ---- the clock ----------------------------------------------------------
        report.check("progress is 0 at departure", doomed.progress(1000L) == 0.0D,
                "progress=" + doomed.progress(1000L));
        report.check("progress is 1 at arrival", doomed.progress(2000L) == 1.0D,
                "progress=" + doomed.progress(2000L));
        report.check("progress is clamped past arrival", doomed.progress(9999L) == 1.0D,
                "a late tick must not put a porter beyond the destination");
        report.check("progress is halfway at the midpoint", doomed.progress(1500L) == 0.5D,
                "progress=" + doomed.progress(1500L));

        // ---- walking the sign path --------------------------------------------------
        // 30 blocks east then 40 south: 70 in all. Halfway (35) is 5 blocks into the second leg.
        final double[] mid = com.thee.the_e.caravan.RoadRoute.pointAt(road2, 0.5D);
        report.check("halfway along the road is on the road, not the straight line",
                Math.abs(mid[0] - 30.5D) < 1.0E-6 && Math.abs(mid[1] - 5.5D) < 1.0E-6,
                "x=" + mid[0] + " z=" + mid[1]);
        report.check("the road's length is the walked length",
                com.thee.the_e.caravan.RoadRoute.length(road2) == 70.0D,
                "length=" + com.thee.the_e.caravan.RoadRoute.length(road2));

        // ---- routing through a colony ----------------------------------------------
        // Colony 1 -> 2 is one chain, 2 -> 3 another, saved from 3's side (so it must be walked
        // reversed). There is also a long direct 1 -> 3 chain that the shorter way beats.
        final var dim = net.minecraft.world.level.Level.OVERWORLD;
        final java.util.List<com.thee.the_e.colony.ColonyIntegration.Road> roads = java.util.List.of(
                new com.thee.the_e.colony.ColonyIntegration.Road(dim, "1-2", java.util.List.of(
                        new net.minecraft.core.BlockPos(0, 64, 0), new net.minecraft.core.BlockPos(50, 64, 0)), 1, 2),
                new com.thee.the_e.colony.ColonyIntegration.Road(dim, "3-2", java.util.List.of(
                        new net.minecraft.core.BlockPos(100, 64, 0), new net.minecraft.core.BlockPos(60, 64, 0)), 3, 2),
                new com.thee.the_e.colony.ColonyIntegration.Road(dim, "1-3 long", java.util.List.of(
                        new net.minecraft.core.BlockPos(0, 64, 0), new net.minecraft.core.BlockPos(0, 64, 400),
                        new net.minecraft.core.BlockPos(100, 64, 0)), 1, 3));
        final var through = com.thee.the_e.caravan.RoadRoute.signPath(roads, dim, 1, 3);
        report.check("a route through a middle colony joins its two roads, the far one reversed",
                through != null && through.equals(java.util.List.of(
                        new net.minecraft.core.BlockPos(0, 64, 0), new net.minecraft.core.BlockPos(50, 64, 0),
                        new net.minecraft.core.BlockPos(60, 64, 0), new net.minecraft.core.BlockPos(100, 64, 0))),
                "route=" + through);
        report.check("colonies with no chain between them have no route",
                com.thee.the_e.caravan.RoadRoute.signPath(roads, dim, 1, 4) == null, "");

        // ---- a dead horse: the rest is walked ----------------------------------------
        final var riding = com.thee.the_e.caravan.CaravanService.harnessCaravan(
                from.id(), to.id(), cargo, 0L, 1000L, 0L, true, java.util.Optional.empty(), false,
                road2, java.util.Optional.of(mount));
        com.thee.the_e.caravan.CaravanService.harnessDismount(riding, 500L, 3000L);
        report.check("losing the horse keeps the ground covered",
                Math.abs(riding.progress(500L) - 0.5D) < 1.0E-9, "progress=" + riding.progress(500L));
        report.check("and walks the rest more slowly",
                riding.arrivesTick() == 3000L && Math.abs(riding.progress(1750L) - 0.75D) < 1.0E-9,
                "arrives=" + riding.arrivesTick() + " progress@1750=" + riding.progress(1750L));
        report.check("and the caravan is on foot now", !riding.mounted(), "mounted=" + riding.mounted());

        // THE ORDERING THAT MATTERS: a server down past BOTH ticks must still lose a
        // caravan that was doomed, not quietly deliver it.
        report.check("a doomed caravan is still lost if the server missed both ticks",
                doomed.hasFailed(9999L) && doomed.hasArrived(9999L),
                "hasFailed is tested before hasArrived in CaravanService.tick");
        final var safe = com.thee.the_e.caravan.CaravanService.harnessCaravan(
                from.id(), to.id(), cargo, 1000L, 2000L, 500L, false,
                java.util.Optional.empty(), false);
        report.check("an unrolled caravan never fails", !safe.hasFailed(999999L),
                "no failsAtTick means it arrives");

        // ---- a loss conserves coin ----------------------------------------------
        data.addCaravan(safe);
        final long buyerBefore = to.treasury();
        final long originBefore = from.treasury();
        final boolean resolved = com.thee.the_e.caravan.CaravanService.loseInTransit(
                server, safe.id(), "harness");
        report.check("a caravan in flight can be resolved as lost", resolved,
                "loseInTransit returned " + resolved);
        report.check("the buyer is refunded exactly what it paid",
                to.treasury() == buyerBefore + 500L,
                "before=" + buyerBefore + " after=" + to.treasury());
        report.check("the origin is NOT paid for goods it never delivered",
                from.treasury() == originBefore,
                "before=" + originBefore + " after=" + from.treasury());
        report.check("the lost caravan is no longer in flight",
                data.caravans().stream().noneMatch(c -> c.id().equals(safe.id())),
                "in flight: " + data.caravans().size());
        report.check("resolving the same caravan twice does nothing",
                !com.thee.the_e.caravan.CaravanService.loseInTransit(server, safe.id(), "harness"),
                "the second call must be a no-op, or a kill race would double-refund");
    }

    // =============================================================================
    // WHAT THE SCULK DOES TO THE GROUND
    //
    // This scenario briefly asserted the opposite of `sculk-discovery`: it was written
    // when cities started at stage 2, while `sculk-discovery` has always asserted that a
    // found city is untouched. Both ran green in isolation and the suite contradicted
    // itself the first time they ran together - caught on the live server, not here.
    //
    // The contract is now the original one: discovery changes nothing, and the sculk
    // reaches the surface by planting catalysts that grow where things die. So this
    // scenario agrees with `sculk-discovery` and covers what that one does not - the
    // catch-up path, and the guard that stops it undoing a siege.
    // =============================================================================
    private static void sculkTerrain(CommandSourceStack source, TheeTest.Report report)
            throws Exception {
        final MinecraftServer server = source.getServer();
        final SculkData data = SculkData.get(server);
        final var dimension = server.overworld().dimension();
        final MarketConfig.SculkTerrain terrain = MarketData.config().sculkTerrain();

        report.check("cities are discovered as vanilla by default",
                terrain.startingStage() == 0,
                "starting_stage=" + terrain.startingStage()
                        + " - anything above 0 contradicts sculk-discovery");
        report.check("so the starting mass is zero", SculkData.startingMass() == 0L,
                "startingMass=" + SculkData.startingMass());
        report.check("catalysts are planted sparsely, not per chunk",
                terrain.chunksPerCatalyst() >= 2,
                "chunks_per_catalyst=" + terrain.chunksPerCatalyst()
                        + " - 1 would seed every chunk, which is the whole-chunk claim again");
        report.check("the per-tick planting budget is bounded",
                terrain.catalystsPerTick() > 0 && terrain.catalystsPerTick() <= 64,
                "catalysts_per_tick=" + terrain.catalystsPerTick());

        final BlockPos far = new BlockPos(1_500_000, 0, 1_500_000);
        data.remove(dimension, far);
        final SculkNode fresh = data.discover(dimension, far, server.overworld().getGameTime());
        report.check("a freshly discovered city claims no ground",
                SculkService.stage(fresh) == 0 && SculkService.radiusChunks(fresh) == 0,
                "stage=" + SculkService.stage(fresh)
                        + " radius=" + SculkService.radiusChunks(fresh));
        data.remove(dimension, far);

        // ---- the catch-up, and the siege it must not undo ----------------------
        // Exercised with an EXPLICIT mass rather than the configured one, because the
        // feature is off by default and the guard still has to be right if it is turned on.
        final long raiseTo = 2000L;
        final BlockPos old = new BlockPos(1_500_512, 0, 1_500_512);
        data.remove(dimension, old);
        TestFixtures.node(server, dimension, old, 0, 0L);
        report.check("the catch-up does nothing when the feature is off",
                !data.raiseToStartingStage(dimension, old, 0L),
                "starting_stage 0 must not quietly raise anything");
        report.check("but it raises a never-grown node when asked",
                data.raiseToStartingStage(dimension, old, raiseTo),
                "a city found under an older rule should catch up");

        final BlockPos fought = new BlockPos(1_501_024, 0, 1_501_024);
        data.remove(dimension, fought);
        TestFixtures.node(server, dimension, fought, 0, raiseTo);
        report.check("a node players have already fought is left alone",
                !data.raiseToStartingStage(dimension, fought, raiseTo),
                "guarded on peak mass, which cannot be ground back down");
        report.check("the catch-up is idempotent",
                !data.raiseToStartingStage(dimension, old, raiseTo),
                "running it twice must not keep re-raising the same node");

        data.remove(dimension, old);
        data.remove(dimension, fought);

        // ---- the reported bug: whole chunks turning to sculk at once ----------
        //
        // Reported from play on 2026-11-21: "it claims entire chunks at a time". The old
        // implementation converted the top blocks of all 256 columns of a sculk-held
        // chunk. This asserts against that directly - plant into a loaded chunk and
        // count how much of its surface became sculk. Catalysts are seeds; the ground is
        // supposed to be left alone until something dies on it.
        final var level = server.overworld();
        final BlockPos spawn = level.getSharedSpawnPos();
        final BlockPos seeded = spawn.offset(0, 0, 0);
        data.remove(dimension, seeded);
        TestFixtures.node(server, dimension, seeded, 0,
                MarketData.config().sculk().massFor(1));
        final net.minecraft.world.level.ChunkPos centre = new net.minecraft.world.level.ChunkPos(spawn);

        int sculkBefore = surfaceSculk(level, centre);
        final int planted = com.thee.the_e.sculk.SculkTerrain.plantNow(level, centre, 1);
        int sculkAfter = surfaceSculk(level, centre);

        report.check("planting seeds a few catalysts, not a field of them", planted <= 9,
                "planted=" + planted + " across a 3x3 chunk area");
        report.check("and converts NO ground to sculk", sculkAfter == sculkBefore,
                "surface sculk before=" + sculkBefore + " after=" + sculkAfter
                        + " - any increase is the whole-chunk bug coming back");
        data.remove(dimension, seeded);

        // ---- pressure: what makes the sculk dangerous --------------------------
        //
        // Baseline is meant to be almost nothing and pressure is what moves it, so the
        // thing worth asserting is the SHAPE: far from anybody reads zero, and the
        // multiplier never drops below 1 (which would make an empire protective).
        final BlockPos lonely = new BlockPos(1_502_048, 0, 1_502_048);
        data.remove(dimension, lonely);
        TestFixtures.node(server, dimension, lonely, 0, 500L);
        final var quiet = com.thee.the_e.sculk.SculkPressure.at(server,
                data.at(dimension, lonely));
        report.check("pressure is zero with nobody nearby", quiet.pressure() == 0.0D,
                quiet.why());
        report.check("and the growth multiplier is exactly 1 there",
                quiet.growthMultiplier() == 1.0D,
                "x" + quiet.growthMultiplier() + " - baseline must not be scaled down either");
        report.check("pressure explains itself", !quiet.why().isBlank(),
                "an invisible number that drives growth has to be debuggable");
        data.remove(dimension, lonely);

        // ---- the safeguard -----------------------------------------------------
        final var cfg = MarketData.config().sculkPressure();
        report.check("a settlement has a safe radius no catalyst may enter",
                cfg.safeRadiusBlocks() > 0,
                "safe_radius_blocks=" + cfg.safeRadiusBlocks()
                        + " - 0 would let an invasion seed inside a town");
        report.check("and pressure has a bounded reach",
                cfg.radiusBlocks() > cfg.safeRadiusBlocks(),
                "radius=" + cfg.radiusBlocks() + " safe=" + cfg.safeRadiusBlocks());

        // ---- waking a city that has not woken yet ------------------------------
        //
        // stage 0 was a trap, and this is the regression guard. A newly generated city
        // starts at mass 0, and `stageAt` returns 0 for a stage-0 node on EVERY chunk
        // including its own - so `strongestAt` matched nothing and a death beside a fresh
        // city fed nothing at all. Catalysts are gated the same way, so no sculk appeared
        // either. A new city was inert for hours no matter what a player did to it.
        // Reported from play 2026-11-22: "I killed a bunch of goats and nothing happens."
        final BlockPos unwokenPos = new BlockPos(1_504_096, 0, 1_504_096);
        data.remove(dimension, unwokenPos);
        TestFixtures.node(server, dimension, unwokenPos, 0, 0L);
        final SculkNode unwoken = data.at(dimension, unwokenPos);
        final net.minecraft.world.level.ChunkPos freshChunk =
                new net.minecraft.world.level.ChunkPos(unwokenPos);
        report.check("a brand-new city really is stage 0",
                SculkService.stage(unwoken) == 0,
                "stage=" + SculkService.stage(unwoken));
        report.check("it holds no ground, so it still looks like scenery",
                SculkService.stageAt(unwoken, freshChunk) == 0,
                "a city nobody has woken must not draw on the map or block claims");
        report.check("and territory lookup still finds nothing there",
                data.strongestAt(dimension, freshChunk) == null,
                "strongestAt answers *whose ground is this*, and the answer is nobody's");

        // ...but a death beside it must still wake it, which is the actual fix.
        report.check("A DEATH IN ITS OWN CHUNK FEEDS IT",
                data.feedableAt(dimension, freshChunk) == unwoken,
                "without this a new city can never leave stage 0: it needed mass to get"
                        + " reach, and reach to get mass");
        final int seedReach = MarketData.config().sculk().seedReachChunks();
        report.check("and so does one just outside it",
                data.feedableAt(dimension, new net.minecraft.world.level.ChunkPos(
                        freshChunk.x + seedReach, freshChunk.z)) == unwoken,
                "seed_reach_chunks=" + seedReach);
        report.check("but a kill a long way off does not",
                data.feedableAt(dimension, new net.minecraft.world.level.ChunkPos(
                        freshChunk.x + seedReach + 3, freshChunk.z)) == null,
                "the seed reach is for waking a city, not for feeding it from anywhere");

        // The bloom must not touch it either, for the same reason: unwoken is invisible.
        report.check("an unwoken city turns no ground",
                MarketData.config().sculkBloom().chargeFor(0) == 0,
                "stage 0 must buy no bloom charge");
        report.check("and a bigger city turns more of it",
                MarketData.config().sculkBloom().chargeFor(4)
                        > MarketData.config().sculkBloom().chargeFor(1),
                "charge_per_stage is what makes stage mean something on the ground");
        data.remove(dimension, unwokenPos);

        // ---- the purse: what a city can afford ---------------------------------
        //
        // The whole threat model now runs through one number, so these assert the two
        // promises it makes: a city nobody bothers can never afford a wave, and cutting
        // its ground back is what pays for one.
        final BlockPos banker = new BlockPos(1_502_560, 0, 1_502_560);
        data.remove(dimension, banker);
        TestFixtures.node(server, dimension, banker, 0, 500L);
        final SculkNode purseNode = data.at(dimension, banker);
        final var purse = MarketData.config().sculkStamina();

        report.check("a new city starts with nothing banked", purseNode.stamina() == 0L,
                "stamina=" + purseNode.stamina());
        report.check("and cannot launch a wave it has not paid for",
                !SculkService.harnessSpend(purseNode, purse.invasionCost()),
                "spend() must refuse rather than go negative");

        // The ONE number that decides whether the sculk is background texture or a
        // standing threat: how many quiet cycles an ignored city needs to afford an
        // invasion. If this ever drops low, waves start arriving at people who never
        // touched the sculk, which is exactly the complaint that caused this rework.
        final long quietIncome = SculkService.incomePerCycleFor(server, purseNode);
        report.check("a quiet city still earns something", quietIncome > 0L,
                "+" + quietIncome + " per cycle - zero would make an ignored node safe");
        report.check("but nowhere near enough to invade anyone",
                purse.invasionCost() / Math.max(1L, quietIncome) >= 20L,
                "an unbothered city would afford a wave in "
                        + (purse.invasionCost() / Math.max(1L, quietIncome)) + " cycles");
        report.check("and pressure is what changes that",
                MarketData.config().sculkPressure().maxGrowthMultiplier() > 1.0D,
                "max_growth_multiplier must exceed 1 or nothing a player does matters");

        // Cutting it back pays it. This is the player-driven half of pressure, and the
        // reason clearing a hotspot has to be finished rather than poked at.
        final long before = purseNode.stamina();
        report.check("destroying its sculk pays the city",
                SculkService.creditDestruction(server, dimension,
                        new net.minecraft.world.level.ChunkPos(banker))
                        && purseNode.stamina() == before + purse.perBlockDestroyed(),
                "stamina " + before + " -> " + purseNode.stamina());

        SculkService.harnessEarn(purseNode, purse.cap() * 2L);
        report.check("the purse is capped", purseNode.stamina() == purse.cap(),
                "stamina=" + purseNode.stamina() + " cap=" + purse.cap()
                        + " - uncapped, a city could bank weeks of quiet and spend it at once");
        report.check("a rich city CAN afford a wave, and paying leaves it poorer",
                SculkService.harnessSpend(purseNode, purse.invasionCost())
                        && purseNode.stamina() == purse.cap() - purse.invasionCost(),
                "stamina=" + purseNode.stamina());
        report.check("and points buy territory", purse.massPerPoint() > 0L
                        && purse.growthSpendPerCycle() > 0L,
                "mass_per_point=" + purse.massPerPoint()
                        + " growth_spend_per_cycle=" + purse.growthSpendPerCycle());

        // A dead city earns nothing, ever. Same promise as the Heart test below, from
        // the other side: clearing the sculk off a destroyed cluster must not wake it.
        SculkService.harnessKill(purseNode);
        report.check("a destroyed cluster cannot be paid",
                !SculkService.creditDestruction(server, dimension,
                        new net.minecraft.world.level.ChunkPos(banker)),
                "mining out a dead city's leftovers must not fund anything");
        data.remove(dimension, banker);

        // ---- a destroyed Heart is permanent -----------------------------------
        //
        // The promise: siege a city's Heart and that cluster never spreads, spawns or
        // shows on the map again - and no OTHER city is affected. Everything downstream
        // reads stage(), so asserting the node reports stage 0 and no reach covers all of
        // it at once: growth skips it, catalysts skip it, invasions skip it, the map
        // skips it.
        final BlockPos sieged = new BlockPos(1_503_072, 0, 1_503_072);
        final BlockPos neighbour = new BlockPos(1_503_200, 0, 1_503_200);
        data.remove(dimension, sieged);
        data.remove(dimension, neighbour);
        TestFixtures.node(server, dimension, sieged, 0, MarketData.config().sculk().massFor(4));
        TestFixtures.node(server, dimension, neighbour, 0, MarketData.config().sculk().massFor(4));
        final SculkNode victim = data.at(dimension, sieged);
        final SculkNode other = data.at(dimension, neighbour);
        report.check("a city holds ground before its Heart falls",
                SculkService.radiusChunks(victim) > 0,
                "radius=" + SculkService.radiusChunks(victim));

        SculkService.harnessKill(victim);
        report.check("a destroyed Heart ends that cluster", SculkService.stage(victim) == 0,
                "stage=" + SculkService.stage(victim));
        report.check("and it claims no ground, so it leaves the map",
                SculkService.radiusChunks(victim) == 0
                        && SculkService.stageAt(victim, new net.minecraft.world.level.ChunkPos(sieged)) == 0,
                "radius=" + SculkService.radiusChunks(victim));
        report.check("the neighbouring city is UNAFFECTED",
                SculkService.stage(other) > 0 && SculkService.radiusChunks(other) > 0,
                "one Heart falling must not touch another city"); 

        // Re-seeding is gone, so a stage-4 neighbour in range cannot bring it back. Run
        // the growth cycle and the dead city must still be dead.
        SculkService.tick(server);
        report.check("and a stage-4 neighbour cannot revive it",
                SculkService.stage(victim) == 0 && victim.dormant(),
                "dormant=" + victim.dormant() + " stage=" + SculkService.stage(victim));
        data.remove(dimension, sieged);
        data.remove(dimension, neighbour);

        report.check("no test nodes were left behind",
                !data.has(dimension, far) && !data.has(dimension, old)
                        && !data.has(dimension, fought) && !data.has(dimension, lonely)
                        && !data.has(dimension, banker) && !data.has(dimension, unwokenPos),
                "this scenario writes to the live node registry, so it cleans up");
    }


    // How many blocks of one chunk's surface are sculk. Used to prove the spread does
    // NOT convert ground wholesale - the thing that was wrong with the first attempt.
    private static int surfaceSculk(net.minecraft.server.level.ServerLevel level,
            net.minecraft.world.level.ChunkPos chunk) {
        int count = 0;
        for (int dx = 0; dx < 16; dx++) {
            for (int dz = 0; dz < 16; dz++) {
                final int x = chunk.getMinBlockX() + dx;
                final int z = chunk.getMinBlockZ() + dz;
                final int y = level.getHeight(
                        net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                        x, z) - 1;
                if (level.getBlockState(new BlockPos(x, y, z))
                        .is(net.minecraft.world.level.block.Blocks.SCULK)) {
                    count++;
                }
            }
        }
        return count;
    }
}
