package com.gonk.atlas.effects;

import java.util.ArrayList;
import java.util.List;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.roll.Effects;
import com.gonk.atlas.roll.SeaRolls;
import com.gonk.atlas.world.RegionLookup;
import com.gonk.atlas.world.WorldgenState;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.Heightmap;

// Local weather's part of /atlas selftest (#61): how often stormy places storm, that calm places
// stay fair, and that the server's isRainingAt follows the local sky.
final class WeatherSelfTest {
    private WeatherSelfTest() {
    }

    static List<String> run(ServerLevel level) {
        final List<String> out = new ArrayList<>();
        final AtlasGeometry g = WorldgenState.geometry();
        final SeaRolls seas = WorldgenState.seas();
        if (g == null || seas == null) {
            out.add("SKIP  local weather (atlas not running)");
            return out;
        }
        int[] storm = null;
        int[] calm = null;
        Effects stormFx = null;
        Effects calmFx = null;
        for (int i = -6; i <= 6 && (storm == null || calm == null); i++) {
            for (int j = -6; j <= 6; j++) {
                final double[] a = g.seaAnchor(i, j);
                final int x = (int) a[0];
                final int z = (int) a[1];
                final AtlasGeometry.Sea sea = RegionLookup.sea(g, x >> 4, z >> 4);
                if (sea == null || sea.i() != i || sea.j() != j) {
                    continue;
                }
                final Effects fx = seas.roll(sea).effects();
                if (storm == null && fx.hasHazard("thunderheads")) {
                    storm = new int[] {x, z};
                    stormFx = fx;
                } else if (calm == null && fx.hasBoon("calm_waters")) {
                    calm = new int[] {x, z};
                    calmFx = fx;
                }
            }
        }
        if (storm == null || calm == null) {
            out.add("SKIP  local weather: no thunderhead sea or calm sea within 6 cells");
            return out;
        }
        int thunder = 0;
        int fair = 0;
        for (long spell = 0; spell < 4000; spell++) {
            thunder += LocalWeather.sky(stormFx, 12345L, spell) == LocalWeather.THUNDER ? 1 : 0;
            fair += LocalWeather.sky(calmFx, 67890L, spell) == LocalWeather.FAIR ? 1 : 0;
        }
        out.add(check(thunder > 1600 && thunder < 2000,
                "a thunderhead sea storms " + thunder * 100 / 4000 + "% of spells (expect ~45%)"));
        out.add(check(fair == 4000, "a calm sea is fair every spell (" + fair + "/4000)"));

        // One day in four has weather (#149), over ordinary places at a day number like the server's.
        int weather = 0;
        for (long day = 50000; day < 50400; day++) {
            for (long place = 0; place < 100; place++) {
                weather += LocalWeather.daily(Effects.NONE, com.gonk.atlas.geo.Hash.of(99L, place), day)
                        != LocalWeather.NONE ? 1 : 0;
            }
        }
        out.add(check(weather > 9400 && weather < 10600, weather / 400.0 + "% of days have weather (expect ~25%)"));

        // Dawn changes a whole place at once: a chunk looked at just before dawn has the new day's roll.
        final long stormSea = LocalWeather.place(g, RegionLookup.sea(g, storm[0] >> 4, storm[1] >> 4));
        final long clock = level.getDayTime();
        int days = 0;
        int split = 0;
        try {
            for (int d = 0; d < 60; d++) {
                level.setDayTime((50000L + d) * 24000L - 1);
                LocalWeather.dailyAt(level, storm[0], storm[1]);
                level.setDayTime((50000L + d) * 24000L);
                final int today = LocalWeather.daily(stormFx, stormSea, 50000L + d);
                days += today != LocalWeather.NONE ? 1 : 0;
                split += LocalWeather.dailyAt(level, storm[0], storm[1]) != today ? 1 : 0;
            }
        } finally {
            level.setDayTime(clock);
        }
        out.add(check(split == 0 && days > 0, "a chunk still had the day before's weather after dawn on " + split
                + " of 60 days (" + days + " with weather)"));

        final java.util.UUID who = new java.util.UUID(149, 149);
        final boolean first = WeatherNews.firstToday(who, 7, 1);
        final boolean again = WeatherNews.firstToday(who, 7, 1);
        final boolean other = WeatherNews.firstToday(who, 7, 2);
        final boolean back = WeatherNews.firstToday(who, 7, 1);
        final boolean tomorrow = WeatherNews.firstToday(who, 8, 1);
        WeatherNews.forget(who);
        out.add(check(first && !again && other && !back && tomorrow,
                "a place's weather is told once a day, also after going away and back"));

        // The server's rain answers the local sky. Open water at each sea, weather clear, then rain.
        final boolean wasRaining = level.isRaining();
        try {
            for (int[] at : new int[][] {storm, calm}) {
                level.getChunk(at[0] >> 4, at[1] >> 4);
                final BlockPos pos = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, new BlockPos(at[0], 0, at[1]));
                final boolean rains = level.getBiome(pos).value().getPrecipitationAt(pos) == Biome.Precipitation.RAIN;
                final int sky = LocalWeather.at(level, pos.getX(), pos.getZ());
                final String where = (at == storm ? "thunderhead sea" : "calm sea") + " at " + pos.toShortString();
                level.setWeatherParameters(6000, 0, false, false);
                // Rain eases out as it eases in: force it off, or a rig world that was raining
                // still reads as raining here and the check fails on the world, not on atlas.
                level.setRainLevel(0f);
                level.setThunderLevel(0f);
                final boolean clearExpect = (sky == LocalWeather.RAIN || sky == LocalWeather.THUNDER) && rains;
                out.add(check(level.isRainingAt(pos) == clearExpect, where + ", sky " + sky
                        + ", world clear: raining " + level.isRainingAt(pos) + " (expect " + clearExpect + ")"));
                level.setWeatherParameters(0, 6000, true, false);
                // Rain level eases in; force it so isRaining() is true now.
                level.setRainLevel(1f);
                final boolean rainExpect = sky != LocalWeather.FAIR && rains;
                out.add(check(level.isRainingAt(pos) == rainExpect, where + ", sky " + sky
                        + ", world raining: raining " + level.isRainingAt(pos) + " (expect " + rainExpect + ")"));
                out.add(check(Boolean.valueOf(true).equals(LocalWeather.rainingAt(level, pos, LocalWeather.THUNDER)) == rains,
                        where + ": a local storm rains here exactly when the biome has rain (" + rains + ")"));
            }
        } finally {
            level.setWeatherParameters(wasRaining ? 0 : 6000, wasRaining ? 6000 : 0, wasRaining, false);
            level.setRainLevel(wasRaining ? 1f : 0f);
        }
        return out;
    }

    private static String check(boolean ok, String what) {
        return (ok ? "PASS  " : "FAIL  ") + "weather: " + what;
    }
}
