package com.gonk.atlas.compat;

import java.lang.reflect.Field;
import java.util.Map;
import java.util.NavigableMap;
import java.util.concurrent.ThreadLocalRandom;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import com.gonk.atlas.spawn.RegionSpawning;

import mobchampions.config.ConfigHandler;
import mobchampions.network.IMobChampion;
import mobchampions.network.MobChampion;
import net.minecraft.world.entity.LivingEntity;

// Region champion rates (#41): the "champions" effect. Mob Champions draws a monster's rank once,
// as championWeightMap.floorEntry(random.nextInt(totalWeight)); the low end of that range is
// "common" (no champion). In a region with a multiplier m, a common roll is re-drawn from the
// champion part of the range with the chance that makes champions m times as likely (capped at
// always), keeping the ranks' relative odds. m below 1 turns champions back into common mobs.
@Mixin(targets = "mobchampions.event.MobChampionEventHandler", remap = false)
public abstract class ChampionBoostMixin {
    @Redirect(method = "lambda$addRandomChampion$1", at = @At(value = "INVOKE",
            target = "Lmobchampions/config/ConfigHandler$Common;getChampionByWeight(I)Lmobchampions/network/MobChampion$Rank;"),
            require = 0)
    private static MobChampion.Rank atlas$regionChampions(int roll, LivingEntity entity, IMobChampion data) {
        final double m = RegionSpawning.at(entity.level(), entity.getBlockX(), entity.getBlockZ()).champions();
        if (m == 1) {
            return ConfigHandler.Common.getChampionByWeight(roll);
        }
        final int total = ConfigHandler.Common.getTotalWeight();
        final int commonEnd = commonEnd();
        if (total <= 0 || commonEnd <= 0 || commonEnd >= total) {
            return ConfigHandler.Common.getChampionByWeight(roll);
        }
        final double p = (total - commonEnd) / (double) total;
        final ThreadLocalRandom r = ThreadLocalRandom.current();
        if (m > 1 && roll < commonEnd) {
            final double q = Math.min(1.0, (m - 1) * p / (1 - p));
            if (r.nextDouble() < q) {
                roll = commonEnd + r.nextInt(total - commonEnd);
            }
        } else if (m < 1 && roll >= commonEnd && r.nextDouble() >= m) {
            roll = 0;
        }
        return ConfigHandler.Common.getChampionByWeight(roll);
    }

    // Where the common range ends: the first key of the weight map whose rank is not COMMON.
    private static int commonEnd() {
        try {
            final Field f = ConfigHandler.Common.class.getDeclaredField("championWeightMap");
            f.setAccessible(true);
            @SuppressWarnings("unchecked")
            final NavigableMap<Integer, MobChampion.Rank> map = (NavigableMap<Integer, MobChampion.Rank>) f.get(null);
            for (Map.Entry<Integer, MobChampion.Rank> e : map.entrySet()) {
                if (e.getValue() != MobChampion.Rank.COMMON) {
                    return e.getKey();
                }
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            return -1;
        }
        return -1;
    }
}
