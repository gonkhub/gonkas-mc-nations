package com.gonk.atlas.effects;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

// Which places' weather each player has been told about today (#149). Kept through logging out, so
// reconnecting does not say it again; only a server restart forgets.
final class WeatherNews {
    private record Told(long day, Set<Long> places) {
    }

    private static final Map<UUID, Told> TOLD = new ConcurrentHashMap<>();

    private WeatherNews() {
    }

    // True the first time it is asked for this player, day and place.
    static boolean firstToday(UUID player, long day, long place) {
        Told told = TOLD.get(player);
        if (told == null || told.day() != day) {
            told = new Told(day, new HashSet<>());
            TOLD.put(player, told);
        }
        return told.places().add(place);
    }

    static void forget(UUID player) {
        TOLD.remove(player);
    }
}
