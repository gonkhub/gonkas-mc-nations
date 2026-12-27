package com.gonk.atlas.effects;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.geo.Hash;
import com.gonk.atlas.roll.Effects;
import com.gonk.atlas.roll.RegionRolls;
import com.gonk.atlas.roll.SeaRolls;
import com.gonk.atlas.world.RegionLookup;
import com.gonk.atlas.world.WorldgenState;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.Heightmap;

// Local weather (#61). Vanilla weather is one sky for the whole world; on top of it, every stormy
// region and sea keeps its own storms. Time is cut into 4-minute spells, and each spell a place
// either storms or does not, by a hash of the place and the spell, so a storm lasts one spell or
// runs on for several. Thunderheads storm often and thunder; corrosive rain and sandstorms bring
// rain (a sandstorm's "rain" is the blowing sand, in a desert that never shows
// rain). Calm waters and hallowed ground stay fair even while it rains everywhere else.
//
// The server's rain (Level#isRainingAt, through LevelWeatherMixin) and what a player sees (rain
// level, sky darkness, sounds: ClientSky) agree: undead stop burning, fires go out and fishing
// quickens in a local storm, and none of it happens under fair local skies.
public final class LocalWeather {
    public static final int NONE = 0;
    public static final int FAIR = 1;
    public static final int RAIN = 2;
    public static final int THUNDER = 3;
    // Fog over the land or water (#90): only seen, never rain to the server.
    public static final int FOG = 4;

    // Daily weather (#90). Every dawn (day time 0) each region and sea rolls once for the day:
    // thunderstorms, rain, fog, or nothing of its own: three days in four since 1.40.0 (#149, the
    // user's figure; it was two in three). A storm day thunders in most
    // spells and rains in the lulls; a rain day rains in most spells; fog lies all day. A place
    // with storms of its own (thunderheads, corrosive rain, sandstorms) keeps those on top, and
    // calm waters and hallowed ground never get any.
    private static final double DAY_STORM = 0.06;
    private static final double DAY_RAIN = 0.10;
    private static final double DAY_FOG = 0.09;
    private static final long NO_DAY = Long.MIN_VALUE;

    static final long SPELL = 4800;
    private static final double THUNDERHEADS = 0.45;
    private static final double SQUALLS = 0.35;
    private static final double SANDSTORMS = 0.3;

    // chunk -> sky, for the current spell of the current day; isRainingAt is asked for every mob
    // every tick. The day has to be part of it: spells run on game time and dawn falls inside one,
    // so chunks looked at before dawn kept yesterday's roll beside chunks that had today's (#149).
    private static final Map<Long, Integer> CACHE = new ConcurrentHashMap<>();
    private static volatile long cachedSpell = Long.MIN_VALUE;
    private static volatile long cachedDay = NO_DAY;

    private LocalWeather() {
    }

    public static int at(Level level, int x, int z) {
        if (level.dimension() != Level.OVERWORLD) {
            return NONE;
        }
        final long spell = Math.floorDiv(level.getGameTime(), SPELL);
        final long day = day(level);
        if (spell != cachedSpell || day != cachedDay || CACHE.size() > 65536) {
            CACHE.clear();
            cachedSpell = spell;
            cachedDay = day;
        }
        return packed(level, x, z, spell) & 0xFF;
    }

    // What the day's roll gave the place (NONE, THUNDER, RAIN or FOG), whatever this spell is doing.
    public static int dailyAt(Level level, int x, int z) {
        if (level.dimension() != Level.OVERWORLD) {
            return NONE;
        }
        at(level, x, z);
        return packed(level, x, z, cachedSpell) >> 8;
    }

    public static long day(Level level) {
        return Math.floorDiv(level.getDayTime(), 24000L);
    }

    // sky | daily << 8, cached per chunk for the spell.
    private static int packed(Level level, int x, int z, long spell) {
        final long chunk = ((long) (x >> 4) << 32) ^ ((z >> 4) & 0xFFFFFFFFL);
        final Integer cached = CACHE.get(chunk);
        if (cached != null) {
            return cached;
        }
        final int value = compute(x >> 4, z >> 4, spell, day(level));
        CACHE.put(chunk, value);
        return value;
    }

    // What a place is to the weather: every roll above is a hash of this and the time.
    static long place(AtlasGeometry g, AtlasGeometry.Sample s) {
        return Hash.of(g.seed, s.plate().i(), s.plate().j(), s.region());
    }

    static long place(AtlasGeometry g, AtlasGeometry.Sea sea) {
        return Hash.of(g.seed ^ 0x5EA, sea.i(), sea.j());
    }

    // The day's roll for a place: NONE, THUNDER, RAIN or FOG.
    static int daily(Effects fx, long place, long day) {
        if (day == NO_DAY || fx.hasBoon("calm_waters") || fx.hasBoon("hallowed_ground")) {
            return NONE;
        }
        final double roll = Hash.unit(Hash.of(place, 0xDA117, day));
        if (roll < DAY_STORM) {
            return THUNDER;
        }
        if (roll < DAY_STORM + DAY_RAIN) {
            return RAIN;
        }
        return roll < DAY_STORM + DAY_RAIN + DAY_FOG ? FOG : NONE;
    }

    private static int compute(int cx, int cz, long spell, long day) {
        final AtlasGeometry g = WorldgenState.geometry();
        final RegionRolls rolls = WorldgenState.rolls();
        if (g == null || rolls == null) {
            return NONE;
        }
        final AtlasGeometry.Sample s = RegionLookup.chunk(g, cx, cz);
        final Effects fx;
        final long place;
        if (!AtlasGeometry.atSea(s)) {
            if (s.plate() == null) {
                return NONE;
            }
            fx = rolls.roll(s.plate(), s.region()).effects();
            place = place(g, s);
        } else {
            final AtlasGeometry.Sea sea = RegionLookup.sea(g, cx, cz);
            final SeaRolls seas = WorldgenState.seas();
            if (sea == null || seas == null) {
                return NONE;
            }
            fx = seas.roll(sea).effects();
            place = place(g, sea);
        }
        return sky(fx, place, spell, day) | daily(fx, place, day) << 8;
    }

    // The sky from a place's own effects alone, no daily weather.
    static int sky(Effects fx, long place, long spell) {
        return sky(fx, place, spell, NO_DAY);
    }

    // Pure: the sky a place with these effects has during this spell of this day.
    static int sky(Effects fx, long place, long spell, long day) {
        final double roll = Hash.unit(Hash.of(place, 0x5C1E5, spell));
        if (fx.hasHazard("thunderheads") && roll < THUNDERHEADS) {
            return THUNDER;
        }
        if (fx.hasHazard("corrosive_rain") && roll < SQUALLS) {
            return RAIN;
        }
        if (fx.hasHazard("sandstorm") && roll < SANDSTORMS) {
            return RAIN;
        }
        if (fx.hasBoon("calm_waters") || fx.hasBoon("hallowed_ground")) {
            return FAIR;
        }
        final double turn = Hash.unit(Hash.of(place, 0x7EA7, spell));
        return switch (daily(fx, place, day)) {
            case THUNDER -> turn < 0.5 ? THUNDER : turn < 0.8 ? RAIN : NONE;
            case RAIN -> turn < 0.6 ? RAIN : NONE;
            case FOG -> FOG;
            default -> NONE;
        };
    }

    // Fog is only seen: to the server's rain it is no weather of its own.
    private static boolean plain(int sky) {
        return sky == NONE || sky == FOG;
    }

    // Is it raining (or storming) over this spot, local storms and fair skies included?
    public static boolean raining(Level level, BlockPos pos) {
        final int sky = at(level, pos.getX(), pos.getZ());
        return sky == RAIN || sky == THUNDER || plain(sky) && level.isRaining();
    }

    public static boolean thundering(Level level, BlockPos pos) {
        final int sky = at(level, pos.getX(), pos.getZ());
        return sky == THUNDER || plain(sky) && level.isThundering();
    }

    // Level#isRainingAt on the server with local weather. Null leaves vanilla's answer alone.
    public static Boolean rainingAt(Level level, BlockPos pos) {
        return rainingAt(level, pos, at(level, pos.getX(), pos.getZ()));
    }

    static Boolean rainingAt(Level level, BlockPos pos, int sky) {
        if (plain(sky)) {
            return null;
        }
        if (sky == FAIR) {
            return false;
        }
        if (!level.canSeeSky(pos) || level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, pos).getY() > pos.getY()) {
            return false;
        }
        return level.getBiome(pos).value().getPrecipitationAt(pos) == Biome.Precipitation.RAIN;
    }
}
