package com.gonk.atlas.effects;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.LivingEntity;

// Damage a region hazard deals (#40), with a death message that says what killed you and where:
// "Steve was cut to ribbons by thorns in Varrow Pines". The damage types are in atlas's data pack
// (data/atlas/damage_type); their message ids are never used, this class writes the message.
public final class RegionDamage extends DamageSource {
    private final String verb;
    private final String region;

    private RegionDamage(Holder<DamageType> type, String verb, String region) {
        super(type);
        this.verb = verb;
        this.region = region;
    }

    public static DamageSource of(ServerLevel level, String type, String verb, String region) {
        final ResourceKey<DamageType> key = ResourceKey.create(Registries.DAMAGE_TYPE,
                ResourceLocation.fromNamespaceAndPath("atlas", type));
        final Holder<DamageType> holder = level.registryAccess().registryOrThrow(Registries.DAMAGE_TYPE)
                .getHolder(key).orElse(null);
        if (holder == null) {
            return level.damageSources().generic();
        }
        return new RegionDamage(holder, verb, region);
    }

    @Override
    public Component getLocalizedDeathMessage(LivingEntity victim) {
        return Component.empty().append(victim.getDisplayName()).append(" " + verb
                + (region == null || region.isEmpty() ? "" : " in " + region));
    }
}
