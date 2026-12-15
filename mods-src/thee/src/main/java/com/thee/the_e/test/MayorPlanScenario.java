package com.thee.the_e.test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.mojang.serialization.JsonOps;
import com.thee.the_e.mayor.MayorPlan;
import com.thee.the_e.mayor.MayorState;
import com.thee.the_e.mayor.Temperament;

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
//   - temperaments (#134): every one finishes the same town from nothing, in its own order; the
//     roll is the same for one colony and spread over all five; it is saved, and an old save
//     without it rolls the same one again; a trader keeps less back, a fisher and farmer sell
//     their own goods first (MayorScenario: it needs Minecolonies)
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

        temperaments(report);
    }

    // ---- temperaments (#134) ------------------------------------------------------------------

    private record Sim(java.util.TreeMap<String, List<Integer>> town, List<String> order, String end) {
    }

    // Grows a colony from a town hall and one builder, doing whatever the planner says, with every
    // citizen housed as soon as there is room and nothing locked or cooling, until it is finished.
    private static Sim grow(Temperament temperament) {
        final List<MayorPlan.Hut> huts = new ArrayList<>(List.of(hut(MayorPlan.TOWN_HALL, 0, 1),
                hut(MayorPlan.BUILDER, 10, 1)));
        final List<String> order = new ArrayList<>();
        int placed = 0;
        String end = "ran out of steps";
        for (int i = 0; i < 400; i++) {
            int housing = 0;
            for (MayorPlan.Hut each : huts) {
                housing += each.type().equals(MayorPlan.RESIDENCE) ? each.level() : 0;
            }
            final MayorPlan.Step step = MayorPlan.next(new MayorPlan.Census(huts, housing, housing, null, Map.of(), HALL),
                    key -> false, temperament);
            if (step instanceof MayorPlan.Build build) {
                huts.add(new MayorPlan.Hut(build.type(), new BlockPos((placed % 10) * 6, 64, 6 + (placed / 10) * 6), 1, 5,
                        true));
                placed++;
                order.add(build.type() + " 1");
            } else if (step instanceof MayorPlan.Upgrade upgrade) {
                final MayorPlan.Hut was = upgrade.hut();
                huts.set(huts.indexOf(was), new MayorPlan.Hut(was.type(), was.pos(), upgrade.target(), was.max(), true));
                order.add(was.type() + " " + upgrade.target());
            } else {
                end = step instanceof MayorPlan.Finished ? "finished" : step.describe();
                break;
            }
        }
        final java.util.TreeMap<String, List<Integer>> town = new java.util.TreeMap<>();
        for (MayorPlan.Hut each : huts) {
            town.computeIfAbsent(each.type(), key -> new ArrayList<>()).add(each.level());
        }
        town.values().forEach(levels -> levels.sort(null));
        return new Sim(town, order, end);
    }

    private static void temperaments(TheeTest.Report report) {
        final Sim plain = grow(null);
        report.equal("from nothing, the plain list finishes", "finished", plain.end());
        report.check("as the Q1 town: town hall 2, builder 3, housing 22",
                plain.town().get(MayorPlan.TOWN_HALL).equals(List.of(2)) && plain.town().get(MayorPlan.BUILDER).equals(List.of(3))
                        && plain.town().get(MayorPlan.RESIDENCE).stream().mapToInt(Integer::intValue).sum() == 22,
                plain.town().toString());
        final java.util.Set<List<String>> orders = new java.util.HashSet<>();
        for (Temperament temperament : Temperament.values()) {
            final Sim sim = grow(temperament);
            report.equal("a " + temperament.id() + " finishes from nothing", "finished", sim.end());
            // Its extras, then the rest must be the plain town exactly.
            final java.util.TreeMap<String, List<Integer>> core = new java.util.TreeMap<>(sim.town());
            if (temperament == Temperament.FISHER) {
                report.equal("a fisher builds a second dock", List.of(1, 1), core.get(MayorPlan.FISHERMAN));
                core.put(MayorPlan.FISHERMAN, List.of(1));
            }
            if (temperament == Temperament.FARMER) {
                report.equal("a farmer raises its dining hall", List.of(2), core.get("minecolonies:cook"));
                core.put("minecolonies:cook", List.of(1));
            }
            report.equal("a " + temperament.id() + " finishes the same town", plain.town(), core);
            orders.add(sim.order());
        }
        report.equal("all five build in a different order", 5, orders.size());
        final List<String> builder = grow(Temperament.BUILDER).order();
        final List<String> trader = grow(Temperament.TRADER).order();
        report.check("the basics come first for all: the station before anything a temperament moves",
                builder.indexOf(MayorPlan.STATION + " 1") < builder.indexOf(MayorPlan.BUILDER + " 2")
                        && trader.indexOf(MayorPlan.STATION + " 1") < trader.indexOf("minecolonies:gatehouse 1"), "");
        report.check("a builder raises its builder before its gatehouse, a trader the other way round",
                builder.indexOf(MayorPlan.BUILDER + " 2") < builder.indexOf("minecolonies:gatehouse 1")
                        && trader.indexOf("minecolonies:gatehouse 1") < trader.indexOf(MayorPlan.BUILDER + " 2"),
                builder + " / " + trader);

        // The roll.
        final java.util.UUID one = java.util.UUID.fromString("6f1c2a4e-9b3d-4c7e-8a21-0d5e6f7a8b9c");
        report.check("one colony always rolls the same", Temperament.roll(one) == Temperament.roll(
                java.util.UUID.fromString(one.toString())), "");
        final Map<Temperament, Integer> spread = new java.util.EnumMap<>(Temperament.class);
        for (int i = 0; i < 1000; i++) {
            spread.merge(Temperament.roll(java.util.UUID.nameUUIDFromBytes(("colony " + i).getBytes(
                    java.nio.charset.StandardCharsets.UTF_8))), 1, Integer::sum);
        }
        report.check("a thousand colonies spread over all five", spread.size() == 5
                && spread.values().stream().allMatch(count -> count >= 120), spread.toString());

        // Saved with it, and an old save without it.
        final MayorState rolled = new MayorState();
        report.check("rolled once, then kept", rolled.settleTemperament(one) && !rolled.settleTemperament(one)
                && rolled.temperament() == Temperament.roll(one), "");
        final com.google.gson.JsonElement saved = MayorState.CODEC.encodeStart(JsonOps.INSTANCE, rolled).getOrThrow();
        final MayorState withIt = MayorState.CODEC.parse(JsonOps.INSTANCE, saved).getOrThrow();
        report.check("the temperament is saved and comes back", withIt.temperament() == Temperament.roll(one)
                && !withIt.settleTemperament(one), saved.toString());
        final com.google.gson.JsonElement old = MayorState.CODEC.encodeStart(JsonOps.INSTANCE, new MayorState()).getOrThrow();
        final MayorState without = MayorState.CODEC.parse(JsonOps.INSTANCE, old).getOrThrow();
        report.check("a save from before temperaments loads, and rolls the same one", !old.toString().contains("temperament")
                && without.temperament() == null && without.settleTemperament(one)
                && without.temperament() == Temperament.roll(one), old.toString());
        // The owner's choice replaces the roll, and is what is saved (2026-12-15).
        final Temperament notRolled = Temperament.roll(one).next();
        withIt.setTemperament(notRolled);
        final MayorState chosen = MayorState.CODEC.parse(JsonOps.INSTANCE,
                MayorState.CODEC.encodeStart(JsonOps.INSTANCE, withIt).getOrThrow()).getOrThrow();
        report.check("an owner's choice replaces the roll and is saved", chosen.temperament() == notRolled
                && !chosen.settleTemperament(one), "");
        Temperament walk = Temperament.BUILDER;
        final java.util.Set<Temperament> seen = java.util.EnumSet.noneOf(Temperament.class);
        for (int i = 0; i < Temperament.values().length; i++) {
            seen.add(walk);
            walk = walk.next();
        }
        report.check("the page's button walks through every temperament and back round",
                walk == Temperament.BUILDER && seen.size() == Temperament.values().length, seen.toString());
        withIt.setTemperament(Temperament.roll(one));
        withIt.handOver();
        report.check("a hand-over keeps it", withIt.temperament() == Temperament.roll(one), "");
        report.equal("the Mayor page's line", "Trader \u2014 keen to sell.", Temperament.TRADER.describe());
    }

    private static MayorPlan.Hut hut(String type, int x, int level) {
        return new MayorPlan.Hut(type, new BlockPos(x, 64, 0), level, 5, true);
    }

    private static MayorPlan.Census census(List<MayorPlan.Hut> huts, int citizens, int housing, String project) {
        return new MayorPlan.Census(huts, citizens, housing, project, Map.of(), HALL);
    }
}
