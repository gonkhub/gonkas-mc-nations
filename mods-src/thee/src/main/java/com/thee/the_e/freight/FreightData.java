package com.thee.the_e.freight;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import com.mojang.serialization.Codec;
import com.thee.the_e.theE;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.saveddata.SavedData;

// Rail freight's own save file (thee_freight.dat), separate from SettlementData on purpose.
//
// "Transport and trade are DECOUPLED" is the standing architecture: thee prices and settles, the
// railway moves the goods. Keeping freight in its own SavedData means the trade records do not
// grow a dependency on Create, and SettlementData's codec - already near Mojang's 16-field
// record ceiling - is not touched at all.
public final class FreightData extends SavedData {
    public static final String ID = "thee_freight";

    private static final Codec<List<Consignment>> CONSIGNMENTS = Consignment.CODEC.listOf();
    private static final Codec<List<Waybill>> WAYBILLS = Waybill.CODEC.listOf();

    private final List<Consignment> waiting = new ArrayList<>();
    private final List<Waybill> aboard = new ArrayList<>();

    public static FreightData get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(factory(), ID);
    }

    public static SavedData.Factory<FreightData> factory() {
        return new SavedData.Factory<>(FreightData::new, FreightData::load, null);
    }

    public List<Consignment> waiting() {
        return Collections.unmodifiableList(waiting);
    }

    public List<Waybill> aboard() {
        return Collections.unmodifiableList(aboard);
    }

    void addWaiting(Consignment consignment) {
        waiting.add(consignment);
        setDirty();
    }

    void replaceWaiting(Consignment old, Consignment updated) {
        int index = waiting.indexOf(old);
        if (index < 0) {
            return;
        }
        if (updated == null || updated.amount() <= 0) {
            waiting.remove(index);
        } else {
            waiting.set(index, updated);
        }
        setDirty();
    }

    void addAboard(Waybill waybill) {
        aboard.add(waybill);
        setDirty();
    }

    void replaceAboard(Waybill old, Waybill updated) {
        int index = aboard.indexOf(old);
        if (index < 0) {
            return;
        }
        if (updated == null || updated.count() <= 0) {
            aboard.remove(index);
        } else {
            aboard.set(index, updated);
        }
        setDirty();
    }

    // Goods bought by this colony that are waiting for a train or riding one. Counted by the
    // caravan scan as already on the way (SettlementData.inboundCargo), for the reason that method
    // gives: ordering against stock that is paid for and coming is how one shortage becomes five.
    // Which items are on their way to a destination, for callers that match a request against
    // several items (SettlementData.inboundItems).
    public java.util.Set<Item> inboundItems(UUID destinationId) {
        final java.util.Set<Item> items = new java.util.HashSet<>();
        for (Consignment consignment : waiting) {
            if (consignment.destinationId().equals(destinationId) && consignment.shipmentId().isEmpty()) {
                items.add(consignment.item());
            }
        }
        for (Waybill waybill : aboard) {
            if (waybill.destinationId().equals(destinationId) && waybill.shipmentId().isEmpty()) {
                items.add(waybill.item());
            }
        }
        return items;
    }

    public int inbound(UUID destinationId, Item item) {
        int total = 0;
        for (Consignment consignment : waiting) {
            if (consignment.destinationId().equals(destinationId) && consignment.item() == item
                    && consignment.shipmentId().isEmpty()) {
                total += consignment.amount();
            }
        }
        for (Waybill waybill : aboard) {
            if (waybill.destinationId().equals(destinationId) && waybill.item() == item
                    && waybill.shipmentId().isEmpty()) {
                total += waybill.count();
            }
        }
        return total;
    }

    // ---- persistence -----------------------------------------------------------------

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        CONSIGNMENTS.encodeStart(NbtOps.INSTANCE, waiting)
                .resultOrPartial(error -> theE.LOGGER.error("[{}] could not save consignments: {}",
                        theE.MODID, error))
                .ifPresent(encoded -> tag.put("waiting", encoded));
        WAYBILLS.encodeStart(NbtOps.INSTANCE, aboard)
                .resultOrPartial(error -> theE.LOGGER.error("[{}] could not save waybills: {}",
                        theE.MODID, error))
                .ifPresent(encoded -> tag.put("aboard", encoded));
        return tag;
    }

    // Partial results are kept, as SculkData does: one entry naming an item a pack no longer has
    // must not take every other shipment with it.
    private static FreightData load(CompoundTag tag, HolderLookup.Provider registries) {
        FreightData data = new FreightData();
        if (tag.contains("waiting")) {
            CONSIGNMENTS.parse(NbtOps.INSTANCE, tag.get("waiting"))
                    .resultOrPartial(error -> theE.LOGGER.error("[{}] consignments partially unreadable: {}",
                            theE.MODID, error))
                    .ifPresent(data.waiting::addAll);
        }
        if (tag.contains("aboard")) {
            WAYBILLS.parse(NbtOps.INSTANCE, tag.get("aboard"))
                    .resultOrPartial(error -> theE.LOGGER.error("[{}] waybills partially unreadable: {}",
                            theE.MODID, error))
                    .ifPresent(data.aboard::addAll);
        }
        return data;
    }

    // For the test harness's round trip.
    static Codec<List<Consignment>> consignmentsCodec() {
        return CONSIGNMENTS;
    }

    static Codec<List<Waybill>> waybillsCodec() {
        return WAYBILLS;
    }
}
