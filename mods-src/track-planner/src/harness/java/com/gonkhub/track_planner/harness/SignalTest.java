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
import com.simibubi.create.content.trains.signal.SignalBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.neoforged.neoforge.common.util.FakePlayer;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Automatic signals: a line with its signals put up by the op build, double track with its pairs, and the
 * survival way (a player with signals, girders and semaphores walking the line). Checks each stack is whole,
 * where it stands, and, after the game has run a while, that Create made a signal of it on the track and the
 * semaphore found its signal.
 */
final class SignalTest {
    static void run(ServerLevel level, BlockPos spawn, String name, int sdx, int sdz, int gdx, int gdz, PrintWriter log) {
        log.println("\n=== signal case " + name);
        log.println("Steam 'n' Rails semaphore: " + (Signals.semaphoreBlock() != null ? "present" : "MISSING (signals only)"));
        Terrain real = new Terrain(level, Terrain.Mode.LOAD_CHUNKS);
        Planner.Weights w = new Planner.Weights();
        int sx = spawn.getX() + sdx, sz = spawn.getZ() + sdz, gx = spawn.getX() + gdx, gz = spawn.getZ() + gdz;
        BlockPos start = new BlockPos(sx, real.surface(sx, sz) + 1, sz), goal = new BlockPos(gx, real.surface(gx, gz) + 1, gz);
        Blueprints all = Blueprints.get(level.getServer());

        // 1. one line, op build
        Planner.Plan a = new Planner(level, Terrain.Mode.PREFETCH, w).plan(start, -1, goal);
        if (a.stats().failure != null) { log.println("FAILED to plan: " + a.stats().failure); return; }
        Blueprint ba = Blueprint.of(all.nextId(), "SignalTester", null, a, start);
        all.add(level.getServer(), ba);
        log.println("a plain blueprint plans no signals: " + ba.signals().isEmpty());
        all.setSignals(level.getServer(), ba, Signals.single(a));
        List<Signals.Spot> single = new ArrayList<>(ba.signals());
        log.printf("single line: %.0f blocks, %d signals planned; gaps along the line %s%n", ba.length(), single.size(), gaps(a, single));
        TrackPlanner.buildBlueprint(level, ba);
        check(level, log, "single", single, a);

        // 2. double track beside a second line, op build
        BlockPos s2 = start.offset(0, 0, 160), g2 = goal.offset(0, 0, 160);
        s2 = new BlockPos(s2.getX(), real.surface(s2.getX(), s2.getZ()) + 1, s2.getZ());
        g2 = new BlockPos(g2.getX(), real.surface(g2.getX(), g2.getZ()) + 1, g2.getZ());
        Planner.Plan p1 = new Planner(level, Terrain.Mode.PREFETCH, w).plan(s2, -1, g2);
        Planner.Plan p2 = p1.stats().failure == null ? new Planner(level, Terrain.Mode.PREFETCH, w).planParallel(p1, 1, 4) : null;
        List<Signals.Spot> first = List.of(), twin = List.of();
        if (p2 != null && p2.stats().failure == null) {
            Blueprint b1 = Blueprint.of(all.nextId(), "SignalTester", null, p1, s2);
            all.add(level.getServer(), b1);
            Blueprint b2 = Blueprint.of(all.nextId(), "SignalTester", null, p2, p2.anchors().get(0).pos());
            all.add(level.getServer(), b2);
            var both = Signals.pair(p1, p2, 1);
            all.setSignals(level.getServer(), b1, both.get(0));
            all.setSignals(level.getServer(), b2, both.get(1));
            first = both.get(0);
            twin = both.get(1);
            log.printf("double track: %d + %d signals; %s%n", first.size(), twin.size(), pairing(first, twin));
            // right-hand running: the twin is on the first line's right, so it carries start-to-goal trains
            long driversRight = java.util.stream.Stream.concat(first.stream(), twin.stream()).filter(x -> x.side() == 1).count();
            long twinForward = twin.stream().filter(x -> !Signals.reversed(p2, x)).count();
            long firstBack = first.stream().filter(x -> Signals.reversed(p1, x)).count();
            log.printf("  right-hand running: %d of %d signals on the driver's right; right-hand line start-to-goal %d of %d, left-hand line goal-to-start %d of %d%n",
                    driversRight, first.size() + twin.size(), twinForward, twin.size(), firstBack, first.size());
            TrackPlanner.buildBlueprint(level, b1);
            TrackPlanner.buildBlueprint(level, b2);
            check(level, log, "double, first line", first, p1);
            check(level, log, "double, second line", twin, p2);
        } else log.println("double track: FAILED to plan");

        // 3. survival: the track is down, a player with the parts walks along and puts the signals up
        BlockPos s3 = start.offset(0, 0, -160), g3 = goal.offset(0, 0, -160);
        s3 = new BlockPos(s3.getX(), real.surface(s3.getX(), s3.getZ()) + 1, s3.getZ());
        g3 = new BlockPos(g3.getX(), real.surface(g3.getX(), g3.getZ()) + 1, g3.getZ());
        Planner.Plan p3 = new Planner(level, Terrain.Mode.PREFETCH, w).plan(s3, -1, g3);
        List<Signals.Spot> walked = List.of();
        if (p3.stats().failure == null) {
            FakePlayer p = new FakePlayer(level, new GameProfile(UUID.nameUUIDFromBytes("signal-walker".getBytes()), "SignalWalker"));
            p.setGameMode(GameType.SURVIVAL);
            Blueprint b3 = Blueprint.of(all.nextId(), "SignalWalker", p.getUUID(), p3, s3);
            all.add(level.getServer(), b3);
            all.setSignals(level.getServer(), b3, Signals.single(p3));
            walked = new ArrayList<>(b3.signals());
            Builder.build(level, p3, w);
            for (int i = 0; i < p3.moves().size(); i++) all.markBuilt(b3, i);
            p.getInventory().clearContent();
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
                if (o.built()) up++;
                else if (o.message() != null) said.add(o.message());
            }
            int left = 0;
            for (ItemStack st : p.getInventory().items)
                if (st.is(AllBlocks.TRACK_SIGNAL.asItem()) || st.is(AllBlocks.METAL_GIRDER.asItem())
                        || Signals.semaphoreBlock() != null && st.is(Signals.semaphoreBlock().asItem())) left += st.getCount();
            log.printf("survival: %d of %d signals put up by walking the line; parts left over %d; blueprint finished: %s; said %s%n",
                    up, n, left, all.byId(b3.id()) == null, said);
            check(level, log, "survival", walked, p3);
        }

        // 4. a diagonal line: its semaphores' arms must reach toward the track too
        BlockPos s4 = start.offset(-200, 0, 200), g4 = s4.offset(260, 0, 260);
        s4 = new BlockPos(s4.getX(), real.surface(s4.getX(), s4.getZ()) + 1, s4.getZ());
        g4 = new BlockPos(g4.getX(), real.surface(g4.getX(), g4.getZ()) + 1, g4.getZ());
        Planner.Plan p4 = new Planner(level, Terrain.Mode.PREFETCH, w).plan(new com.gonkhub.track_planner.LineEnd(s4, 1 << 1, false, false),
                com.gonkhub.track_planner.LineEnd.free(g4));
        List<Signals.Spot> diag = new ArrayList<>();
        if (p4.stats().failure == null) {
            Blueprint b4 = Blueprint.of(all.nextId(), "SignalTester", null, p4, s4);
            all.add(level.getServer(), b4);
            all.setSignals(level.getServer(), b4, Signals.single(p4));
            diag.addAll(b4.signals());
            TrackPlanner.buildBlueprint(level, b4);
            log.printf("diagonal line: %d signals, %d on diagonal track%n", diag.size(), diag.stream().filter(x -> x.travel() % 2 == 1).count());
            check(level, log, "diagonal", diag, p4);
        }
        armCheck(level, log, "all lines", java.util.stream.Stream.of(single, first, twin, walked, diag).flatMap(List::stream).toList());

        // camera viewpoints for screenshots of the built stacks (see Camera): a single signal, a double-track pair
        List<String> views = new ArrayList<>();
        if (!single.isEmpty()) views.add(view("signal_single", single.get(single.size() / 2), 9, 6));
        if (!first.isEmpty()) views.add(view("signal_pair", first.get(first.size() / 2), 12, 9));
        if (!first.isEmpty()) views.add(view("signal_pair_driver", first.get(first.size() / 2), 24, 1.5));
        diag.stream().filter(x -> x.travel() % 2 == 1).findFirst().ifPresent(x -> views.add(view("signal_diagonal", x, 9, 6)));
        diag.stream().filter(x -> x.travel() % 2 == 1).findFirst().ifPresent(x -> views.add(view("signal_diagonal_driver", x, 16, 1.5)));
        try { java.nio.file.Files.write(java.nio.file.Path.of("viewpoints-signals.txt"), views); } catch (java.io.IOException ignored) {}

        // after the game has run: Create's signals on the graph, semaphores seeing them
        final List<Signals.Spot> f1 = first, f2 = twin, f3 = walked, f4 = diag;
        Harness.later.add(() -> {
            log.println("--- after 20 s of game time: " + name);
            linked(level, log, "single", single);
            linked(level, log, "double, first line", f1);
            linked(level, log, "double, second line", f2);
            linked(level, log, "survival", f3);
            linked(level, log, "diagonal", f4);
        });
    }

    /** A view of a stack from back along the track (as an approaching driver), lifted and a little to the track side. */
    static String view(String name, Signals.Spot s, double back, double up) {
        int[] u = Moves.DIR[s.travel()];
        double ul = Math.hypot(u[0], u[1]);
        double ux = u[0] / ul, uz = u[1] / ul;
        double tx = s.track().getX() + 0.5, tz = s.track().getZ() + 0.5;
        double cx = tx - ux * back, cz = tz - uz * back, cy = s.track().getY() + up;
        double lx = s.base().getX() + 0.5, ly = s.base().getY() + 2.5, lz = s.base().getZ() + 0.5;
        double dx = lx - cx, dy = ly - cy, dz = lz - cz;
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz)), pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz)));
        return String.format(java.util.Locale.ROOT, "%s %.1f %.1f %.1f %.1f %.1f", name, cx, cy, cz, yaw, pitch);
    }

    /** The semaphore's arm reaches toward the track: its FACING points from the post toward the track block. */
    static void armCheck(ServerLevel level, PrintWriter log, String what, List<Signals.Spot> spots) {
        if (Signals.semaphoreBlock() == null) return;
        int toward = 0, n = 0;
        for (Signals.Spot s : spots) {
            var st = level.getBlockState(s.base().above(Signals.GIRDERS + 1));
            if (!st.hasProperty(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING)) continue;
            n++;
            var f = st.getValue(net.minecraft.world.level.block.state.properties.BlockStateProperties.HORIZONTAL_FACING);
            double dx = s.track().getX() - s.base().getX(), dz = s.track().getZ() - s.base().getZ();
            if (f.getStepX() * dx + f.getStepZ() * dz > 0) toward++;
        }
        log.printf("  %s: %d of %d semaphore arms reach toward their track%n", what, toward, n);
    }

    /** Is every stack whole, three blocks off the track on the right side? */
    static void check(ServerLevel level, PrintWriter log, String what, List<Signals.Spot> spots, Planner.Plan line) {
        int whole = 0, offsetOk = 0, sideOk = 0;
        List<String> bad = new ArrayList<>();
        for (Signals.Spot s : spots) {
            level.setChunkForced(s.base().getX() >> 4, s.base().getZ() >> 4, true);
            List<BlockPos> col = Signals.column(s);
            boolean ok = level.getBlockState(col.get(0)).is(AllBlocks.TRACK_SIGNAL.get());
            for (int i = 1; i < col.size() - 1; i++) ok &= level.getBlockState(col.get(i)).is(AllBlocks.METAL_GIRDER.get());
            if (col.size() > 1) ok &= level.getBlockState(col.get(col.size() - 1)).is(Signals.semaphoreBlock());
            if (ok) whole++;
            else if (bad.size() < 3) bad.add(s.base().toShortString() + ": " + describe(level, col));
            int[] u = Moves.DIR[s.travel()];
            double dx = s.base().getX() - s.track().getX(), dz = s.base().getZ() - s.track().getZ();
            double off = Math.hypot(dx, dz);
            if (Math.abs(off - (s.travel() % 2 == 0 ? Signals.OFFSET : 2 * Math.sqrt(2))) < 0.01) offsetOk++;
            // x east, z south: heading east, the right is south (+z), so right of travel is a positive cross product
            double cross = u[0] * dz - u[1] * dx;
            if (Math.signum(cross) == Math.signum(s.side())) sideOk++;
        }
        log.printf("  %s: %d of %d stacks whole; %d at the planned offset (3 blocks, or 2 diagonal steps = 2.8 on diagonal track); %d on the planned side%s%n",
                what, whole, spots.size(), offsetOk, sideOk, bad.isEmpty() ? "" : "; " + bad);
    }

    /** Create made a signal of it on the track graph, and the semaphore above found it. */
    static void linked(ServerLevel level, PrintWriter log, String what, List<Signals.Spot> spots) {
        if (spots.isEmpty()) return;
        int onGraph = 0, semaphores = 0;
        for (Signals.Spot s : spots) {
            if (level.getBlockEntity(s.base()) instanceof SignalBlockEntity sbe && sbe.edgePoint.getEdgePoint() != null) onGraph++;
            var top = level.getBlockEntity(s.base().above(Signals.GIRDERS + 1));
            if (top instanceof com.railwayteam.railways.content.semaphore.SemaphoreBlockEntity sem && sem.isValid) semaphores++;
        }
        log.printf("  %s: %d of %d signals on Create's track graph; %d semaphores linked to their signal%n", what, onGraph, spots.size(), semaphores);
    }

    static String describe(ServerLevel level, List<BlockPos> col) {
        StringBuilder sb = new StringBuilder();
        for (BlockPos p : col) sb.append(level.getBlockState(p).getBlock().getName().getString()).append(" / ");
        return sb.toString();
    }

    /** Distances along the line between one signal and the next. */
    static String gaps(Planner.Plan line, List<Signals.Spot> spots) {
        List<Long> d = new ArrayList<>();
        for (int i = 1; i < spots.size(); i++)
            d.add(Math.round(Math.hypot(spots.get(i).track().getX() - spots.get(i - 1).track().getX(), spots.get(i).track().getZ() - spots.get(i - 1).track().getZ())));
        return d.toString() + " (straight-line)";
    }

    /** For double track: how far apart each pair of signals is, along the track and across. */
    static String pairing(List<Signals.Spot> a, List<Signals.Spot> b) {
        double maxAlong = 0, minAcross = 1e9, maxAcross = 0;
        int paired = 0;
        for (Signals.Spot t : b) {
            Signals.Spot best = null;
            double bd = 1e9;
            for (Signals.Spot s : a) { double d = s.base().distSqr(t.base()); if (d < bd) { bd = d; best = s; } }
            if (best == null) continue;
            paired++;
            int[] u = Moves.DIR[best.travel()];
            double ul = Math.hypot(u[0], u[1]);
            double dx = t.base().getX() - best.base().getX(), dz = t.base().getZ() - best.base().getZ();
            double along = Math.abs(dx * u[0] + dz * u[1]) / ul, across = Math.abs(dx * u[1] - dz * u[0]) / ul;
            maxAlong = Math.max(maxAlong, along);
            minAcross = Math.min(minAcross, across);
            maxAcross = Math.max(maxAcross, across);
        }
        return String.format("%d pairs; within a pair %.1f blocks apart along the track at most, %.1f-%.1f across (track spacing 4 + 3 + 3 = 10 expected)",
                paired, maxAlong, minAcross, maxAcross);
    }

    private SignalTest() {}
}
