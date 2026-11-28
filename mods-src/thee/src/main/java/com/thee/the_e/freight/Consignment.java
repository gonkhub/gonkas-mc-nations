package com.thee.the_e.freight;

import java.util.UUID;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;

// Goods sold by rail, sitting at the origin colony's platform until a train that serves the
// destination stops there (FREIGHT, thee 1.42.0).
//
// The rail counterpart of a staged CaravanJob, with the same money rule: the goods have already
// left the origin's export shelf and the buyer has already paid `payment + freight`. Nothing is
// owed to anyone until the goods reach the destination shelf, and a consignment that never gets
// a train is refunded both ways (FreightService.expire).
//
// Immutable on purpose. Loading part of a consignment onto a train replaces it with a smaller
// one (`less`), so the money held for what remains is always proportional to what remains and
// cannot drift through repeated partial loads.
public record Consignment(UUID id, UUID originId, UUID destinationId, Item item, int amount,
        long payment, long freight, long createdTick, java.util.Optional<UUID> shipmentId) {

    public static final Codec<Consignment> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            UUIDUtil.CODEC.fieldOf("id").forGetter(Consignment::id),
            UUIDUtil.CODEC.fieldOf("origin").forGetter(Consignment::originId),
            UUIDUtil.CODEC.fieldOf("destination").forGetter(Consignment::destinationId),
            BuiltInRegistries.ITEM.byNameCodec().fieldOf("item").forGetter(Consignment::item),
            Codec.INT.fieldOf("amount").forGetter(Consignment::amount),
            Codec.LONG.optionalFieldOf("payment", 0L).forGetter(Consignment::payment),
            Codec.LONG.optionalFieldOf("freight", 0L).forGetter(Consignment::freight),
            Codec.LONG.fieldOf("created").forGetter(Consignment::createdTick),
            // A leg of a sale routed through other colonies (thee 1.50.0, #32), carrying no money.
            UUIDUtil.CODEC.optionalFieldOf("shipment").forGetter(Consignment::shipmentId)
    ).apply(instance, Consignment::new));

    public static Consignment create(UUID originId, UUID destinationId, Item item, int amount, long payment,
            long freight, long gameTime) {
        return new Consignment(UUID.randomUUID(), originId, destinationId, item, amount, payment, freight,
                gameTime, java.util.Optional.empty());
    }

    public static Consignment leg(UUID originId, UUID destinationId, Item item, int amount, long gameTime,
            UUID shipmentId) {
        return new Consignment(UUID.randomUUID(), originId, destinationId, item, amount, 0L, 0L, gameTime,
                java.util.Optional.of(shipmentId));
    }

    // The share of `total` that belongs to `part` of this consignment's goods. Rounded down, and
    // `less` gives the remainder to what stays behind, so splitting never creates or loses a spur.
    long shareOf(long total, int part) {
        if (amount <= 0 || part <= 0) {
            return 0L;
        }
        if (part >= amount) {
            return total;
        }
        return total * part / amount;
    }

    // What is left after `taken` units were loaded onto a train, carrying exactly the money not
    // handed to the waybill.
    Consignment less(int taken) {
        return new Consignment(id, originId, destinationId, item, amount - taken,
                payment - shareOf(payment, taken), freight - shareOf(freight, taken), createdTick, shipmentId);
    }
}
