package com.gonk.atlas.server;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import com.gonk.atlas.AtlasConfig;
import com.gonk.atlas.content.MessageBottles;

import net.minecraft.ChatFormatting;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

// FARTHEST REACH (1.39.0, gonkhub/gonkas-mc-nations#132).
//
// Distance from the middle of the world is the pack's one dial, so it is also the bragging right.
// The world keeps each player's farthest point from 0,0 (straight-line, as the frontier tiers
// measure it), the ten farthest are flags on the web map and in /atlas reach, a new record for the
// whole server is said in chat, and so is the first player across each frontier line.
//
// OVERWORLD ONLY. The Nether is not counted, not even scaled by eight: a block walked there is
// eight "blocks out" for none of the danger, and the record is about walking the land.
//
// SAMPLED, not tracked: every five seconds per player, from the player's own tick. Survival and
// adventure only - an operator flying about in creative or spectator sets nothing.
//
// A RECORD is announced when the server's farthest player is recordStep (1,000) past the last
// record that was announced, never below recordMinimum (5,000), and at most once every three
// minutes; one long ride outward is one message per thousand blocks at the most. A record held
// back by the three minutes is said when they are up, if its holder is still online. Being the
// first across a frontier line is always said, once per line for the life of the world, and
// stands in for the record message it necessarily also is.
//
// Kept in the overworld's data/atlas_reach.dat. Server thread only.
public final class Reach extends SavedData {
    private static final String FILE = "atlas_reach";
    // The frontier lines, as the bottle caches and the frontier advancements draw them.
    public static final int[] LINES = MessageBottles.TIERS;
    public static final int TOP = 10;
    private static final int EVERY_TICKS = 100;
    public static final long COOLDOWN_TICKS = 3L * 60 * 20;

    // A player's farthest point: how far out, and the block it was reached at.
    public record Mark(UUID id, String name, int distance, int x, int y, int z) {
    }

    // What one sample decided: the lines to say in chat, and whether the top ten moved.
    public record Result(List<String> said, boolean topChanged) {
        static final Result NOTHING = new Result(List.of(), false);
    }

    private static final Comparator<Mark> FARTHEST = Comparator.comparingInt(Mark::distance).reversed()
            .thenComparing(Mark::name).thenComparing(Mark::id);

    private final Map<UUID, Mark> marks = new HashMap<>();
    // Frontier line -> the first player across it.
    private final Map<Integer, Mark> firsts = new TreeMap<>();
    // The last record said in chat, and when (server ticks; not saved, so a restart lets the next
    // one through at once).
    private int announced;
    private long announcedAt = Long.MIN_VALUE / 2;
    private int best;
    // When this world's record book was started (epoch ms; 0 for one saved before this was
    // kept), and for each line whose first was found from the advancements, when they got it.
    private long created;
    private final Map<Integer, Long> firstAt = new HashMap<>();

    private static final SavedData.Factory<Reach> FACTORY =
            new SavedData.Factory<>(Reach::fresh, (tag, registries) -> read(tag), null);

    // The frontier advancements, one per line in LINES, which carry the date a player got them.
    private static final String[] ADVANCEMENTS = {"explore/frontier", "explore/wilds", "explore/worlds_edge"};

    // A blank book started at `ms`, for the selftest.
    public static Reach startedAt(long ms) {
        final Reach r = new Reach();
        r.created = ms;
        return r;
    }

    private static Reach fresh() {
        final Reach r = new Reach();
        r.created = System.currentTimeMillis();
        r.setDirty();
        return r;
    }

    public static Reach get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, FILE);
    }

    // A blank record book; the world's own is get(). The selftest works on one of these.
    public Reach() {
    }

    public static Reach read(CompoundTag tag) {
        final Reach r = new Reach();
        for (Tag t : tag.getList("marks", Tag.TAG_COMPOUND)) {
            final Mark m = mark((CompoundTag) t);
            if (m != null) {
                r.marks.put(m.id(), m);
                r.best = Math.max(r.best, m.distance());
            }
        }
        final CompoundTag f = tag.getCompound("firsts");
        for (String k : f.getAllKeys()) {
            final Mark m = mark(f.getCompound(k));
            try {
                if (m != null) {
                    r.firsts.put(Integer.parseInt(k), m);
                }
            } catch (NumberFormatException odd) {
                // Not a line this version knows; dropped.
            }
        }
        r.announced = tag.getInt("announced");
        r.created = tag.getLong("created");
        final CompoundTag at = tag.getCompound("firstAt");
        for (String k : at.getAllKeys()) {
            try {
                r.firstAt.put(Integer.parseInt(k), at.getLong(k));
            } catch (NumberFormatException odd) {
                // dropped, as above
            }
        }
        return r;
    }

    private static Mark mark(CompoundTag t) {
        return t.hasUUID("id") ? new Mark(t.getUUID("id"), t.getString("name"), t.getInt("d"), t.getInt("x"),
                t.getInt("y"), t.getInt("z")) : null;
    }

    private static CompoundTag write(Mark m) {
        final CompoundTag t = new CompoundTag();
        t.putUUID("id", m.id());
        t.putString("name", m.name());
        t.putInt("d", m.distance());
        t.putInt("x", m.x());
        t.putInt("y", m.y());
        t.putInt("z", m.z());
        return t;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        final ListTag list = new ListTag();
        for (Mark m : marks.values()) {
            list.add(write(m));
        }
        tag.put("marks", list);
        final CompoundTag f = new CompoundTag();
        firsts.forEach((line, m) -> f.put(Integer.toString(line), write(m)));
        tag.put("firsts", f);
        tag.putInt("announced", announced);
        tag.putLong("created", created);
        final CompoundTag at = new CompoundTag();
        firstAt.forEach((line, t) -> at.putLong(Integer.toString(line), t));
        tag.put("firstAt", at);
        return tag;
    }

    public static void onPlayerTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer p) || p.tickCount % EVERY_TICKS != 0
                || p instanceof FakePlayer || p.isSpectator() || p.isCreative()
                || p.level().dimension() != Level.OVERWORLD || !AtlasConfig.REACH.get()) {
            return;
        }
        final MinecraftServer server = p.server;
        backdate(get(server), p);
        final Result r = get(server).observe(p.getUUID(), p.getGameProfile().getName(), p.getX(), p.getY(),
                p.getZ(), server.getTickCount(), AtlasConfig.REACH_STEP.get(), AtlasConfig.REACH_MINIMUM.get());
        for (String line : r.said()) {
            server.getPlayerList().broadcastSystemMessage(Component.literal(line).withStyle(ChatFormatting.GOLD),
                    false);
        }
        if (r.topChanged()) {
            WebMap.reachChanged();
        }
    }

    // A line crossed BEFORE this record book was started: the world was explored before 1.39.0,
    // and up to its first draft whoever happened to be sampled out there after the update was
    // named "the first across" for good. The frontier advancements say when each player first
    // stood past each line, so the earliest of those that is older than the book wins the line,
    // silently - it was news long ago. Asked of each player as they are sampled, so the line
    // settles on the earliest as players come online.
    static void backdate(Reach reach, ServerPlayer p) {
        if (reach.created <= 0L) {
            return;
        }
        for (int i = 0; i < LINES.length && i < ADVANCEMENTS.length; i++) {
            final net.minecraft.advancements.AdvancementHolder holder = p.server.getAdvancements()
                    .get(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("atlas", ADVANCEMENTS[i]));
            if (holder == null) {
                continue;
            }
            final net.minecraft.advancements.AdvancementProgress progress = p.getAdvancements().getOrStartProgress(holder);
            final java.time.Instant when = progress.isDone() ? progress.getFirstProgressDate() : null;
            if (when != null) {
                reach.settle(LINES[i], p.getUUID(), p.getGameProfile().getName(), when.toEpochMilli());
            }
        }
    }

    // `id` reached `line` at `when` (epoch ms): theirs if that is before the book and before
    // whoever holds it from an earlier backdate.
    public void settle(int line, UUID id, String name, long when) {
        if (when >= created) {
            return;
        }
        final Long held = firstAt.get(line);
        if (held != null && held <= when) {
            return;
        }
        firsts.put(line, new Mark(id, name, line, 0, 0, 0));
        firstAt.put(line, when);
        setDirty();
    }

    // One sample of a player where they stand. The farthest point only ever moves outward.
    public Result observe(UUID id, String name, double x, double y, double z, long now, int step, int minimum) {
        final int d = (int) Math.floor(Math.hypot(x, z));
        final Mark old = marks.get(id);
        final List<String> said = new ArrayList<>();
        boolean top = false;
        if (old == null || d > old.distance()) {
            final Mark mark = new Mark(id, name, d, (int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z));
            marks.put(id, mark);
            best = Math.max(best, d);
            setDirty();
            top = top(TOP).contains(mark);
            for (int line : LINES) {
                if (d >= line && !firsts.containsKey(line)) {
                    firsts.put(line, mark);
                    said.add(name + " is the first to cross " + String.format(Locale.ROOT, "%,d", line) + " blocks.");
                }
            }
            if (!said.isEmpty()) {
                // Nobody had been this far, so it is the record as well; one message is enough.
                announced = Math.max(announced, d);
                announcedAt = now;
                return new Result(said, top);
            }
        } else if (!old.name().equals(name)) {
            marks.put(id, new Mark(id, name, old.distance(), old.x(), old.y(), old.z()));
            setDirty();
        }
        final int mine = marks.get(id).distance();
        if (mine >= best && mine >= minimum && mine >= announced + step && now - announcedAt >= COOLDOWN_TICKS) {
            announced = mine;
            announcedAt = now;
            said.add(name + " has gone farther than anyone: " + blocks(mine) + " blocks out.");
        }
        return said.isEmpty() && !top ? Result.NOTHING : new Result(said, top);
    }

    public Mark of(UUID id) {
        return marks.get(id);
    }

    // The n farthest, farthest first.
    public List<Mark> top(int n) {
        final List<Mark> all = new ArrayList<>(marks.values());
        all.sort(FARTHEST);
        return all.size() <= n ? all : new ArrayList<>(all.subList(0, n));
    }

    // Frontier line -> the first player across it, lowest line first.
    public Map<Integer, Mark> firsts() {
        return Collections.unmodifiableMap(firsts);
    }

    public int announced() {
        return announced;
    }

    // A distance as chat and the map say it: to the hundred below, with commas. "31,200".
    public static String blocks(int distance) {
        return String.format(Locale.ROOT, "%,d", distance - distance % 100);
    }
}
