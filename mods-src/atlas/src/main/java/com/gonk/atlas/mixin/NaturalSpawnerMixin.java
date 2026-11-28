package com.gonk.atlas.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.gonk.atlas.spawn.RegionSpawning;
import com.gonk.atlas.spawn.SpawnHooks;

import net.minecraft.core.Holder;
import net.minecraft.util.RandomSource;
import net.minecraft.util.random.WeightedRandomList;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.MobSpawnSettings;

// The animals a chunk is generated with come from the biome's CREATURE list directly, with no
// NeoForge event, so the region roll is applied here. The HEAD inject remembers which chunk is
// being populated (the redirect below cannot see the method's arguments); the redirect swaps
// the biome's list for the region's.
@Mixin(NaturalSpawner.class)
public abstract class NaturalSpawnerMixin {
    @Unique
    private static final ThreadLocal<long[]> atlas$chunk = new ThreadLocal<>();

    @Inject(method = "spawnForChunk", at = @At("HEAD"))
    private static void atlas$spawningIn(ServerLevel level, LevelChunk chunk,
            @org.spongepowered.asm.mixin.injection.Coerce Object state, boolean friendlies, boolean monsters,
            boolean despawn, CallbackInfo ci) {
        RegionSpawning.SPAWNING_LEVEL.set(level.dimension() == Level.OVERWORLD ? level : null);
    }

    @Inject(method = "spawnForChunk", at = @At("RETURN"))
    private static void atlas$spawnedIn(ServerLevel level, LevelChunk chunk,
            @org.spongepowered.asm.mixin.injection.Coerce Object state, boolean friendlies, boolean monsters,
            boolean despawn, CallbackInfo ci) {
        RegionSpawning.SPAWNING_LEVEL.remove();
    }

    @Inject(method = "spawnMobsForChunkGeneration", at = @At("HEAD"))
    private static void atlas$rememberChunk(ServerLevelAccessor level, Holder<Biome> biome, ChunkPos pos,
            RandomSource random, CallbackInfo ci) {
        atlas$chunk.set(level.getLevel().dimension() == Level.OVERWORLD
                ? new long[] {pos.getMiddleBlockX(), pos.getMiddleBlockZ()} : null);
    }

    @Redirect(method = "spawnMobsForChunkGeneration", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/biome/MobSpawnSettings;getMobs(Lnet/minecraft/world/entity/MobCategory;)Lnet/minecraft/util/random/WeightedRandomList;"))
    private static WeightedRandomList<MobSpawnSettings.SpawnerData> atlas$regionAnimals(MobSpawnSettings settings,
            MobCategory category) {
        final WeightedRandomList<MobSpawnSettings.SpawnerData> list = settings.getMobs(category);
        final long[] at = atlas$chunk.get();
        return at == null ? list : SpawnHooks.filter(list, category, (int) at[0], (int) at[1]);
    }
}
