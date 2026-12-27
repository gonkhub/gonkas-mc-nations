package com.thee.the_e.roads;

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

// Every route that has ever opened (thee 1.73.0, gonkhub/gonkas-mc-nations#126), so an opening is
// news once and `/roads` can list them. No Minecraft state is needed to use it, so the test makes a
// fresh one and never touches the world's.
public final class RoadNewsData extends SavedData {
    public static final String ID = "thee_road_news";

    // A road, sea lane or railway between two places. `at` is when it opened, in real time (epoch
    // milliseconds); 0 when that is not known. `day` is the overworld day 1.73.0 wrote instead, kept
    // for the routes it recorded, and -1 for every other. Neither: it was already there the first
    // time anyone looked.
    public record Route(String a, String b, String mode, long day, long at) {
        CompoundTag save() {
            final CompoundTag tag = new CompoundTag();
            tag.putString("a", a);
            tag.putString("b", b);
            tag.putString("mode", mode);
            tag.putLong("day", day);
            tag.putLong("at", at);
            return tag;
        }

        static Route load(CompoundTag tag) {
            return new Route(tag.getString("a"), tag.getString("b"), tag.getString("mode"), tag.getLong("day"),
                    tag.getLong("at"));
        }
    }

    // Every pair of places a route has ever joined, as "smaller-uuid|larger-uuid". Forever: a road
    // cut and rebuilt is not news twice.
    private final Map<String, Route> opened = new LinkedHashMap<>();
    // False until the routes the world already had are on record. Those are not news.
    private boolean seeded;

    public RoadNewsData() {
    }

    public static RoadNewsData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(RoadNewsData::new, RoadNewsData::load, null), ID);
    }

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
    // null when they have. `at` as in Route.
    @Nullable
    public Route open(UUID a, String aName, UUID b, String bName, String mode, long at) {
        final String key = key(a, b);
        if (opened.containsKey(key)) {
            return null;
        }
        final Route route = new Route(aName, bName, mode, -1L, at);
        opened.put(key, route);
        setDirty();
        return route;
    }

    // Every route on record, oldest first.
    public List<Route> routes() {
        return List.copyOf(opened.values());
    }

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
        return tag;
    }

    public static RoadNewsData load(CompoundTag tag, HolderLookup.Provider registries) {
        final RoadNewsData data = new RoadNewsData();
        for (Tag entry : tag.getList("opened", Tag.TAG_COMPOUND)) {
            final CompoundTag route = (CompoundTag) entry;
            data.opened.put(route.getString("key"), Route.load(route));
        }
        data.seeded = tag.getBoolean("seeded");
        return data;
    }
}
