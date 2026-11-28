package com.gonk.atlas.world;

import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

// What the plant and tree gates actually did since the server started, for /atlas stats.
//
// A block survey is a poor check on plants: Farmer's Delight's wild crops place in about one
// chunk in 120, so whether a few hundred surveyed chunks happen to contain onions says little.
// These counters see every decision instead. Only gated features are counted, so the cost is one
// LongAdder increment per managed plant or tree - nothing for the thousands of other features.
public final class RegionStats {
    private static final Map<String, LongAdder> counters = new ConcurrentHashMap<>();

    private RegionStats() {
    }

    static void count(String key) {
        counters.computeIfAbsent(key, k -> new LongAdder()).increment();
    }

    public static Map<String, Long> snapshot() {
        final Map<String, Long> out = new TreeMap<>();
        counters.forEach((k, v) -> out.put(k, v.sum()));
        return out;
    }

    public static void reset() {
        counters.clear();
    }
}
