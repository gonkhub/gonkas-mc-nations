package com.gonk.atlas;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.net.AtlasNetwork;
import com.gonk.atlas.net.RegionInfo;

import net.neoforged.neoforge.network.PacketDistributor;

// The client's copy of the atlas: the geometry (computed locally from the params the server
// sent) and whatever region infos it has asked for. Deliberately free of client-only classes,
// because the packet handlers that fill it are registered from common code.
public final class ClientAtlas {
    private static volatile AtlasGeometry geometry;
    private static final Map<Long, RegionInfo> infos = new ConcurrentHashMap<>();
    private static final Set<Long> asked = ConcurrentHashMap.newKeySet();
    private static final List<int[]> queue = new ArrayList<>();

    private ClientAtlas() {
    }

    public static AtlasGeometry geometry() {
        return geometry;
    }

    public static void setParams(long seed, int spacing, double landChance, int seaLayout) {
        geometry = new AtlasGeometry(seed, spacing, landChance, seaLayout);
        infos.clear();
        asked.clear();
    }

    public static void clear() {
        geometry = null;
        infos.clear();
        asked.clear();
        stats.clear();
        rivers.clear();
        riversAsked.clear();
        currents.clear();
        flowAsked.clear();
        flowSpeed = 0;
        notice = null;
        synchronized (queue) {
            queue.clear();
        }
    }

    // ---- the continent card and renames (#18) -------------------------------------------

    private static final Map<Long, AtlasNetwork.Stats> stats = new ConcurrentHashMap<>();
    private static volatile AtlasNetwork.Notice notice;
    private static volatile long noticeAt;

    public static void receive(AtlasNetwork.Stats s) {
        stats.put(RegionInfo.key(s.i(), s.j(), 0), s);
    }

    // The last numbers the server sent for the continent, or null until they arrive.
    public static AtlasNetwork.Stats stats(int i, int j) {
        return stats.get(RegionInfo.key(i, j, 0));
    }

    // Asked each time the card opens, so its numbers are never older than the opening.
    public static void requestStats(int i, int j) {
        PacketDistributor.sendToServer(new AtlasNetwork.StatsRequest(i, j));
    }

    // ---- river names (#100) --------------------------------------------------------------

    // Ocean currents (#101): tiles of the stream, asked for as the player or the map comes to
    // them. A tile is asked for again after three seconds while the server is still working it
    // out, and at most a few are asked for in any one tick.
    private static final Map<Long, Long> flowAsked = new ConcurrentHashMap<>();
    private static volatile double flowSpeed;
    private static volatile long flowTick;
    private static volatile int flowAsks;
    private static final com.gonk.atlas.geo.Currents currents = new com.gonk.atlas.geo.Currents((tx, tz) -> {
        final long key = com.gonk.atlas.geo.Currents.key(tx, tz);
        final long now = System.currentTimeMillis();
        final Long last = flowAsked.get(key);
        if (last != null && now - last < 3000) {
            return;
        }
        if (now / 50 != flowTick) {
            flowTick = now / 50;
            flowAsks = 0;
        }
        if (flowAsks++ >= 6) {
            return;
        }
        flowAsked.put(key, now);
        PacketDistributor.sendToServer(new AtlasNetwork.FlowRequest(tx, tz));
    });

    public static void receive(AtlasNetwork.FlowTile t) {
        flowSpeed = t.speed();
        if (t.known() && t.values().length == com.gonk.atlas.geo.Currents.SIDE * com.gonk.atlas.geo.Currents.SIDE) {
            currents.put(new com.gonk.atlas.geo.Currents.Tile(t.tx(), t.tz(), t.values()));
        } else if (t.known()) {
            // Currents are off on this server: an empty tile is all still water.
            currents.put(new com.gonk.atlas.geo.Currents.Tile(t.tx(), t.tz(),
                    new float[com.gonk.atlas.geo.Currents.SIDE * com.gonk.atlas.geo.Currents.SIDE]));
        }
    }

    // The current at a position, {x, z} scaled 0 to 1; null while it is not known (asked for when
    // `ask`).
    public static double[] flow(double x, double z, boolean ask) {
        return geometry == null ? null : currents.at(x, z, ask);
    }

    // Blocks a second in the middle of a current, 0 until the server has said.
    public static double flowSpeed() {
        return flowSpeed;
    }

    private static final Map<Long, AtlasNetwork.RiverNames> rivers = new ConcurrentHashMap<>();
    private static final Map<Long, Long> riversAsked = new ConcurrentHashMap<>();

    public static void receive(AtlasNetwork.RiverNames n) {
        rivers.put(RegionInfo.key(n.i(), n.j(), 0), n);
    }

    // The names on a continent, empty until the server has answered. Asked once, and again every
    // half minute while the server says the rivers have not been worked out yet.
    public static List<AtlasNetwork.RiverName> rivers(int i, int j) {
        final long key = RegionInfo.key(i, j, 0);
        final AtlasNetwork.RiverNames have = rivers.get(key);
        if (have == null || !have.known()) {
            final long now = System.currentTimeMillis();
            final Long last = riversAsked.get(key);
            if (last == null || now - last > 30_000) {
                riversAsked.put(key, now);
                PacketDistributor.sendToServer(new AtlasNetwork.RiversRequest(i, j));
            }
        }
        return have == null ? List.of() : have.names();
    }

    public static void rename(int i, int j, int region, boolean continent, String name) {
        PacketDistributor.sendToServer(new AtlasNetwork.Rename(i, j, region, continent, name));
    }

    public static void notice(AtlasNetwork.Notice n) {
        notice = n;
        noticeAt = System.currentTimeMillis();
    }

    // How the last rename went, for six seconds after the answer arrives.
    public static AtlasNetwork.Notice notice() {
        final AtlasNetwork.Notice n = notice;
        return n != null && System.currentTimeMillis() - noticeAt < 6000 ? n : null;
    }

    public static void receive(List<RegionInfo> list) {
        for (RegionInfo i : list) {
            infos.put(i.key(), i);
        }
    }

    // The info for a region, or null - in which case it has been asked for and will turn up.
    public static RegionInfo info(int i, int j, int region) {
        final long key = RegionInfo.key(i, j, region);
        final RegionInfo info = infos.get(key);
        if (info == null && asked.add(key)) {
            synchronized (queue) {
                queue.add(new int[] {i, j, region});
            }
        }
        return info;
    }

    // Called once a frame by the map layer: sends whatever was asked for since the last frame.
    public static void flush() {
        final int[] triples;
        synchronized (queue) {
            if (queue.isEmpty()) {
                return;
            }
            final int n = Math.min(queue.size(), 48);
            triples = new int[n * 3];
            for (int k = 0; k < n; k++) {
                final int[] t = queue.remove(0);
                triples[k * 3] = t[0];
                triples[k * 3 + 1] = t[1];
                triples[k * 3 + 2] = t[2];
            }
        }
        PacketDistributor.sendToServer(new AtlasNetwork.Request(triples));
    }
}
