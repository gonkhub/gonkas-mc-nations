package com.thee.the_e.freight;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.thee.the_e.debug.DebugLog;
import com.thee.the_e.market.MarketConfig;
import com.thee.the_e.market.MarketData;
import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;
import com.thee.the_e.stock.StationLedger;
import com.thee.the_e.theE;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;

// WATER ROUTES (thee 1.47.0, #9): two colonies trade by water when each has a DOCK and the two
// docks sit on one continuous body of water. Infrastructure players build, not where a vessel
// happened to stop - the learned links of 1.46.0 are gone.
//
//   DOCK      a built fisherman's hut (Colonial calls its fisherman's hut "Dock"), or a dock
//             decoration built with a Decoration Controller (Nordic waterfront docks, Acacia
//             boardwalk docks and piers, Cavern's main-gate dock). DockBridge.
//   WATER     a boat-navigable path over water from one dock to the other, found by WaterSurvey.
//
// SURVEYED, THEN CACHED (thee_water_routes.dat). A survey reads terrain, which is the one
// expensive thing here, so its answer is saved per colony pair along with a SIGNATURE of both
// colonies' docks. The link query (linked) is a map lookup, cheap enough for the caravan scan.
// A pair is surveyed again when either side builds or loses a dock (the signature changes) and
// otherwise once a game day, so a canal dug or a dam built is noticed within a day.
//
// One survey runs at a time, a slice per freight check (RouteSurvey.step); the queue is
// refreshed every REFRESH_TICKS. Pairs further apart than `water_route_max_blocks` are never
// surveyed and never linked.
//
// TWO SURVEYS (#79). Docks within FINE_SURVEY_BLOCKS of each other are searched column by column
// (WaterSurvey: rivers, lakes, a strait). Docks further apart are searched chunk by chunk from
// saved chunk data (SeaSurvey), which is what lets colonies on different continents link.
public final class WaterRoutes extends SavedData {
    public static final String ID = "thee_water_routes";

    private static final long TICKS_PER_DAY = 24000L;
    private static final long REFRESH_TICKS = 200L;
    // Survey slice per freight check. Disk loads come from config (water_survey_chunks).
    private static final int NODES_PER_STEP = 20_000;
    // Docks further apart than this get the long survey; it reads saved chunk data without
    // loading the chunk, so it is given more reads a check and fewer, larger nodes.
    static final int FINE_SURVEY_BLOCKS = 1500;
    private static final int SEA_NODES_PER_STEP = 4_000;
    private static final int SEA_READS_FACTOR = 4;

    // One surveyed pair, `a` < `b` by UUID order. `path` runs from a's dock to b's dock.
    public record Route(UUID a, UUID b, boolean connected, int length, List<BlockPos> path, long surveyed,
            long signature) {
        static final Codec<Route> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                UUIDUtil.STRING_CODEC.fieldOf("a").forGetter(Route::a),
                UUIDUtil.STRING_CODEC.fieldOf("b").forGetter(Route::b),
                Codec.BOOL.fieldOf("connected").forGetter(Route::connected),
                Codec.INT.optionalFieldOf("length", 0).forGetter(Route::length),
                Codec.LONG.listOf().optionalFieldOf("path", List.of())
                        .xmap(list -> list.stream().map(BlockPos::of).toList(),
                                list -> list.stream().map(BlockPos::asLong).toList())
                        .forGetter(Route::path),
                Codec.LONG.fieldOf("surveyed").forGetter(Route::surveyed),
                Codec.LONG.fieldOf("signature").forGetter(Route::signature)
        ).apply(instance, Route::new));
    }

    private static final Codec<List<Route>> CODEC = Route.CODEC.listOf();

    private final Map<String, Route> routes = new LinkedHashMap<>();
    // settlement -> dock decorations found so far (saved). Decorations are found by looking at
    // loaded chunks (DockBridge.decorations), so what was seen is remembered until its chunk is
    // loaded again and the controller is gone; a dock nobody is standing near still counts.
    private final Map<UUID, List<BlockPos>> decorations = new HashMap<>();
    private static final Codec<Map<UUID, List<BlockPos>>> DECORATIONS_CODEC = Codec.unboundedMap(
            UUIDUtil.STRING_CODEC, Codec.LONG.listOf().xmap(
                    list -> list.stream().map(BlockPos::of).toList(),
                    list -> list.stream().map(BlockPos::asLong).toList()));

    // ---- transient: rebuilt after every restart within REFRESH_TICKS ----
    // settlement -> its docks now. Absent until the first refresh, which is why linked() trusts
    // the saved signature until then rather than calling every route broken at boot.
    private final Map<UUID, List<BlockPos>> docks = new HashMap<>();
    private boolean refreshed;
    @Nullable
    private Pending running;
    private final List<Pending> queue = new ArrayList<>();

    private record Pending(UUID a, UUID b, ResourceKey<Level> dimension, List<BlockPos> docksA,
            List<BlockPos> docksB, long signature, RouteSurvey[] survey) {
        boolean far() {
            return nearest(docksA, docksB) > (long) FINE_SURVEY_BLOCKS * FINE_SURVEY_BLOCKS;
        }
    }

    public static WaterRoutes get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(factory(), ID);
    }

    public static SavedData.Factory<WaterRoutes> factory() {
        return new SavedData.Factory<>(WaterRoutes::new, WaterRoutes::load, null);
    }

    static String key(UUID x, UUID y) {
        return x.compareTo(y) <= 0 ? x + "|" + y : y + "|" + x;
    }

    // ---- queries -------------------------------------------------------------------------

    // Are these two colonies' docks on one body of water, by the latest survey?
    public boolean linked(UUID x, UUID y) {
        Route route = routes.get(key(x, y));
        if (route == null || !route.connected()) {
            return false;
        }
        if (!refreshed) {
            return true;
        }
        List<BlockPos> dx = docks.get(x);
        List<BlockPos> dy = docks.get(y);
        if (dx == null || dy == null || dx.isEmpty() || dy.isEmpty()) {
            return false;
        }
        boolean xFirst = x.compareTo(y) <= 0;
        return route.signature() == signature(xFirst ? dx : dy, xFirst ? dy : dx);
    }

    // The water path from `from`'s dock to `to`'s, as waypoints, or empty when not linked.
    public List<BlockPos> path(UUID from, UUID to) {
        if (!linked(from, to)) {
            return List.of();
        }
        Route route = routes.get(key(from, to));
        if (route.a().equals(from)) {
            return route.path();
        }
        List<BlockPos> reversed = new ArrayList<>(route.path());
        java.util.Collections.reverse(reversed);
        return reversed;
    }

    // Length in blocks of the surveyed water path between the two, 0 when not linked.
    public int length(UUID x, UUID y) {
        Route route = routes.get(key(x, y));
        return route == null || !linked(x, y) ? 0 : route.length();
    }

    // This colony's docks as last seen; empty when it has none or before the first refresh.
    public List<BlockPos> docksOf(UUID settlement) {
        return docks.getOrDefault(settlement, List.of());
    }

    public Map<String, Route> routes() {
        return java.util.Collections.unmodifiableMap(routes);
    }

    // ---- the tick ------------------------------------------------------------------------

    static void tick(MinecraftServer server, SettlementData data, long gameTime) {
        WaterRoutes self = get(server);
        if (!self.refreshed || gameTime % REFRESH_TICKS < Math.max(1, MarketData.config().freight().checkIntervalTicks())) {
            self.refresh(server, data, gameTime);
        }
        self.step(server, data, gameTime);
    }

    // Re-read every colony's docks and queue the pairs whose answer is missing or stale.
    void refresh(MinecraftServer server, SettlementData data, long gameTime) {
        MarketConfig.Freight config = MarketData.config().freight();
        Map<UUID, ResourceKey<Level>> dimensions = new HashMap<>();
        Map<ResourceKey<Level>, DockBridge.Scan> scans = new HashMap<>();
        docks.clear();
        for (Settlement settlement : data.all()) {
            StationLedger ledger = data.ledgerForSettlement(settlement.id());
            if (ledger == null) {
                continue;
            }
            List<BlockPos> found = new ArrayList<>(findDocks(ledger.colonyId(), ledger.dimension()));
            DockBridge.Scan scan = scans.computeIfAbsent(ledger.dimension(), dim -> scanDecorations(server, dim));
            if (scan != null) {
                List<BlockPos> known = decorations.getOrDefault(settlement.id(), List.of());
                List<BlockPos> now = mergeDecorations(known,
                        scan.found().getOrDefault(ledger.colonyId(), List.of()), scan.scanned());
                if (!now.equals(known)) {
                    if (now.isEmpty()) {
                        decorations.remove(settlement.id());
                    } else {
                        decorations.put(settlement.id(), now);
                    }
                    setDirty();
                }
            }
            found.addAll(decorations.getOrDefault(settlement.id(), List.of()));
            docks.put(settlement.id(), sortedDistinct(found));
            dimensions.put(settlement.id(), ledger.dimension());
        }
        refreshed = true;

        long max = (long) config.waterRouteMaxBlocks() * config.waterRouteMaxBlocks();
        List<UUID> ids = new ArrayList<>(docks.keySet());
        ids.sort(UUID::compareTo);
        for (int i = 0; i < ids.size(); i++) {
            for (int j = i + 1; j < ids.size(); j++) {
                UUID a = ids.get(i);
                UUID b = ids.get(j);
                String key = key(a, b);
                List<BlockPos> da = docks.get(a);
                List<BlockPos> db = docks.get(b);
                boolean eligible = !da.isEmpty() && !db.isEmpty() && dimensions.get(a) == dimensions.get(b)
                        && nearest(da, db) <= max;
                if (!eligible) {
                    // No dock at one end, or too far apart: nothing to survey. A saved route
                    // already fails linked() on its signature; drop it so the file stays small.
                    if (routes.remove(key) != null) {
                        setDirty();
                    }
                    continue;
                }
                long signature = signature(da, db);
                Route known = routes.get(key);
                boolean stale = known == null || known.signature() != signature
                        || gameTime - known.surveyed() >= TICKS_PER_DAY;
                if (!stale || queued(a, b)) {
                    continue;
                }
                queue.add(new Pending(a, b, dimensions.get(a), da, db, signature, new RouteSurvey[1]));
            }
        }
    }

    // Null when Minecolonies is absent or the scan failed; then nothing remembered is changed.
    @Nullable
    private static DockBridge.Scan scanDecorations(MinecraftServer server, ResourceKey<Level> dimension) {
        ServerLevel level = server.getLevel(dimension);
        if (level == null || !com.thee.the_e.colony.ColonyIntegration.isAvailable()) {
            return null;
        }
        try {
            return DockBridge.decorations(level);
        } catch (RuntimeException | LinkageError e) {
            theE.LOGGER.error("[{}] water routes: could not look for dock decorations", theE.MODID, e);
            return null;
        }
    }

    // What a colony's dock decorations are after a scan: everything found now, plus what was
    // known before in chunks the scan could not see (not loaded). A known dock in a chunk that
    // WAS seen and no longer has its controller is gone.
    static List<BlockPos> mergeDecorations(List<BlockPos> known, List<BlockPos> found,
            java.util.Set<net.minecraft.world.level.ChunkPos> scanned) {
        List<BlockPos> out = new ArrayList<>(found);
        for (BlockPos pos : known) {
            if (!scanned.contains(new net.minecraft.world.level.ChunkPos(pos))) {
                out.add(pos);
            }
        }
        return sortedDistinct(out);
    }

    private static List<BlockPos> sortedDistinct(List<BlockPos> in) {
        return in.stream().map(BlockPos::immutable).distinct()
                .sorted(java.util.Comparator.comparingLong(BlockPos::asLong)).toList();
    }

    // Is this blueprint a dock? Matched on its last folder and file name, so "boardwalk/dock1",
    // "waterfront/dock2", "boardwalk/pier1" and "large_deco/maingatedock" are docks and a
    // "harbor/structures/crane" is not.
    private static final java.util.regex.Pattern DOCK_NAME =
            java.util.regex.Pattern.compile("dock|pier|jetty|wharf|quay");

    static boolean isDockBlueprint(@Nullable String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        String[] parts = path.replace('\\', '/').toLowerCase(java.util.Locale.ROOT).split("/");
        String tail = parts[parts.length - 1].replace(".blueprint", "");
        if (parts.length > 1) {
            tail = parts[parts.length - 2] + "/" + tail;
        }
        return DOCK_NAME.matcher(tail).find();
    }

    // Whether the colony has a built dock, for the map (thee 1.57.0, #85).
    public static boolean hasDock(int colonyId, ResourceKey<Level> dimension) {
        return !findDocks(colonyId, dimension).isEmpty();
    }

    private static List<BlockPos> findDocks(int colonyId, ResourceKey<Level> dimension) {
        if (!com.thee.the_e.colony.ColonyIntegration.isAvailable()) {
            return List.of();
        }
        try {
            return DockBridge.docks(colonyId, dimension);
        } catch (RuntimeException | LinkageError e) {
            // A Minecolonies update that moved something we read costs water routes, not the tick.
            theE.LOGGER.error("[{}] water routes: could not read colony {}'s docks", theE.MODID, colonyId, e);
            return List.of();
        }
    }

    private boolean queued(UUID a, UUID b) {
        if (running != null && running.a().equals(a) && running.b().equals(b)) {
            return true;
        }
        for (Pending pending : queue) {
            if (pending.a().equals(a) && pending.b().equals(b)) {
                return true;
            }
        }
        return false;
    }

    private void step(MinecraftServer server, SettlementData data, long gameTime) {
        if (running == null) {
            if (queue.isEmpty()) {
                return;
            }
            running = queue.remove(0);
        }
        MarketConfig.Freight config = MarketData.config().freight();
        ServerLevel level = server.getLevel(running.dimension());
        if (level == null) {
            running = null;
            return;
        }
        boolean far = running.far();
        if (running.survey()[0] == null) {
            running.survey()[0] = far
                    ? new TwoWaySurvey(level, running.docksA(), running.docksB(), config.vesselDockRange())
                    : new WaterSurvey(level, running.docksA(), running.docksB(), config.vesselDockRange());
        }
        RouteSurvey survey = running.survey()[0];
        WaterSurvey.Result result;
        try {
            result = stepSurvey(survey, far, config);
        } catch (RuntimeException e) {
            theE.LOGGER.error("[{}] water survey failed; the pair is marked unconnected until the next one",
                    theE.MODID, e);
            result = WaterSurvey.Result.DISCONNECTED;
        }
        if (result == WaterSurvey.Result.RUNNING) {
            return;
        }
        Pending done = running;
        running = null;
        boolean connected = result == WaterSurvey.Result.CONNECTED;
        Route before = routes.put(key(done.a(), done.b()), new Route(done.a(), done.b(), connected,
                connected ? survey.length() : 0, connected ? survey.path() : List.of(), gameTime, done.signature()));
        setDirty();
        if (before == null || before.connected() != connected) {
            Settlement a = data.byId(done.a());
            Settlement b = data.byId(done.b());
            DebugLog.log(server, DebugLog.Channel.FREIGHT, () -> String.format(Locale.ROOT,
                    "water survey %s <-> %s: %s (%d nodes, %d chunks read from disk)",
                    a == null ? "<gone>" : a.name(), b == null ? "<gone>" : b.name(),
                    connected ? "connected, " + survey.length() + " blocks of water" : "no water route",
                    survey.expanded(), survey.chunksLoaded()));
        }
    }

    // One slice of a survey on the per-check budget (also what SurveyProbe spends).
    static WaterSurvey.Result stepSurvey(RouteSurvey survey, boolean far, MarketConfig.Freight config) {
        int reads = Math.max(1, config.waterSurveyChunks());
        return far ? survey.step(SEA_NODES_PER_STEP, reads * SEA_READS_FACTOR) : survey.step(NODES_PER_STEP, reads);
    }

    // Forget every answer and survey again from scratch (operator command).
    public void resurvey() {
        routes.clear();
        queue.clear();
        running = null;
        refreshed = false;
        setDirty();
    }

    // "Northgate <-> Southport: connected, 412 blocks (surveyed 0.3d ago)" per saved pair, then
    // the survey in progress and the queue.
    public static List<String> describe(MinecraftServer server, SettlementData data) {
        WaterRoutes self = get(server);
        long now = server.overworld().getGameTime();
        List<String> out = new ArrayList<>();
        for (Settlement settlement : data.all()) {
            List<BlockPos> found = self.docksOf(settlement.id());
            if (!found.isEmpty()) {
                out.add(settlement.name() + " docks: " + found.stream().map(BlockPos::toShortString).toList());
            }
        }
        for (Route route : self.routes.values()) {
            Settlement a = data.byId(route.a());
            Settlement b = data.byId(route.b());
            out.add(String.format(Locale.ROOT, "%s <-> %s: %s (surveyed %.1fd ago)",
                    a == null ? "<gone>" : a.name(), b == null ? "<gone>" : b.name(),
                    self.linked(route.a(), route.b()) ? "connected, " + route.length() + " blocks of water"
                            : route.connected() ? "docks changed, resurveying" : "no water route",
                    (now - route.surveyed()) / (double) TICKS_PER_DAY));
            if (a != null && b != null && self.linked(route.a(), route.b())) {
                // The voyage each way, currents included, and how the path is kept.
                double tpb = MarketData.config().freight().boatTicksPerBlock();
                double there = SeaCurrents.ratio(server, self, a.id(), b.id(), server.overworld(), tpb);
                double back = SeaCurrents.ratio(server, self, b.id(), a.id(), server.overworld(), tpb);
                out.add(String.format(Locale.ROOT, "  %s to %s %s (currents x%.3f), back %s (x%.3f); %d waypoints",
                        a.name(), b.name(), DebugLog.ticksAsTime(BoatTrips.travelTicks(route.length(), tpb * there)),
                        there, DebugLog.ticksAsTime(BoatTrips.travelTicks(route.length(), tpb * back)), back,
                        route.path().size()));
            }
        }
        if (self.running != null) {
            RouteSurvey survey = self.running.survey()[0];
            out.add("surveying " + name(data, self.running.a()) + " <-> " + name(data, self.running.b())
                    + (survey == null ? "" : " (" + survey.expanded() + " nodes, " + survey.chunksLoaded() + " chunks)"));
        }
        if (!self.queue.isEmpty()) {
            out.add(self.queue.size() + " pair(s) queued for survey");
        }
        return out;
    }

    private static String name(SettlementData data, UUID id) {
        Settlement settlement = data.byId(id);
        return settlement == null ? "<gone>" : settlement.name();
    }

    static long signature(List<BlockPos> a, List<BlockPos> b) {
        long hash = 1L;
        for (BlockPos pos : a) {
            hash = hash * 31L + pos.asLong();
        }
        hash = hash * 31L + 7L;
        for (BlockPos pos : b) {
            hash = hash * 31L + pos.asLong();
        }
        return hash;
    }

    private static long nearest(List<BlockPos> a, List<BlockPos> b) {
        long best = Long.MAX_VALUE;
        for (BlockPos p : a) {
            for (BlockPos q : b) {
                long dx = p.getX() - q.getX();
                long dz = p.getZ() - q.getZ();
                best = Math.min(best, dx * dx + dz * dz);
            }
        }
        return best;
    }

    // For the scenario: plant a dock list and a survey answer without touching terrain.
    void putForTest(UUID settlement, List<BlockPos> found) {
        docks.put(settlement, List.copyOf(found));
        refreshed = true;
    }

    void putRouteForTest(Route route) {
        routes.put(key(route.a(), route.b()), route);
    }

    // ---- persistence ---------------------------------------------------------------------

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        CODEC.encodeStart(NbtOps.INSTANCE, new ArrayList<>(routes.values()))
                .resultOrPartial(error -> theE.LOGGER.error("[{}] could not save water routes: {}", theE.MODID, error))
                .ifPresent(encoded -> tag.put("routes", encoded));
        DECORATIONS_CODEC.encodeStart(NbtOps.INSTANCE, decorations)
                .resultOrPartial(error -> theE.LOGGER.error("[{}] could not save dock decorations: {}", theE.MODID, error))
                .ifPresent(encoded -> tag.put("decorations", encoded));
        return tag;
    }

    private static WaterRoutes load(CompoundTag tag, HolderLookup.Provider registries) {
        WaterRoutes self = new WaterRoutes();
        if (tag.contains("routes")) {
            CODEC.parse(NbtOps.INSTANCE, tag.get("routes"))
                    .resultOrPartial(error -> theE.LOGGER.error("[{}] water routes partially unreadable: {}",
                            theE.MODID, error))
                    .ifPresent(list -> list.forEach(route -> self.routes.put(key(route.a(), route.b()), route)));
        }
        if (tag.contains("decorations")) {
            DECORATIONS_CODEC.parse(NbtOps.INSTANCE, tag.get("decorations"))
                    .resultOrPartial(error -> theE.LOGGER.error("[{}] dock decorations partially unreadable: {}",
                            theE.MODID, error))
                    .ifPresent(self.decorations::putAll);
        }
        return self;
    }

    static Codec<List<Route>> codec() {
        return CODEC;
    }
}
