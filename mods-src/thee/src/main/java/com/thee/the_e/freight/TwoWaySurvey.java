package com.thee.the_e.freight;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;

// THE LONG SURVEY, FROM BOTH ENDS (#79). One search from A toward B does well when A's water
// leads straight out, and badly when A sits on open sea with a wide dead-end basin between it and
// B: every chunk of that basin is nearer B than the real way round, so all of it is searched
// first. Measured on a copy of the live world, Subwayn to The Empire (17,413 blocks): searched
// from The Empire, whose dock is on a river with one way out, 7,137 chunks and four minutes;
// searched from Subwayn, on open sea, still unanswered after 56,000 chunks and half an hour.
// Which end is the good one cannot be told beforehand.
//
// So two searches run, one from each end, taking turns. The first to finish answers for both,
// since water that carries a boat one way carries it back. The cost is at most twice the cheaper
// direction, and the turns keep the disk reads per check where they were.
final class TwoWaySurvey implements RouteSurvey {
    private final SeaSurvey forward;
    private final SeaSurvey backward;
    private boolean backwardsTurn;
    private SeaSurvey winner;
    private WaterSurvey.Result result = WaterSurvey.Result.RUNNING;
    private List<BlockPos> path = List.of();

    TwoWaySurvey(ServerLevel level, List<BlockPos> docksA, List<BlockPos> docksB, int entryRange) {
        this.forward = new SeaSurvey(level, docksA, docksB, entryRange);
        this.backward = new SeaSurvey(level, docksB, docksA, entryRange);
    }

    WaterSurvey.Result result() {
        return result;
    }

    @Override
    public WaterSurvey.Result step(int nodes, int loads) {
        if (result != WaterSurvey.Result.RUNNING) {
            return result;
        }
        SeaSurvey turn = backwardsTurn ? backward : forward;
        backwardsTurn = !backwardsTurn;
        WaterSurvey.Result now = turn.step(nodes, loads);
        if (now == WaterSurvey.Result.RUNNING) {
            return now;
        }
        winner = turn;
        result = now;
        if (now == WaterSurvey.Result.CONNECTED) {
            // Always A to B, whichever search found it.
            List<BlockPos> found = new ArrayList<>(turn.path());
            if (turn == backward) {
                Collections.reverse(found);
            }
            path = List.copyOf(found);
        }
        return result;
    }

    @Override
    public List<BlockPos> path() {
        return path;
    }

    @Override
    public int length() {
        return winner == null ? 0 : winner.length();
    }

    @Override
    public int expanded() {
        return forward.expanded() + backward.expanded();
    }

    @Override
    public int chunksLoaded() {
        return forward.chunksLoaded() + backward.chunksLoaded();
    }
}
