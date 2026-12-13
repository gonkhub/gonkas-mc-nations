package com.thee.the_e.test;

import java.util.Map;
import java.util.UUID;

import com.mojang.authlib.GameProfile;
import com.thee.the_e.colony.ColonyIntegration;
import com.thee.the_e.mayor.Mayor;
import com.thee.the_e.mayor.MayorPlan;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.settlement.StandingColonies;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

// THE PUPPET MAYOR IN A REAL COLONY (#121). A generated village, woken with no mayor (as
// StandingVillageScenario does), then:
//   - nobody owns it, so the mayor runs it, and nobody can switch that off
//   - it reads the village: every hut, its town hall, its citizens
//   - nobody real is in it, so the server's pass leaves it alone
//   - asked anyway, it thinks; with nobody at work in the builder's hut it waits
//   - a project under way (the owner's own) means it starts nothing
//   - a volunteer takes it over: the puppet goes off and the volunteer is the mayor (Q10)
//   - only the owner may switch it back on, or set its budget
//   - switched on, it runs; and nobody else can volunteer for it (Q10)
// Needs real Minecolonies (the rig's -Pcolonies). Development runs only: a village cannot be put back.
//
// NOT COVERED: a staffed builder's upgrade being carried out (citizens need a player nearby to
// tick), and the real presence test (the rig has no players).
final class MayorScenario {

    // Away from StandingVillageScenario's sites, so each has a village of its own.
    private static final int[][] SITES = {{2400, 0}, {0, 2400}, {-2400, 0}, {0, -2400}, {2400, 2400}, {-2400, -2400}};

    private MayorScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MinecraftServer server = source.getServer();
        if (!ColonyIntegration.isAvailable()) {
            report.skip("Minecolonies is not loaded (run the rig with -Pcolonies)");
            return;
        }
        if (net.neoforged.fml.loading.FMLEnvironment.production) {
            report.skip("places a whole village, which cannot be put back; development runs only");
            return;
        }
        final ServerLevel level = server.overworld();
        final Map<BlockPos, ColonyIntegration.Dormant> village = StandingVillageScenario.place(source, level, SITES);
        if (village == null) {
            report.skip("no village could be placed");
            return;
        }
        final SettlementData data = SettlementData.get(server);
        ColonyIntegration.ColonyRef ref = null;
        try {
            StandingColonies.pass(server, (l, p) -> true);
            final BlockPos hall = village.entrySet().stream()
                    .filter(entry -> entry.getValue() == ColonyIntegration.Dormant.TOWN_HALL)
                    .map(Map.Entry::getKey).findFirst().orElseThrow();
            ref = ColonyIntegration.colonyAt(server, level.dimension(), hall);
            if (!report.check("the village woke as a colony", ref != null, "")) {
                return;
            }
            TestFixtures.rememberColony(level, ref.id());
            final Settlement record = data.byId(SettlementData.idForColony(ref));
            if (!report.check("it is on our books", record != null, "")) {
                return;
            }

            report.check("nobody owns it, so the mayor runs it", Mayor.runs(ref, record), "");
            final ServerPlayer stranger = net.neoforged.neoforge.common.util.FakePlayerFactory.get(level,
                    new GameProfile(UUID.randomUUID(), "theetest_stranger"));
            report.equal("and nobody can switch it off", Mayor.Change.NO_OWNER,
                    Mayor.setPuppet(server, stranger, ref, false));

            final MayorPlan.Census census = ColonyIntegration.mayorCensus(ref);
            if (!report.check("it reads the village", census != null, "")) {
                return;
            }
            report.equal("every hut", village.size(), census.huts().size());
            report.equal("its town hall", hall, census.townHall());
            report.check("and the builder's hut", census.huts().stream().anyMatch(h -> MayorPlan.BUILDER.equals(h.type())),
                    "types=" + census.huts().stream().map(MayorPlan.Hut::type).toList());

            report.check("nobody real is in it", !ColonyIntegration.mayorPresent(ref), "");
            final MayorPlan.Step first = Mayor.think(server, ref, record);
            report.check("asked anyway, it thinks: with nobody in the builder's hut it waits",
                    first instanceof MayorPlan.Waiting || first instanceof MayorPlan.Busy, first.describe());

            // Asked for as a player's click asks, Minecolonies refuses: no builder is at work (the
            // village has no citizens yet), the same refusal a player would get.
            final BlockPos builder = census.huts().stream().filter(h -> MayorPlan.BUILDER.equals(h.type()))
                    .map(MayorPlan.Hut::pos).findFirst().orElseThrow();
            report.check("with no builder at work, Minecolonies refuses the upgrade, as for a player",
                    !ColonyIntegration.mayorRequestUpgrade(ref, builder), "");
            // A project under way, as an owner's own would be.
            report.check("a project under way", ColonyIntegration.addWorkOrderForTest(ref, builder),
                    "project=" + ColonyIntegration.mayorProject(ref));
            report.equal("and the mayor starts nothing", MayorPlan.Busy.class, Mayor.think(server, ref, record).getClass());

            final ServerPlayer mayor = net.neoforged.neoforge.common.util.FakePlayerFactory.get(level,
                    new GameProfile(UUID.randomUUID(), "theetest_mayor"));
            record.mayor().setEnabled(true);
            report.equal("a volunteer takes it over", StandingColonies.Result.OK,
                    StandingColonies.volunteer(server, mayor, ref));
            report.check("the puppet goes off; the volunteer is the mayor", !Mayor.runs(ref, record)
                    && !record.mayor().enabled(), "");
            report.equal("a stranger cannot switch it on", Mayor.Change.NOT_THE_OWNER,
                    Mayor.setPuppet(server, stranger, ref, true));
            report.equal("nor set its budget", Mayor.Change.NOT_THE_OWNER, Mayor.setBudget(server, stranger, ref, 10L));
            report.equal("the owner can", Mayor.Change.OK, Mayor.setPuppet(server, mayor, ref, true));
            report.equal("and set the budget", Mayor.Change.OK, Mayor.setBudget(server, mayor, ref, 900L));
            report.check("switched on, it runs, within that budget", Mayor.runs(ref, record)
                    && Mayor.budget(record) == 900L, "budget=" + Mayor.budget(record));
            report.equal("a puppeted colony is still its owner's: nobody else can volunteer",
                    StandingColonies.Result.HAS_A_MAYOR, StandingColonies.volunteer(server, stranger, ref));
        } finally {
            if (ref != null) {
                data.remove(SettlementData.idForColony(ref));
            }
            StandingColonies.clear();
        }
    }
}
