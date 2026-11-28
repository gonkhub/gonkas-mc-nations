package com.gonk.atlas.mixin;

import java.util.List;
import java.util.Map;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

import com.gonk.atlas.spawn.LocalMobCapAccess;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LocalMobCapCalculator;

// LocalMobCapCalculator#canSpawn with the per-player cap scaled (#41, see RegionSpawning).
@Mixin(LocalMobCapCalculator.class)
public abstract class LocalMobCapCalculatorMixin implements LocalMobCapAccess {
    @SuppressWarnings("rawtypes")
    @Shadow
    @Final
    private Map playerMobCounts;

    @Shadow
    protected abstract List<ServerPlayer> getPlayersNear(ChunkPos pos);

    @Override
    public boolean atlas$canSpawn(MobCategory category, ChunkPos pos, double multiplier) {
        final int cap = (int) Math.round(category.getMaxInstancesPerChunk() * multiplier);
        for (ServerPlayer player : getPlayersNear(pos)) {
            final Object counts = playerMobCounts.get(player);
            if (counts == null || ((MobCountsAccessor) counts).atlas$counts().getOrDefault(category, 0) < cap) {
                return true;
            }
        }
        return false;
    }
}
