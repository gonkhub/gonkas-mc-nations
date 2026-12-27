package com.thee.the_e.test;

import java.util.UUID;

import com.mojang.authlib.GameProfile;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.market.Economy;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.settlement.StandingColonies;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

// STANDING COLONIES (thee 1.72.0, gonkhub/gonkas-mc-nations#121): a colony with no mayor is taken
// over by volunteering. Needs real Minecolonies (the rig's -Pcolonies); skips without it.
//
// A real colony is founded for one stand-in player, left without a mayor, and taken by another:
//   - a colony somebody founded has a mayor, and cannot be taken over
//   - left without one it is nobody's, on Minecolonies' books and on ours
//   - it is paid no founding grant while nobody owns it
//   - a player who walks in is told, once, that it has no mayor; nobody is told once it has one
//   - anybody may volunteer, for nothing, and is then its owner everywhere
//   - and then it has a mayor, and cannot be taken again
//   - its first mayor's founding grant is paid to it, they having had none
final class StandingColonyScenario {

    private StandingColonyScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        final ServerPlayer founder = TheeTest.needPlayer(source, report, "a colony needs a Player to found it");
        if (founder == null) {
            return;
        }
        if (!ColonyIntegration.isAvailable()) {
            report.skip("Minecolonies is not loaded (run the rig with -Pcolonies)");
            return;
        }
        final TestFixtures.Fixture fixture = TestFixtures.settlement(server, founder, "standing", 0, null, 1);
        if (fixture == null || !fixture.bound()) {
            report.skip("could not create a bound colony");
            return;
        }
        final ColonyIntegration.ColonyRef ref = fixture.colony();
        final Settlement record = fixture.settlement();
        final SettlementData data = SettlementData.get(server);
        final StationLedger ledger = data.ledgerForSettlement(record.id());
        if (!report.check("the colony has a ledger to trade through", ledger != null, "")) {
            return;
        }
        ledger.addStation(record.center());
        try {
            report.check("a colony somebody founded has a mayor", !ColonyIntegration.isUnowned(ref)
                    && founder.getUUID().equals(ColonyIntegration.ownerOf(ref)), "owner=" + ColonyIntegration.ownerOf(ref));
            report.equal("and cannot be taken over", StandingColonies.Result.HAS_A_MAYOR,
                    StandingColonies.volunteer(server, founder, ref));

            report.check("it can be left without one", ColonyIntegration.setUnowned(ref), "");
            report.check("and is then nobody's", ColonyIntegration.isUnowned(ref)
                    && ColonyIntegration.ownerOf(ref) == null, "owner=" + ColonyIntegration.ownerOf(ref));

            record.setOwner(null);
            record.addTreasury(-record.treasury());
            Economy.grantFounders(server, data);
            report.equal("a colony nobody owns is paid no founding grant", 0L, record.treasury());

            final ServerPlayer mayor = net.neoforged.neoforge.common.util.FakePlayerFactory.get(founder.serverLevel(),
                    new GameProfile(UUID.randomUUID(), "theetest_mayor"));
            final var line = StandingColonies.visitorLine(server, mayor, ref);
            report.check("a visitor is told it has no mayor, and the command",
                    line != null && line.getString().endsWith("/mayor volunteer"), "line=" + line);
            report.check("only the first time", StandingColonies.visitorLine(server, mayor, ref) == null, "");
            report.check("another visitor is told too", StandingColonies.visitorLine(server, founder, ref) != null, "");
            report.check("the map shows it, with no mayor", onMap(data, record) != null && onMap(data, record).noMayor(),
                    "node=" + onMap(data, record));
            ledger.removeStation(record.center());
            report.check("and still does with no caravan station", onMap(data, record) != null
                    && !onMap(data, record).station(), "node=" + onMap(data, record));
            ledger.addStation(record.center());
            report.equal("no colony here, nothing to volunteer for", StandingColonies.Result.NOT_IN_A_COLONY,
                    StandingColonies.volunteer(server, mayor, null));
            report.equal("anybody may volunteer as its mayor", StandingColonies.Result.OK,
                    StandingColonies.volunteer(server, mayor, ref));
            report.check("and is then its owner", !ColonyIntegration.isUnowned(ref)
                    && mayor.getUUID().equals(ColonyIntegration.ownerOf(ref)), "owner=" + ColonyIntegration.ownerOf(ref));
            report.check("on our record as well", record.owner().filter(mayor.getUUID()::equals).isPresent(),
                    "owner=" + record.owner());
            report.check("the map no longer says it has no mayor",
                    onMap(data, record) != null && !onMap(data, record).noMayor(), "node=" + onMap(data, record));
            final ServerPlayer later = net.neoforged.neoforge.common.util.FakePlayerFactory.get(founder.serverLevel(),
                    new GameProfile(UUID.randomUUID(), "theetest_later"));
            report.check("a visitor to a colony with a mayor is told nothing",
                    StandingColonies.visitorLine(server, later, ref) == null, "");
            report.equal("so it has a mayor, and cannot be taken again", StandingColonies.Result.HAS_A_MAYOR,
                    StandingColonies.volunteer(server, founder, ref));

            Economy.grantFounders(server, data);
            report.equal("its first mayor's founding grant is paid to it",
                    MarketData.config().economy().foundingGrant(), record.treasury());
        } finally {
            ledger.removeStation(record.center());
        }
    }

    // The colony as the trade map is sent it, or null if it is not on the map.
    private static com.thee.the_e.caravan.TradeMapNetwork.Node onMap(SettlementData data, Settlement record) {
        for (com.thee.the_e.caravan.TradeMapNetwork.Node node : com.thee.the_e.caravan.TradeMapNetwork.nodes(data)) {
            if (node.x() == record.center().getX() && node.z() == record.center().getZ()) {
                return node;
            }
        }
        return null;
    }
}
