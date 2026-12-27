package com.thee.the_e.mayor;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.jetbrains.annotations.Nullable;

import com.thee.the_e.settlement.Settlement;
import com.thee.the_e.settlement.SettlementData;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

// What Envoys remembers (thee 1.73.0, gonkhub/gonkas-mc-nations#131): the last day it looked, the
// day each colony last sent a gift, and the gifts still on the road with what of them has arrived.
// A new file of its own, so no older save has to change shape.
public final class EnvoyData extends SavedData {
    public static final String ID = "thee_envoys";

    // A gift still open this long after it was sent lost its shipments some other way (an operator,
    // a save from another build). Forgotten quietly.
    private static final long PENDING_DAYS = 60L;

    // A gift on its way. `outstanding`: its shipments not yet closed. `delivered`: item id to count.
    public static final class Pending {
        private final UUID sender;
        private final String senderName;
        private final UUID receiver;
        private final String receiverName;
        private long day;
        private int outstanding;
        private final Map<String, Integer> delivered = new LinkedHashMap<>();

        Pending(UUID sender, String senderName, UUID receiver, String receiverName, long day) {
            this.sender = sender;
            this.senderName = senderName;
            this.receiver = receiver;
            this.receiverName = receiverName;
            this.day = day;
        }

        public UUID sender() {
            return sender;
        }

        public String senderName() {
            return senderName;
        }

        public UUID receiver() {
            return receiver;
        }

        public String receiverName() {
            return receiverName;
        }

        public int outstanding() {
            return outstanding;
        }

        public Map<String, Integer> delivered() {
            return delivered;
        }

        CompoundTag save() {
            final CompoundTag tag = new CompoundTag();
            tag.putUUID("sender", sender);
            tag.putString("sender_name", senderName);
            tag.putUUID("receiver", receiver);
            tag.putString("receiver_name", receiverName);
            tag.putLong("day", day);
            tag.putInt("outstanding", outstanding);
            final CompoundTag goods = new CompoundTag();
            delivered.forEach(goods::putInt);
            tag.put("delivered", goods);
            return tag;
        }

        static Pending load(CompoundTag tag) {
            final Pending pending = new Pending(tag.getUUID("sender"), tag.getString("sender_name"),
                    tag.getUUID("receiver"), tag.getString("receiver_name"), tag.getLong("day"));
            pending.outstanding = tag.getInt("outstanding");
            final CompoundTag goods = tag.getCompound("delivered");
            for (String id : goods.getAllKeys()) {
                pending.delivered.put(id, goods.getInt(id));
            }
            return pending;
        }
    }

    private long lastDay = -1L;
    // Are the days here counted from the world's age? False for a record written by 1.73.0, which
    // counted them from the time of day.
    private boolean gameClock = true;
    private final Map<UUID, Long> lastGift = new HashMap<>();
    private final Map<UUID, Pending> pending = new LinkedHashMap<>();

    public EnvoyData() {
    }

    public static EnvoyData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(
                new SavedData.Factory<>(EnvoyData::new, EnvoyData::load, null), ID);
    }

    public long lastDay() {
        return lastDay;
    }

    // A record from 1.73.0 counted other days (#144). The two cannot be compared, so whatever it
    // remembers happened today: a colony that has given waits its week, and none gives twice.
    public void toGameClock(long today) {
        if (gameClock) {
            return;
        }
        gameClock = true;
        lastDay = -1L;
        lastGift.replaceAll((id, day) -> today);
        pending.values().forEach(p -> p.day = today);
        setDirty();
    }

    public void setLastDay(long day) {
        lastDay = day;
        setDirty();
    }

    @Nullable
    public Long lastGift(UUID settlement) {
        return lastGift.get(settlement);
    }

    public void setLastGift(UUID settlement, long day) {
        lastGift.put(settlement, day);
        setDirty();
    }

    // For the test harness: forget a colony's gifts.
    public void forget(UUID settlement) {
        if (lastGift.remove(settlement) != null) {
            setDirty();
        }
        if (pending.values().removeIf(p -> p.sender.equals(settlement) || p.receiver.equals(settlement))) {
            setDirty();
        }
    }

    @Nullable
    public Pending pending(UUID gift) {
        return pending.get(gift);
    }

    public int pendingCount() {
        return pending.size();
    }

    void open(UUID gift, Settlement sender, Settlement receiver, long day) {
        pending.put(gift, new Pending(sender.id(), sender.name(), receiver.id(), receiver.name(), day));
        setDirty();
    }

    void shipped(UUID gift) {
        final Pending p = pending.get(gift);
        if (p != null) {
            p.outstanding++;
            setDirty();
        }
    }

    void received(UUID gift, String item, int count) {
        final Pending p = pending.get(gift);
        if (p != null && count > 0) {
            p.delivered.merge(item, count, Integer::sum);
            setDirty();
        }
    }

    // One shipment of `gift` closed. Returns the gift, or null when it is not on record.
    @Nullable
    Pending closed(UUID gift) {
        final Pending p = pending.get(gift);
        if (p != null) {
            p.outstanding = Math.max(0, p.outstanding - 1);
            setDirty();
        }
        return p;
    }

    void drop(UUID gift) {
        if (pending.remove(gift) != null) {
            setDirty();
        }
    }

    // Colonies that no longer exist, and gifts open far too long.
    void prune(SettlementData data, long day) {
        boolean changed = lastGift.keySet().removeIf(id -> data.byId(id) == null);
        changed |= pending.values().removeIf(p -> day >= p.day && day - p.day > PENDING_DAYS);
        if (changed) {
            setDirty();
        }
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        tag.putLong("last_day", lastDay);
        tag.putBoolean("game_clock", gameClock);
        final CompoundTag gifts = new CompoundTag();
        lastGift.forEach((id, day) -> gifts.putLong(id.toString(), day));
        tag.put("last_gift", gifts);
        final ListTag open = new ListTag();
        pending.forEach((id, p) -> {
            final CompoundTag entry = p.save();
            entry.putUUID("id", id);
            open.add(entry);
        });
        tag.put("pending", open);
        return tag;
    }

    public static EnvoyData load(CompoundTag tag, HolderLookup.Provider registries) {
        final EnvoyData data = new EnvoyData();
        data.lastDay = tag.contains("last_day") ? tag.getLong("last_day") : -1L;
        data.gameClock = tag.getBoolean("game_clock");
        final CompoundTag gifts = tag.getCompound("last_gift");
        for (String key : gifts.getAllKeys()) {
            try {
                data.lastGift.put(UUID.fromString(key), gifts.getLong(key));
            } catch (IllegalArgumentException ignored) {
                // Not a settlement id; nothing to remember.
            }
        }
        for (Tag entry : tag.getList("pending", Tag.TAG_COMPOUND)) {
            final CompoundTag p = (CompoundTag) entry;
            if (p.hasUUID("id") && p.hasUUID("sender") && p.hasUUID("receiver")) {
                data.pending.put(p.getUUID("id"), Pending.load(p));
            }
        }
        return data;
    }
}
