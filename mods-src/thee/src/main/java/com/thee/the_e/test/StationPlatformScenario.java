package com.thee.the_e.test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.thee.the_e.caravan.StationPlatform;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.PlatformParcel;
import com.thee.the_e.stock.StationLedger;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

// THE TRAIN PLATFORM (thee 1.52.0, gonkhub/gonkas-mc-nations#35), without Minecolonies: the hands'
// walking needs a real game, but where the goods are at every step is all StationPlatform, checked
// here on a bare station ledger.
//   - no hands: train cargo lands in the station at once, as before 1.52.0
//   - hands at work: it waits on the platform, and is not the colony's stock yet
//   - a hand carrying it in makes it stock; carrying more than is there moves only what is there
//   - hands gone: what was left on the platform lands by itself
//   - outgoing: nothing loads until a hand carries it out, then only that much
final class StationPlatformScenario {

    private static final int COLONY = -970_001;

    private StationPlatformScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        final SettlementData data = SettlementData.get(server);
        final TestFixtures.Fixture fix = TestFixtures.settlement(server, null, "Platform", 0, null, 0);
        if (fix == null) {
            report.skip("settlement fixture unavailable");
            return;
        }
        final Settlement here = fix.settlement();
        final StationLedger ledger = data.ledgerForColonyOrCreate(COLONY, here.dimension());
        ledger.addStation(here.center());
        ledger.bindSettlement(here.id());
        try {
            check(server, data, report, here, ledger);
        } finally {
            for (var entry : Map.copyOf(ledger.goods()).entrySet()) {
                data.stock(here).withdraw(entry.getKey(), entry.getValue());
            }
            for (PlatformParcel parcel : List.copyOf(ledger.platformIn())) {
                ledger.takeFromPlatform(parcel, parcel.count());
            }
            ledger.clearStagedOut();
            ledger.markHandsActive(Long.MIN_VALUE);
            List.copyOf(ledger.stations()).forEach(ledger::removeStation);
            ledger.bindSettlement(null);
        }
    }

    private static void check(MinecraftServer server, SettlementData data, TheeTest.Report report, Settlement here,
            StationLedger ledger) {
        final long now = server.overworld().getGameTime();
        final Item iron = Items.IRON_INGOT;

        // ---- no hands ----
        ledger.markHandsActive(Long.MIN_VALUE);
        report.equal("with no hands, 40 iron off a train are taken", 40,
                StationPlatform.receive(server, data, here, new PlatformParcel(iron, 40, Optional.empty()), now));
        report.equal("and land in the station at once", 40, data.stock(here).count(iron));
        report.check("leaving the platform empty", ledger.platformIn().isEmpty(), "");

        // ---- hands at work ----
        ledger.markHandsActive(now + 1_200L);
        StationPlatform.receive(server, data, here, new PlatformParcel(iron, 100, Optional.empty()), now);
        report.equal("with hands, 100 more wait on the platform", 100,
                ledger.platformIn().isEmpty() ? 0 : ledger.platformIn().get(0).count());
        report.equal("and are not stock yet", 40, data.stock(here).count(iron));
        final PlatformParcel parcel = ledger.platformIn().get(0);
        report.equal("a hand carries in a stack", 64, StationPlatform.carryIn(server, data, here, parcel, 64, now));
        report.equal("which is now stock", 104, data.stock(here).count(iron));
        report.equal("a second hand asking for 64 gets only the 36 left", 36,
                StationPlatform.carryIn(server, data, here, parcel, 64, now));
        report.check("and the platform is clear", ledger.platformIn().isEmpty(), "");

        // ---- hands gone ----
        StationPlatform.receive(server, data, here, new PlatformParcel(iron, 20, Optional.empty()), now);
        ledger.markHandsActive(Long.MIN_VALUE);
        StationPlatform.tick(server, data, now);
        report.equal("when the hands stop, what was left lands by itself", 160, data.stock(here).count(iron));

        // ---- outgoing ----
        ledger.markHandsActive(now + 1_200L);
        report.equal("with hands, nothing loads that has not been carried out", 0,
                StationPlatform.loadable(data, here, iron, 50, now));
        StationPlatform.carriedOut(data, here, iron, 30);
        report.equal("then only what was carried out", 30, StationPlatform.loadable(data, here, iron, 50, now));
        StationPlatform.loaded(data, here, iron, 30);
        report.equal("and a train taking it uses it up", 0, ledger.stagedOut(iron));
        ledger.markHandsActive(Long.MIN_VALUE);
        report.equal("with no hands, everything waiting loads", 50, StationPlatform.loadable(data, here, iron, 50, now));
    }
}
