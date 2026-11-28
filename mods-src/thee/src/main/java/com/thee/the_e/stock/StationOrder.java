package com.thee.the_e.stock;

import java.util.UUID;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;

// AN ORDER A PLAYER PLACED AT THEIR STATION (thee 1.51.0, gonkhub/gonkas-mc-nations#33).
//
// "I want 512 granite." It joins the colony's own requests as demand (ColonyDemand.wants), so the
// ordinary trade scan fills it from whoever on the network sells granite, by the ordinary rules:
// priced at the buyer's market when it ships, minimum loads, routes, food for the road. Nothing
// about trade is special-cased for it except the price cap.
//
// `maxPrice` is the most the player will pay PER ITEM, zero meaning no limit. Enforced when a
// shipment is priced (OrderBook.priceAllowed), not when the order is placed, because the price is
// only known then.
//
// `remaining` counts down as goods for this colony are DELIVERED, whatever shipment brought them.
// The order is a want, and goods arriving satisfy it however they came; telling apart the stone
// an order bought from the stone a Builder's request bought would need a tag on every leg of
// every shipment for no difference a player could see. Lives on the station ledger, so it is
// saved with the colony and stands while the colony is dormant.
public record StationOrder(UUID id, Item item, int ordered, int remaining, long maxPrice, long createdTick) {

    public static final Codec<StationOrder> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            UUIDUtil.CODEC.fieldOf("id").forGetter(StationOrder::id),
            BuiltInRegistries.ITEM.byNameCodec().fieldOf("item").forGetter(StationOrder::item),
            Codec.INT.fieldOf("ordered").forGetter(StationOrder::ordered),
            Codec.INT.fieldOf("remaining").forGetter(StationOrder::remaining),
            Codec.LONG.optionalFieldOf("maxPrice", 0L).forGetter(StationOrder::maxPrice),
            Codec.LONG.fieldOf("created").forGetter(StationOrder::createdTick)
    ).apply(instance, StationOrder::new));

    public static StationOrder create(Item item, int amount, long maxPrice, long gameTime) {
        return new StationOrder(UUID.randomUUID(), item, amount, amount, Math.max(0L, maxPrice), gameTime);
    }

    StationOrder less(int delivered) {
        return new StationOrder(id, item, ordered, remaining - delivered, maxPrice, createdTick);
    }
}
