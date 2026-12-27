package com.thee.the_e.test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import com.thee.the_e.theE;

import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

// `/theetest` — the scenario harness.
//
// WHY THIS EXISTS. Eight increments shipped without ever being run: 1.18.0, 1.19.0, and 1.22.0
// through 1.27.0. Almost all of them only happen LATE — an empire with vassals, sculk bordering
// a colony, an invasion, a leased mercenary squad — and nobody should have to play a save to
// that point to find out whether a method works. So each scenario FAST-FORWARDS the state it
// needs, asserts what should be true, tears itself down, and reports PASS or FAIL.
//
// THE DESIGN RULES, which are what make this worth having rather than a pile of commands:
//
//   1. ONE COMMAND. `/theetest all` runs everything and prints a summary line. A scenario that
//      needs a hand-built world is a scenario nobody runs twice.
//   2. EVERY CHECK IS NAMED. A failure says which assertion failed and what it saw, not just
//      "scenario 4 failed". Debugging a red test by re-reading the test is a waste of a test.
//   3. CHECKS DO NOT ABORT. One failed assertion does not hide the nine after it, so a single
//      run tells you everything that is broken rather than the first thing.
//   4. SKIP IS A RESULT. A scenario that needs Minecolonies, or Numismatics, or a town hall it
//      cannot build, reports SKIP with the reason. A harness that silently passes when it could
//      not test anything is worse than no harness.
//   5. IT CLEANS UP. Every scenario tears down what it made, and `all` cleans before it starts.
//      Running the suite on a live world must not leave rubble.
//
// OPERATOR ONLY (permission 2), like `/settlement`. It creates and deletes colonies, mints
// spurs and seeds sculk; none of that belongs in a player's hands.
public final class TheeTest {

    private TheeTest() {
    }

    // ---- results ---------------------------------------------------------------------

    public enum Status {
        PASS,
        FAIL,
        SKIP
    }

    // One assertion's outcome.
    public record Check(Status status, String name, String detail) {
    }

    // A scenario's outcome: its checks, plus a skip reason if it never ran.
    public static final class Report {
        private final String scenario;
        private final List<Check> checks = new ArrayList<>();
        private String skipped;

        Report(String scenario) {
            this.scenario = scenario;
        }

        // The assertion helper every scenario uses. Returns the condition so a scenario can
        // bail out of a sequence that cannot continue, without that being the normal case.
        public boolean check(String name, boolean condition, String detail) {
            checks.add(new Check(condition ? Status.PASS : Status.FAIL, name, detail));
            return condition;
        }

        public boolean check(String name, boolean condition) {
            return check(name, condition, "");
        }

        // For a value comparison, so the failure message carries what was actually seen —
        // "expected 2, saw 1" is the whole difference between a useful and a useless failure.
        public boolean equal(String name, Object expected, Object actual) {
            final boolean ok = expected == null ? actual == null : expected.equals(actual);
            return check(name, ok, "expected " + expected + ", saw " + actual);
        }

        // Ends the scenario as SKIP. Not a failure: it means the world this is running on
        // cannot host the test, which is information rather than a bug.
        public void skip(String reason) {
            this.skipped = reason;
        }

        public boolean isSkipped() {
            return skipped != null;
        }

        public String scenario() {
            return scenario;
        }

        public List<Check> checks() {
            return checks;
        }

        public long failures() {
            return checks.stream().filter(c -> c.status() == Status.FAIL).count();
        }

        public Status status() {
            if (skipped != null) {
                return Status.SKIP;
            }
            if (checks.isEmpty()) {
                // A scenario that asserted nothing has not passed; it has done nothing, and
                // saying PASS would be the most misleading thing this harness could do.
                return Status.FAIL;
            }
            return failures() > 0 ? Status.FAIL : Status.PASS;
        }

        String skipReason() {
            return skipped == null ? "" : skipped;
        }
    }

    // The player a scenario is being run by, or null on a server console.
    //
    // SKIPS RATHER THAN THROWS. A dedicated server has no player, and a scenario that needs a
    // body — to strike a Heart, to be near an invasion, to own a colony — cannot run there.
    // Saying so is a result; dying with a CommandSyntaxException is a bug report about the
    // harness.
    @org.jetbrains.annotations.Nullable
    static net.minecraft.server.level.ServerPlayer needPlayer(CommandSourceStack source,
            Report report, String why) {
        final net.minecraft.server.level.ServerPlayer player = source.getPlayer();
        if (player != null) {
            return player;
        }
        // A FAKE PLAYER RATHER THAN A SKIP, where one will do.
        //
        // NeoForge's FakePlayer is a real ServerPlayer that is simply not in the player list,
        // which is exactly the shape `IColonyManager.createColony` and `SculkService.strike`
        // need — one takes a Player to own a colony, the other records who struck. Using one
        // turns six scenarios from "cannot be tested on a console" into real automated
        // coverage of the seams that matter most.
        //
        // WHAT IT STILL CANNOT DO: it is invisible to `ServerLevel.getNearestPlayer`, so an
        // invasion's `require_player_nearby` guard refuses it. That is the guard working, and
        // the invasion scenario says so rather than pretending otherwise.
        final net.minecraft.server.level.ServerPlayer fake = fakePlayer(source);
        if (fake == null) {
            report.skip("needs a player in the world (" + why + ")");
        }
        return fake;
    }

    @org.jetbrains.annotations.Nullable
    private static net.minecraft.server.level.ServerPlayer fakePlayer(CommandSourceStack source) {
        try {
            // The console's source has no level of its own on a dedicated server (found the first
            // time Minecolonies was in the rig, #121): the overworld then.
            final net.minecraft.server.level.ServerLevel level = source.getLevel() != null ? source.getLevel()
                    : source.getServer().overworld();
            final net.minecraft.server.level.ServerPlayer fake =
                    net.neoforged.neoforge.common.util.FakePlayerFactory.getMinecraft(level);
            if (fake == null) {
                return null;
            }
            // Stood where the command was run from, so fixtures are built somewhere sensible
            // rather than at (0, 0, 0) in the void.
            final net.minecraft.world.phys.Vec3 at = source.getPosition();
            fake.setPos(at.x, at.y, at.z);
            return fake;
        } catch (Throwable error) {
            theE.LOGGER.warn("[{}] /theetest: no FakePlayer available", theE.MODID, error);
            return null;
        }
    }

    // A scenario: given a source and a report, set up, assert, tear down.
    public interface Scenario {
        void run(CommandSourceStack source, Report report) throws Exception;
    }

    // ---- the registry ----------------------------------------------------------------

    // Ordered, and the order is BY RISK — the things most likely to be wrong run first, so a
    // run that is interrupted has still tested what mattered most. The list is the risk
    // assessment written down.
    private static final Map<String, Scenario> SCENARIOS = new LinkedHashMap<>();

    private static void register(String name, Scenario scenario) {
        SCENARIOS.put(name, scenario);
    }

    static {
        TestScenarios.registerAll(TheeTest::register);
    }

    // ---- the command -----------------------------------------------------------------

    private static final SuggestionProvider<CommandSourceStack> NAMES = (ctx, builder) ->
            SharedSuggestionProvider.suggest(SCENARIOS.keySet(), builder);

    public static void register(RegisterCommandsEvent event) {
        register(event.getDispatcher());
    }

    private static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("theetest")
                .requires(source -> source.hasPermission(2))
                .executes(TheeTest::list)
                .then(Commands.literal("list").executes(TheeTest::list))
                .then(Commands.literal("all").executes(ctx -> runAll(ctx.getSource())))
                .then(Commands.literal("cleanup").executes(TheeTest::cleanup))
                .then(Commands.literal("run")
                        .then(Commands.argument("scenario", StringArgumentType.string())
                                .suggests(NAMES)
                                .executes(TheeTest::runOne))));
    }

    private static int list(CommandContext<CommandSourceStack> ctx) {
        final CommandSourceStack source = ctx.getSource();
        source.sendSuccess(() -> Component.literal(SCENARIOS.size()
                + " scenario(s), in risk order. /theetest all runs them."), false);
        int index = 1;
        for (String name : SCENARIOS.keySet()) {
            final int at = index++;
            source.sendSuccess(() -> Component.literal("  " + at + ". " + name), false);
        }
        return SCENARIOS.size();
    }

    private static int runOne(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        final CommandSourceStack source = ctx.getSource();
        final String name = StringArgumentType.getString(ctx, "scenario");
        final Scenario scenario = SCENARIOS.get(name);
        if (scenario == null) {
            source.sendFailure(Component.literal("No scenario named '" + name
                    + "'. /theetest list"));
            return 0;
        }
        final Report report = execute(source, name, scenario);
        print(source, report, true);
        return report.status() == Status.PASS ? 1 : 0;
    }

    private static int runAll(CommandSourceStack source) {
        // CLEAN BEFORE, not only after. A previous run that crashed part-way, or a scenario
        // whose teardown was itself broken, must not make the next run fail for the wrong
        // reason — which is exactly the kind of thing that gets a test suite abandoned.
        TestFixtures.cleanUp(source.getServer());

        final List<Report> reports = new ArrayList<>();
        for (Map.Entry<String, Scenario> entry : SCENARIOS.entrySet()) {
            reports.add(execute(source, entry.getKey(), entry.getValue()));
        }

        long passed = 0;
        long failed = 0;
        long skipped = 0;
        for (Report report : reports) {
            switch (report.status()) {
                case PASS -> passed++;
                case FAIL -> failed++;
                case SKIP -> skipped++;
            }
            // Only the failures and skips are printed in full. A green run should be one line,
            // or nobody reads it.
            print(source, report, report.status() != Status.PASS);
        }

        final long finalPassed = passed;
        final long finalFailed = failed;
        final long finalSkipped = skipped;
        source.sendSuccess(() -> Component.literal(String.format(Locale.ROOT,
                        "/theetest: %d passed, %d FAILED, %d skipped",
                        finalPassed, finalFailed, finalSkipped))
                .withStyle(finalFailed > 0 ? ChatFormatting.RED : ChatFormatting.GREEN), true);
        return (int) failed;
    }

    // Runs one scenario with its own teardown, whatever happens.
    //
    // A THROWN EXCEPTION IS A FAILURE, NOT A CRASH. These scenarios poke at another mod's API
    // through reflection-free facades that can still return null in a shape nobody expected,
    // and a harness that takes the server down with it on a bad assumption is unusable. The
    // stack trace goes to the log; the command prints the message.
    private static Report execute(CommandSourceStack source, String name, Scenario scenario) {
        final Report report = new Report(name);
        // What a scenario makes and spends is not the world's money (#145).
        com.thee.the_e.market.EconomyBook.redirect(new com.thee.the_e.market.EconomyBook());
        try {
            scenario.run(source, report);
        } catch (Throwable error) {
            report.check("scenario completed without throwing", false,
                    error.getClass().getSimpleName() + ": " + error.getMessage());
            theE.LOGGER.error("[{}] /theetest scenario '{}' threw", theE.MODID, name, error);
        } finally {
            try {
                TestFixtures.cleanUp(source.getServer());
            } catch (Throwable error) {
                report.check("teardown completed", false, String.valueOf(error.getMessage()));
                theE.LOGGER.error("[{}] /theetest teardown after '{}' threw",
                        theE.MODID, name, error);
            }
            com.thee.the_e.market.EconomyBook.redirect(null);
        }
        return report;
    }

    private static void print(CommandSourceStack source, Report report, boolean verbose) {
        final Status status = report.status();
        final ChatFormatting colour = switch (status) {
            case PASS -> ChatFormatting.GREEN;
            case FAIL -> ChatFormatting.RED;
            case SKIP -> ChatFormatting.YELLOW;
        };
        final String head = status + "  " + report.scenario()
                + (status == Status.SKIP ? "  (" + report.skipReason() + ")"
                        : "  " + report.checks().size() + " check(s)");
        source.sendSuccess(() -> Component.literal(head).withStyle(colour), false);
        if (!verbose) {
            return;
        }
        for (Check check : report.checks()) {
            if (check.status() == Status.PASS && status == Status.FAIL) {
                // On a failing scenario, show only what failed. The passes are noise at the
                // moment somebody is reading this.
                continue;
            }
            final String line = "    " + (check.status() == Status.PASS ? "ok   " : "FAIL ")
                    + check.name()
                    + (check.status() == Status.PASS || check.detail().isEmpty()
                            ? "" : "  [" + check.detail() + "]");
            source.sendSuccess(() -> Component.literal(line)
                    .withStyle(check.status() == Status.PASS
                            ? ChatFormatting.DARK_GREEN : ChatFormatting.RED), false);
        }
    }

    private static int cleanup(CommandContext<CommandSourceStack> ctx) {
        final CommandSourceStack source = ctx.getSource();
        final int removed = TestFixtures.cleanUp(source.getServer());
        source.sendSuccess(() -> Component.literal(
                "Removed " + removed + " leftover test object(s)"), true);
        return removed;
    }
}
