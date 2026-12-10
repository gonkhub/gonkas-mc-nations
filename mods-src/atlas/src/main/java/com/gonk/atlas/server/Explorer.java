package com.gonk.atlas.server;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.gonk.atlas.Atlas;
import com.gonk.atlas.geo.AtlasGeometry;
import com.gonk.atlas.roll.RegionPresets;
import com.gonk.atlas.roll.RegionRolls;
import com.gonk.atlas.roll.SeaRolls;
import com.gonk.atlas.world.AtlasNames;
import com.gonk.atlas.world.WorldgenState;

import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;

// Discovery advancements (atlas 1.36.0, #106): the "Atlas" advancement tab, data/atlas/advancement/
// explore. Every advancement here that is about WHERE a player has been has minecraft:impossible
// criteria and is granted from this class; the ones about holding a specialty are plain
// inventory_changed JSON and need no code.
//
// Discovery calls land() and sea() once a second under its own rules (standing or riding on land,
// afloat at sea - flying over counts for nothing), and first*() when it makes a player the finder
// of somewhere. Pressure calls trench(). Nothing is worked out again until the player moves to
// another region or sea.
//
// A grant names an advancement and one of its criteria: "done" for most, the preset or sea type id
// for the two that want every one of them. Entering a rarer place also grants the tiers below it.
public final class Explorer {
    public static final String DONE = "done";
    private static final List<String> RANKS = List.of("common", "uncommon", "rare", "legendary");
    private static final String[] REGION_TIERS = {"named_place", "uncommon_region", "rare_region", "legendary_region"};
    private static final String[] SEA_TIERS = {"open_water", "uncommon_sea", "rare_sea", "legendary_sea"};
    private static final String[] FRONTIER = {"frontier", "wilds", "worlds_edge"};

    public record Grant(String advancement, String criterion) {
    }

    private static final Map<UUID, Long> LAST = new ConcurrentHashMap<>();

    private Explorer() {
    }

    // What setting foot in a region is worth.
    public static List<Grant> forLand(RegionRolls rolls, AtlasGeometry.Plate plate, int region) {
        final List<Grant> out = new ArrayList<>();
        out.add(new Grant("root", DONE));
        if (plate.i() != 0 || plate.j() != 0) {
            out.add(new Grant("new_shores", DONE));
            final int level = rolls.presets().frontier(plate).level();
            for (int n = 0; n < FRONTIER.length && n < level; n++) {
                out.add(new Grant(FRONTIER[n], DONE));
            }
        }
        final RegionPresets.Preset preset = rolls.roll(plate, region).preset();
        if (preset != null) {
            final int rank = Math.max(0, RANKS.indexOf(preset.tier()));
            for (int n = 0; n <= rank; n++) {
                out.add(new Grant(REGION_TIERS[n], DONE));
            }
            out.add(new Grant("gazetteer", preset.id()));
        }
        return out;
    }

    // What sailing into a sea is worth. Home waters are only the root.
    public static List<Grant> forSea(SeaRolls seas, AtlasGeometry.Sea sea) {
        final List<Grant> out = new ArrayList<>();
        out.add(new Grant("root", DONE));
        if (sea.home()) {
            return out;
        }
        final SeaRolls.SeaType type = seas.roll(sea).type();
        final int rank = Math.max(0, RANKS.indexOf(type.tier()));
        for (int n = 0; n <= rank; n++) {
            out.add(new Grant(SEA_TIERS[n], DONE));
        }
        out.add(new Grant("all_seas", type.id()));
        return out;
    }

    static void land(ServerPlayer p, AtlasGeometry.Sample s) {
        final RegionRolls rolls = WorldgenState.rolls();
        if (rolls == null || p instanceof FakePlayer
                || moved(p, ((long) s.plate().i() << 40) ^ ((long) s.plate().j() << 8) ^ s.region()) == false) {
            return;
        }
        grant(p, forLand(rolls, s.plate(), s.region()));
    }

    static void sea(ServerPlayer p, AtlasGeometry.Sea sea) {
        final SeaRolls seas = WorldgenState.seas();
        if (seas == null || p instanceof FakePlayer
                || moved(p, com.gonk.atlas.geo.Hash.of(0x5EA, sea.i(), sea.j())) == false) {
            return;
        }
        grant(p, forSea(seas, sea));
    }

    static void firstRegion(ServerPlayer p) {
        grant(p, "first_region", DONE);
    }

    static void firstContinent(ServerPlayer p) {
        grant(p, "first_continent", DONE);
    }

    static void firstSea(ServerPlayer p) {
        grant(p, "first_sea", DONE);
    }

    // More water overhead than anything but a trench has (Pressure.CRUSH_DEPTH).
    public static void trench(ServerPlayer p) {
        grant(p, "trench", DONE);
    }

    // Finders from before these advancements existed get theirs on joining.
    public static void onLogin(PlayerEvent.PlayerLoggedInEvent e) {
        if (!(e.getEntity() instanceof ServerPlayer p) || p instanceof FakePlayer) {
            return;
        }
        final AtlasNames names = AtlasNames.get(p.server);
        if (names.hasFoundRegion(p.getUUID())) {
            firstRegion(p);
        }
        if (names.hasFoundContinent(p.getUUID())) {
            firstContinent(p);
        }
        if (names.hasFoundSea(p.getUUID())) {
            firstSea(p);
        }
    }

    public static void onLogout(PlayerEvent.PlayerLoggedOutEvent e) {
        LAST.remove(e.getEntity().getUUID());
    }

    private static boolean moved(ServerPlayer p, long key) {
        final Long before = LAST.put(p.getUUID(), key);
        return before == null || before != key;
    }

    private static void grant(ServerPlayer p, List<Grant> grants) {
        for (Grant g : grants) {
            grant(p, g.advancement(), g.criterion());
        }
    }

    public static ResourceLocation id(String advancement) {
        return ResourceLocation.fromNamespaceAndPath(Atlas.MODID, "explore/" + advancement);
    }

    private static void grant(ServerPlayer p, String advancement, String criterion) {
        if (p instanceof FakePlayer) {
            return;
        }
        final AdvancementHolder holder = p.server.getAdvancements().get(id(advancement));
        if (holder != null) {
            p.getAdvancements().award(holder, criterion);
        }
    }
}
