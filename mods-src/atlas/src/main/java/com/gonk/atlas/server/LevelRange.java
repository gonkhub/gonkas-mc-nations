package com.gonk.atlas.server;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.roll.RegionRolls;
import com.gonk.atlas.world.WorldgenState;

import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.neoforged.fml.loading.FMLPaths;

// The enemy levels a region or continent has (#42): "Level 14-17" on the map cards. Monster levels
// come from omnifix's Far From Home bands - a curve of straight-line distance from world spawn, plus
// a random spread - and atlas's own region danger bonus on top (#41). This reads the same curve
// from omnifix-common.toml and works it out over the region's land: the lowest level is the curve
// at its nearest land, the highest is the curve at its farthest plus the spread.
//
// Bosses are capped separately by omnifix and are not part of the range. With omnifix missing or its
// band scaling turned off there is no range to show (null).
public final class LevelRange {
    public record Range(int min, int max) {
    }

    private record Curve(List<double[]> points, int spread, long stamp) {
    }

    private static final Pattern CURVE = Pattern.compile("levelCurve\\s*=\\s*\\[(.*?)]", Pattern.DOTALL);
    private static final Pattern SPREAD = Pattern.compile("levelSpread\\s*=\\s*(\\d+)");
    private static final Pattern ENABLED = Pattern.compile("\\[farfromhome]\\s*(?:#[^\\n]*\\n\\s*)*enabled\\s*=\\s*(\\w+)");
    private static volatile Curve curve;

    private LevelRange() {
    }

    private static Curve curve() {
        final Path file = FMLPaths.CONFIGDIR.get().resolve("omnifix-common.toml");
        try {
            if (!Files.exists(file)) {
                return null;
            }
            final long stamp = Files.getLastModifiedTime(file).toMillis();
            final Curve c = curve;
            if (c != null && c.stamp == stamp) {
                return c.points.isEmpty() ? null : c;
            }
            final String text = Files.readString(file);
            final List<double[]> points = new ArrayList<>();
            final Matcher en = ENABLED.matcher(text);
            if (!en.find() || en.group(1).equals("true")) {
                final Matcher m = CURVE.matcher(text);
                if (m.find()) {
                    final Matcher p = Pattern.compile("\"\\s*([0-9.]+)\\s*=\\s*([0-9.]+)\\s*\"").matcher(m.group(1));
                    while (p.find()) {
                        points.add(new double[] {Double.parseDouble(p.group(1)), Double.parseDouble(p.group(2))});
                    }
                }
            }
            points.sort((a, b) -> Double.compare(a[0], b[0]));
            final Matcher s = SPREAD.matcher(text);
            final Curve fresh = new Curve(points, s.find() ? Integer.parseInt(s.group(1)) : 0, stamp);
            curve = fresh;
            return points.isEmpty() ? null : fresh;
        } catch (Exception e) {
            return null;
        }
    }

    private static double at(List<double[]> pts, double blocks) {
        if (blocks <= pts.get(0)[0]) {
            return pts.get(0)[1];
        }
        for (int k = 1; k < pts.size(); k++) {
            final double[] a = pts.get(k - 1);
            final double[] b = pts.get(k);
            if (blocks <= b[0]) {
                return a[1] + (b[1] - a[1]) * (blocks - a[0]) / (b[0] - a[0]);
            }
        }
        return pts.get(pts.size() - 1)[1];
    }

    // The range over a sea (#58): the curve across its cell around its anchor point, plus its danger.
    public static Range ofSea(MinecraftServer server, AtlasGeometry g, AtlasGeometry.Sea sea, int danger) {
        final Curve c = curve();
        if (c == null || g == null) {
            return null;
        }
        final BlockPos spawn = server.overworld().getSharedSpawnPos();
        final double[] at = g.seaAnchor(sea.i(), sea.j());
        final double d = Math.hypot(at[0] - spawn.getX(), at[1] - spawn.getZ());
        final double half = g.seaCell() * 0.6;
        final int min = Math.max(0, (int) Math.floor(at(c.points, Math.max(0, d - half))) + danger);
        final int max = Math.max(min, (int) Math.floor(at(c.points, d + half)) + c.spread + danger);
        return new Range(min, max);
    }

    // The range over one region's land, or over the whole continent when region < 0.
    public static Range of(MinecraftServer server, AtlasGeometry.Plate plate, int region) {
        final Curve c = curve();
        final AtlasGeometry g = WorldgenState.geometry();
        final RegionRolls rolls = WorldgenState.rolls();
        if (c == null || g == null || rolls == null) {
            return null;
        }
        final BlockPos spawn = server.overworld().getSharedSpawnPos();
        double near = Double.MAX_VALUE;
        double far = -1;
        int dangerMin = Integer.MAX_VALUE;
        int dangerMax = Integer.MIN_VALUE;
        for (double u = -1.1; u <= 1.1; u += 0.05) {
            for (double v = -1.1; v <= 1.1; v += 0.05) {
                final double x = plate.worldX(u, v);
                final double z = plate.worldZ(u, v);
                final AtlasGeometry.Sample s = g.sample(x, z);
                if (s.plate() == null || s.plate().i() != plate.i() || s.plate().j() != plate.j() || !s.land()
                        || (region >= 0 && s.region() != region)) {
                    continue;
                }
                final double d = Math.hypot(x - spawn.getX(), z - spawn.getZ());
                near = Math.min(near, d);
                far = Math.max(far, d);
                final int danger = rolls.roll(plate, s.region()).effects().danger();
                dangerMin = Math.min(dangerMin, danger);
                dangerMax = Math.max(dangerMax, danger);
            }
        }
        if (far < 0) {
            return null;
        }
        final int min = Math.max(0, (int) Math.floor(at(c.points, near)) + dangerMin);
        final int max = Math.max(min, (int) Math.floor(at(c.points, far)) + c.spread + dangerMax);
        return new Range(min, max);
    }
}
