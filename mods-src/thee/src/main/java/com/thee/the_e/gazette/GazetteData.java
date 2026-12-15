package com.thee.the_e.gazette;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.annotation.Nullable;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

// What the Gazette knows (thee 1.73.0, gonkhub/gonkas-mc-nations#126): every route that has ever
// opened, the news of the day so far, the last dispatch printed, and who has read it.
//
// Every write is a map put or a comparison, so the places that feed it (a delivery, a founding, the
// trade graph being rebuilt) pay nothing worth measuring. The dispatch itself is made once a day.
//
// No Minecraft state is needed to use it, so the test makes a fresh one and never touches the
// world's.
public final class GazetteData extends SavedData {
    public static final String ID = "thee_gazette";

    // How many routes one day's news keeps. A day that opens more says "and N more".
    private static final int ROUTES_KEPT = 8;
    private static final int FOUNDED_KEPT = 8;
    private static final int GIFTS_KEPT = 8;
    private static final int FAIRS_KEPT = 8;

    // A road, sea lane or railway between two places, opened on `day`.
    public record Route(String a, String b, String mode, long day) {
        CompoundTag save() {
            final CompoundTag tag = new CompoundTag();
            tag.putString("a", a);
            tag.putString("b", b);
            tag.putString("mode", mode);
            tag.putLong("day", day);
            return tag;
        }

        static Route load(CompoundTag tag) {
            return new Route(tag.getString("a"), tag.getString("b"), tag.getString("mode"), tag.getLong("day"));
        }
    }

    // `item` is a registry id, so the dispatch names it in each reader's own language.
    public record Delivery(String item, int count, String from, String to) {
    }

    public record Wanted(String item, int units, String where) {
    }

    // `camp` is how many blocks out a frontier camp went up (#130); 0 for anything else.
    public record Founding(String name, boolean outpost, int camp) {
    }

    // A colony that runs itself sent a gift to a player colony (#131, mayor/Envoys).
    public record Gift(String from, String to) {
    }

    // One day's news. `issue` is 0 while the day is still going, and the dispatch's number once
    // it is printed.
    public static final class Day {
        private final long day;
        private int issue;
        private final List<Route> routes = new ArrayList<>();
        private int moreRoutes;
        @Nullable
        private Delivery biggest;
        @Nullable
        private Wanted wanted;
        private final List<Founding> founded = new ArrayList<>();
        private final List<Gift> gifts = new ArrayList<>();
        // Colonies that started a fair for a new Town Hall level (#133, festival/Festivals).
        private final List<String> fairs = new ArrayList<>();

        Day(long day) {
            this.day = day;
        }

        public long day() {
            return day;
        }

        public int issue() {
            return issue;
        }

        public List<Route> routes() {
            return routes;
        }

        public int moreRoutes() {
            return moreRoutes;
        }

        @Nullable
        public Delivery biggest() {
            return biggest;
        }

        @Nullable
        public Wanted wanted() {
            return wanted;
        }

        public List<Founding> founded() {
            return founded;
        }

        public List<Gift> gifts() {
            return gifts;
        }

        public List<String> fairs() {
            return fairs;
        }

        // Worth printing. What is wanted is said every day somebody is online, so on its own it
        // is not news; it rides along with something that is.
        public boolean newsworthy() {
            return !routes.isEmpty() || biggest != null || !founded.isEmpty() || !gifts.isEmpty()
                    || !fairs.isEmpty();
        }

        CompoundTag save() {
            final CompoundTag tag = new CompoundTag();
            tag.putLong("day", day);
            tag.putInt("issue", issue);
            final ListTag routeList = new ListTag();
            routes.forEach(route -> routeList.add(route.save()));
            tag.put("routes", routeList);
            tag.putInt("more_routes", moreRoutes);
            if (biggest != null) {
                final CompoundTag delivery = new CompoundTag();
                delivery.putString("item", biggest.item());
                delivery.putInt("count", biggest.count());
                delivery.putString("from", biggest.from());
                delivery.putString("to", biggest.to());
                tag.put("biggest", delivery);
            }
            if (wanted != null) {
                final CompoundTag want = new CompoundTag();
                want.putString("item", wanted.item());
                want.putInt("units", wanted.units());
                want.putString("where", wanted.where());
                tag.put("wanted", want);
            }
            final ListTag foundings = new ListTag();
            for (Founding founding : founded) {
                final CompoundTag entry = new CompoundTag();
                entry.putString("name", founding.name());
                entry.putBoolean("outpost", founding.outpost());
                if (founding.camp() > 0) {
                    entry.putInt("camp", founding.camp());
                }
                foundings.add(entry);
            }
            tag.put("founded", foundings);
            if (!gifts.isEmpty()) {
                final ListTag giftList = new ListTag();
                for (Gift gift : gifts) {
                    final CompoundTag entry = new CompoundTag();
                    entry.putString("from", gift.from());
                    entry.putString("to", gift.to());
                    giftList.add(entry);
                }
                tag.put("gifts", giftList);
            }
            if (!fairs.isEmpty()) {
                final ListTag fairList = new ListTag();
                for (String fair : fairs) {
                    final CompoundTag entry = new CompoundTag();
                    entry.putString("colony", fair);
                    fairList.add(entry);
                }
                tag.put("fairs", fairList);
            }
            return tag;
        }

        static Day load(CompoundTag tag) {
            final Day day = new Day(tag.getLong("day"));
            day.issue = tag.getInt("issue");
            for (Tag route : tag.getList("routes", Tag.TAG_COMPOUND)) {
                day.routes.add(Route.load((CompoundTag) route));
            }
            day.moreRoutes = tag.getInt("more_routes");
            if (tag.contains("biggest")) {
                final CompoundTag delivery = tag.getCompound("biggest");
                day.biggest = new Delivery(delivery.getString("item"), delivery.getInt("count"),
                        delivery.getString("from"), delivery.getString("to"));
            }
            if (tag.contains("wanted")) {
                final CompoundTag want = tag.getCompound("wanted");
                day.wanted = new Wanted(want.getString("item"), want.getInt("units"), want.getString("where"));
            }
            for (Tag entry : tag.getList("founded", Tag.TAG_COMPOUND)) {
                final CompoundTag founding = (CompoundTag) entry;
                day.founded.add(new Founding(founding.getString("name"), founding.getBoolean("outpost"),
                        founding.getInt("camp")));
            }
            // Absent in a day saved before #131: no gifts.
            for (Tag entry : tag.getList("gifts", Tag.TAG_COMPOUND)) {
                final CompoundTag gift = (CompoundTag) entry;
                day.gifts.add(new Gift(gift.getString("from"), gift.getString("to")));
            }
            // Absent in a day saved before #133: no fairs.
            for (Tag entry : tag.getList("fairs", Tag.TAG_COMPOUND)) {
                day.fairs.add(((CompoundTag) entry).getString("colony"));
            }
            return day;
        }
    }

    // Every pair of places a route has ever joined, as "smaller-uuid|larger-uuid", with the route
    // as it was named then. Forever: a road cut and rebuilt is not news twice.
    private final Map<String, Route> opened = new LinkedHashMap<>();
    // False until the routes the world already had are on record. Those are not news: the first
    // build with the Gazette learns them without a word.
    private boolean seeded;
    // The overworld day being reported on, -1 before the first look.
    private long dayNumber = -1L;
    private Day today = new Day(-1L);
    @Nullable
    private Day latest;
    private int issues;
    // The last issue each player has read.
    private final Map<UUID, Integer> read = new HashMap<>();

    public GazetteData() {
    }

    public static GazetteData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(GazetteData::new, GazetteData::load, null), ID);
    }

    // ---- routes -----------------------------------------------------------------------------

    private static String key(UUID a, UUID b) {
        return a.compareTo(b) < 0 ? a + "|" + b : b + "|" + a;
    }

    public boolean seeded() {
        return seeded;
    }

    public void markSeeded() {
        seeded = true;
        setDirty();
    }

    public boolean knows(UUID a, UUID b) {
        return opened.containsKey(key(a, b));
    }

    // Records a route between `a` and `b` if they have never been joined before, and returns it;
    // null when they have. `news` false records it without making it the day's news (the world's
    // first look, or the Gazette switched off).
    @Nullable
    public Route open(UUID a, String aName, UUID b, String bName, String mode, boolean news) {
        final String key = key(a, b);
        if (opened.containsKey(key)) {
            return null;
        }
        // A route learned without being news has no opening day (-1): it was there before anyone wrote
        // it down.
        final Route route = new Route(aName, bName, mode, news ? Math.max(0L, dayNumber) : -1L);
        opened.put(key, route);
        if (news) {
            if (today.routes.size() < ROUTES_KEPT) {
                today.routes.add(route);
            } else {
                today.moreRoutes++;
            }
        }
        setDirty();
        return route;
    }

    // Every route on record, oldest first.
    public List<Route> routes() {
        return List.copyOf(opened.values());
    }

    // ---- the day's news ---------------------------------------------------------------------

    public void delivered(String item, int count, String from, String to) {
        if (count <= 0) {
            return;
        }
        if (today.biggest == null || count > today.biggest.count()) {
            today.biggest = new Delivery(item, count, from, to);
            setDirty();
        }
    }

    public void wanted(String item, int units, String where) {
        if (units <= 0) {
            return;
        }
        if (today.wanted == null || units > today.wanted.units()) {
            today.wanted = new Wanted(item, units, where);
            setDirty();
        }
    }

    public void founded(String name, boolean outpost, int camp) {
        if (today.founded.size() < FOUNDED_KEPT) {
            today.founded.add(new Founding(name, outpost, Math.max(0, camp)));
            setDirty();
        }
    }

    public void gifted(String from, String to) {
        if (today.gifts.size() < GIFTS_KEPT) {
            today.gifts.add(new Gift(from, to));
            setDirty();
        }
    }

    public void fair(String colony) {
        if (today.fairs.size() < FAIRS_KEPT && !today.fairs.contains(colony)) {
            today.fairs.add(colony);
            setDirty();
        }
    }

    public Day today() {
        return today;
    }

    // ---- the dispatch -----------------------------------------------------------------------

    // The overworld is on day `day`. The first time it is a day not seen before, the news of the
    // day before is closed: printed as the next issue if there was any, dropped if not. Returns
    // the new issue, or null when there is nothing to print (or this is not a new day).
    @Nullable
    public Day dawn(long day) {
        if (dayNumber == day) {
            return null;
        }
        if (day < dayNumber) {
            // The clock was set back (/time set): carry on from the new day, and print nothing
            // for it. The news so far stays in today's issue.
            dayNumber = day;
            setDirty();
            return null;
        }
        final boolean first = dayNumber < 0L;
        final Day closing = today;
        dayNumber = day;
        today = new Day(day);
        setDirty();
        if (first || !closing.newsworthy()) {
            return null;
        }
        closing.issue = ++issues;
        latest = closing;
        return closing;
    }

    @Nullable
    public Day latest() {
        return latest;
    }

    public boolean unread(UUID player) {
        return latest != null && read.getOrDefault(player, 0) < latest.issue;
    }

    public void markRead(UUID player) {
        if (latest != null && read.getOrDefault(player, 0) < latest.issue) {
            read.put(player, latest.issue);
            setDirty();
        }
    }

    // ---- the save ---------------------------------------------------------------------------

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        final ListTag routes = new ListTag();
        for (Map.Entry<String, Route> entry : opened.entrySet()) {
            final CompoundTag route = entry.getValue().save();
            route.putString("key", entry.getKey());
            routes.add(route);
        }
        tag.put("opened", routes);
        tag.putBoolean("seeded", seeded);
        tag.putLong("day_number", dayNumber);
        tag.put("today", today.save());
        if (latest != null) {
            tag.put("latest", latest.save());
        }
        tag.putInt("issues", issues);
        final CompoundTag readTag = new CompoundTag();
        read.forEach((player, issue) -> readTag.putInt(player.toString(), issue));
        tag.put("read", readTag);
        return tag;
    }

    public static GazetteData load(CompoundTag tag, HolderLookup.Provider registries) {
        final GazetteData data = new GazetteData();
        for (Tag entry : tag.getList("opened", Tag.TAG_COMPOUND)) {
            final CompoundTag route = (CompoundTag) entry;
            data.opened.put(route.getString("key"), Route.load(route));
        }
        data.seeded = tag.getBoolean("seeded");
        data.dayNumber = tag.contains("day_number") ? tag.getLong("day_number") : -1L;
        if (tag.contains("today")) {
            data.today = Day.load(tag.getCompound("today"));
        }
        if (tag.contains("latest")) {
            data.latest = Day.load(tag.getCompound("latest"));
        }
        data.issues = tag.getInt("issues");
        final CompoundTag readTag = tag.getCompound("read");
        for (String player : readTag.getAllKeys()) {
            try {
                data.read.put(UUID.fromString(player), readTag.getInt(player));
            } catch (IllegalArgumentException ignored) {
                // Not a player id; nothing to remember.
            }
        }
        return data;
    }
}
