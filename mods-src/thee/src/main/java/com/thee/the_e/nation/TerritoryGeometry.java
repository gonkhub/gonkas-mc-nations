package com.thee.the_e.nation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

// Plain 2D polygon arithmetic for nation territory outlines.
//
// Polygons are flat arrays x0,z0,x1,z1,... in block coordinates, closed implicitly (the last
// point connects back to the first). Doubles throughout on the client side because the
// freehand stroke is sampled from a zoomed map cursor; the server stores ints, since a block
// is the finest thing anyone can point at.
//
// NO MINECRAFT TYPES, on purpose. The same routines run on the dedicated server (validating
// an outline a player sent) and on the client (simplifying the stroke before sending it, and
// triangulating it for the fill), and keeping this class free of client classes is what lets
// both sides load it.
public final class TerritoryGeometry {

    private TerritoryGeometry() {
    }

    public static int count(double[] poly) {
        return poly.length / 2;
    }

    public static double[] toDouble(int[] poly) {
        final double[] out = new double[poly.length];
        for (int i = 0; i < poly.length; i++) {
            out[i] = poly[i];
        }
        return out;
    }

    public static int[] toInt(double[] poly) {
        final int[] out = new int[poly.length];
        for (int i = 0; i < poly.length; i++) {
            out[i] = (int) Math.round(poly[i]);
        }
        return out;
    }

    // Twice the signed area; positive when the points run counter-clockwise in (x, z).
    public static double signedArea2(double[] p) {
        double sum = 0;
        final int n = count(p);
        for (int i = 0; i < n; i++) {
            final int j = (i + 1) % n;
            sum += p[2 * i] * p[2 * j + 1] - p[2 * j] * p[2 * i + 1];
        }
        return sum;
    }

    // Even-odd ray cast. Points exactly on an edge may land either way; for "is this colony
    // centre inside the drawn shape" a block's worth of ambiguity is irrelevant.
    public static boolean contains(double[] p, double x, double z) {
        boolean inside = false;
        final int n = count(p);
        for (int i = 0, j = n - 1; i < n; j = i++) {
            final double xi = p[2 * i];
            final double zi = p[2 * i + 1];
            final double xj = p[2 * j];
            final double zj = p[2 * j + 1];
            if ((zi > z) != (zj > z) && x < (xj - xi) * (z - zi) / (zj - zi) + xi) {
                inside = !inside;
            }
        }
        return inside;
    }

    private static double cross(double ax, double az, double bx, double bz, double cx, double cz) {
        return (bx - ax) * (cz - az) - (bz - az) * (cx - ax);
    }

    // Proper crossing test (touching endpoints do not count), which is the right strictness
    // for "do two nations' outlines overlap": two neighbours drawn edge to edge should pass.
    public static boolean segmentsCross(double ax, double az, double bx, double bz,
            double cx, double cz, double dx, double dz) {
        final double d1 = cross(cx, cz, dx, dz, ax, az);
        final double d2 = cross(cx, cz, dx, dz, bx, bz);
        final double d3 = cross(ax, az, bx, bz, cx, cz);
        final double d4 = cross(ax, az, bx, bz, dx, dz);
        return ((d1 > 0 && d2 < 0) || (d1 < 0 && d2 > 0))
                && ((d3 > 0 && d4 < 0) || (d3 < 0 && d4 > 0));
    }

    // Do two outlines share any ground? Either an edge of one crosses an edge of the other, or
    // one lies wholly inside the other (no crossings, but a vertex is inside). O(n*m), which at
    // the 512-point cap and a handful of nations is nothing.
    public static boolean overlaps(double[] a, double[] b) {
        final int n = count(a);
        final int m = count(b);
        for (int i = 0; i < n; i++) {
            final int i2 = (i + 1) % n;
            for (int j = 0; j < m; j++) {
                final int j2 = (j + 1) % m;
                if (segmentsCross(a[2 * i], a[2 * i + 1], a[2 * i2], a[2 * i2 + 1],
                        b[2 * j], b[2 * j + 1], b[2 * j2], b[2 * j2 + 1])) {
                    return true;
                }
            }
        }
        return (n > 0 && contains(b, a[0], a[1])) || (m > 0 && contains(a, b[0], b[1]));
    }

    // Ramer-Douglas-Peucker on an OPEN polyline. Used on the freehand stroke before it is
    // sent: a hand-drawn loop is hundreds of cursor samples, almost all of them collinear
    // with their neighbours, and the server caps an outline at MAX_POINTS.
    public static double[] simplify(double[] p, double epsilon) {
        final int n = count(p);
        if (n < 3) {
            return p.clone();
        }
        final boolean[] keep = new boolean[n];
        keep[0] = true;
        keep[n - 1] = true;
        rdp(p, 0, n - 1, epsilon, keep);
        final List<Double> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (keep[i]) {
                out.add(p[2 * i]);
                out.add(p[2 * i + 1]);
            }
        }
        final double[] result = new double[out.size()];
        for (int i = 0; i < result.length; i++) {
            result[i] = out.get(i);
        }
        return result;
    }

    private static void rdp(double[] p, int first, int last, double epsilon, boolean[] keep) {
        // Iterative would avoid deep recursion on pathological input, but the stroke is
        // capped at a few thousand samples and RDP recurses log-deep on real drawings.
        double maxDist = -1;
        int index = -1;
        final double ax = p[2 * first];
        final double az = p[2 * first + 1];
        final double bx = p[2 * last];
        final double bz = p[2 * last + 1];
        final double len = Math.hypot(bx - ax, bz - az);
        for (int i = first + 1; i < last; i++) {
            final double px = p[2 * i];
            final double pz = p[2 * i + 1];
            final double d = len == 0
                    ? Math.hypot(px - ax, pz - az)
                    : Math.abs(cross(ax, az, bx, bz, px, pz)) / len;
            if (d > maxDist) {
                maxDist = d;
                index = i;
            }
        }
        if (index >= 0 && maxDist > epsilon) {
            keep[index] = true;
            rdp(p, first, index, epsilon, keep);
            rdp(p, index, last, epsilon, keep);
        }
    }

    // Simplify until the outline fits under `maxPoints`, doubling the tolerance each time.
    public static double[] simplifyTo(double[] p, double startEpsilon, int maxPoints) {
        double epsilon = startEpsilon;
        double[] out = simplify(p, epsilon);
        while (count(out) > maxPoints && epsilon < 1.0e6) {
            epsilon *= 2;
            out = simplify(p, epsilon);
        }
        return out;
    }

    // Chaikin corner cutting on a CLOSED polygon: each pass replaces every corner with two
    // points a quarter of the way along its edges. Two passes turn a hull's hard corners into
    // the soft, amorphous blob the user asked for, without wandering far from the original.
    public static double[] chaikin(double[] p, int passes) {
        double[] cur = p;
        for (int pass = 0; pass < passes; pass++) {
            final int n = count(cur);
            final double[] next = new double[n * 4];
            for (int i = 0; i < n; i++) {
                final int j = (i + 1) % n;
                final double x0 = cur[2 * i];
                final double z0 = cur[2 * i + 1];
                final double x1 = cur[2 * j];
                final double z1 = cur[2 * j + 1];
                next[4 * i] = 0.75 * x0 + 0.25 * x1;
                next[4 * i + 1] = 0.75 * z0 + 0.25 * z1;
                next[4 * i + 2] = 0.25 * x0 + 0.75 * x1;
                next[4 * i + 3] = 0.25 * z0 + 0.75 * z1;
            }
            cur = next;
        }
        return cur;
    }

    // Andrew's monotone chain. Returns the hull counter-clockwise, no repeated end point.
    public static double[] convexHull(double[] pts) {
        final int n = count(pts);
        if (n < 3) {
            return pts.clone();
        }
        final Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        Arrays.sort(order, (a, b) -> pts[2 * a] != pts[2 * b]
                ? Double.compare(pts[2 * a], pts[2 * b])
                : Double.compare(pts[2 * a + 1], pts[2 * b + 1]));
        final int[] hull = new int[2 * n];
        int k = 0;
        for (int idx = 0; idx < n; idx++) {
            final int i = order[idx];
            while (k >= 2 && cross(pts[2 * hull[k - 2]], pts[2 * hull[k - 2] + 1],
                    pts[2 * hull[k - 1]], pts[2 * hull[k - 1] + 1], pts[2 * i], pts[2 * i + 1]) <= 0) {
                k--;
            }
            hull[k++] = i;
        }
        for (int idx = n - 2, lower = k + 1; idx >= 0; idx--) {
            final int i = order[idx];
            while (k >= lower && cross(pts[2 * hull[k - 2]], pts[2 * hull[k - 2] + 1],
                    pts[2 * hull[k - 1]], pts[2 * hull[k - 1] + 1], pts[2 * i], pts[2 * i + 1]) <= 0) {
                k--;
            }
            hull[k++] = i;
        }
        final double[] out = new double[2 * (k - 1)];
        for (int i = 0; i < k - 1; i++) {
            out[2 * i] = pts[2 * hull[i]];
            out[2 * i + 1] = pts[2 * hull[i] + 1];
        }
        return out;
    }

    // Pushes every vertex `distance` blocks away from the centroid. Not a true polygon offset,
    // but for a convex hull about to be Chaikin-smoothed it gives the colonies' outermost
    // chunks some breathing room inside the blob, which is all it is for.
    public static double[] inflate(double[] p, double distance) {
        final int n = count(p);
        double cx = 0;
        double cz = 0;
        for (int i = 0; i < n; i++) {
            cx += p[2 * i];
            cz += p[2 * i + 1];
        }
        cx /= n;
        cz /= n;
        final double[] out = new double[p.length];
        for (int i = 0; i < n; i++) {
            final double dx = p[2 * i] - cx;
            final double dz = p[2 * i + 1] - cz;
            final double len = Math.hypot(dx, dz);
            final double scale = len == 0 ? 0 : (len + distance) / len;
            out[2 * i] = cx + dx * scale;
            out[2 * i + 1] = cz + dz * scale;
        }
        return out;
    }

    // Ear-clipping triangulation for the translucent fill. Returns vertex INDICES, three per
    // triangle. A freehand outline may cross itself; when no ear can be found the routine
    // stops and returns what it has, so a messy drawing gets a partial fill rather than none
    // (the dashed outline is drawn regardless and is the part that carries the meaning).
    public static int[] triangulate(double[] p) {
        final int n = count(p);
        if (n < 3) {
            return new int[0];
        }
        final List<Integer> idx = new ArrayList<>(n);
        if (signedArea2(p) >= 0) {
            for (int i = 0; i < n; i++) {
                idx.add(i);
            }
        } else {
            for (int i = n - 1; i >= 0; i--) {
                idx.add(i);
            }
        }
        final List<Integer> tris = new ArrayList<>();
        int guard = 0;
        while (idx.size() > 3 && guard++ < n * n) {
            boolean clipped = false;
            for (int k = 0; k < idx.size(); k++) {
                final int a = idx.get((k + idx.size() - 1) % idx.size());
                final int b = idx.get(k);
                final int c = idx.get((k + 1) % idx.size());
                if (cross(p[2 * a], p[2 * a + 1], p[2 * b], p[2 * b + 1], p[2 * c], p[2 * c + 1]) <= 0) {
                    continue;
                }
                boolean empty = true;
                for (int other : idx) {
                    if (other == a || other == b || other == c) {
                        continue;
                    }
                    if (inTriangle(p, other, a, b, c)) {
                        empty = false;
                        break;
                    }
                }
                if (!empty) {
                    continue;
                }
                tris.add(a);
                tris.add(b);
                tris.add(c);
                idx.remove(k);
                clipped = true;
                break;
            }
            if (!clipped) {
                break;
            }
        }
        if (idx.size() == 3) {
            tris.add(idx.get(0));
            tris.add(idx.get(1));
            tris.add(idx.get(2));
        }
        final int[] out = new int[tris.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = tris.get(i);
        }
        return out;
    }

    private static boolean inTriangle(double[] p, int v, int a, int b, int c) {
        final double px = p[2 * v];
        final double pz = p[2 * v + 1];
        final double d1 = cross(p[2 * a], p[2 * a + 1], p[2 * b], p[2 * b + 1], px, pz);
        final double d2 = cross(p[2 * b], p[2 * b + 1], p[2 * c], p[2 * c + 1], px, pz);
        final double d3 = cross(p[2 * c], p[2 * c + 1], p[2 * a], p[2 * a + 1], px, pz);
        return d1 >= 0 && d2 >= 0 && d3 >= 0;
    }
}
