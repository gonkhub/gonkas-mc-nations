package com.thee.the_e.freight;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.thee.the_e.theE;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

// Where each SHIP has been (thee_vessel_routes.dat). Since #9 (1.47.0) this no longer makes
// links - docks on connected water do (WaterRoutes). It answers one question: has a player's
// ship actually SERVED a pair lately (Vessels.served)? Records of airships and carts, and the
// learned links they made, are dropped when a 1.46 save loads. The history below is kept for
// why the file exists at all.
//
// THE GRAPH NOBODY ELSE MAINTAINS (1.46.0).
//
// Rail links were cheap because Create keeps a track graph and stores every station on it.
// Nothing keeps one for water or open land, which is why NATIONS.md left "dock and stables
// links" unbuilt. This is that graph, built from what players actually do: every time a vessel
// docks at a colony's caravan station, the colony and the time are written against the vessel.
// A vessel's ROUTE is the colonies it has docked at within `vessel_route_days`, and two
// colonies are LINKED by water or land when one vessel's route holds both.
//
// So a link is a trip somebody made, not a property of the terrain, which is what the survey
// asked for ("let player-built infrastructure declare the link... it makes the connection
// something you BUILD"). It lapses on its own when the vessel stops making the trip.
//
// Holds no Sable type: it is plain ids and ticks, so it loads and saves (and is tested) on a
// server without Sable.
public final class VesselRoutes extends SavedData {
    public static final String ID = "thee_vessel_routes";

    // One vessel: its last known name and kind, and the last tick it docked at each colony.
    public record Vessel(String name, String kind, Map<UUID, Long> docks) {
        static final Codec<Vessel> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                Codec.STRING.optionalFieldOf("name", "").forGetter(Vessel::name),
                Codec.STRING.optionalFieldOf("kind", Vessels.VESSEL).forGetter(Vessel::kind),
                Codec.unboundedMap(UUIDUtil.STRING_CODEC, Codec.LONG).fieldOf("docks").forGetter(Vessel::docks)
        ).apply(instance, Vessel::new));
    }

    private static final Codec<Map<UUID, Vessel>> CODEC = Codec.unboundedMap(UUIDUtil.STRING_CODEC, Vessel.CODEC);

    // A dock is re-recorded every check while the vessel sits there; only write it down when it
    // has moved on by this much, so a parked boat does not dirty the save every second.
    private static final long RECORD_GRANULARITY = 1200L;

    private final Map<UUID, Vessel> vessels = new LinkedHashMap<>();

    public static VesselRoutes get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(factory(), ID);
    }

    public static SavedData.Factory<VesselRoutes> factory() {
        return new SavedData.Factory<>(VesselRoutes::new, VesselRoutes::load, null);
    }

    public Map<UUID, Vessel> vessels() {
        return java.util.Collections.unmodifiableMap(vessels);
    }

    // This vessel is docked at this colony now.
    public void recordDock(UUID vessel, String name, String kind, UUID settlement, long gameTime) {
        Vessel known = vessels.get(vessel);
        Map<UUID, Long> docks = known == null ? new HashMap<>() : new HashMap<>(known.docks());
        Long last = docks.get(settlement);
        boolean renamed = known == null || !known.name().equals(name) || !known.kind().equals(kind);
        if (!renamed && last != null && gameTime - last < RECORD_GRANULARITY) {
            return;
        }
        docks.put(settlement, gameTime);
        vessels.put(vessel, new Vessel(name, kind, docks));
        setDirty();
    }

    // The colonies this vessel serves from `here`: every other colony it has docked at within
    // the window. A vessel loads goods only for these.
    public Set<UUID> destinations(UUID vessel, UUID here, long gameTime, long window) {
        Vessel known = vessels.get(vessel);
        Set<UUID> out = new HashSet<>();
        if (known == null) {
            return out;
        }
        for (Map.Entry<UUID, Long> dock : known.docks().entrySet()) {
            if (!dock.getKey().equals(here) && gameTime - dock.getValue() <= window) {
                out.add(dock.getKey());
            }
        }
        return out;
    }

    // The kind of the most recent vessel that has docked at both colonies within the window,
    // or "" when no vessel links them. Most recent, because if a boat and a cart both run the
    // route the one that ran it last is the one the player is likely to recognise.
    public String linkKind(UUID a, UUID b, long gameTime, long window) {
        String kind = "";
        long newest = Long.MIN_VALUE;
        for (Vessel vessel : vessels.values()) {
            Long atA = vessel.docks().get(a);
            Long atB = vessel.docks().get(b);
            if (atA == null || atB == null || gameTime - atA > window || gameTime - atB > window) {
                continue;
            }
            long latest = Math.max(atA, atB);
            if (latest > newest) {
                newest = latest;
                kind = vessel.kind();
            }
        }
        return kind;
    }

    // Forget docks older than the window, and vessels with none left. Run now and then, not
    // every check: an expired dock already counts for nothing in the queries above.
    public void prune(long gameTime, long window) {
        List<UUID> empty = new ArrayList<>();
        boolean changed = false;
        for (Map.Entry<UUID, Vessel> entry : vessels.entrySet()) {
            Map<UUID, Long> docks = new HashMap<>(entry.getValue().docks());
            if (docks.values().removeIf(tick -> gameTime - tick > window)) {
                changed = true;
                if (docks.isEmpty()) {
                    empty.add(entry.getKey());
                } else {
                    entry.setValue(new Vessel(entry.getValue().name(), entry.getValue().kind(), docks));
                }
            }
        }
        empty.forEach(vessels::remove);
        if (changed) {
            setDirty();
        }
    }

    // ---- persistence -----------------------------------------------------------------

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        CODEC.encodeStart(NbtOps.INSTANCE, vessels)
                .resultOrPartial(error -> theE.LOGGER.error("[{}] could not save vessel routes: {}", theE.MODID, error))
                .ifPresent(encoded -> tag.put("vessels", encoded));
        return tag;
    }

    private static VesselRoutes load(CompoundTag tag, HolderLookup.Provider registries) {
        VesselRoutes routes = new VesselRoutes();
        if (tag.contains("vessels")) {
            CODEC.parse(NbtOps.INSTANCE, tag.get("vessels"))
                    .resultOrPartial(error -> theE.LOGGER.error("[{}] vessel routes partially unreadable: {}",
                            theE.MODID, error))
                    .ifPresent(all -> all.forEach((id, vessel) -> {
                        // #9: only ships ever count again; a 1.46 save's carts and airships go.
                        if (Vessels.SHIP.equals(vessel.kind())) {
                            routes.vessels.put(id, vessel);
                        }
                    }));
        }
        return routes;
    }

    // For the test harness's round trip.
    static Codec<Map<UUID, Vessel>> codec() {
        return CODEC;
    }
}
