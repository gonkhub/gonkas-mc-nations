package com.thee.the_e.nation;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.theE;

import net.minecraft.server.MinecraftServer;

// Seat power, made real: a nation's leadership can walk into a member colony and build.
//
// RE-KEYED 2026-11-22 (membership rework): "overlord" / "vassal" below now mean the nation's
// leadership (founder + capital owner) and a member colony. See `leaders`.
//
// THE LAST OF `MINECOLONIES-INTEGRATION.md`'S FOUR CONFLICTS, and the only one that was still
// untouched. Its own list had it as *"6. Nation membership → colony permission ranks: not
// started."* `NATIONS.md` had already decided what it should mean:
//
//   *"Seat power: economic + build rights… The seat funds and places buildings in a vassal
//   colony; it never commands it, never levies its guards."*
//
// And the user asked for it in as many words, describing what a small vassal gets out of an
// empire: *"it can even still be upgraded and have more buildings, especially if the player
// managing the empire goes to their colony and upgrades it and builds stuff. And because they
// have permissions to do so, or should."*
//
// WHAT MAKES THIS WORTH HAVING, rather than a nicety. The pack's hardest problem is the casual
// player: somebody who builds a few houses and some wheat farms and then mostly stops. Shared
// research and leased soldiers help them, but neither puts a building in their colony. This
// does: an active player who wants their empire's holdings developed can go and develop them,
// with the vassal's own Builder doing the work. A quiet colony can grow while its owner is
// away, which is the AFK principle applied to construction.
//
// DOWNWARD ONLY. An overlord gets rights in its vassals' colonies, up the whole chain — a top
// seat may build in a vassal of a vassal. A vassal gets NOTHING in its overlord's colonies.
// That is the hierarchy `NATIONS.md` describes, and the asymmetry is the point: a seat is
// responsible for its holdings, not the reverse, and a grudge-holding vassal cannot touch the
// capital.
public final class SeatRights {

    private SeatRights() {
    }

    // Once a minute. Slow because it is a reconciliation, not an event: the events that change
    // the answer (vassalage accepted, secession, a settlement changing hands) all call
    // `reconcile` directly, and this pass exists to catch what no event covers — a settlement
    // being claimed by a different player, a colony being re-bound, a nation dissolved while
    // the server was shutting down.
    private static final long INTERVAL_TICKS = 1200L;

    public static void tick(MinecraftServer server) {
        if (server.overworld().getGameTime() % INTERVAL_TICKS != 0L) {
            return;
        }
        reconcile(server);
    }

    // Brings every colony's Empire rank into line with who is above it in its empire.
    //
    // THE SHAPE OF THE PASS: for each settlement that belongs to a nation, work out which
    // PLAYERS sit above it in the chain, then make the colony's Empire rank hold exactly those
    // players. Both the add and the remove are driven from the same computed set, so a
    // secession is handled by the same code that handles a new vassalage — there is no separate
    // teardown path to get wrong.
    public static void reconcile(MinecraftServer server) {
        if (!ColonyIntegration.isAvailable()) {
            return;
        }
        final SettlementData data = SettlementData.get(server);
        // No early return when there are no nations (thee 1.48.0): the last nation dissolving
        // is exactly when every Empire rank it granted has to come off, and returning here
        // left them all in place for good.

        // Player uuid -> display name, for every settlement owner. Built once: `addPlayer`
        // needs a name, and a uuid alone would put "?" in the vassal's permissions GUI where a
        // player's name belongs.
        final Map<UUID, String> names = ownerNames(server, data);

        for (Settlement settlement : data.all()) {
            // A colony in NO nation is still visited (thee 1.48.0). Skipping it was the bug:
            // a colony that left its nation kept its old leadership's Empire rank forever,
            // because the remove loop below was the only thing that took it away and it never
            // ran for that colony again. Now it runs with nobody entitled. `seat-rank`'s
            // "leaving revokes the Empire rank" check caught it once Minecolonies was loaded.
            final Nation holder = NationService.holding(data.nations(), settlement.id());
            final StationLedger ledger = data.ledgerForSettlement(settlement.id());
            if (ledger == null) {
                continue;
            }
            final ColonyIntegration.ColonyRef colony =
                    new ColonyIntegration.ColonyRef(ledger.colonyId(), ledger.dimension());

            // The capital's own colony gets nobody: the leadership already runs it.
            if (holder != null && holder.seat().equals(settlement.id())) {
                continue;
            }
            // MONEY SHELVED (#11): a nation is cosmetic, so its leadership is entitled to
            // nothing in member colonies. An empty set here REVOKES rights granted while nations
            // were mechanical, through the same remove loop below; flipping economy.enabled back
            // on re-grants them on the next pass.
            final Set<UUID> entitled = holder != null && com.thee.the_e.market.Economy.nationsMechanical()
                    ? leaders(data, holder) : new HashSet<>();
            // The holding's own owner is never in our rank — they are the colony's owner, and
            // `grantSeatRights` refuses them anyway. Removed here too so a player who owns both
            // ends of a one-player empire does not churn.
            settlement.owner().ifPresent(entitled::remove);

            final Set<UUID> current = ColonyIntegration.seatRightsHolders(colony);
            for (UUID player : entitled) {
                if (!current.contains(player)
                        && ColonyIntegration.grantSeatRights(colony, player,
                                names.getOrDefault(player, "?"))) {
                    theE.LOGGER.info("[{}] seat rights: granted to {} in \"{}\"",
                            theE.MODID, names.getOrDefault(player, player.toString()),
                            settlement.name());
                }
            }
            for (UUID player : current) {
                if (!entitled.contains(player)
                        && ColonyIntegration.revokeSeatRights(colony, player)) {
                    theE.LOGGER.info("[{}] seat rights: revoked from {} in \"{}\"",
                            theE.MODID, names.getOrDefault(player, player.toString()),
                            settlement.name());
                }
            }
        }
    }

    // The nation's LEADERSHIP: its founder and its capital's owner.
    //
    // Was `overlordOwners` — every owner of every holding above this nation in the vassal
    // chain. The 2026-11-22 membership rework removed the chain, so "above a member colony"
    // is now just the nation's leadership. Other member colonies' owners get NOTHING in each
    // other's colonies, which keeps the old rule that rights flow downward only: a member
    // cannot build in the capital, and members are not entitled in each other.
    private static Set<UUID> leaders(SettlementData data, Nation nation) {
        final Set<UUID> leaders = new HashSet<>();
        nation.founder().ifPresent(leaders::add);
        final Settlement seat = data.byId(nation.seat());
        if (seat != null) {
            seat.owner().ifPresent(leaders::add);
        }
        return leaders;
    }

    private static Map<UUID, String> ownerNames(MinecraftServer server, SettlementData data) {
        final Map<UUID, String> names = new LinkedHashMap<>();
        for (Settlement settlement : data.all()) {
            settlement.owner().ifPresent(owner -> {
                final var online = server.getPlayerList().getPlayer(owner);
                if (online != null) {
                    names.put(owner, online.getName().getString());
                    return;
                }
                // Offline: the server's own profile cache, which is how Minecolonies' own
                // commands resolve a name for somebody who is not logged in. Falls back to the
                // uuid rather than failing, so an unknown player still gets their rights.
                server.getProfileCache().get(owner).ifPresent(
                        profile -> names.put(owner, profile.getName()));
            });
        }
        return names;
    }
}
