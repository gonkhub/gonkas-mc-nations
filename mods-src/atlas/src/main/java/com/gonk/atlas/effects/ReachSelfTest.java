package com.gonk.atlas.effects;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.gonk.atlas.server.Reach;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;

// Farthest reach's part of /atlas selftest (#132): a farthest point only moves outward, a record
// is said once per step and never below the minimum, the first across each frontier line is said
// once, the top ten are the ten farthest in order, and all of it survives a save and load.
//
// The stand-in players are made-up ids in a blank record book of their own, never the world's:
// nothing here is written to the rig's save, and no chat is sent.
final class ReachSelfTest {
    private static final int STEP = 1000;
    private static final int MIN = 5000;
    private static final long WAIT = Reach.COOLDOWN_TICKS;

    private ReachSelfTest() {
    }

    static List<String> run(ServerLevel level) {
        final List<String> out = new ArrayList<>();
        try {
            outward(out);
            records(out);
            frontier(out);
            backdated(out, level);
            ranking(out);
            saved(out, level);
        } catch (RuntimeException e) {
            out.add("FAIL  farthest reach exception: " + e);
        }
        return out;
    }

    // A line crossed before the record book began goes to the earliest frontier advancement,
    // silently: a later crossing is not announced as "the first", an earlier date takes the line
    // over, a later one and one after the book began do not, and it all survives a save.
    private static void backdated(List<String> out, ServerLevel level) {
        final long start = 1_000_000L;
        final Reach r = Reach.startedAt(start);
        final UUID a = id("a");
        final UUID b = id("b");
        final UUID c = id("c");
        r.settle(30000, b, "Bo", start - 500);
        final List<String> said = r.observe(a, "Ada", 30500, 64, 0, 0, STEP, MIN).said();
        final boolean quiet = said.stream().noneMatch(l -> l.contains("first to cross"));
        r.settle(30000, c, "Cy", start - 900);
        r.settle(30000, a, "Ada", start - 100);
        r.settle(60000, a, "Ada", start + 10);
        final Reach back = Reach.read(r.save(new CompoundTag(), level.registryAccess()));
        final Reach.Mark first = back.firsts().get(30000);
        out.add(check("a line crossed before the record book goes to the earliest frontier advancement, unsaid ("
                + (first == null ? "none" : first.name()) + "; said " + said.size() + ")",
                quiet && first != null && first.id().equals(c) && !back.firsts().containsKey(60000)));
    }

    private static UUID id(String name) {
        return UUID.nameUUIDFromBytes(("atlas:reach:" + name).getBytes(StandardCharsets.UTF_8));
    }

    // 10,000 out, then back to 8,000 and across to the other side at 9,000: the mark stays where
    // it was. Then 12,000 out moves it there.
    private static void outward(List<String> out) {
        final Reach r = new Reach();
        final UUID a = id("a");
        r.observe(a, "Ada", 6000, 70, 8000, 0, STEP, MIN);
        r.observe(a, "Ada", 8000, 70, 0, 100, STEP, MIN);
        r.observe(a, "Ada", -9000, 70, 0, 200, STEP, MIN);
        final Reach.Mark held = r.of(a);
        r.observe(a, "Ada", 0, 80, -12000, 300, STEP, MIN);
        final Reach.Mark moved = r.of(a);
        out.add(check("a farthest point only moves outward (10,000 kept after 8,000 and 9,000; then "
                + Reach.blocks(moved.distance()) + " at " + moved.x() + ", " + moved.z() + ")",
                held.distance() == 10000 && held.x() == 6000 && held.z() == 8000 && moved.distance() == 12000
                        && moved.x() == 0 && moved.z() == -12000 && moved.y() == 80));
    }

    // Below 5,000 nothing; past it once; not again until 1,000 more and three minutes; a record
    // held back by the three minutes is said once they are up; a player behind the record never.
    private static void records(List<String> out) {
        final Reach r = new Reach();
        final UUID a = id("a");
        final UUID b = id("b");
        int said = 0;
        final List<String> lines = new ArrayList<>();
        final long[] at = {0};
        final java.util.function.BiFunction<UUID, Integer, Integer> walk = (who, d) -> {
            final List<String> s = r.observe(who, who.equals(a) ? "Ada" : "Bo", d, 64, 0, at[0], STEP, MIN).said();
            lines.addAll(s);
            return s.size();
        };
        final int under = walk.apply(a, 4900);
        at[0] += WAIT;
        final int first = walk.apply(a, 5200);
        final int notStep = walk.apply(a, 6100);
        final int soon = walk.apply(a, 6300);
        at[0] += WAIT;
        final int later = walk.apply(a, 6300);
        final int again = walk.apply(a, 6300);
        at[0] += WAIT;
        final int behind = walk.apply(b, 6000);
        at[0] += WAIT;
        final int ride = walk.apply(b, 7400);
        said = under + first + notStep + soon + later + again + behind + ride;
        out.add(check("no record is said under " + MIN + " blocks", under == 0));
        out.add(check("a record is said once per " + STEP + " blocks and three minutes (" + said + " said: "
                + String.join(" / ", lines) + ")", first == 1 && notStep == 0 && soon == 0 && later == 1
                        && again == 0 && behind == 0 && ride == 1 && said == 3
                        && lines.get(0).equals("Ada has gone farther than anyone: 5,200 blocks out.")));
    }

    // The first across 30,000 is said once, and instead of the record; a second player across the
    // same line is not; 60,000 and 100,000 are lines of their own.
    private static void frontier(List<String> out) {
        final Reach r = new Reach();
        final UUID a = id("a");
        final UUID b = id("b");
        final UUID c = id("c");
        final List<String> s1 = r.observe(a, "Ada", 31000, 64, 0, 0, STEP, MIN).said();
        final List<String> s2 = r.observe(b, "Bo", 0, 64, 32500, WAIT, STEP, MIN).said();
        final List<String> s3 = r.observe(a, "Ada", 31500, 64, 0, 2 * WAIT, STEP, MIN).said();
        final List<String> s4 = r.observe(c, "Cy", 61000, 64, 0, 3 * WAIT, STEP, MIN).said();
        final List<String> s5 = r.observe(a, "Ada", 105000, 64, 0, 3 * WAIT + 1, STEP, MIN).said();
        final List<String> s6 = r.observe(b, "Bo", 0, 64, 120000, 9 * WAIT, STEP, MIN).said();
        out.add(check("the first across 30,000 is said once (" + s1 + "), the second is only a record (" + s2 + ")",
                s1.equals(List.of("Ada is the first to cross 30,000 blocks."))
                        && s2.equals(List.of("Bo has gone farther than anyone: 32,500 blocks out."))
                        && s3.isEmpty()));
        out.add(check("60,000 and 100,000 are lines of their own, each said once (" + s4 + ", " + s5 + ", " + s6 + ")",
                s4.equals(List.of("Cy is the first to cross 60,000 blocks."))
                        && s5.equals(List.of("Ada is the first to cross 100,000 blocks."))
                        && s6.equals(List.of("Bo has gone farther than anyone: 120,000 blocks out."))
                        && r.firsts().get(30000).name().equals("Ada") && r.firsts().get(60000).name().equals("Cy")
                        && r.firsts().get(100000).name().equals("Ada")));
    }

    // Twelve players: the top ten are the ten farthest, farthest first, and a change among them is
    // flagged for the web map while one outside them is not.
    private static void ranking(List<String> out) {
        final Reach r = new Reach();
        final int[] far = {3000, 41000, 900, 17000, 26000, 8000, 52000, 12000, 33000, 21000, 600, 47000};
        for (int k = 0; k < far.length; k++) {
            r.observe(id("p" + k), "P" + k, far[k], 64, 0, k, STEP, 100000);
        }
        final List<Reach.Mark> top = r.top(Reach.TOP);
        boolean ordered = top.size() == 10;
        for (int k = 1; k < top.size(); k++) {
            ordered &= top.get(k - 1).distance() >= top.get(k).distance();
        }
        final boolean ends = top.get(0).name().equals("P6") && top.get(9).name().equals("P0")
                && top.stream().noneMatch(m -> m.name().equals("P2") || m.name().equals("P10"));
        final boolean outside = r.observe(id("p10"), "P10", 700, 64, 0, 50, STEP, 100000).topChanged();
        final boolean inside = r.observe(id("p3"), "P3", 18000, 64, 0, 51, STEP, 100000).topChanged();
        final StringBuilder list = new StringBuilder();
        for (Reach.Mark m : top) {
            list.append(list.length() == 0 ? "" : ", ").append(m.name()).append(' ').append(m.distance() / 1000)
                    .append('k');
        }
        out.add(check("the top ten are the ten farthest, farthest first (" + list + ")", ordered && ends));
        out.add(check("the web map's flags are redrawn when the top ten move, not otherwise", inside && !outside));
    }

    // Saved and loaded: the marks, the firsts and the last record said all come back, and the
    // record is not said again.
    private static void saved(List<String> out, ServerLevel level) {
        final Reach r = new Reach();
        final UUID a = id("a");
        final UUID b = id("b");
        r.observe(a, "Ada", 31234, 71, -50, 0, STEP, MIN);
        r.observe(b, "Bo", 9000, 64, 0, WAIT, STEP, MIN);
        final CompoundTag tag = r.save(new CompoundTag(), level.registryAccess());
        final Reach back = Reach.read(tag);
        final Reach.Mark m = back.of(a);
        final boolean same = m != null && m.equals(r.of(a)) && back.of(b) != null && back.of(b).equals(r.of(b))
                && back.firsts().equals(r.firsts()) && back.announced() == r.announced()
                && back.top(Reach.TOP).equals(r.top(Reach.TOP));
        final List<String> again = back.observe(a, "Ada", 31234, 71, -50, 0, STEP, MIN).said();
        out.add(check("farthest reach survives a save and load (Ada " + (m == null ? "lost" : m.distance() + " at "
                + m.x() + ", " + m.y() + ", " + m.z()) + "; first across 30,000 kept; nothing said again)",
                same && again.isEmpty()));
    }

    private static String check(String what, boolean ok) {
        return (ok ? "PASS  " : "FAIL  ") + what;
    }
}
