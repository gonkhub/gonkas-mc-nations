package com.thee.the_e.nation;

import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.market.MarketConfig;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.theE;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

// Founding a nation from a Minecolonies colony.
//
// THIS CLOSES THE HOLE NATIONS.md LEFT. That document says players found nations from
// villages; the pack cut vanilla village worldgen and villagers both, so there were no
// villages to found one from and no code path that founded one at all — `Nation`,
// `VassalOffer` and `NationService` were a complete data layer with nothing able to create
// the first row.
//
// NATION-MODEL-SURVEY.md settled the replacement: *"Founding — from a Minecolonies colony.
// The principle says resources come from colony effort, which makes the colony the unit of
// effort; nationhood should therefore be earned by building one. Place a Town Hall, grow the
// colony, charter it as a nation at a citizen or building threshold."*
//
// So this is a GATE, not a shop. The price is a colony somebody actually grew. The xp toll is
// a formality next to that, and exists only so founding is a deliberate act rather than
// something you discover you qualified for three sessions ago.
//
// NO MINECOLONIES TYPES. The colony is read through ColonyIntegration's facade, and the
// colony itself is found through the station ledger's recorded binding rather than by a
// position lookup — the same offline-safe route TreasuryService.housing uses. Founding is an
// interactive act so the chunk is loaded anyway, but using the same path everywhere means
// there is one answer to "which colony is this settlement".
public final class NationCharter {

    private NationCharter() {
    }

    public enum Result {
        OK,
        // The settlement is not bound to a colony, so there is nothing to found a nation on.
        // Distinct from NO_COLONY: this one means `thee` does not know the colony, which
        // `/settlement bind` fixes.
        NOT_BOUND,
        // The binding names a colony that is no longer there.
        NO_COLONY,
        TOO_FEW_CITIZENS,
        TOWN_HALL_TOO_LOW,
        // This settlement is already in a nation — its own or somebody else's.
        ALREADY_HELD,
        NAME_TAKEN,
        NOT_ENOUGH_XP
    }

    // Everything a player needs to be told about whether they can found a nation here, in one
    // object, whether or not they can.
    //
    // ONE RECORD FOR BOTH ANSWERS on purpose. A gate that only says "no" makes a player guess
    // what to grow; this carries the live figures and the thresholds side by side, so the
    // refusal message can say "6 of 8 citizens, town hall 2 of 3" and the player knows exactly
    // what to go and do.
    public record Readiness(Result result, String colonyName, int citizens, int minCitizens,
            int buildings, int townHallLevel, int minTownHallLevel, int xpCost, int playerXp) {
        public boolean ok() {
            return result == Result.OK;
        }
    }

    // Checks the gate without founding anything. `player` may be null for a console check,
    // in which case the xp requirement is reported but not enforced — the same admin
    // convention CharterService follows, and the only way RCON can exercise this at all.
    public static Readiness readiness(MinecraftServer server, SettlementData data, Settlement settlement,
            String name, @Nullable ServerPlayer player) {
        final MarketConfig.Nations config = MarketData.config().nations();
        final int playerXp = player == null ? Integer.MAX_VALUE : player.experienceLevel;

        final StationLedger ledger = data.ledgerForSettlement(settlement.id());
        if (ledger == null) {
            return new Readiness(Result.NOT_BOUND, "", 0, config.minCitizens(), 0, 0,
                    config.minTownHallLevel(), config.xpCost(), playerXp);
        }

        final ColonyIntegration.ColonyStanding standing = ColonyIntegration.standing(
                new ColonyIntegration.ColonyRef(ledger.colonyId(), ledger.dimension()));
        if (!standing.exists()) {
            return new Readiness(Result.NO_COLONY, "", 0, config.minCitizens(), 0, 0,
                    config.minTownHallLevel(), config.xpCost(), playerXp);
        }

        // Ordered so the message a player gets is the most useful one. "You are already in a
        // nation" and "that name is taken" are facts about the request; the two growth
        // thresholds are things to go and do. The request problems come first because no
        // amount of growing fixes them.
        final Result result;
        if (NationService.holding(data.nations(), settlement.id()) != null) {
            result = Result.ALREADY_HELD;
        } else if (NationService.byName(data.nations(), name) != null) {
            result = Result.NAME_TAKEN;
        } else if (standing.citizens() < config.minCitizens()) {
            result = Result.TOO_FEW_CITIZENS;
        } else if (standing.townHallLevel() < config.minTownHallLevel()) {
            result = Result.TOWN_HALL_TOO_LOW;
        } else if (playerXp < config.xpCost()) {
            result = Result.NOT_ENOUGH_XP;
        } else {
            result = Result.OK;
        }

        return new Readiness(result, standing.name(), standing.citizens(), config.minCitizens(),
                standing.buildings(), standing.townHallLevel(), config.minTownHallLevel(),
                config.xpCost(), playerXp);
    }

    // Founds the nation, seated at this settlement. Returns the readiness that was actually
    // acted on, so a caller never has to check twice and cannot act on a stale one.
    //
    // RE-CHECKS RATHER THAN TRUSTING A PASSED-IN Readiness, which is the same reason
    // CharterService re-derives its offer at execution: between a player opening a screen and
    // pressing the button, a citizen can die, a town hall can be downgraded, or somebody else
    // can take the name. Checking at the moment of the write is the only check that counts.
    public static Readiness found(MinecraftServer server, SettlementData data, Settlement settlement,
            String name, @Nullable ServerPlayer player) {
        final Readiness ready = readiness(server, data, settlement, name, player);
        if (!ready.ok()) {
            return ready;
        }

        final UUID founder = player == null ? null : player.getUUID();
        final long tick = server.overworld().getGameTime();
        final Nation nation = data.createNation(name, settlement.id(), founder, tick);
        if (nation == null) {
            // createNation refuses a held seat or a taken name, both of which readiness has
            // already checked. Reaching here means the two disagreed, which is a bug rather
            // than a player error — so it is reported as the honest one of the two and logged.
            theE.LOGGER.error("[{}] nation \"{}\" refused by the registry after passing readiness "
                            + "for settlement \"{}\" - the two checks disagree",
                    theE.MODID, name, settlement.name());
            return new Readiness(Result.NAME_TAKEN, ready.colonyName(), ready.citizens(),
                    ready.minCitizens(), ready.buildings(), ready.townHallLevel(),
                    ready.minTownHallLevel(), ready.xpCost(), ready.playerXp());
        }

        // Seed the treasury so a tithe has somewhere to land and a new empire is not born
        // unable to do anything. Same reasoning CharterService gives for a settlement's
        // founding grant: an entity with a zero balance has no path to a first coin.
        nation.deposit(MarketData.config().nations().startingTreasury());

        // Charged AFTER the nation exists. The other order would take a player's levels and
        // then discover the registry refused them.
        if (player != null) {
            player.giveExperienceLevels(-ready.xpCost());
        }

        theE.LOGGER.info("[{}] nation \"{}\" founded at \"{}\" (colony \"{}\": {} citizens, "
                        + "{} buildings, town hall {}) by {}",
                theE.MODID, name, settlement.name(), ready.colonyName(), ready.citizens(),
                ready.buildings(), ready.townHallLevel(),
                player == null ? "<console>" : player.getGameProfile().getName());
        return ready;
    }
}
