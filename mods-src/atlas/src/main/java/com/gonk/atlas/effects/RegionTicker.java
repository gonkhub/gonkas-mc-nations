package com.gonk.atlas.effects;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.net.AtlasNetwork;
import com.gonk.atlas.roll.Effects;
import com.gonk.atlas.roll.RegionRolls;
import com.gonk.atlas.server.RegionInfoService;
import com.gonk.atlas.world.WorldgenState;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.event.entity.EntityTeleportEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

// Region hazards and boons, live (#40). Once a second per player it works out the region the
// player stands in, and when that changes it tells them (and their client, for fog and boats)
// what the new region does. Then the boons run, and - unless the player is protected - the hazards.
//
// PROTECTED, so a hazard can never feel like a cheap shot:
//   creative and spectator players
//   the first 10 seconds after joining, respawning, changing dimension or teleporting
//   inside a MineColonies colony's borders (home is safe)
//   sleeping
// Hazards that deal damage check their counter first every time (Hazards), and no two of them stack
// on one player in the same second: once one has hurt the player, the rest wait for the next.
//
// Continents frozen on the LEGACY rules (#39) have Effects.NONE everywhere, so nothing here ever
// runs on land generated before atlas 1.6.0.
public final class RegionTicker {
    static final int GRACE_TICKS = 200;

    static final class State {
        long graceUntil;
        long regionKey = Long.MIN_VALUE;
        Effects effects = Effects.NONE;
        String regionName = "";
        // The specialty of the preset region or sea type the player is in (atlas 1.35.0, #104),
        // null for none, and the stone the region rolled (null at sea and for plain stone).
        com.gonk.atlas.content.Specialties.Def specialty;
        net.minecraft.world.level.block.Block stone;
        int scorch;
        // Seconds in a row under trench pressure without a helmet (#59).
        int pressure;
        int seconds;
        // The local weather last sent to the player's client (#61); -1 until the first send.
        int sky = -1;
        // The place whose daily weather the player is in (LocalWeather.place), and whether it is one.
        long weatherPlace;
        boolean hasWeather;
        boolean freezing;
        boolean hurtThisSecond;
        final Set<String> warned = new HashSet<>();
    }

    private static final Map<UUID, State> STATES = new ConcurrentHashMap<>();

    private RegionTicker() {
    }

    static State state(ServerPlayer p) {
        return STATES.computeIfAbsent(p.getUUID(), k -> new State());
    }

    // The effects where a player stands right now (as of the last once-a-second check).
    public static Effects effectsOf(ServerPlayer p) {
        final State s = STATES.get(p.getUUID());
        return s == null ? Effects.NONE : s.effects;
    }

    public static String regionNameOf(ServerPlayer p) {
        final State s = STATES.get(p.getUUID());
        return s == null ? "" : s.regionName;
    }

    // What the place a player stands in yields (#104), as of the last once-a-second check.
    public static com.gonk.atlas.content.Specialties.Def specialtyOf(ServerPlayer p) {
        final State s = STATES.get(p.getUUID());
        return s == null ? null : s.specialty;
    }

    public static net.minecraft.world.level.block.Block stoneOf(ServerPlayer p) {
        final State s = STATES.get(p.getUUID());
        return s == null ? null : s.stone;
    }

    public static void onTick(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer p) || !(p.level() instanceof ServerLevel level)) {
            return;
        }
        final State s = state(p);
        // Freezing builds every tick: vanilla thaws 2 ticks of frost per tick out of powder snow,
        // so +3 and +2 alternately is a net half a tick of frost per tick - fully frozen after
        // about 14 seconds, with the frost overlay creeping in the whole time.
        if (s.freezing && p.canFreeze()) {
            final int add = (p.tickCount & 1) == 0 ? 3 : 2;
            p.setTicksFrozen(Math.min(p.getTicksRequiredToFreeze() + 20, p.getTicksFrozen() + add));
        }
        if ((level.getGameTime() + p.getId()) % 20 != 0) {
            return;
        }
        s.seconds++;
        s.hurtThisSecond = false;
        update(p, level, s);
        final int sky = LocalWeather.at(level, p.getBlockX(), p.getBlockZ());
        if (sky != s.sky) {
            s.sky = sky;
            PacketDistributor.sendToPlayer(p, new AtlasNetwork.Sky(sky));
        }
        // Daily weather (#90): said once when the player meets it, at dawn or on arriving.
        // Asked of the region the player is named as being in, not of the chunk, whose middle can be
        // over the border; and once a day for each place however often they come back (#149).
        final long day = LocalWeather.day(level);
        final int daily = s.hasWeather ? LocalWeather.daily(s.effects, s.weatherPlace, day) : LocalWeather.NONE;
        if (daily != LocalWeather.NONE && WeatherNews.firstToday(p.getUUID(), day, s.weatherPlace)) {
            final String where = s.regionName == null || s.regionName.isEmpty() ? "here" : s.regionName;
            final String text = daily == LocalWeather.THUNDER ? "Thunderstorms are rolling over " + where + " today"
                    : daily == LocalWeather.RAIN ? "Rain has set in over " + where + " today"
                    : "Fog lies over " + where + " today";
            p.displayClientMessage(Component.literal(text).withStyle(ChatFormatting.GRAY), false);
        }
        Boons.tick(p, level, s);
        Wanderers.tick(p, level, s.effects);
        Pressure.tick(p, level, s);
        DeepSpawns.tick(p, level);
        if (protectedNow(p, level, s)) {
            s.freezing = false;
            s.scorch = 0;
            return;
        }
        Hazards.tick(p, level, s);
    }

    private static void update(ServerPlayer p, ServerLevel level, State s) {
        final AtlasGeometry g = WorldgenState.geometry();
        final RegionRolls rolls = WorldgenState.rolls();
        long key = Long.MIN_VALUE + 1;
        Effects effects = Effects.NONE;
        AtlasGeometry.Sample sample = null;
        AtlasGeometry.Sea sea = null;
        com.gonk.atlas.content.Specialties.Def specialty = null;
        net.minecraft.world.level.block.Block stone = null;
        if (g != null && rolls != null && level.dimension() == Level.OVERWORLD) {
            sample = g.sample(p.getX(), p.getZ());
            if (sample.plate() != null && sample.d() < 1.05) {
                key = ((long) sample.plate().i() << 40) ^ ((long) sample.plate().j() << 8) ^ sample.region();
                final RegionRolls.Roll roll = rolls.roll(sample.plate(), sample.region());
                effects = roll.effects();
                if (roll.preset() != null) {
                    specialty = com.gonk.atlas.content.Specialties.of(roll.preset().id());
                    stone = roll.stone() == null ? null : roll.stone().block();
                }
            } else if ((sea = g.sea(p.getX(), p.getZ(), sample)) != null && WorldgenState.seas() != null) {
                // At sea (#58): the sea's roll, keyed apart from every region.
                key = com.gonk.atlas.geo.Hash.of(0x5EA, sea.i(), sea.j());
                final com.gonk.atlas.roll.SeaRolls.Roll roll = WorldgenState.seas().roll(sea);
                effects = roll.effects();
                specialty = com.gonk.atlas.content.Specialties.ofSea(roll.type().id());
            }
        }
        if (key == s.regionKey) {
            return;
        }
        final Effects before = s.effects;
        s.regionKey = key;
        s.effects = effects;
        s.hasWeather = key != Long.MIN_VALUE + 1;
        s.weatherPlace = !s.hasWeather ? 0L
                : sea != null ? LocalWeather.place(g, sea) : LocalWeather.place(g, sample);
        s.specialty = specialty;
        s.stone = stone;
        final com.gonk.atlas.net.RegionInfo info = sample != null && sample.plate() != null && sample.d() < 1.05
                ? RegionInfoService.info(p.server, sample.plate(), sample.region())
                : sea != null && WorldgenState.seas() != null ? RegionInfoService.sea(p.server, sea) : null;
        s.regionName = info == null ? "" : info.name();
        // PROTOTYPE (#142): the region's name as a title on arriving.
        com.gonk.atlas.proto.RegionTitles.entered(p, key, info);
        s.freezing = false;
        s.scorch = 0;
        Boons.changed(p, before, effects);
        PacketDistributor.sendToPlayer(p, new AtlasNetwork.Here(effects.hazards(), effects.boons()));
        announce(p, s);
    }

    // On entering a region with hazards or boons: a line on the action bar every time, and the
    // full explanation in chat the first time this session.
    private static void announce(ServerPlayer p, State s) {
        final List<String> hazards = s.effects.hazards();
        final List<String> boons = s.effects.boons();
        if (hazards.isEmpty() && boons.isEmpty()) {
            return;
        }
        final StringBuilder bar = new StringBuilder();
        for (String id : hazards) {
            final EffectInfo.Info info = EffectInfo.get(id);
            if (info != null) {
                bar.append(bar.isEmpty() ? "" : ", ").append(info.name());
            }
        }
        if (!bar.isEmpty()) {
            p.displayClientMessage(Component.literal(s.regionName + ": " + bar).withStyle(ChatFormatting.GOLD), true);
        }
        for (String id : hazards) {
            final EffectInfo.Info info = EffectInfo.get(id);
            if (info != null && s.warned.add(id)) {
                final ChatFormatting colour = switch (info.severity()) {
                    case PUNISHING -> ChatFormatting.RED;
                    case MEDIUM -> ChatFormatting.GOLD;
                    default -> ChatFormatting.YELLOW;
                };
                p.sendSystemMessage(Component.literal("⚠ " + info.name() + ": ").withStyle(colour)
                        .append(Component.literal(info.text()).withStyle(ChatFormatting.GRAY)));
            }
        }
        for (String id : boons) {
            final EffectInfo.Info info = EffectInfo.get(id);
            if (info != null && s.warned.add(id)) {
                p.sendSystemMessage(Component.literal("✦ " + info.name() + ": ").withStyle(ChatFormatting.GREEN)
                        .append(Component.literal(info.text()).withStyle(ChatFormatting.GRAY)));
            }
        }
    }

    private static boolean protectedNow(ServerPlayer p, ServerLevel level, State s) {
        if (p.isCreative() || p.isSpectator() || p.isSleeping() || !p.isAlive()) {
            return true;
        }
        if (level.getGameTime() < s.graceUntil) {
            return true;
        }
        return ModList.get().isLoaded("minecolonies") && Colonies.inColony(level, p);
    }

    static void grace(ServerPlayer p) {
        final State s = state(p);
        s.graceUntil = p.level().getGameTime() + GRACE_TICKS;
        s.regionKey = Long.MIN_VALUE;
        s.freezing = false;
        s.scorch = 0;
    }

    public static void onLogin(PlayerEvent.PlayerLoggedInEvent e) {
        if (e.getEntity() instanceof ServerPlayer p) {
            grace(p);
        }
    }

    public static void onRespawn(PlayerEvent.PlayerRespawnEvent e) {
        if (e.getEntity() instanceof ServerPlayer p) {
            grace(p);
        }
    }

    public static void onDimension(PlayerEvent.PlayerChangedDimensionEvent e) {
        if (e.getEntity() instanceof ServerPlayer p) {
            grace(p);
        }
    }

    public static void onTeleport(EntityTeleportEvent e) {
        if (e.getEntity() instanceof ServerPlayer p && !(e instanceof EntityTeleportEvent.ChorusFruit)) {
            grace(p);
        }
    }

    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent e) {
        if (e.getEntity() instanceof ServerPlayer p) {
            Boons.changed(p, effectsOf(p), Effects.NONE);
            STATES.remove(p.getUUID());
            com.gonk.atlas.proto.RegionTitles.forget(p.getUUID());
        }
    }

    // Kept apart so MineColonies classes load only when it is installed.
    static final class Colonies {
        static boolean inColony(ServerLevel level, ServerPlayer p) {
            try {
                return com.minecolonies.api.IMinecoloniesAPI.getInstance().getColonyManager()
                        .isCoordinateInAnyColony(level, p.blockPosition());
            } catch (RuntimeException | LinkageError e) {
                return false;
            }
        }
    }
}
