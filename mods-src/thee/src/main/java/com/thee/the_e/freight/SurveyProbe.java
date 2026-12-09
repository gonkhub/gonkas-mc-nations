package com.thee.the_e.freight;

import java.util.List;
import java.util.Locale;

import com.thee.the_e.market.MarketData;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

// OPERATOR PROBE (#79): `/station survey <x1> <z1> <x2> <z2> [reach]` asks "could a colony boat
// sail between these two points?" without building a dock at either. It runs the same surveys
// WaterRoutes runs, on the same per-check budget, so it also shows what a real survey of that
// crossing costs. `/station survey` reports how far it has got. One probe at a time; a new one
// replaces the last. Nothing is saved and no route is created.
public final class SurveyProbe {
    private static RouteSurvey survey;
    private static boolean far;
    private static String label = "";
    private static WaterSurvey.Result result = WaterSurvey.Result.RUNNING;
    private static int checks;

    private SurveyProbe() {
    }

    public static void start(ServerLevel level, BlockPos a, BlockPos b, int reach) {
        long dx = a.getX() - b.getX();
        long dz = a.getZ() - b.getZ();
        far = dx * dx + dz * dz > (long) WaterRoutes.FINE_SURVEY_BLOCKS * WaterRoutes.FINE_SURVEY_BLOCKS;
        survey = far ? new TwoWaySurvey(level, List.of(a), List.of(b), reach)
                : new WaterSurvey(level, List.of(a), List.of(b), reach);
        label = a.getX() + " " + a.getZ() + " <-> " + b.getX() + " " + b.getZ();
        result = WaterSurvey.Result.RUNNING;
        checks = 0;
    }

    // One slice, from FreightService.tick at the freight check interval.
    static void tick() {
        if (survey == null || result != WaterSurvey.Result.RUNNING) {
            return;
        }
        checks++;
        try {
            result = WaterRoutes.stepSurvey(survey, far, MarketData.config().freight());
        } catch (RuntimeException e) {
            result = WaterSurvey.Result.DISCONNECTED;
        }
    }

    static void reset() {
        survey = null;
    }

    public static String describe() {
        if (survey == null) {
            return "No survey probe has been started.";
        }
        String state = result == WaterSurvey.Result.RUNNING ? "still surveying"
                : result == WaterSurvey.Result.CONNECTED ? "connected, " + survey.length() + " blocks of water, "
                        + survey.path().size() + " waypoints"
                : "no water route";
        return String.format(Locale.ROOT, "%s (%s survey): %s; %d nodes, %d chunks read from disk, %d checks",
                label, far ? "sea" : "fine", state, survey.expanded(), survey.chunksLoaded(), checks);
    }
}
