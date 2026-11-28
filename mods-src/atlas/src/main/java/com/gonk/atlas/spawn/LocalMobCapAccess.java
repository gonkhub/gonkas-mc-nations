package com.gonk.atlas.spawn;

import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.ChunkPos;

// Implemented on LocalMobCapCalculator by LocalMobCapCalculatorMixin: its per-player cap check,
// with the cap scaled.
public interface LocalMobCapAccess {
    boolean atlas$canSpawn(MobCategory category, ChunkPos pos, double multiplier);
}
