package com.thee.the_e.market;

import java.util.Map;

import com.thee.the_e.market.MarketConfig.Treasury;
import com.thee.the_e.debug.DebugLog;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;

import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Mth;
import net.minecraft.world.item.Item;

// Settlement coin income (ECONOMY_DESIGN.md §6.3).
//
// Settlements earn from four sources: player purchases and caravan sales (handled at the
// transaction site), completed projects, and a slow passive accrual handled here.
//
// The passive accrual is explicitly money from thin air, which makes it a faucet. Per
// Principle 2 it is bounded twice over:
//   1. **Rate** scales with activity x population. A neglected, empty settlement earns
//      almost nothing; both factors require player effort (trading it, and defending it
//      enough to grow a population).
//   2. **Cap** is tier-scaled. Passive accrual stops at the cap, so a settlement left
//      alone does not quietly become infinitely rich. Earned income may exceed the cap —
//      only the thin-air part is capped.
//
// "Health" (how reliably a project's scheduled draws were met) used to be a third factor
// here — REMOVED (second patch, 2026-07-29) on the user's explicit instruction to scrap it,
// alongside PricingEngine's "days of supply", rather than continue tuning it. It had already
// been redesigned once in the design doc's history (§6.4a/§6.4b) to stop collapsing on
// project completion and to stop multiplying income to exactly zero, and was still reported
// as too punishing in play. See PricingEngine's header for what replaced "days of supply" on
// the pricing side — the same activity/population figures used here.
public final class TreasuryService {
    // Accrue once per game day. Passive income is described in per-day terms, and a
    // coarse interval keeps this off the hot path entirely.
    private static final int ACCRUE_INTERVAL_TICKS = 24000;

    private TreasuryService() {
    }

    // THERE IS NO PASSIVE INCOME ANY MORE (2026-11-20, the user's call). What is left of
    // this tick is a daily solvency report, which is worth keeping for exactly the reason the
    // old one gave: a settlement that cannot pay is the commonest cause of "the market is
    // broken", and nothing else announces it.
    //
    // WHY THE FAUCET WENT. The design principle the user set: *"on a local level, spurs aren't
    // really used. Once you start trading with another colony, or you start needing to pay for
    // operations or features that are unique to an empire, this is where spurs go."* Passive
    // income was the exact opposite of that — spurs appearing locally, from a settlement merely
    // existing, with no trade involved. It was also by far the largest faucet in the pack:
    // 7,500 a day at town hall 5, times activity up to 2.0, times housing up to 1.8, so up to
    // about 27,000 a day per settlement. And `passive_cap` bounded the BALANCE rather than the
    // total, so every spur a settlement spent freed room to mint more — the faucet was
    // effectively unbounded over a world's life.
    //
    // WHAT REPLACES IT: a settlement's income is the payment it receives when another colony
    // BUYS its goods, which is already a settlement-to-settlement transfer and therefore
    // zero-sum. Spurs circulate instead of accumulating.
    //
    // THE ONE FAUCET LEFT IS THE SCULK, and it is built (`thee 1.25.0`,
    // com.thee.the_e.sculk): spurs are minted as the reward for beating it back, paid to the
    // empire that ran the campaign. Nothing else in the pack mints money.
    public static void tick(MinecraftServer server) {
        long gameTime = server.overworld().getGameTime();
        if (gameTime % ACCRUE_INTERVAL_TICKS != 0L) {
            return;
        }

        for (Settlement settlement : SettlementData.get(server).all()) {
            // A settlement that cannot pay is the commonest cause of "the market is
            // broken", and nothing else announces it.
            if (settlement.treasury() <= 0L) {
                DebugLog.log(server, DebugLog.Channel.TREASURY, () ->
                        settlement.name() + " is BROKE - it cannot buy anything from players until it earns more");
            }
        }
    }

    // How many people live here. THE one population figure in the mod: treasury income,
    // pricing, decay, food need and two reports all read it, so population means one thing
    // everywhere.
    //
    // Used to be a live count of beds in the settlement's radius (`village/Housing`, walking
    // vanilla's POI index). Beds were always a proxy for population, and with vanilla
    // villagers cut from the pack they stopped being even that — nothing lived in them. It is
    // now the bound colony's citizen count, which is the real figure, maintained by the mod
    // that owns housing. MINECOLONIES-INTEGRATION.md: "Housing and citizen cap ->
    // Minecolonies. thee/Housing defers entirely."
    //
    // The colony is reached through the station ledger rather than by a position lookup,
    // because a position lookup needs the chunk loaded and this method runs on a timer for
    // every settlement whether anyone is near it or not. The ledger recorded the colony id
    // when a station registered, for exactly this reason — see StationLedger.
    //
    // Returns 0 for a settlement with no station, hence no recorded colony. That is honest
    // rather than unfortunate: every caller either multiplies by it or floors it against a
    // configured minimum, and a settlement with no colony behind it has no population.
    public static int housing(MinecraftServer server, Settlement settlement) {
        com.thee.the_e.stock.StationLedger ledger =
                com.thee.the_e.settlement.SettlementData.get(server).ledgerForSettlement(settlement.id());
        if (ledger == null) {
            return 0;
        }
        return com.thee.the_e.colony.ColonyIntegration.citizenCount(
                new com.thee.the_e.colony.ColonyIntegration.ColonyRef(ledger.colonyId(), ledger.dimension()));
    }





    // How busy the settlement has been, as a multiplier. Scaled against a reference trade
    // volume so the curve is tunable, and clamped at both ends: a dead settlement still
    // ticks over slightly, and a very busy one cannot run away.
    public static double activityFactor(Settlement settlement, Treasury config, long gameTime) {
        double volume = settlement.tradeActivity(gameTime, config.activityHalfLifeTicks());
        double reference = Math.max(1.0D, config.activityReferenceVolume());
        // Diminishing returns: doubling volume does not double income.
        double raw = Math.sqrt(volume / reference);
        return Mth.clamp(raw, config.minActivityFactor(), config.maxActivityFactor());
    }

    // WHAT KEYS INCOME NOW THAT TIER IS GONE: the TOWN HALL's level, as a string "0".."5".
    //
    // The settlement tier it replaces was a `thee` number bought with coins. A town hall
    // level is Minecolonies' own five-step ladder, raised by hauling real materials to a real
    // Builder — so passive income is now keyed to something the colony EARNED, which is the
    // AFK principle this pack is built on rather than a figure a rich player could buy.
    //
    // "0" for a settlement with no colony bound and for a colony whose town hall is not built
    // yet. Both get whatever the config puts at "0", which is 0 by default: a holding with no
    // town hall is not a going concern and should not pay rent.
    private static String level(MinecraftServer server, Settlement settlement) {
        final com.thee.the_e.stock.StationLedger ledger =
                com.thee.the_e.settlement.SettlementData.get(server).ledgerForSettlement(settlement.id());
        if (ledger == null) {
            return "0";
        }
        final com.thee.the_e.colony.ColonyIntegration.ColonyStanding standing =
                com.thee.the_e.colony.ColonyIntegration.standing(
                        new com.thee.the_e.colony.ColonyIntegration.ColonyRef(
                                ledger.colonyId(), ledger.dimension()));
        return standing.exists() ? Integer.toString(standing.townHallLevel()) : "0";
    }

    // The project-completion bounty is GONE with the build project that triggered it. There
    // is no `thee` event that means "this settlement finished building something" any more —
    // a colony finishing a build is Minecolonies' business, and paying a bounty for it would
    // mean watching another mod's builders to hand out money.

    // Records a trade against the settlement's activity measure. Called from every path
    // that moves coin, so player trades and caravan settlements both count as "busy".
    public static void recordTrade(Settlement settlement, long spurs, long gameTime) {
        settlement.recordTradeActivity(spurs, gameTime, MarketData.config().treasury().activityHalfLifeTicks());
    }
}
