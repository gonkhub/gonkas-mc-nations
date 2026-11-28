package com.thee.the_e.caravan;

import java.util.Optional;
import java.util.UUID;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;

// A trade match that has been withdrawn from both settlements but has not yet become a
// travelling Caravan (ECONOMY_DESIGN.md §6.6, staging phase).
//
// Goods and the base goods payment leave the origin/buyer exactly as they would for an
// immediate dispatch — that invariant does not change. What is new is the gap between
// "withdrawn" and "on the road": a job sits here accumulating food provisions from the
// origin's own stock (see CaravanService.tickStaging) until it has enough to travel, at
// which point it is promoted into a real Caravan, or expires and is refunded.
//
// Mirrors Caravan's origin/destination/finalDestination shape on purpose: a relay job's
// `destinationId` is the bridge it travels through, and `finalDestinationId` is where it is
// actually headed. (Players could once claim a job as a courier package; cut in 1.41.0.)
public class CaravanJob {
    public static final Codec<CaravanJob> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            UUIDUtil.CODEC.fieldOf("id").forGetter(CaravanJob::id),
            UUIDUtil.CODEC.fieldOf("origin").forGetter(CaravanJob::originId),
            UUIDUtil.CODEC.fieldOf("destination").forGetter(CaravanJob::destinationId),
            UUIDUtil.CODEC.optionalFieldOf("finalDestination").forGetter(CaravanJob::finalDestinationId),
            BuiltInRegistries.ITEM.byNameCodec().fieldOf("item").forGetter(CaravanJob::item),
            Codec.INT.fieldOf("amount").forGetter(CaravanJob::amount),
            Codec.LONG.optionalFieldOf("payment", 0L).forGetter(CaravanJob::payment),
            Codec.LONG.optionalFieldOf("courierReward", 0L).forGetter(CaravanJob::courierReward),
            Codec.LONG.optionalFieldOf("freight", 0L).forGetter(CaravanJob::freight),
            Codec.LONG.fieldOf("createdTick").forGetter(CaravanJob::createdTick),
            Codec.INT.optionalFieldOf("provisioned", 0).forGetter(CaravanJob::provisioned),
            UUIDUtil.CODEC.optionalFieldOf("mount").forGetter(CaravanJob::mountId),
            // A leg of a sale routed through other colonies (thee 1.50.0, #32): the sale lives on
            // the Shipment, and this job carries the goods one leg with no money of its own.
            UUIDUtil.CODEC.optionalFieldOf("shipment").forGetter(CaravanJob::shipmentId)
    ).apply(instance, CaravanJob::new));

    private final UUID id;
    private final UUID originId;
    private final UUID destinationId;
    private final Optional<UUID> finalDestinationId;
    private final Item item;
    private final int amount;
    // Base goods payment, already withdrawn from the buyer, owed to the origin on delivery
    // — same meaning as Caravan.payment, just not on the road yet.
    private final long payment;
    // The relay fee reserved for the bridge on a relay job, credited in
    // CaravanService.promoteToTransit when the job departs. Zero on a direct job. The name
    // predates freight and the cut courier packages; it is a save key, so it stays.
    private final long courierReward;
    // What the BUYER paid to have this shipment run, over and above the goods (see
    // MarketConfig.CaravanStaging.freight). Released to the origin colony when its caravan
    // completes the haul.
    private final long freight;
    private final long createdTick;
    private int provisioned;
    // The Stable horse set aside for this shipment when it was staged (#7), taken when it
    // departs. Its storage is part of why the load is as big as it is. Empty: on foot.
    private final Optional<UUID> mountId;
    private final Optional<UUID> shipmentId;

    CaravanJob(UUID id, UUID originId, UUID destinationId, Optional<UUID> finalDestinationId,
            Item item, int amount, long payment, long courierReward, long freight, long createdTick,
            int provisioned, Optional<UUID> mountId, Optional<UUID> shipmentId) {
        this.mountId = mountId;
        this.shipmentId = shipmentId;
        this.id = id;
        this.originId = originId;
        this.destinationId = destinationId;
        this.finalDestinationId = finalDestinationId;
        this.item = item;
        this.amount = amount;
        this.payment = payment;
        this.courierReward = courierReward;
        this.freight = freight;
        this.createdTick = createdTick;
        this.provisioned = provisioned;
    }

    static CaravanJob create(UUID originId, UUID destinationId, Optional<UUID> finalDestinationId,
            Item item, int amount, long payment, long courierReward, long freight, long createdTick,
            Optional<UUID> mountId) {
        return new CaravanJob(UUID.randomUUID(), originId, destinationId, finalDestinationId,
                item, amount, payment, courierReward, freight, createdTick, 0, mountId, Optional.empty());
    }

    // One leg of a routed sale: no money, no relay, the Shipment does the rest.
    static CaravanJob leg(UUID originId, UUID destinationId, Item item, int amount, long createdTick,
            Optional<UUID> mountId, UUID shipmentId) {
        return new CaravanJob(UUID.randomUUID(), originId, destinationId, Optional.empty(),
                item, amount, 0L, 0L, 0L, createdTick, 0, mountId, Optional.of(shipmentId));
    }

    public Optional<UUID> shipmentId() {
        return shipmentId;
    }

    public UUID id() {
        return id;
    }

    public UUID originId() {
        return originId;
    }

    public UUID destinationId() {
        return destinationId;
    }

    public Optional<UUID> finalDestinationId() {
        return finalDestinationId;
    }

    // Where this job is actually headed, bridge or not.
    public UUID trueDestinationId() {
        return finalDestinationId.orElse(destinationId);
    }

    public Item item() {
        return item;
    }

    public int amount() {
        return amount;
    }

    public long payment() {
        return payment;
    }

    // The relay fee held for the bridge, and nothing else. Named before freight existed, when
    // this field carried a direct job's minted courier pay too; that is now `freight`.
    public long courierReward() {
        return courierReward;
    }

    public long freight() {
        return freight;
    }

    public long createdTick() {
        return createdTick;
    }

    public int provisioned() {
        return provisioned;
    }

    public Optional<UUID> mountId() {
        return mountId;
    }

    void addProvisions(int amount) {
        provisioned += amount;
    }
}
