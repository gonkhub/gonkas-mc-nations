package com.gonk.atlas.mixin;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.gonk.atlas.spawn.LocalMobCapAccess;
import com.gonk.atlas.spawn.RegionSpawning;

import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LocalMobCapCalculator;

// Region monster caps (#41): see RegionSpawning. Same two checks as vanilla, each cap times the
// region's multiplier. 289 is NaturalSpawner.MAGIC_NUMBER (17 squared).
@Mixin(targets = "net.minecraft.world.level.NaturalSpawner$SpawnState")
public abstract class SpawnStateMixin {
    @Shadow
    @Final
    private int spawnableChunkCount;
    @Shadow
    @Final
    private Object2IntOpenHashMap<MobCategory> mobCategoryCounts;
    @Shadow
    @Final
    private LocalMobCapCalculator localMobCapCalculator;

    @Inject(method = "canSpawnForCategory", at = @At("HEAD"), cancellable = true)
    private void atlas$regionCap(MobCategory category, ChunkPos pos, CallbackInfoReturnable<Boolean> cir) {
        final ServerLevel level = RegionSpawning.SPAWNING_LEVEL.get();
        if (category != MobCategory.MONSTER || level == null) {
            return;
        }
        final double m = RegionSpawning.monsterCap(level, pos);
        if (m == 1) {
            return;
        }
        final int global = (int) (category.getMaxInstancesPerChunk() * spawnableChunkCount / 289 * m);
        if (mobCategoryCounts.getInt(category) >= global) {
            cir.setReturnValue(false);
            return;
        }
        cir.setReturnValue(((LocalMobCapAccess) localMobCapCalculator).atlas$canSpawn(category, pos, m));
    }
}
