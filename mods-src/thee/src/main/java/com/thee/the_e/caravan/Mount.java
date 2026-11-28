package com.thee.the_e.caravan;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;

// A real horse, taken out of a colony's Stable to carry a caravan (#7).
//
// `horse` is the whole entity as it was saved when it left - its UUID, owner, stats, saddle,
// its own bags and (with Icy's Better Horses) the cart and the cart's chest, which that mod
// keeps on the horse rather than on the cart entity. While a caravan is on the road this
// record is the only copy of the horse. It comes back out at `home` when the return leg
// reaches the origin (Mounts.stable).
//
// `speed` is the horse's movement speed in blocks per second and `capacity` the item room its
// storage had, both read off the live entity at departure and frozen, because the entity does
// not exist again until somebody is near enough to see it.
public record Mount(CompoundTag horse, BlockPos home, double speed, int capacity, String name) {
    public static final Codec<Mount> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            CompoundTag.CODEC.fieldOf("horse").forGetter(Mount::horse),
            BlockPos.CODEC.fieldOf("home").forGetter(Mount::home),
            Codec.DOUBLE.fieldOf("speed").forGetter(Mount::speed),
            Codec.INT.optionalFieldOf("capacity", 0).forGetter(Mount::capacity),
            Codec.STRING.optionalFieldOf("name", "horse").forGetter(Mount::name)
    ).apply(instance, Mount::new));

    // The same horse, re-saved after somebody watched it walk part of the way (it may have
    // been hurt). Speed and capacity stay as they were at departure.
    public Mount withHorse(CompoundTag updated) {
        return new Mount(updated, home, speed, capacity, name);
    }
}
