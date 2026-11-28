package com.thee.the_e.stock;

import java.util.Optional;
import java.util.UUID;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;

// GOODS UNLOADED FROM A TRAIN, WAITING ON THE PLATFORM (thee 1.52.0, gonkhub/gonkas-mc-nations#35).
//
// When a colony has Station Hands at work, a stopping train's cargo is set down on the platform
// rather than appearing in the station at once, and the hands carry it in a stack at a time
// (colony/station/StationHandAI). Until then the goods are here: on the station ledger, saved with
// it, and NOT in the colony's stock - they cannot be sold on or handed to the Warehouse yet.
//
// `shipment` is set when the goods belong to a sale routed through other colonies, so carrying them
// in hands them to TradeNetwork exactly as an instant unload would have.
//
// Never a second store that could disagree with the first: goods are on the platform OR in the
// station, and only StationPlatform.land moves them from one to the other.
public record PlatformParcel(Item item, int count, Optional<UUID> shipment) {

    public static final Codec<PlatformParcel> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            BuiltInRegistries.ITEM.byNameCodec().fieldOf("item").forGetter(PlatformParcel::item),
            Codec.INT.fieldOf("count").forGetter(PlatformParcel::count),
            UUIDUtil.CODEC.optionalFieldOf("shipment").forGetter(PlatformParcel::shipment)
    ).apply(instance, PlatformParcel::new));

    PlatformParcel less(int taken) {
        return new PlatformParcel(item, count - taken, shipment);
    }
}
