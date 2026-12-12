package com.thee.the_e.caravan;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.mojang.serialization.Codec;
import com.thee.the_e.theE;

import net.minecraft.core.HolderLookup;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

// What the trade network has to remember that belongs to no single colony (thee 1.50.0, #32).
//
// Its own SavedData rather than more fields on SettlementData or Settlement, deliberately:
// Settlement's codec group is at RecordCodecBuilder's sixteen-field ceiling, and none of this
// is a property of one settlement anyway. A world from before 1.50.0 simply has none of it,
// which reads correctly as "nobody granted, nothing minted, nothing in transit".
//
//   - `shipments`: sales routed through other colonies, in flight (see Shipment).
//   - `granted`: colonies that have had their founding grant (Economy.grantFounders).
//   - `grantedPlayers`: players who have had theirs (1.64.0, #108). The grant is one per player
//     for good; `granted` alone let a player found colony after colony and be paid for each.
//   - `minted`: new money paid to each seller today, for mint_daily_cap. Keyed by the game DAY,
//     and only today's entries are kept.
//   - `waiting`: when each small order first appeared (CaravanService's minimum-load wait), as
//     "buyer|item" -> tick. Persisted so a restart does not reset a colony's day of waiting.
public final class TradeNetworkData extends SavedData {
    public static final String ID = "thee_trade_network";

    private static final long TICKS_PER_DAY = 24_000L;

    private static final Codec<List<Shipment>> SHIPMENTS = Shipment.CODEC.listOf();
    private static final Codec<List<UUID>> GRANTED = UUIDUtil.CODEC.listOf();
    private static final Codec<Map<String, Long>> LONGS = Codec.unboundedMap(Codec.STRING, Codec.LONG);

    private final List<Shipment> shipments = new ArrayList<>();
    private final Set<UUID> granted = new HashSet<>();
    private final Set<UUID> grantedPlayers = new HashSet<>();
    private final Map<String, Long> minted = new HashMap<>();
    private final Map<String, Long> waiting = new HashMap<>();

    public static TradeNetworkData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(factory(), ID);
    }

    public static SavedData.Factory<TradeNetworkData> factory() {
        return new SavedData.Factory<>(TradeNetworkData::new, TradeNetworkData::load, null);
    }

    // ---- shipments --------------------------------------------------------------------

    public List<Shipment> shipments() {
        return Collections.unmodifiableList(shipments);
    }

    void addShipment(Shipment shipment) {
        shipments.add(shipment);
        setDirty();
    }

    void removeShipment(Shipment shipment) {
        shipments.remove(shipment);
        setDirty();
    }

    @org.jetbrains.annotations.Nullable
    Shipment shipment(UUID id) {
        for (Shipment shipment : shipments) {
            if (shipment.id().equals(id)) {
                return shipment;
            }
        }
        return null;
    }

    // Goods of `item` on their way to `buyer` through other colonies. The buyer counts them as
    // coming, the same way it counts a direct caravan, so it does not order them twice.
    public int inbound(UUID buyer, net.minecraft.world.item.Item item) {
        int total = 0;
        for (Shipment shipment : shipments) {
            if (shipment.buyerId().equals(buyer) && shipment.item() == item) {
                total += shipment.remaining();
            }
        }
        return total;
    }

    public Set<net.minecraft.world.item.Item> inboundItems(UUID buyer) {
        final Set<net.minecraft.world.item.Item> items = new HashSet<>();
        for (Shipment shipment : shipments) {
            if (shipment.buyerId().equals(buyer)) {
                items.add(shipment.item());
            }
        }
        return items;
    }

    // ---- the founding grant -----------------------------------------------------------

    // True the first time a colony is marked, which is the one time it is paid.
    public boolean markGranted(UUID settlement) {
        if (!granted.add(settlement)) {
            return false;
        }
        setDirty();
        return true;
    }

    public boolean isGranted(UUID settlement) {
        return granted.contains(settlement);
    }

    // The same for a player (1.64.0, #108): true the first time and never again - not for a
    // second colony, not after their colony is deleted, not on another continent.
    public boolean markPlayerGranted(UUID player) {
        if (!grantedPlayers.add(player)) {
            return false;
        }
        setDirty();
        return true;
    }

    public boolean isPlayerGranted(UUID player) {
        return grantedPlayers.contains(player);
    }

    // ---- the mint ---------------------------------------------------------------------

    // How much of `wanted` new money `seller` may still have today under `dailyCap`, recorded as
    // minted. A cap of zero or less means no cap.
    public long mint(UUID seller, long wanted, long dailyCap, long gameTime) {
        if (wanted <= 0L) {
            return 0L;
        }
        final long day = gameTime / TICKS_PER_DAY;
        final String dayPrefix = day + "|";
        // Yesterday's tallies are dead weight: drop them the first time today is touched.
        minted.keySet().removeIf(key -> !key.startsWith(dayPrefix));
        final String key = dayPrefix + seller;
        final long sofar = minted.getOrDefault(key, 0L);
        final long allowed = dailyCap > 0L ? Math.max(0L, Math.min(wanted, dailyCap - sofar)) : wanted;
        if (allowed > 0L) {
            minted.put(key, sofar + allowed);
            setDirty();
        }
        return allowed;
    }

    // What mint() would allow `seller` now, recording nothing: for a price shown before a sale.
    public long mintRoom(UUID seller, long wanted, long dailyCap, long gameTime) {
        if (wanted <= 0L) {
            return 0L;
        }
        if (dailyCap <= 0L) {
            return wanted;
        }
        final long sofar = minted.getOrDefault((gameTime / TICKS_PER_DAY) + "|" + seller, 0L);
        return Math.max(0L, Math.min(wanted, dailyCap - sofar));
    }

    // ---- small orders waiting ---------------------------------------------------------

    // When `buyer` first wanted `item` in a quantity under the minimum load; recorded now if this
    // is the first time asked.
    long waitingSince(UUID buyer, net.minecraft.world.item.Item item, long gameTime) {
        final String key = buyer + "|" + net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item);
        final Long since = waiting.get(key);
        if (since != null) {
            return since;
        }
        waiting.put(key, gameTime);
        setDirty();
        return gameTime;
    }

    // The order shipped, or the want went away: the next small order starts its own wait.
    void clearWaiting(UUID buyer, net.minecraft.world.item.Item item) {
        final String key = buyer + "|" + net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(item);
        if (waiting.remove(key) != null) {
            setDirty();
        }
    }

    // Drops waits nobody has asked about for a week: a want that went away without ever being
    // shipped would otherwise sit here for good.
    void pruneWaiting(long gameTime) {
        if (waiting.values().removeIf(since -> gameTime - since > 7L * TICKS_PER_DAY)) {
            setDirty();
        }
    }

    // ---- persistence ------------------------------------------------------------------

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        SHIPMENTS.encodeStart(NbtOps.INSTANCE, shipments)
                .resultOrPartial(error -> theE.LOGGER.error("[{}] could not save shipments: {}", theE.MODID, error))
                .ifPresent(encoded -> tag.put("shipments", encoded));
        GRANTED.encodeStart(NbtOps.INSTANCE, new ArrayList<>(granted))
                .resultOrPartial(error -> theE.LOGGER.error("[{}] could not save grants: {}", theE.MODID, error))
                .ifPresent(encoded -> tag.put("granted", encoded));
        GRANTED.encodeStart(NbtOps.INSTANCE, new ArrayList<>(grantedPlayers))
                .resultOrPartial(error -> theE.LOGGER.error("[{}] could not save player grants: {}", theE.MODID, error))
                .ifPresent(encoded -> tag.put("granted_players", encoded));
        LONGS.encodeStart(NbtOps.INSTANCE, minted)
                .resultOrPartial(error -> theE.LOGGER.error("[{}] could not save mint tally: {}", theE.MODID, error))
                .ifPresent(encoded -> tag.put("minted", encoded));
        LONGS.encodeStart(NbtOps.INSTANCE, waiting)
                .resultOrPartial(error -> theE.LOGGER.error("[{}] could not save order waits: {}", theE.MODID, error))
                .ifPresent(encoded -> tag.put("waiting", encoded));
        return tag;
    }

    // Partial results are kept, as FreightData does: one shipment naming an item the pack no
    // longer has must not take every other sale with it.
    private static TradeNetworkData load(CompoundTag tag, HolderLookup.Provider registries) {
        final TradeNetworkData data = new TradeNetworkData();
        if (tag.contains("shipments")) {
            SHIPMENTS.parse(NbtOps.INSTANCE, tag.get("shipments"))
                    .resultOrPartial(error -> theE.LOGGER.error("[{}] shipments partially unreadable: {}",
                            theE.MODID, error))
                    .ifPresent(data.shipments::addAll);
        }
        if (tag.contains("granted")) {
            GRANTED.parse(NbtOps.INSTANCE, tag.get("granted")).result().ifPresent(data.granted::addAll);
        }
        if (tag.contains("granted_players")) {
            GRANTED.parse(NbtOps.INSTANCE, tag.get("granted_players")).result()
                    .ifPresent(data.grantedPlayers::addAll);
        }
        if (tag.contains("minted")) {
            LONGS.parse(NbtOps.INSTANCE, tag.get("minted")).result().ifPresent(data.minted::putAll);
        }
        if (tag.contains("waiting")) {
            LONGS.parse(NbtOps.INSTANCE, tag.get("waiting")).result().ifPresent(data.waiting::putAll);
        }
        return data;
    }

    // For the test harness's round trip.
    static Codec<List<Shipment>> shipmentsCodec() {
        return SHIPMENTS;
    }
}
