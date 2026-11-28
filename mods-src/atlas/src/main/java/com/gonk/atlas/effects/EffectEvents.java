package com.gonk.atlas.effects;

import com.gonk.atlas.roll.Effects;
import com.gonk.atlas.spawn.RegionSpawning;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.monster.Silverfish;
import net.minecraft.world.entity.monster.Spider;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.event.entity.living.BabyEntitySpawnEvent;
import net.neoforged.neoforge.event.entity.living.LivingDamageEvent;
import net.neoforged.neoforge.event.entity.living.LivingExperienceDropEvent;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.level.block.CropGrowEvent;

// The hazards and boons that react to something happening (#40), rather than ticking.
public final class EffectEvents {
    private EffectEvents() {
    }

    private static Effects at(Level level, BlockPos pos) {
        return RegionSpawning.at(level, pos.getX(), pos.getZ());
    }

    // Venom and ender drift: when a player in the region is hit by a mob.
    public static void onDamaged(LivingDamageEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer p) || !(p.level() instanceof ServerLevel level)
                || p.isCreative() || p.isSpectator()) {
            return;
        }
        final Effects e = RegionTicker.effectsOf(p);
        if (e.hazards().isEmpty() || !(event.getSource().getEntity() instanceof LivingEntity attacker)) {
            return;
        }
        if (e.hasHazard("venom") && attacker instanceof Spider) {
            p.addEffect(new MobEffectInstance(MobEffects.POISON, 100, 0));
        }
        if (e.hasHazard("ender_drift") && p.getVehicle() == null && p.getRandom().nextFloat() < 0.15f) {
            drift(p, level);
        }
    }

    // A chorus-fruit blink: up to 16 tries at a safe spot within 8 blocks.
    private static void drift(ServerPlayer p, ServerLevel level) {
        final RandomSource r = p.getRandom();
        for (int k = 0; k < 16; k++) {
            final double x = p.getX() + (r.nextDouble() - 0.5) * 16;
            final double y = Math.max(level.getMinBuildHeight(), Math.min(level.getMaxBuildHeight() - 1,
                    p.getY() + r.nextInt(16) - 8));
            final double z = p.getZ() + (r.nextDouble() - 0.5) * 16;
            final double ox = p.getX();
            final double oy = p.getY();
            final double oz = p.getZ();
            if (p.randomTeleport(x, y, z, true)) {
                level.playSound(null, ox, oy, oz, SoundEvents.CHORUS_FRUIT_TELEPORT, SoundSource.PLAYERS, 1, 1);
                p.resetFallDistance();
                return;
            }
        }
    }

    // Rockfall and infested stone: breaking natural stone underground.
    public static void onBreak(BlockEvent.BreakEvent event) {
        if (!(event.getPlayer() instanceof ServerPlayer p) || !(event.getLevel() instanceof ServerLevel level)
                || p.isCreative()) {
            return;
        }
        final BlockState state = event.getState();
        final BlockPos pos = event.getPos();
        if (!state.is(BlockTags.BASE_STONE_OVERWORLD) || level.canSeeSky(pos.above())) {
            return;
        }
        final Effects e = RegionTicker.effectsOf(p);
        final RandomSource r = p.getRandom();
        if (e.hasHazard("rockfall") && r.nextInt(30) == 0) {
            final RegionTicker.State s = RegionTicker.state(p);
            final boolean helmet = !p.getItemBySlot(EquipmentSlot.HEAD).isEmpty();
            level.playSound(null, p.blockPosition(), SoundEvents.DRIPSTONE_BLOCK_BREAK, SoundSource.BLOCKS, 1, 0.6f);
            level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, state), p.getX(), p.getY() + 2,
                    p.getZ(), 20, 0.4, 0.2, 0.4, 0.1);
            if (Hazards.hurt(p, level, s, "rockfall", "was crushed by falling rock", helmet ? 1.0f : 4.0f)) {
                if (helmet) {
                    p.getItemBySlot(EquipmentSlot.HEAD).hurtAndBreak(4, p, EquipmentSlot.HEAD);
                } else {
                    p.displayClientMessage(Component.literal("Rock falls from above - a helmet would help")
                            .withStyle(ChatFormatting.RED), true);
                }
            }
        }
        if (e.hasHazard("infested") && r.nextInt(25) == 0) {
            final Silverfish fish = EntityType.SILVERFISH.create(level);
            if (fish != null) {
                fish.moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, 0, 0);
                fish.finalizeSpawn(level, level.getCurrentDifficultyAt(pos), MobSpawnType.EVENT, null);
                level.addFreshEntity(fish);
                fish.spawnAnim();
            }
        }
    }

    // Fertile soil: a crop's growth check passes outright about a third of the time.
    public static void onCropGrow(CropGrowEvent.Pre event) {
        if (!(event.getLevel() instanceof ServerLevel level)) {
            return;
        }
        if (level.getRandom().nextFloat() < 0.35f && at(level, event.getPos()).hasBoon("fertile_soil")) {
            event.setResult(CropGrowEvent.Pre.Result.GROW);
        }
    }

    // Rich pasture: babies are born halfway to grown.
    public static void onBaby(BabyEntitySpawnEvent event) {
        if (event.getChild() != null && event.getParentA().level() instanceof ServerLevel level
                && at(level, event.getParentA().blockPosition()).hasBoon("rich_pasture")) {
            event.getChild().setAge(-12000);
        }
    }

    // Proving grounds: half again the experience from mobs a player kills there.
    public static void onExperience(LivingExperienceDropEvent event) {
        if (event.getAttackingPlayer() instanceof ServerPlayer p
                && RegionTicker.effectsOf(p).hasBoon("proving_grounds")) {
            event.setDroppedExperience((int) Math.ceil(event.getDroppedExperience() * 1.5));
        }
    }
}
