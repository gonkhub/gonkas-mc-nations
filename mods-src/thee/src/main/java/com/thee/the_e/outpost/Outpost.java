package com.thee.the_e.outpost;

import java.util.List;
import java.util.UUID;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

// One outpost: whose it is, where its block stands, and who else may build there.
//
// The owner's name is kept beside their id, as Settlement keeps its contributors': the map shows
// it on a client that cannot resolve a uuid, and for a player who is not online.
public record Outpost(UUID id, UUID owner, String ownerName, ResourceKey<Level> dimension, BlockPos pos,
        long placed, List<UUID> trusted) {

    public static final Codec<Outpost> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            UUIDUtil.CODEC.fieldOf("id").forGetter(Outpost::id),
            UUIDUtil.CODEC.fieldOf("owner").forGetter(Outpost::owner),
            Codec.STRING.optionalFieldOf("owner_name", "").forGetter(Outpost::ownerName),
            Level.RESOURCE_KEY_CODEC.fieldOf("dimension").forGetter(Outpost::dimension),
            BlockPos.CODEC.fieldOf("pos").forGetter(Outpost::pos),
            Codec.LONG.optionalFieldOf("placed", 0L).forGetter(Outpost::placed),
            UUIDUtil.CODEC.listOf().optionalFieldOf("trusted", List.of()).forGetter(Outpost::trusted)
    ).apply(instance, Outpost::new));

    public Outpost {
        trusted = List.copyOf(trusted);
    }

    // May this player build here as the owner's own people do?
    public boolean welcomes(UUID player) {
        return owner.equals(player) || trusted.contains(player);
    }

    public Outpost withTrusted(List<UUID> next) {
        return new Outpost(id, owner, ownerName, dimension, pos, placed, next);
    }
}
