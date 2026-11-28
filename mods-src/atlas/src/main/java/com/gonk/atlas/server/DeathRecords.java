package com.gonk.atlas.server;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.roll.RuleBook;
import com.gonk.atlas.world.WorldgenState;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;

// Per-continent death tallies for the continent card (#42), kept in the overworld's
// data/atlas_deaths.dat from atlas 1.6.0 on - nothing recorded them before, so older deaths are not
// in it:
//
//   deaths       players who died on the continent, in total and by player name
//   foes         which mob type killed them (only deaths with a mob behind them count here)
//   champions    Mob Champions (any rank above common) killed by players on the continent
public final class DeathRecords extends SavedData {
    public static final class Continent {
        int deaths;
        int champions;
        final Map<String, Integer> byPlayer = new HashMap<>();
        final Map<String, Integer> foes = new HashMap<>();
    }

    private static final String FILE = "atlas_deaths";
    private static final SavedData.Factory<DeathRecords> FACTORY =
            new SavedData.Factory<>(DeathRecords::new, DeathRecords::load, null);

    private final Map<Long, Continent> continents = new HashMap<>();

    public static DeathRecords get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, FILE);
    }

    public Continent of(int i, int j) {
        return continents.get(RuleBook.key(i, j));
    }

    private Continent at(int i, int j) {
        return continents.computeIfAbsent(RuleBook.key(i, j), k -> new Continent());
    }

    public static int deaths(Continent c) {
        return c == null ? 0 : c.deaths;
    }

    public static int champions(Continent c) {
        return c == null ? 0 : c.champions;
    }

    // The mob type that killed the most players here, and how many; null when none has.
    public static Map.Entry<String, Integer> deadliest(Continent c) {
        if (c == null) {
            return null;
        }
        return c.foes.entrySet().stream().max(Map.Entry.comparingByValue()).orElse(null);
    }

    // "Name: n" lines, most deaths first, at most five.
    public static List<String> top(Continent c) {
        final List<String> out = new ArrayList<>();
        if (c == null) {
            return out;
        }
        c.byPlayer.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(5)
                .forEach(e -> out.add(e.getKey() + ": " + e.getValue()));
        return out;
    }

    public static void onDeath(LivingDeathEvent event) {
        final LivingEntity dead = event.getEntity();
        if (!(dead.level() instanceof ServerLevel level) || level.dimension() != Level.OVERWORLD) {
            return;
        }
        final AtlasGeometry g = WorldgenState.geometry();
        if (g == null) {
            return;
        }
        final AtlasGeometry.Sample s = g.sample(dead.getX(), dead.getZ());
        if (s.plate() == null || s.d() > 1.2) {
            return;
        }
        final DeathRecords records = get(level.getServer());
        if (dead instanceof ServerPlayer player) {
            final Continent c = records.at(s.plate().i(), s.plate().j());
            c.deaths++;
            c.byPlayer.merge(player.getGameProfile().getName(), 1, Integer::sum);
            if (event.getSource().getEntity() instanceof LivingEntity killer && !(killer instanceof Player)) {
                c.foes.merge(BuiltInRegistries.ENTITY_TYPE.getKey(killer.getType()).toString(), 1, Integer::sum);
            }
            records.setDirty();
        } else if (event.getSource().getEntity() instanceof Player && ModList.get().isLoaded("mobchampions")
                && Champions.isChampion(dead)) {
            records.at(s.plate().i(), s.plate().j()).champions++;
            records.setDirty();
        }
    }

    // Kept apart so Mob Champions classes load only when it is installed.
    static final class Champions {
        static boolean isChampion(LivingEntity e) {
            try {
                return mobchampions.platform.Services.PLATFORM.getMobChampionData(e)
                        .map(d -> d.getRank() != null && d.getRank() != mobchampions.network.MobChampion.Rank.COMMON)
                        .orElse(false);
            } catch (RuntimeException | LinkageError ex) {
                return false;
            }
        }
    }

    private static DeathRecords load(CompoundTag tag, HolderLookup.Provider provider) {
        final DeathRecords r = new DeathRecords();
        for (Tag t : tag.getList("continents", Tag.TAG_COMPOUND)) {
            final CompoundTag ct = (CompoundTag) t;
            final Continent c = new Continent();
            c.deaths = ct.getInt("deaths");
            c.champions = ct.getInt("champions");
            final CompoundTag players = ct.getCompound("players");
            players.getAllKeys().forEach(k -> c.byPlayer.put(k, players.getInt(k)));
            final CompoundTag foes = ct.getCompound("foes");
            foes.getAllKeys().forEach(k -> c.foes.put(k, foes.getInt(k)));
            r.continents.put(ct.getLong("key"), c);
        }
        return r;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider provider) {
        final ListTag list = new ListTag();
        continents.forEach((key, c) -> {
            final CompoundTag ct = new CompoundTag();
            ct.putLong("key", key);
            ct.putInt("deaths", c.deaths);
            ct.putInt("champions", c.champions);
            final CompoundTag players = new CompoundTag();
            c.byPlayer.forEach(players::putInt);
            ct.put("players", players);
            final CompoundTag foes = new CompoundTag();
            c.foes.forEach(foes::putInt);
            ct.put("foes", foes);
            list.add(ct);
        });
        tag.put("continents", list);
        return tag;
    }
}
