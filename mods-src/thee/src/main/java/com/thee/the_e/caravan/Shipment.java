package com.thee.the_e.caravan;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;

// ONE SALE CROSSING THE NETWORK THROUGH OTHER COLONIES (thee 1.50.0, gonkhub/gonkas-mc-nations#32).
//
// A direct trade needs nothing like this: one caravan, job or consignment carries the goods AND
// the money from seller to buyer, and its own arrival settles the sale. A routed trade is several
// legs, each run by a different colony with its own crew, food and carrier, and the sale must
// outlive every one of them. So the sale lives here, and each leg is an ordinary caravan job,
// caravan or consignment carrying `shipment = this id` and NO money of its own. A leg's arrival
// hands its goods back to TradeNetwork, which either delivers them (at the buyer) or starts the
// next leg (anywhere else).
//
// LEGS MAY SPLIT. A train loads what fits, so one consignment can arrive in several pieces, and
// each piece goes on independently. That is why `remaining` counts goods not yet DELIVERED OR
// LOST rather than goods in one place, and why money is always paid and refunded pro rata over
// `remaining` (shareOf), never as a lump.
//
// MONEY HELD HERE, all of it already withdrawn from the buyer at dispatch:
//   - `payment` and `freight` for the goods still outstanding: released to the seller on delivery
//     (Economy.settleSale), refunded to the buyer for goods lost.
//   - `feesHeld`: the transit fees for colonies not yet passed. Each waypoint takes `feeEach` the
//     first time goods of this sale reach it (`visited`), and whatever is left when the sale
//     closes goes back to the buyer. A re-route through more colonies than were paid for simply
//     runs out of fees; the buyer is never charged after dispatch.
public final class Shipment {
    // Goods sitting at a colony because their next leg could not leave yet (no carrier, no road
    // any more). Retried by TradeNetwork.tick; given up on after `held_expiry`.
    public record Held(UUID at, int count, long since) {
        public static final Codec<Held> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                UUIDUtil.CODEC.fieldOf("at").forGetter(Held::at),
                Codec.INT.fieldOf("count").forGetter(Held::count),
                Codec.LONG.fieldOf("since").forGetter(Held::since)
        ).apply(instance, Held::new));
    }

    public static final Codec<Shipment> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            UUIDUtil.CODEC.fieldOf("id").forGetter(Shipment::id),
            UUIDUtil.CODEC.fieldOf("seller").forGetter(Shipment::sellerId),
            UUIDUtil.CODEC.fieldOf("buyer").forGetter(Shipment::buyerId),
            BuiltInRegistries.ITEM.byNameCodec().fieldOf("item").forGetter(Shipment::item),
            Codec.INT.fieldOf("remaining").forGetter(Shipment::remaining),
            Codec.LONG.optionalFieldOf("payment", 0L).forGetter(Shipment::payment),
            Codec.LONG.optionalFieldOf("freight", 0L).forGetter(Shipment::freight),
            Codec.LONG.optionalFieldOf("feeEach", 0L).forGetter(Shipment::feeEach),
            Codec.LONG.optionalFieldOf("feesHeld", 0L).forGetter(Shipment::feesHeld),
            UUIDUtil.CODEC.listOf().optionalFieldOf("visited", List.of()).forGetter(Shipment::visited),
            Held.CODEC.listOf().optionalFieldOf("held", List.of()).forGetter(Shipment::held),
            Codec.LONG.fieldOf("created").forGetter(Shipment::createdTick),
            // A gift from a colony that runs itself (#131, mayor/Envoys): no money, and the gift it
            // is part of. Optional, so every save from before it loads as a sale.
            UUIDUtil.CODEC.optionalFieldOf("gift").forGetter(Shipment::gift)
    ).apply(instance, Shipment::new));

    private final UUID id;
    private final UUID sellerId;
    private final UUID buyerId;
    private final Item item;
    private int remaining;
    private long payment;
    private long freight;
    private final long feeEach;
    private long feesHeld;
    private final List<UUID> visited;
    private final List<Held> held;
    private final long createdTick;
    private final java.util.Optional<UUID> gift;

    Shipment(UUID id, UUID sellerId, UUID buyerId, Item item, int remaining, long payment, long freight,
            long feeEach, long feesHeld, List<UUID> visited, List<Held> held, long createdTick,
            java.util.Optional<UUID> gift) {
        this.gift = gift;
        this.id = id;
        this.sellerId = sellerId;
        this.buyerId = buyerId;
        this.item = item;
        this.remaining = remaining;
        this.payment = payment;
        this.freight = freight;
        this.feeEach = feeEach;
        this.feesHeld = feesHeld;
        this.visited = new ArrayList<>(visited);
        this.held = new ArrayList<>(held);
        this.createdTick = createdTick;
    }

    static Shipment create(UUID sellerId, UUID buyerId, Item item, int amount, long payment, long freight,
            long feeEach, int waypoints, long gameTime) {
        return new Shipment(UUID.randomUUID(), sellerId, buyerId, item, amount, payment, freight, feeEach,
                feeEach * Math.max(0, waypoints), List.of(), List.of(), gameTime, java.util.Optional.empty());
    }

    // Part of gift `gift`: carried like a sale, with no money on it at all.
    static Shipment gift(UUID giftId, UUID senderId, UUID receiverId, Item item, int amount, long gameTime) {
        return new Shipment(UUID.randomUUID(), senderId, receiverId, item, amount, 0L, 0L, 0L, 0L, List.of(),
                List.of(), gameTime, java.util.Optional.of(giftId));
    }

    // The gift this is part of, if it is one (#131).
    public java.util.Optional<UUID> gift() {
        return gift;
    }

    public UUID id() {
        return id;
    }

    public UUID sellerId() {
        return sellerId;
    }

    public UUID buyerId() {
        return buyerId;
    }

    public Item item() {
        return item;
    }

    public int remaining() {
        return remaining;
    }

    public long payment() {
        return payment;
    }

    public long freight() {
        return freight;
    }

    public long feeEach() {
        return feeEach;
    }

    public long feesHeld() {
        return feesHeld;
    }

    public List<UUID> visited() {
        return List.copyOf(visited);
    }

    public List<Held> held() {
        return List.copyOf(held);
    }

    public long createdTick() {
        return createdTick;
    }

    public boolean done() {
        return remaining <= 0;
    }

    // `part` of the remaining goods' share of `total`, the same pro-rata rule Consignment uses.
    static long shareOf(long total, int part, int of) {
        if (of <= 0 || part <= 0) {
            return 0L;
        }
        if (part >= of) {
            return total;
        }
        return total * part / of;
    }

    // Takes `count` goods off the books (delivered or lost) and returns {payment, freight} for them.
    long[] close(int count) {
        final int n = Math.min(count, remaining);
        final long pay = shareOf(payment, n, remaining);
        final long fr = shareOf(freight, n, remaining);
        payment -= pay;
        freight -= fr;
        remaining -= n;
        return new long[] {pay, fr};
    }

    // The transit fee for reaching `colony`, once per colony per sale; zero when this sale has
    // been there before or its fees are spent.
    long takeFee(UUID colony) {
        if (visited.contains(colony)) {
            return 0L;
        }
        visited.add(colony);
        final long fee = Math.min(feeEach, feesHeld);
        feesHeld -= fee;
        return fee;
    }

    // Whatever fees were never earned, handed back when the sale closes.
    long releaseFees() {
        final long left = feesHeld;
        feesHeld = 0L;
        return left;
    }

    void hold(UUID at, int count, long gameTime) {
        for (int i = 0; i < held.size(); i++) {
            final Held h = held.get(i);
            if (h.at().equals(at)) {
                held.set(i, new Held(at, h.count() + count, Math.min(h.since(), gameTime)));
                return;
            }
        }
        held.add(new Held(at, count, gameTime));
    }

    void clearHeld(UUID at) {
        held.removeIf(h -> h.at().equals(at));
    }

    int heldTotal() {
        int total = 0;
        for (Held h : held) {
            total += h.count();
        }
        return total;
    }
}
