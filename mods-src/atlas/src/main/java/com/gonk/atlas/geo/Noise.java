package com.gonk.atlas.geo;

// 2D gradient noise with gradients taken straight from Hash, so it needs no permutation table
// and gives the same value on the server and on a client for the same seed. Output is roughly
// in [-1, 1]. Used only to bend coastlines and region borders, so speed matters more than
// isotropy.
public final class Noise {
    private final long seed;

    public Noise(long seed) {
        this.seed = seed;
    }

    public double sample(double x, double z) {
        final int x0 = floor(x);
        final int z0 = floor(z);
        final double fx = x - x0;
        final double fz = z - z0;
        final double n00 = grad(x0, z0, fx, fz);
        final double n10 = grad(x0 + 1, z0, fx - 1, fz);
        final double n01 = grad(x0, z0 + 1, fx, fz - 1);
        final double n11 = grad(x0 + 1, z0 + 1, fx - 1, fz - 1);
        final double u = fade(fx);
        final double v = fade(fz);
        final double nx0 = n00 + u * (n10 - n00);
        final double nx1 = n01 + u * (n11 - n01);
        return (nx0 + v * (nx1 - nx0)) * 1.41421356;
    }

    private double grad(int ix, int iz, double dx, double dz) {
        final double angle = Hash.unit(Hash.of(seed, ix, iz)) * (Math.PI * 2);
        return Math.cos(angle) * dx + Math.sin(angle) * dz;
    }

    private static double fade(double t) {
        return t * t * t * (t * (t * 6 - 15) + 10);
    }

    private static int floor(double v) {
        final int i = (int) v;
        return v < i ? i - 1 : i;
    }
}
