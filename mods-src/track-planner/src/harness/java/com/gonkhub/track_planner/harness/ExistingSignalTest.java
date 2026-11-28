package com.gonkhub.track_planner.harness;

import com.gonkhub.track_planner.Blueprint;
import com.gonkhub.track_planner.Blueprints;
import com.gonkhub.track_planner.Builder;
import com.gonkhub.track_planner.Moves;
import com.gonkhub.track_planner.Planner;
import com.gonkhub.track_planner.Signals;
import com.gonkhub.track_planner.SurvivalBuilder;
import com.gonkhub.track_planner.Terrain;
import com.gonkhub.track_planner.TrackPlanner;
import com.mojang.authlib.GameProfile;
import com.simibubi.create.AllBlocks;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.common.util.FakePlayer;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Signals along track that is already there: lines are built first (as players would have), then signals are
 * planned along them from Create's track graph, between two points, both ways round, on double track, and put up
 * by the op build and by a player walking along.
 */
final class ExistingSignalTest {
    static void run(ServerLevel level, BlockPos spawn, String name, int sdx, int sdz, int gdx, int gdz, PrintWriter log) {
        log.println("\n=== existing-track signal case " + name);
        Terrain real = new Terrain(level, Terrain.Mode.LOAD_CHUNKS);
        Planner.Weights w = new Planner.Weights();
        Blueprints all = Blueprints.get(level.getServer());
        BlockPos start = ground(real, spawn.getX() + sdx, spawn.getZ() + sdz), goal = ground(real, spawn.getX() + gdx, spawn.getZ() + gdz);

        // existing track: a line built without any signals
        Planner.Plan a = new Planner(level, Terrain.Mode.PREFETCH, w).plan(start, -1, goal);
        if (a.stats().failure != null) { log.println("FAILED to plan the track: " + a.stats().failure); return; }
        Builder.build(level, a, w);
        BlockPos from = a.anchors().get(0).pos(), to = a.anchors().get(a.anchors().size() - 1).pos();
        log.printf("existing line: %.0f blocks, built%n", a.moves().stream().mapToDouble(Moves.Move::length).sum());

        // the other two layouts, built now too
        BlockPos s2 = ground(real, start.getX(), start.getZ() + 170), g2 = ground(real, goal.getX(), goal.getZ() + 170);
        Planner.Plan p1 = new Planner(level, Terrain.Mode.PREFETCH, w).plan(s2, -1, g2);
        Planner.Plan p2 = p1.stats().failure == null ? new Planner(level, Terrain.Mode.PREFETCH, w).planParallel(p1, 1, 4) : null;
        if (p2 != null && p2.stats().failure == null) { Builder.build(level, p1, w); Builder.build(level, p2, w); }
        BlockPos s3 = ground(real, start.getX(), start.getZ() - 170), g3 = ground(real, goal.getX(), goal.getZ() - 170);
        Planner.Plan p3 = new Planner(level, Terrain.Mode.PREFETCH, w).plan(s3, -1, g3);
        if (p3.stats().failure == null) Builder.build(level, p3, w);
        for (Planner.Plan pl : new Planner.Plan[]{a, p1, p2, p3})
            if (pl != null && pl.stats().failure == null)
                for (var an : pl.anchors()) for (int dx = -1; dx <= 1; dx++) for (int dz = -1; dz <= 1; dz++)
                    level.setChunkForced((an.x() >> 4) + dx, (an.z() >> 4) + dz, true);
        log.println("all track built; signals are planned once Create has it in its graph (10 s)");
        Harness.midway.add(() -> midway(level, log, name, a, start, from, to, p1, p2, p3));
    }

    static void midway(ServerLevel level, PrintWriter log, String name, Planner.Plan a, BlockPos start, BlockPos from, BlockPos to,
                       Planner.Plan p1, Planner.Plan p2, Planner.Plan p3) {
        log.println("--- 10 s in: " + name);
        Blueprints all = Blueprints.get(level.getServer());
        // clicked a little off the track, as on the map
        Blueprint fwd = TrackPlanner.signalsAlong(level, from.offset(5, 0, -3), to.offset(-4, 0, 6), "Tester", null, m -> log.println("   says: " + m.getString()));
        List<Signals.Spot> f = fwd == null ? List.of() : new ArrayList<>(fwd.signals());
        log.printf("first to second point: %d signals; running that way %s; %s%n", f.size(), direction(a, f, false), spacing(f));
        if (fwd != null) TrackPlanner.buildBlueprint(level, fwd);
        SignalTest.check(level, log, "first to second", f, a);

        // the other way round, on the same track: on the other side, facing the other way
        Blueprint back = TrackPlanner.signalsAlong(level, to, from, "Tester", null, m -> log.println("   says: " + m.getString()));
        List<Signals.Spot> bk = back == null ? List.of() : new ArrayList<>(back.signals());
        log.printf("second to first point: %d signals; running that way %s%n", bk.size(), direction(a, bk, true));
        if (back != null) TrackPlanner.buildBlueprint(level, back);
        SignalTest.check(level, log, "second to first", bk, a);

        // double track, already built: each line signalled the way it runs (right-hand running)
        List<Signals.Spot> d1 = List.of(), d2 = List.of();
        if (p2 != null && p2.stats().failure == null) {
            // the right-hand line (p2) runs start to goal, the left-hand line (p1) back
            Blueprint b2 = TrackPlanner.signalsAlong(level, p2.anchors().get(0).pos(), p2.anchors().get(p2.anchors().size() - 1).pos(), "Tester", null, m -> {});
            Blueprint b1 = TrackPlanner.signalsAlong(level, p1.anchors().get(p1.anchors().size() - 1).pos(), p1.anchors().get(0).pos(), "Tester", null, m -> {});
            d2 = b2 == null ? List.of() : new ArrayList<>(b2.signals());
            d1 = b1 == null ? List.of() : new ArrayList<>(b1.signals());
            log.printf("double track: right-hand line %d signals (%s), left-hand line %d (%s); %s%n", d2.size(), direction(p2, d2, false),
                    d1.size(), direction(p1, d1, true), SignalTest.pairing(d1, d2));
            if (b2 != null) TrackPlanner.buildBlueprint(level, b2);
            if (b1 != null) TrackPlanner.buildBlueprint(level, b1);
            SignalTest.check(level, log, "double, right-hand line", d2, p2);
            SignalTest.check(level, log, "double, left-hand line", d1, p1);
        } else log.println("double track: FAILED to plan");

        // a player puts them up, walking along with the parts
        List<Signals.Spot> walked = new ArrayList<>();
        if (p3.stats().failure == null) {
            FakePlayer p = new FakePlayer(level, new GameProfile(UUID.nameUUIDFromBytes("existing-walker".getBytes()), "ExistingWalker"));
            p.setGameMode(GameType.SURVIVAL);
            Blueprint b3 = TrackPlanner.signalsAlong(level, p3.anchors().get(0).pos(), p3.anchors().get(p3.anchors().size() - 1).pos(), "ExistingWalker", p.getUUID(), m -> {});
            if (b3 != null) {
                walked.addAll(b3.signals());
                int n = walked.size();
                p.getInventory().add(new ItemStack(AllBlocks.TRACK_SIGNAL.asItem(), n));
                p.getInventory().add(new ItemStack(AllBlocks.METAL_GIRDER.asItem(), n * Signals.GIRDERS));
                if (Signals.semaphoreBlock() != null) p.getInventory().add(new ItemStack(Signals.semaphoreBlock().asItem(), n));
                p.getInventory().add(new ItemStack(Items.DIAMOND_PICKAXE));
                p.getInventory().add(new ItemStack(Items.DIAMOND_SHOVEL));
                p.getInventory().add(new ItemStack(Items.DIAMOND_AXE));
                int up = 0;
                List<String> said = new ArrayList<>();
                for (Signals.Spot s : walked) {
                    p.setPos(s.base().getX() + 0.5, s.base().getY(), s.base().getZ() + 0.5);
                    var o = SurvivalBuilder.buildNear(p);
                    if (o.built()) up++; else if (o.message() != null) said.add(o.message());
                }
                log.printf("survival: %d of %d put up walking along; blueprint finished: %s; said %s%n", up, n, all.byId(b3.id()) == null, said);
                SignalTest.check(level, log, "survival", walked, p3);
            }
        }

        // nowhere near track
        TrackPlanner.signalsAlong(level, start.offset(400, 0, 400), start.offset(600, 0, 400), "Tester", null, m -> log.println("no track near: says \"" + m.getString() + "\""));

        List<Signals.Spot> every = new ArrayList<>();
        for (List<Signals.Spot> l : List.of(f, bk, d1, d2, walked)) every.addAll(l);
        SignalTest.armCheck(level, log, "all", every);
        final List<Signals.Spot> ff = f, bb = bk, dd1 = d1, dd2 = d2;
        Harness.later.add(0, () -> {
            log.println("--- after 20 s of game time: " + name);
            SignalTest.linked(level, log, "first to second", ff);
            SignalTest.linked(level, log, "second to first", bb);
            SignalTest.linked(level, log, "double, right-hand line", dd2);
            SignalTest.linked(level, log, "double, left-hand line", dd1);
            SignalTest.linked(level, log, "survival", walked);
            // asking again for the first stretch, now signalled both ways: nothing new to plan
            TrackPlanner.signalsAlong(level, from, to, "Tester", null, m -> log.println("signalled again first to second: says \"" + m.getString() + "\""));
        });
    }

    /** Do the signals govern trains running along the line's own heading (reverse: against it)? */
    static String direction(Planner.Plan line, List<Signals.Spot> spots, boolean reverse) {
        Map<BlockPos, Integer> dir = new HashMap<>();
        for (int i = 0; i < line.moves().size(); i++) {
            var m = line.moves().get(i);
            var an = line.anchors().get(i);
            if (m.kind() != Moves.Kind.STRAIGHT) continue;
            int k = Math.max(Math.abs(m.dx()), Math.abs(m.dz()));
            int[] u = Moves.DIR[m.dir()];
            for (int j = 0; j <= k; j++) dir.put(an.pos().offset(u[0] * j, 0, u[1] * j), m.dir());
        }
        int ok = 0;
        for (Signals.Spot s : spots) {
            Integer d = dir.get(s.track());
            if (d != null && s.travel() == (reverse ? (d + 4) & 7 : d) && s.side() == 1) ok++;
        }
        return ok + " of " + spots.size() + " on the driver's right";
    }

    static String spacing(List<Signals.Spot> spots) {
        List<Long> d = new ArrayList<>();
        for (int i = 1; i < spots.size(); i++)
            d.add(Math.round(Math.hypot(spots.get(i).track().getX() - spots.get(i - 1).track().getX(), spots.get(i).track().getZ() - spots.get(i - 1).track().getZ())));
        return "gaps " + d;
    }

    static BlockPos ground(Terrain t, int x, int z) { return new BlockPos(x, t.surface(x, z) + 1, z); }

    private ExistingSignalTest() {}
}
