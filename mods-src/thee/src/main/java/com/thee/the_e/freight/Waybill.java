package com.thee.the_e.freight;

import java.util.UUID;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;

// Goods that are physically aboard a Create train, bound for a colony (FREIGHT, thee 1.42.0).
//
// THE TRAIN'S CARGO IS THE TRUTH FOR WHERE THE GOODS ARE; this record is the CLAIM on them. The
// items sit in the carriages' real storage, where a player can see them and could take them.
// The waybill says how many of which item belong to which sale, and what money is held against
// them. On arrival FreightService takes up to `count` out of the train: what it finds is
// delivered and paid for, what it does not find was lost on the way and is refunded to the buyer.
// So the two can disagree and nothing is duplicated - the train can only ever be short.
//
// `carrier` says what kind of thing `trainId` names (thee 1.46.0): "train" for a Create train,
// or a vessel kind - "ship", "cart", "airship", "vessel" - for a Sable vehicle (Vessels). The
// field names stay train* so saves from 1.42-1.45 read unchanged; a missing carrier is a train.
public record Waybill(UUID id, UUID trainId, String trainName, String carrier, UUID originId,
        UUID destinationId, Item item, int count, long payment, long freight, long loadedTick,
        java.util.Optional<UUID> shipmentId) {

    public static final String TRAIN = "train";

    public static final Codec<Waybill> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            UUIDUtil.CODEC.fieldOf("id").forGetter(Waybill::id),
            UUIDUtil.CODEC.fieldOf("train").forGetter(Waybill::trainId),
            Codec.STRING.optionalFieldOf("trainName", "").forGetter(Waybill::trainName),
            Codec.STRING.optionalFieldOf("carrier", TRAIN).forGetter(Waybill::carrier),
            UUIDUtil.CODEC.fieldOf("origin").forGetter(Waybill::originId),
            UUIDUtil.CODEC.fieldOf("destination").forGetter(Waybill::destinationId),
            BuiltInRegistries.ITEM.byNameCodec().fieldOf("item").forGetter(Waybill::item),
            Codec.INT.fieldOf("count").forGetter(Waybill::count),
            Codec.LONG.optionalFieldOf("payment", 0L).forGetter(Waybill::payment),
            Codec.LONG.optionalFieldOf("freight", 0L).forGetter(Waybill::freight),
            Codec.LONG.fieldOf("loaded").forGetter(Waybill::loadedTick),
            // A leg of a routed sale (thee 1.50.0, #32), carried over from its Consignment.
            UUIDUtil.CODEC.optionalFieldOf("shipment").forGetter(Waybill::shipmentId)
    ).apply(instance, Waybill::new));

    long shareOf(long total, int part) {
        if (count <= 0 || part <= 0) {
            return 0L;
        }
        if (part >= count) {
            return total;
        }
        return total * part / count;
    }

    // What is still aboard after `settled` units were delivered or written off.
    Waybill less(int settled) {
        return new Waybill(id, trainId, trainName, carrier, originId, destinationId, item, count - settled,
                payment - shareOf(payment, settled), freight - shareOf(freight, settled), loadedTick, shipmentId);
    }
}
