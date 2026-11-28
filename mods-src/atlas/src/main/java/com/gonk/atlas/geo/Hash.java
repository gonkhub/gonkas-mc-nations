package com.gonk.atlas.geo;

// Deterministic integer hashing. Everything Atlas rolls (where a continent sits, how many
// regions it has, what each region's climate, ores and mobs are) comes out of these, keyed by
// the world's atlas seed, so the server and every client compute the same world from the same
// three numbers and nothing has to be stored.
public final class Hash {
    private Hash() {
    }

    // SplitMix64's finaliser: a full-avalanche 64-bit mix.
    public static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    public static long of(long seed, long a) {
        return mix(seed ^ mix(a + 0x9E3779B97F4A7C15L));
    }

    public static long of(long seed, long a, long b) {
        return of(of(seed, a), b);
    }

    public static long of(long seed, long a, long b, long c) {
        return of(of(of(seed, a), b), c);
    }

    // A double in [0, 1) from the top 53 bits.
    public static double unit(long h) {
        return (h >>> 11) * 0x1.0p-53;
    }

    // A small sequential generator for rolls that need several draws from one key. Not
    // java.util.Random: its algorithm is not something we control, and a roll must never change
    // under a JDK update.
    public static final class Seq {
        private long state;

        public Seq(long seed) {
            this.state = seed;
        }

        public long next() {
            state += 0x9E3779B97F4A7C15L;
            return mix(state);
        }

        public double nextDouble() {
            return unit(next());
        }

        public int nextInt(int bound) {
            return (int) Math.floorMod(next(), (long) bound);
        }
    }
}
