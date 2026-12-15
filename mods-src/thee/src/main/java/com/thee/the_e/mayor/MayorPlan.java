package com.thee.the_e.mayor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.jetbrains.annotations.Nullable;

import net.minecraft.core.BlockPos;

// WHAT THE PUPPET MAYOR BUILDS NEXT (#121, docs/PUPPET-MAYOR.md 3.2). A pure function over a
// census of the colony, so it can be tested with no Minecolonies at all.
//
// The rule is a fixed priority list; the first line that is unmet AND possible now wins. A line
// that cannot go ahead now (research not done, no builder of the level, cooling down after a
// failure) is skipped, not waited on. When every line is met the town is FINISHED: the user's
// ruling (2026-12-13, Q1) is a town of about 20 citizens at Town Hall level 2 with "all the basics",
// and "it actually shouldn't build forever."
public final class MayorPlan {

    public static final String BUILDER = "minecolonies:builder";
    public static final String TOWN_HALL = "minecolonies:townhall";
    public static final String RESIDENCE = "minecolonies:residence";
    public static final String STATION = "thee:caravanstation";
    public static final String FISHERMAN = "minecolonies:fisherman";

    // Housing the finished town is built for: ~17 jobs and a few spare hands.
    public static final int HOUSING_TARGET = 22;
    // Residences are raised to this level before another is built, when the builder can.
    public static final int RESIDENCE_LEVEL = 3;
    // Minecolonies' own limit: no staffed Builder within 100 blocks gives "builders too far"
    // (WorkOrderBuilding.tooFarFromAnyBuilder, distSqr <= 10000).
    public static final int BUILDER_REACH = 100;

    // One line of the list: `count` buildings of `type`, each at least `level`.
    public record Goal(String type, int count, int level, boolean optional) {
        static Goal of(String type, int count, int level) {
            return new Goal(type, count, level, false);
        }
    }

    // The pieces of the list. A null entry is the housing line, worked out from the citizens.
    private static final List<List<Goal>> BASICS = List.of(
            List.of(Goal.of(BUILDER, 1, 1)),
            List.of(Goal.of(STATION, 1, 1)),
            java.util.Collections.singletonList(null),
            List.of(Goal.of("minecolonies:farmer", 1, 1), Goal.of("minecolonies:lumberjack", 1, 1),
                    Goal.of("minecolonies:cook", 1, 1), Goal.of("minecolonies:warehouse", 1, 1),
                    Goal.of("minecolonies:deliveryman", 1, 1)));
    // Only where there is water to put it on (4.4); an inland town has none and is finished
    // without it.
    private static final List<Goal> FISH = List.of(new Goal(FISHERMAN, 1, 1, true));
    private static final List<Goal> GATE = List.of(Goal.of("minecolonies:gatehouse", 1, 1));
    private static final List<Goal> HALL2 = List.of(Goal.of(BUILDER, 1, 2), Goal.of(TOWN_HALL, 1, 2));
    private static final List<Goal> LEARN = List.of(Goal.of("minecolonies:university", 1, 1),
            Goal.of("minecolonies:hospital", 1, 1));
    private static final List<Goal> SMELT = List.of(Goal.of("minecolonies:miner", 1, 2),
            Goal.of("minecolonies:smeltery", 1, 1));
    private static final List<Goal> BUILDER3 = List.of(Goal.of(BUILDER, 1, 3));
    private static final List<Goal> SAW = List.of(Goal.of("minecolonies:lumberjack", 1, 3),
            Goal.of("minecolonies:sawmill", 1, 1));
    private static final List<Goal> STONE = List.of(Goal.of("minecolonies:miner", 1, 3),
            Goal.of("minecolonies:stonemason", 1, 1), Goal.of("minecolonies:blacksmith", 1, 1));
    private static final List<Goal> GUARDS = List.of(Goal.of("minecolonies:guardtower", 2, 1));
    private static final List<Goal> FIELDS = List.of(Goal.of("minecolonies:farmer", 2, 1));
    private static final List<Goal> COURIERS = List.of(Goal.of("minecolonies:deliveryman", 2, 1),
            Goal.of("minecolonies:warehouse", 1, 2));
    // Extras (#134): optional, so a town is finished without them; built when they can be.
    private static final List<Goal> SECOND_DOCK = List.of(new Goal(FISHERMAN, 2, 1, true));
    private static final List<Goal> KITCHEN = List.of(new Goal("minecolonies:cook", 1, 2, true));

    // The list as it stood before temperaments (docs/PUPPET-MAYOR.md 3.2).
    public static final List<List<Goal>> LINES = lines(BASICS, FISH, GATE, HALL2, LEARN, SMELT, BUILDER3, SAW, STONE,
            GUARDS, FIELDS, COURIERS);

    // THE TEMPERAMENTS (#134). The shared basics come first for every one; after them each takes
    // the SAME remaining lines in its own order, so every one ends as the same finished town (Q1),
    // and only a fisher's second dock and a farmer's bigger kitchen are extra.
    private static final Map<Temperament, List<List<Goal>>> BY_TEMPERAMENT = Map.of(
            Temperament.BUILDER, lines(BASICS, HALL2, BUILDER3, GATE, FISH, LEARN, SMELT, SAW, STONE, GUARDS,
                    FIELDS, COURIERS),
            Temperament.TRADER, lines(BASICS, GATE, COURIERS, FISH, HALL2, LEARN, SMELT, BUILDER3, SAW, STONE,
                    FIELDS, GUARDS),
            Temperament.FISHER, lines(BASICS, FISH, SECOND_DOCK, GATE, HALL2, LEARN, SMELT, BUILDER3, SAW, STONE,
                    GUARDS, FIELDS, COURIERS),
            Temperament.FARMER, lines(BASICS, FIELDS, KITCHEN, FISH, GATE, HALL2, LEARN, SMELT, BUILDER3, SAW,
                    STONE, GUARDS, COURIERS),
            Temperament.SCHOLAR, lines(BASICS, LEARN, HALL2, FISH, GATE, SMELT, BUILDER3, SAW, STONE, GUARDS,
                    FIELDS, COURIERS));

    @SafeVarargs
    private static List<List<Goal>> lines(List<List<Goal>> basics, List<Goal>... rest) {
        final List<List<Goal>> out = new ArrayList<>(basics);
        out.addAll(List.of(rest));
        return java.util.Collections.unmodifiableList(out);
    }

    // The list a colony of this temperament walks; null for the plain one.
    public static List<List<Goal>> lines(@Nullable Temperament temperament) {
        return temperament == null ? LINES : BY_TEMPERAMENT.get(temperament);
    }

    // Every hut type the list names, for the bridge to read research gates for. The temperaments
    // name the same types.
    public static List<String> types() {
        final List<String> out = new ArrayList<>();
        for (List<Goal> line : LINES) {
            for (Goal goal : line) {
                final String type = goal == null ? RESIDENCE : goal.type();
                if (!out.contains(type)) {
                    out.add(type);
                }
            }
        }
        return out;
    }

    // One building of the colony. `staffed`: a citizen works there (only read for builders).
    public record Hut(String type, BlockPos pos, int level, int max, boolean staffed) {
    }

    // What the mayor reads before it decides. `unlockedTo` is, per hut type with a research
    // gate, the highest level research lets it be built to (0 = locked); a type with no gate is
    // absent. `project` names the build or upgrade under way, null when none. `occupied` is the
    // box every building takes (IBuilding.getCorners), for the site search.
    public record Census(List<Hut> huts, int citizens, int housing, @Nullable String project,
            Map<String, Integer> unlockedTo, BlockPos townHall, List<net.minecraft.world.phys.AABB> occupied) {
        public Census(List<Hut> huts, int citizens, int housing, @Nullable String project,
                Map<String, Integer> unlockedTo, BlockPos townHall) {
            this(huts, citizens, housing, project, unlockedTo, townHall, List.of());
        }
    }

    public sealed interface Step permits Upgrade, Build, Busy, Waiting, Finished {
        String describe();
    }

    public record Upgrade(Hut hut, int target) implements Step {
        public String describe() {
            return (hut.level() == 0 ? "build " : "upgrade ") + hut.type() + " at " + hut.pos().toShortString()
                    + " to level " + target;
        }
    }

    public record Build(String type) implements Step {
        public String describe() {
            return "place a new " + type;
        }
    }

    public record Busy(String project) implements Step {
        public String describe() {
            return "busy: " + project;
        }
    }

    public record Waiting(String reason) implements Step {
        public String describe() {
            return "waiting: " + reason;
        }
    }

    public record Finished() implements Step {
        public String describe() {
            return "the town is finished";
        }
    }

    // A cool-down key: a new building of a type, or one building.
    public static String buildKey(String type) {
        return "build:" + type;
    }

    public static String hutKey(Hut hut) {
        return hut.type() + "@" + hut.pos().toShortString();
    }

    public interface Cooling {
        boolean blocked(String key);
    }

    private MayorPlan() {
    }

    public static Step next(Census census, Cooling cooling) {
        return next(census, cooling, null);
    }

    public static Step next(Census census, Cooling cooling, @Nullable Temperament temperament) {
        if (census.project() != null) {
            return new Busy(census.project());
        }
        final boolean anyBuilder = census.huts().stream().anyMatch(hut -> BUILDER.equals(hut.type()) && hut.staffed()
                && hut.level() >= 1);
        if (!anyBuilder) {
            // Line 1 is a Builder, but a Builder cannot build itself from nothing: the village's
            // own has to be staffed first. Nothing to do until a citizen takes the job.
            return new Waiting("no builder at work");
        }
        String reason = null;
        boolean unmet = false;
        for (List<Goal> line : lines(temperament)) {
            for (Goal goal : line) {
                final Outcome outcome = goal == null ? housing(census, cooling) : goal(census, goal, cooling);
                if (outcome == null) {
                    continue;
                }
                if (outcome.step != null) {
                    return outcome.step;
                }
                if (goal == null || !goal.optional()) {
                    unmet = true;
                    if (reason == null) {
                        reason = outcome.reason;
                    }
                }
            }
        }
        return unmet ? new Waiting(reason) : new Finished();
    }

    // null: met. Otherwise a step to take, or the reason it cannot be taken now.
    private record Outcome(@Nullable Step step, @Nullable String reason) {
        static Outcome take(Step step) {
            return new Outcome(step, null);
        }

        static Outcome blocked(String reason) {
            return new Outcome(null, reason);
        }
    }

    @Nullable
    private static Outcome goal(Census census, Goal goal, Cooling cooling) {
        final List<Hut> huts = ofType(census, goal.type());
        // The best `count` of them stand for the goal; extra ones a village came with are kept
        // and left alone.
        final List<Hut> counted = huts.stream().sorted(Comparator.comparingInt(Hut::level).reversed())
                .limit(goal.count()).toList();
        if (counted.size() < goal.count()) {
            return build(census, goal.type(), cooling);
        }
        final Hut low = counted.stream().filter(hut -> hut.level() < goal.level())
                .min(Comparator.comparingInt(Hut::level).thenComparingDouble(hut -> hut.pos().distSqr(census.townHall())))
                .orElse(null);
        return low == null ? null : upgrade(census, low, cooling);
    }

    // Line 3: room for every citizen and two more, up to the finished town's housing.
    @Nullable
    private static Outcome housing(Census census, Cooling cooling) {
        final int wanted = Math.min(census.citizens() + 2, HOUSING_TARGET);
        if (census.housing() >= wanted) {
            return null;
        }
        // Raise a residence before building another, where the builder can.
        final List<Hut> homes = ofType(census, RESIDENCE).stream()
                .filter(hut -> hut.level() < Math.min(RESIDENCE_LEVEL, hut.max()))
                .sorted(Comparator.comparingInt(Hut::level).thenComparingDouble(hut -> hut.pos().distSqr(census.townHall())))
                .toList();
        for (Hut home : homes) {
            final Outcome up = upgrade(census, home, cooling);
            if (up.step != null) {
                return up;
            }
        }
        return build(census, RESIDENCE, cooling);
    }

    private static Outcome build(Census census, String type, Cooling cooling) {
        if (TOWN_HALL.equals(type)) {
            return Outcome.blocked("the colony has no town hall");
        }
        if (unlockedTo(census, type) < 1) {
            return Outcome.blocked(type + " needs research");
        }
        if (cooling.blocked(buildKey(type))) {
            return Outcome.blocked("a new " + type + " is cooling down");
        }
        return Outcome.take(new Build(type));
    }

    private static Outcome upgrade(Census census, Hut hut, Cooling cooling) {
        final int target = hut.level() + 1;
        if (target > hut.max()) {
            return Outcome.blocked(hut.type() + " is at its highest level");
        }
        if (unlockedTo(census, hut.type()) < target) {
            return Outcome.blocked(hut.type() + " level " + target + " needs research");
        }
        if (!builderFor(census, hut, target)) {
            return Outcome.blocked("no builder of level " + target + " near " + hut.type());
        }
        if (cooling.blocked(hutKey(hut))) {
            return Outcome.blocked(hut.type() + " at " + hut.pos().toShortString() + " is cooling down");
        }
        return Outcome.take(new Upgrade(hut, target));
    }

    // AbstractWorkOrder.canBeResolved: a staffed Builder of level >= target; a Builder may also
    // raise ITSELF one level (BuildingBuilder.canBeBuiltByBuilder). Within reach of the site.
    static boolean builderFor(Census census, Hut hut, int target) {
        final double reach = (double) BUILDER_REACH * BUILDER_REACH;
        for (Hut builder : ofType(census, BUILDER)) {
            if (!builder.staffed() || builder.pos().distSqr(hut.pos()) > reach) {
                continue;
            }
            if (builder.level() >= target || (builder.pos().equals(hut.pos()) && builder.level() + 1 == target)) {
                return true;
            }
        }
        return false;
    }

    static int unlockedTo(Census census, String type) {
        return census.unlockedTo().getOrDefault(type, Integer.MAX_VALUE);
    }

    static List<Hut> ofType(Census census, String type) {
        final List<Hut> out = new ArrayList<>();
        for (Hut hut : census.huts()) {
            if (type.equals(hut.type())) {
                out.add(hut);
            }
        }
        return out;
    }
}
