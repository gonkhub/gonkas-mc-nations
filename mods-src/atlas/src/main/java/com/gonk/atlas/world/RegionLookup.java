package com.gonk.atlas.world;

import com.gonk.atlas.geo.AtlasGeometry;

// The region a chunk belongs to, cached per worldgen thread.
//
// WHY. The plant and tree gates ask "which region is this chunk in?" for every gated feature
// call - a forest chunk asks a dozen times, all with the same answer. AtlasGeometry#sample is
// cheap (six noise samples and nine plate lookups) but not free, so the answer for the last 64
// chunks a thread touched is kept. Worldgen threads work chunk by chunk, so nearly every repeat
// is a hit. Keyed on the geometry instance too, so a server restart (new geometry) never sees a
// stale entry. Like OreRegions, it samples the chunk's centre: a region border through a chunk
// puts the whole chunk on one side.
public final class RegionLookup {
    private record Entry(AtlasGeometry geometry, int x, int z, AtlasGeometry.Sample sample, AtlasGeometry.Sea sea) {
    }

    private static final ThreadLocal<Entry[]> CACHE = ThreadLocal.withInitial(() -> new Entry[64]);

    private RegionLookup() {
    }

    public static AtlasGeometry.Sample chunk(AtlasGeometry geometry, int chunkX, int chunkZ) {
        return entry(geometry, chunkX, chunkZ).sample;
    }

    // The sea the chunk's centre is in (#58), or null on land and the shelf.
    public static AtlasGeometry.Sea sea(AtlasGeometry geometry, int chunkX, int chunkZ) {
        return entry(geometry, chunkX, chunkZ).sea;
    }

    private static Entry entry(AtlasGeometry geometry, int chunkX, int chunkZ) {
        final Entry[] cache = CACHE.get();
        final int slot = (chunkX & 7) | ((chunkZ & 7) << 3);
        final Entry e = cache[slot];
        if (e != null && e.x == chunkX && e.z == chunkZ && e.geometry == geometry) {
            return e;
        }
        final int x = (chunkX << 4) + 8;
        final int z = (chunkZ << 4) + 8;
        final AtlasGeometry.Sample s = geometry.sample(x, z);
        final Entry fresh = new Entry(geometry, chunkX, chunkZ, s, geometry.sea(x, z, s));
        cache[slot] = fresh;
        return fresh;
    }
}
