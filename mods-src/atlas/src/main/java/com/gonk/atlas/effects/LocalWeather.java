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
// runs on for several. Thunderheads storm often and thunder; rough seas, corrosive rain and
// sandstorms bring rain (a sandstorm's "rain" is the blowing sand, in a desert that never shows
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

    static final long SPELL = 4800;
    private static final double THUNDERHEADS = 0.45;
    private static final double SQUALLS = 0.35;
    private static final double SANDSTORMS = 0.3;

    // chunk -> sky, for the current spell; isRainingAt is asked for every mob every tick.
    private static final Map<Long, Integer> CACHE = new ConcurrentHashMap<>();
    private static volatile long cachedSpell = Long.MIN_VALUE;

    private LocalWeather() {
    }

    public static int at(Level level, int x, int z) {
        if (level.dimension() != Level.OVERWORLD) {
            return NONE;
        }
        final long spell = Math.floorDiv(level.getGameTime(), SPELL);
        if (spell != cachedSpell || CACHE.size() > 65536) {
            CACHE.clear();
            cachedSpell = spell;
        }
        final long chunk = ((long) (x >> 4) << 32) ^ ((z >> 4) & 0xFFFFFFFFL);
        final Integer cached = CACHE.get(chunk);
        if (cached != null) {
            return cached;
        }
        final int sky = compute(x >> 4, z >> 4, spell);
        CACHE.put(chunk, sky);
        return sky;
    }

    private static int compute(int cx, int cz, long spell) {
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
            place = Hash.of(g.seed, s.plate().i(), s.plate().j(), s.region());
        } else {
            final AtlasGeometry.Sea sea = RegionLookup.sea(g, cx, cz);
            final SeaRolls seas = WorldgenState.seas();
            if (sea == null || seas == null) {
                return NONE;
            }
            fx = seas.roll(sea).effects();
            place = Hash.of(g.seed ^ 0x5EA, sea.i(), sea.j());
        }
        return sky(fx, place, spell);
    }

    // Pure: the sky a place with these effects has during this spell.
    static int sky(Effects fx, long place, long spell) {
        final double roll = Hash.unit(Hash.of(place, 0x5C1E5, spell));
        if (fx.hasHazard("thunderheads") && roll < THUNDERHEADS) {
            return THUNDER;
        }
        if ((fx.hasHazard("rough_seas") || fx.hasHazard("corrosive_rain")) && roll < SQUALLS) {
            return RAIN;
        }
        if (fx.hasHazard("sandstorm") && roll < SANDSTORMS) {
            return RAIN;
        }
        if (fx.hasBoon("calm_waters") || fx.hasBoon("hallowed_ground")) {
            return FAIR;
        }
        return NONE;
    }

    // Is it raining (or storming) over this spot, local storms and fair skies included?
    public static boolean raining(Level level, BlockPos pos) {
        final int sky = at(level, pos.getX(), pos.getZ());
        return sky == RAIN || sky == THUNDER || sky == NONE && level.isRaining();
    }

    public static boolean thundering(Level level, BlockPos pos) {
        final int sky = at(level, pos.getX(), pos.getZ());
        return sky == THUNDER || sky == NONE && level.isThundering();
    }

    // Level#isRainingAt on the server with local weather. Null leaves vanilla's answer alone.
    public static Boolean rainingAt(Level level, BlockPos pos) {
        return rainingAt(level, pos, at(level, pos.getX(), pos.getZ()));
    }

    static Boolean rainingAt(Level level, BlockPos pos, int sky) {
        if (sky == NONE) {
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
