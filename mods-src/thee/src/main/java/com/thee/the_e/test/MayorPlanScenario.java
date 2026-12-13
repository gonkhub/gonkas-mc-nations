package com.thee.the_e.test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.mojang.serialization.JsonOps;
import com.thee.the_e.mayor.MayorPlan;
import com.thee.the_e.mayor.MayorState;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;

// THE PUPPET MAYOR'S PLANNER (#121, docs/PUPPET-MAYOR.md 3.2): what it builds next, worked out
// over made-up colonies. Needs no Minecolonies; the planner is plain Java.
//   - nothing starts while a project is under way, the owner's included
//   - nothing while no builder is at work
//   - the first unmet line wins, in the list's order
//   - housing comes before the rest, and a residence is raised before another is built
//   - a line that cannot go now (research, builder level, cooling down) is skipped, not waited on
//   - a builder may raise itself one level
//   - the finished town (Q1): every line met, and the fisherman not needed where there is no water
//   - the mayor's saved state comes back the same
final class MayorPlanScenario {

    private static final BlockPos HALL = new BlockPos(0, 64, 0);

    private MayorPlanScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final MayorPlan.Cooling none = key -> false;
        final List<MayorPlan.Hut> village = new ArrayList<>(List.of(
                hut(MayorPlan.TOWN_HALL, 0, 1),
                hut(MayorPlan.BUILDER, 10, 1),
                hut(MayorPlan.RESIDENCE, 20, 1),
                hut("minecolonies:farmer", 30, 1)));

        report.equal("a project under way: nothing starts", MayorPlan.Busy.class,
                MayorPlan.next(census(village, 1, 3, "UPGRADE at 0,64,30"), none).getClass());
        final List<MayorPlan.Hut> idle = new ArrayList<>(village);
        idle.set(1, new MayorPlan.Hut(MayorPlan.BUILDER, new BlockPos(10, 64, 0), 1, 5, false));
        report.equal("no builder at work: it waits", "waiting: no builder at work",
                MayorPlan.next(census(idle, 1, 3, null), none).describe());

        // Housing for 1 + 2 and the citizens fit: the first unmet line is the caravan station.
        report.equal("first, a caravan station", "place a new " + MayorPlan.STATION,
                MayorPlan.next(census(village, 1, 3, null), none).describe());
        village.add(hut(MayorPlan.STATION, 40, 1));

        // Three citizens, room for three: a residence goes up, but builder L1 cannot raise one to
        // L2, so a new one is built instead.
        report.equal("short of housing: builder L1 builds a new residence", "place a new " + MayorPlan.RESIDENCE,
                MayorPlan.next(census(village, 3, 3, null), none).describe());
        final List<MayorPlan.Hut> l2 = new ArrayList<>(village);
        l2.set(1, hut(MayorPlan.BUILDER, 10, 2));
        report.equal("with builder L2 the residence is raised instead",
                "upgrade " + MayorPlan.RESIDENCE + " at 20, 64, 0 to level 2",
                MayorPlan.next(census(l2, 3, 3, null), none).describe());

        // Housing fine: line 4, in its order: farmer met, lumberjack next.
        report.equal("then the basics, in order", "place a new minecolonies:lumberjack",
                MayorPlan.next(census(village, 1, 3, null), none).describe());
        report.equal("a cooling line is skipped, not waited on", "place a new minecolonies:cook",
                MayorPlan.next(census(village, 1, 3, null),
                        key -> key.equals(MayorPlan.buildKey("minecolonies:lumberjack"))).describe());

        // A town with lines 1-6 met: next is builder L2, which the builder does for itself.
        final List<MayorPlan.Hut> town = new ArrayList<>(village);
        for (String type : List.of("minecolonies:lumberjack", "minecolonies:cook", "minecolonies:warehouse",
                "minecolonies:deliveryman", "minecolonies:gatehouse", MayorPlan.FISHERMAN)) {
            town.add(hut(type, 50 + town.size() * 5, 1));
        }
        report.equal("a builder raises itself one level", "upgrade " + MayorPlan.BUILDER + " at 10, 64, 0 to level 2",
                MayorPlan.next(census(town, 1, 3, null), none).describe());

        // Research: the sawmill is locked, the rest of its line goes ahead.
        final List<MayorPlan.Hut> grown = new ArrayList<>();
        for (MayorPlan.Hut each : town) {
            grown.add(each.type().equals(MayorPlan.BUILDER) || each.type().equals(MayorPlan.TOWN_HALL)
                    ? hut(each.type(), each.pos().getX(), 3) : each);
        }
        for (String type : List.of("minecolonies:university", "minecolonies:hospital", "minecolonies:smeltery")) {
            grown.add(hut(type, 200 + grown.size() * 5, 1));
        }
        grown.add(hut("minecolonies:miner", 60, 2));
        grown.add(hut("minecolonies:lumberjack", 310, 3));
        final MayorPlan.Census locked = new MayorPlan.Census(grown, 1, 3, null,
                Map.of("minecolonies:sawmill", 0), HALL);
        report.equal("a hut that needs research is skipped", "upgrade minecolonies:miner at 60, 64, 0 to level 3",
                MayorPlan.next(locked, none).describe());

        // The finished town: everything on the list, no fisherman (inland, so it never placed one).
        final List<MayorPlan.Hut> done = new ArrayList<>();
        for (MayorPlan.Hut each : grown) {
            if (!each.type().equals(MayorPlan.FISHERMAN)) {
                done.add(each);
            }
        }
        done.removeIf(each -> each.type().equals("minecolonies:miner") || each.type().equals("minecolonies:warehouse"));
        done.add(hut("minecolonies:miner", 300, 3));
        done.add(hut("minecolonies:warehouse", 320, 2));
        for (String type : List.of("minecolonies:sawmill", "minecolonies:stonemason", "minecolonies:blacksmith",
                "minecolonies:guardtower", "minecolonies:guardtower", "minecolonies:farmer", "minecolonies:deliveryman")) {
            done.add(hut(type, 400 + done.size() * 5, 1));
        }
        report.equal("every line met, no water: the town is finished", MayorPlan.Finished.class,
                MayorPlan.next(new MayorPlan.Census(done, 20, 22, null, Map.of(), HALL),
                        key -> key.equals(MayorPlan.buildKey(MayorPlan.FISHERMAN))).getClass());
        report.equal("and it does not build houses for ever", MayorPlan.Finished.class,
                MayorPlan.next(new MayorPlan.Census(done, 22, 22, null, Map.of(), HALL),
                        key -> key.equals(MayorPlan.buildKey(MayorPlan.FISHERMAN))).getClass());

        // Saved and read back.
        final MayorState state = new MayorState();
        state.setEnabled(true);
        state.setBudget(1234L);
        state.recordSpend(7L, 300L);
        state.block("build:x", 99L);
        state.setStarted(new MayorState.Project(MayorPlan.BUILDER, new BlockPos(1, 2, 3), 2, 50L));
        final MayorState back = MayorState.CODEC.parse(JsonOps.INSTANCE,
                MayorState.CODEC.encodeStart(JsonOps.INSTANCE, state).getOrThrow()).getOrThrow();
        report.check("the mayor's state comes back the same", back.enabled() && back.budgetSetting() == 1234L
                && back.spentOn(7L) == 300L && back.spentOn(8L) == 0L && back.isBlocked("build:x", 98L)
                && back.started() != null && back.started().target() == 2, "");
        back.handOver();
        report.check("a hand-over switches it off and unsets the budget",
                !back.enabled() && back.budgetSetting() == -1L && back.started() == null, "");
    }

    private static MayorPlan.Hut hut(String type, int x, int level) {
        return new MayorPlan.Hut(type, new BlockPos(x, 64, 0), level, 5, true);
    }

    private static MayorPlan.Census census(List<MayorPlan.Hut> huts, int citizens, int housing, String project) {
        return new MayorPlan.Census(huts, citizens, housing, project, Map.of(), HALL);
    }
}
