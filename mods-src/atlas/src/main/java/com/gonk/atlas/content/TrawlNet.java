package com.gonk.atlas.content;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.roll.Effects;
import com.gonk.atlas.roll.SeaRolls;
import com.gonk.atlas.spawn.RegionSpawning;
import com.gonk.atlas.world.WorldgenState;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

// Trawl net catches (#59). Once a second, every net aboard a loaded Sable vehicle (TrawlSable):
//
//   in water        a face of the net must touch water (#84): one of its six sides is open, with
//                   none of the vehicle in front of it (TrawlSable.open), and the block it looks
//                   into is world water. A net in the side or bottom of a hull below the
//                   waterline works; one on deck or in the hold does not. The catch rate is
//                   catchPerBlock for EACH wet face, up to maxFaces: one face is very slow, five
//                   is five times that, a sixth adds nothing
//   distance        how far the net moved sideways since last second; jumps over 60 are teleports
//   fresh water     the world is cut into `cell`-block squares. Entering a square this NET
//                   trawled within freshMinutes catches nothing while in it, and one visit
//                   counts at most two squares' width of travel, so circling earns nothing.
//                   Each net keeps its own record (#84): every net aboard is its own catch, so
//                   a ship with many well-placed nets catches many times over
//   catches         catchPerBlock per wet face per fresh block (x1.5 in a sea with fishing grounds), carried
//                   over between seconds; each one rolls its category from the depth of the water
//                   under the net (TrawlLoot), x2 treasure with treasure tides, x3 in a Maelstrom.
//                   In a sea type with a specialty, Specialties.TRAWL of catches are it instead (#104)
//   one at a time   a net lands one catch, then nothing for catchCooldownSeconds (#82). What it
//                   would have caught meanwhile is kept, up to one catch, so a faster boat
//                   catches more often until it reaches one catch per cooldown and no further
//   dredging        a net within dredgeHeight of the floor takes some catches from the seabed
//
// A full net catches nothing until emptied.
public final class TrawlNet {
    private static volatile TrawlLoot loot;
    // The overworld's nets as of the last second, for /atlas nets.
    private static volatile java.util.List<String> seen = java.util.List.of();

    public static java.util.List<String> seen() {
        return seen;
    }

    private static final class Track {
        Vec3 last;
        double carry;
        long cell = Long.MIN_VALUE;
        boolean fresh;
        double inCell;
        long lastCatch = -1_000_000L;
    }

    private static final Map<String, Track> TRACKS = new ConcurrentHashMap<>();
    private static final Map<String, Map<Long, Long>> TRAWLED = new ConcurrentHashMap<>();

    private TrawlNet() {
    }

    public static void onServerAboutToStart(ServerAboutToStartEvent e) {
        loot = TrawlLoot.load();
        TRACKS.clear();
        TRAWLED.clear();
    }

    public static TrawlLoot loot() {
        return loot;
    }

    public static void onLevelTick(LevelTickEvent.Post e) {
        if (!(e.getLevel() instanceof ServerLevel level) || level.getGameTime() % 20 != 7 || loot == null
                || !ModList.get().isLoaded("sable")) {
            return;
        }
        final java.util.List<TrawlSable.Net> nets = TrawlSable.nets(level);
        for (TrawlSable.Net net : nets) {
            step(level, net.vehicle(), net.plot(), net.world(), net.entity(), level.getGameTime(), net.faces());
        }
        if (level.dimension() == net.minecraft.world.level.Level.OVERWORLD) {
            seen = nets.stream().map(n -> String.format("vehicle %s at %.0f %.0f %.0f: %d stacks caught",
                    n.vehicle().toString().substring(0, 8), n.world().x, n.world().y, n.world().z,
                    (int) java.util.stream.IntStream.range(0, n.entity().getContainerSize())
                            .filter(i -> !n.entity().getItem(i).isEmpty()).count())).toList();
        }
        if (level.getGameTime() % 6000 == 7) {
            prune(level.getGameTime());
        }
    }

    // One second of one net; public so the selftest can drive a net without a vehicle.
    // `now` is the game time this second belongs to; the selftest passes its own clock. Without
    // a vehicle every side of the net is an open face.
    public static int step(ServerLevel level, UUID vehicle, BlockPos plot, Vec3 world, TrawlNetBlockEntity be,
            long now) {
        final java.util.List<Vec3> faces = new java.util.ArrayList<>();
        for (net.minecraft.core.Direction side : net.minecraft.core.Direction.values()) {
            faces.add(world.add(side.getStepX(), side.getStepY(), side.getStepZ()));
        }
        return step(level, vehicle, plot, world, be, now, faces);
    }

    public static int step(ServerLevel level, UUID vehicle, BlockPos plot, Vec3 world, TrawlNetBlockEntity be,
            long now, java.util.List<Vec3> faces) {
        final TrawlLoot l = loot;
        final String net = vehicle + "@" + plot.asLong();
        final Track t = TRACKS.computeIfAbsent(net, k -> new Track());
        final Vec3 before = t.last;
        t.last = world;
        if (l == null) {
            return 0;
        }
        if (before == null) {
            // First sight of this net: the square it starts in counts as being trawled now.
            final long cell = cellKey(BlockPos.containing(world), l.cell);
            TRAWLED.computeIfAbsent(net, k -> new HashMap<>()).put(cell, now);
            t.cell = cell;
            t.fresh = true;
            return 0;
        }
        final double dx = world.x - before.x;
        final double dz = world.z - before.z;
        final double dist = Math.sqrt(dx * dx + dz * dz);
        final BlockPos at = BlockPos.containing(world);
        final int wet = wetFaces(level, faces);
        if (dist < 0.5 || dist > 60 || be.full() || wet == 0) {
            return 0;
        }
        final long cell = cellKey(at, l.cell);
        if (cell != t.cell) {
            final Map<Long, Long> seen = TRAWLED.computeIfAbsent(net, k -> new HashMap<>());
            final Long when = seen.get(cell);
            t.cell = cell;
            t.inCell = 0;
            t.fresh = when == null || now - when > l.freshTicks;
            if (t.fresh) {
                seen.put(cell, now);
            }
        }
        if (!t.fresh) {
            return 0;
        }
        final double counted = Math.max(0, Math.min(dist, 2.0 * l.cell - t.inCell));
        t.inCell += dist;
        final Effects fx = RegionSpawning.at(level, at.getX(), at.getZ());
        double rate = l.catchPerBlock * (fx.hasBoon("fishing_grounds") ? 1.5 : 1.0)
                * Math.min(wet, l.maxFaces);
        double treasure = fx.hasBoon("treasure_tides") ? 2.0 : 1.0;
        final String seaType = seaType(at);
        if ("maelstrom".equals(seaType)) {
            treasure = 3.0;
        }
        t.carry += counted * rate;
        int catches = (int) t.carry;
        if (l.cooldownTicks > 0) {
            t.carry = Math.min(t.carry, 1.0);
            if (catches == 0 || now - t.lastCatch < l.cooldownTicks) {
                return 0;
            }
            catches = 1;
            t.lastCatch = now;
        }
        t.carry -= catches;
        if (catches == 0) {
            return 0;
        }
        final int floor = level.getHeight(Heightmap.Types.OCEAN_FLOOR, at.getX(), at.getZ());
        final int water = level.getSeaLevel() - floor;
        final TrawlLoot.Tier tier = l.tierFor(water);
        final boolean dredge = at.getY() - floor <= l.dredgeHeight;
        final RandomSource rand = level.getRandom();
        int landed = 0;
        for (int i = 0; i < catches; i++) {
            // The sea's specialty (#104) takes the place of some catches in a sea that has one.
            // Rarely, a message in a bottle (#127).
            ItemStack stack = MessageBottles.caught(level, at, rand);
            if (stack.isEmpty()) {
                stack = Specialties.trawl(seaType, rand);
            }
            if (stack.isEmpty()) {
                final String pool = dredge && rand.nextDouble() < l.dredgeShare ? "seabed"
                        : TrawlLoot.CATEGORIES[l.category(tier, treasure, rand)];
                stack = l.roll(pool, tier, level, at, rand);
            }
            if (stack.isEmpty()) {
                continue;
            }
            if (!be.offer(stack)) {
                break;
            }
            landed++;
        }
        return landed;
    }

    // The id of the sea type the net is in, null on land and the shelf.
    private static String seaType(BlockPos at) {
        final AtlasGeometry g = WorldgenState.geometry();
        final SeaRolls seas = WorldgenState.seas();
        if (g == null || seas == null) {
            return null;
        }
        final AtlasGeometry.Sea sea = g.sea(at.getX(), at.getZ());
        return sea == null ? null : seas.roll(sea).type().id();
    }

    private static int wetFaces(ServerLevel level, java.util.List<Vec3> faces) {
        int wet = 0;
        for (Vec3 face : faces) {
            if (water(level, BlockPos.containing(face))) {
                wet++;
            }
        }
        return wet;
    }

    static boolean water(ServerLevel level, BlockPos pos) {
        if (!level.isLoaded(pos) || level.isOutsideBuildHeight(pos)) {
            return false;
        }
        final LevelChunk chunk = level.getChunkAt(pos);
        return chunk.getSection(chunk.getSectionIndex(pos.getY()))
                .getFluidState(pos.getX() & 15, pos.getY() & 15, pos.getZ() & 15).is(FluidTags.WATER);
    }

    static long cellKey(BlockPos p, int cell) {
        return ((long) Math.floorDiv(p.getX(), cell) << 32) ^ (Math.floorDiv(p.getZ(), cell) & 0xFFFFFFFFL);
    }

    private static void prune(long now) {
        final TrawlLoot l = loot;
        if (l == null) {
            return;
        }
        for (Map<Long, Long> seen : TRAWLED.values()) {
            final Iterator<Map.Entry<Long, Long>> it = seen.entrySet().iterator();
            while (it.hasNext()) {
                if (now - it.next().getValue() > l.freshTicks) {
                    it.remove();
                }
            }
        }
        TRAWLED.values().removeIf(Map::isEmpty);
        if (TRACKS.size() > 4096) {
            TRACKS.clear();
        }
    }
}
