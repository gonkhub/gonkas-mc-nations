package com.gonk.atlas.effects;

import com.gonk.atlas.roll.Effects;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.BeehiveBlock;
import net.minecraft.world.level.block.entity.BeehiveBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.fml.ModList;

// The boons that work on the player directly (#40). Attribute boons are transient modifiers, put on
// when the player enters the region and taken off when they leave or log out, so they never stick
// to a player who walked out. Boons that work on blocks or recipes (boilers, windmills, water wheels,
// crops, breeding, brewing, fishing, experience) are in EffectEvents and the compat mixins.
final class Boons {
    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath("atlas", "region_boon");
    private static final ResourceLocation HORSE = ResourceLocation.fromNamespaceAndPath("atlas", "tailwinds");

    private Boons() {
    }

    static void changed(ServerPlayer p, Effects before, Effects after) {
        set(p, Attributes.GRAVITY, after.hasBoon("low_gravity"), -0.35, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);
        set(p, Attributes.JUMP_STRENGTH, after.hasBoon("low_gravity"), 0.1, AttributeModifier.Operation.ADD_VALUE);
        set(p, Attributes.SAFE_FALL_DISTANCE, after.hasBoon("low_gravity"), 6, AttributeModifier.Operation.ADD_VALUE);
        set(p, Attributes.FALL_DAMAGE_MULTIPLIER, after.hasBoon("low_gravity"), -0.5,
                AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);
        set(p, Attributes.BLOCK_BREAK_SPEED, after.hasBoon("brittle_stone"), 0.3,
                AttributeModifier.Operation.ADD_MULTIPLIED_BASE);
        // Treasure tides (#58): fishing loot reads the player's luck.
        set(p, Attributes.LUCK, after.hasBoon("treasure_tides"), 2, AttributeModifier.Operation.ADD_VALUE);
        if (!after.hasBoon("tailwinds") && p.getVehicle() instanceof AbstractHorse horse) {
            horseSpeed(horse, false);
        }
    }

    private static void set(LivingEntity e, Holder<Attribute> attribute, boolean on, double amount,
            AttributeModifier.Operation op) {
        final AttributeInstance inst = e.getAttribute(attribute);
        if (inst == null) {
            return;
        }
        inst.removeModifier(ID);
        if (on) {
            inst.addTransientModifier(new AttributeModifier(ID, amount, op));
        }
    }

    private static void horseSpeed(AbstractHorse horse, boolean on) {
        final AttributeInstance inst = horse.getAttribute(Attributes.MOVEMENT_SPEED);
        if (inst == null) {
            return;
        }
        if (on && !inst.hasModifier(HORSE)) {
            inst.addTransientModifier(new AttributeModifier(HORSE, 0.2, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
        } else if (!on) {
            inst.removeModifier(HORSE);
        }
    }

    static void tick(ServerPlayer p, ServerLevel level, RegionTicker.State s) {
        final Effects e = s.effects;
        if (p.getVehicle() instanceof AbstractHorse horse) {
            horseSpeed(horse, e.hasBoon("tailwinds"));
        }
        if (e.boons().isEmpty()) {
            return;
        }
        // Sea boons (#58). Effects are hidden (no particles) and long enough that night vision never
        // flickers; they simply run out a few seconds after leaving the water or the sea.
        if (e.hasBoon("dolphin_waters") && p.isInWater()) {
            p.addEffect(new MobEffectInstance(MobEffects.DOLPHINS_GRACE, 60, 0, true, false, true));
        }
        if (e.hasBoon("deep_breath") && p.isUnderWater() && p.getAirSupply() < p.getMaxAirSupply()) {
            p.setAirSupply(Math.min(p.getMaxAirSupply(), p.getAirSupply() + 10));
        }
        if (e.hasBoon("bioluminescence") && p.isUnderWater() && !Hazards.day(level)) {
            final MobEffectInstance nv = p.getEffect(MobEffects.NIGHT_VISION);
            if (nv == null || nv.getDuration() < 240) {
                p.addEffect(new MobEffectInstance(MobEffects.NIGHT_VISION, 300, 0, true, false, true));
            }
        }
        // Half a heart every 30 seconds, always: slow, but it never stops.
        if (e.hasBoon("hallowed_ground") && s.seconds % 30 == 0 && p.getHealth() < p.getMaxHealth() && p.isAlive()) {
            p.heal(1.0f);
        }
        if (e.hasBoon("bee_country") && s.seconds % 30 == 0) {
            hives(p, level);
        }
        if ((e.hasBoon("ley_convergence") || e.hasBoon("flux_sink")) && s.seconds % 10 == 0
                && ModList.get().isLoaded("thaumaturge")) {
            Aura.tick(level, p.blockPosition(), e.hasBoon("ley_convergence"), e.hasBoon("flux_sink"));
        }
    }

    // A quarter of the hives in the player's chunk and its neighbours gain a level of honey.
    private static void hives(ServerPlayer p, ServerLevel level) {
        final ChunkPos c = p.chunkPosition();
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                final LevelChunk chunk = level.getChunkSource().getChunkNow(c.x + dx, c.z + dz);
                if (chunk == null) {
                    continue;
                }
                for (BlockEntity be : chunk.getBlockEntities().values()) {
                    if (!(be instanceof BeehiveBlockEntity) || p.getRandom().nextInt(4) != 0) {
                        continue;
                    }
                    final BlockState st = be.getBlockState();
                    if (st.hasProperty(BeehiveBlock.HONEY_LEVEL)) {
                        final int honey = st.getValue(BeehiveBlock.HONEY_LEVEL);
                        if (honey < BeehiveBlock.MAX_HONEY_LEVELS) {
                            level.setBlockAndUpdate(be.getBlockPos(), st.setValue(BeehiveBlock.HONEY_LEVEL, honey + 1));
                        }
                    }
                }
            }
        }
    }

    // Thaumaturge's public aura API, in a class of its own so it loads only when Thaumaturge does.
    static final class Aura {
        static void tick(ServerLevel level, BlockPos at, boolean ley, boolean sink) {
            try {
                for (int dx = -16; dx <= 16; dx += 16) {
                    for (int dz = -16; dz <= 16; dz += 16) {
                        final BlockPos pos = at.offset(dx, 0, dz);
                        if (ley) {
                            final float room = com.leclowndu93150.thaumaturge.api.aura.AuraHelper.capacityRemaining(level, pos);
                            if (room > 0) {
                                com.leclowndu93150.thaumaturge.api.aura.AuraHelper.addVis(level, pos, Math.min(room, 2.0f));
                            }
                        }
                        if (sink) {
                            com.leclowndu93150.thaumaturge.api.aura.AuraHelper.drainFlux(level, pos, 3.0f, false);
                        }
                    }
                }
            } catch (RuntimeException | LinkageError e) {
                // An aura API change must not break the server tick.
            }
        }
    }
}
