package com.gonk.atlas.effects;

import java.util.List;

import com.gonk.atlas.roll.Effects;
import com.gonk.atlas.spawn.RegionSpawning;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

// Rough seas for ships (#60). Vanilla boats are slowed by BoatMixin; a Create Aeronautics or Deep
// Seas vehicle is a Sable rigid body, so here the sea works on its physics instead: a ship riding
// the surface of a rough sea drags (loses a share of its sideways speed every second) and is
// rocked by a swell that rolls and pitches it, harder in rain and hardest in a thunderstorm. A
// ship under the surface or in the air is left alone. Calm waters do the opposite: a little less
// drag and no swell. All of the Sable side is in ShipSeasSable.
public final class ShipSeas {
    // Share of horizontal speed lost per second at strength 1, on top of Sable's own water drag.
    // Measured on a kicked raft: its speed decays at about 1.9/s in ordinary water, 2.4/s in a
    // rough sea (top speed about a fifth lower, as rough seas slow a boat a quarter), more in rain
    // and storms, and 1.4/s in calm waters (strength -0.5; about a third faster, like a boat).
    static final double DRAG = 0.7;
    // Swell, in radians per second squared at strength 1, for a ship 6 blocks wide or less; wider
    // ships rock less. A small raft heels up to about 5 degrees at strength 1 and 9 in a storm.
    static final double ROCK = 1.6;
    static final double SURVEY_TICKS = 10;

    private ShipSeas() {
    }

    public static void registerSable() {
        ShipSeasSable.register();
    }

    // How rough the sea is here: 0 for ordinary water, 1 for rough seas, more in rain and storms,
    // below 0 for calm waters.
    public static double strength(ServerLevel level, int x, int z) {
        final Effects fx = RegionSpawning.at(level, x, z);
        if (fx == null) {
            return 0;
        }
        if (!fx.hasHazard("rough_seas")) {
            return fx.hasBoon("calm_waters") ? -0.5 : 0;
        }
        final net.minecraft.core.BlockPos at = new net.minecraft.core.BlockPos(x, level.getSeaLevel(), z);
        if (LocalWeather.thundering(level, at)) {
            return 2;
        }
        return LocalWeather.raining(level, at) ? 1.5 : 1;
    }

    public static void onLevelTick(LevelTickEvent.Post e) {
        if (e.getLevel() instanceof ServerLevel level && level.dimension() == Level.OVERWORLD
                && level.getGameTime() % (long) SURVEY_TICKS == 3 && ModList.get().isLoaded("sable")) {
            ShipSeasSable.survey(level);
        }
    }

    // One line per vehicle for /atlas ships.
    public static List<String> report(ServerLevel level) {
        return ModList.get().isLoaded("sable") ? ShipSeasSable.report(level) : List.of("Sable is not loaded.");
    }
}
