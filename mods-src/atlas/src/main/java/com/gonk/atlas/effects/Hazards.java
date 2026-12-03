package com.gonk.atlas.effects;

import java.util.List;

import com.gonk.atlas.roll.Effects;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.MobSpawnType;
import net.minecraft.world.entity.monster.Phantom;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

// The hazards' once-a-second checks (#40). Each one tests its counter before it does anything, so a
// player who has prepared is never touched. Damage goes through RegionDamage (a death message naming
// the hazard and the region) and at most one damaging hazard lands per player per second.
// Event-driven hazards (venom, ender drift, rockfall, infested stone) are in EffectEvents.
final class Hazards {
    private Hazards() {
    }

    static void tick(ServerPlayer p, ServerLevel level, RegionTicker.State s) {
        final Effects e = s.effects;
        s.freezing = false;
        if (e.hazards().isEmpty()) {
            s.scorch = 0;
            return;
        }
        final RandomSource r = p.getRandom();
        final boolean sky = exposed(level, p);
        final boolean day = day(level);

        // ---- punishing ----
        if (e.hasHazard("freezing") || (e.hasHazard("frostbite") && !day)) {
            s.freezing = sky && p.canFreeze() && !heatNearby(level, p.blockPosition());
            if (s.freezing && p.getTicksFrozen() > 40) {
                firstTime(p, s, "freezing_on", "You are freezing. Leather armour, a roof or a fire will warm you.");
            }
        }
        // Seas (#58). Frigid water freezes like Freezing, but only in the water: a boat, any leather
        // armour (vanilla's own freeze immunity) or fire resistance stop it.
        if (e.hasHazard("frigid_water") && inWater(level, p) && !(p.getVehicle() instanceof Boat)
                && !p.hasEffect(MobEffects.FIRE_RESISTANCE) && p.canFreeze()) {
            s.freezing = true;
            if (p.getTicksFrozen() > 40) {
                firstTime(p, s, "frigid_on", "The water is freezing. Get out, or into a boat.");
            }
        }
        if (e.hasHazard("witchwater") && inWater(level, p) && !(p.getVehicle() instanceof Boat)
                && !p.hasEffect(MobEffects.WATER_BREATHING) && !p.hasEffect(MobEffects.CONDUIT_POWER)) {
            final MobEffectInstance poison = p.getEffect(MobEffects.POISON);
            if (poison == null || poison.getDuration() < 20) {
                // Poison never kills on its own: it stops at half a heart.
                p.addEffect(new MobEffectInstance(MobEffects.POISON, 60, 1));
                firstTime(p, s, "witchwater_on", "The water burns like poison. Get out, or into a boat.");
            }
        }
        if (e.hasHazard("radiation") && !fullHazmat(p)) {
            radiate(p);
        }
        if (e.hasHazard("corrosive_rain") && level.isRainingAt(BlockPos.containing(p.getEyePosition()))
                && s.seconds % 3 == 0) {
            if (hurt(p, level, s, "corrosion", "was dissolved by corrosive rain", 1.0f)) {
                for (EquipmentSlot slot : new EquipmentSlot[] {EquipmentSlot.HEAD, EquipmentSlot.CHEST,
                        EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
                    final ItemStack armour = p.getItemBySlot(slot);
                    if (!armour.isEmpty() && armour.isDamageableItem()) {
                        armour.hurtAndBreak(1, p, slot);
                    }
                }
                firstTime(p, s, "corrosive_on", "The rain burns. Get under a roof.");
            }
        }
        if (e.hasHazard("scorching")) {
            final boolean exposed = day && sky && !p.isInWaterOrRain() && p.getItemBySlot(EquipmentSlot.HEAD).isEmpty()
                    && !p.hasEffect(MobEffects.FIRE_RESISTANCE);
            if (exposed) {
                s.scorch++;
                if (s.scorch == 5) {
                    p.displayClientMessage(Component.literal("The sun is scorching - wear a helmet or find shade")
                            .withStyle(ChatFormatting.RED), true);
                }
                if (s.scorch >= 10) {
                    p.igniteForSeconds(3);
                    s.scorch = 5;
                }
            } else {
                s.scorch = Math.max(0, s.scorch - 2);
            }
        }
        if (e.hasHazard("unending_dusk")) {
            if (r.nextInt(40) == 0 && !p.hasEffect(MobEffects.DARKNESS)) {
                p.addEffect(new MobEffectInstance(MobEffects.DARKNESS, 120, 0));
            }
            if (sky && r.nextInt(150) == 0) {
                phantom(p, level);
            }
        }

        // ---- medium ----
        if (e.hasHazard("gloom") && !day && r.nextInt(45) == 0 && !p.hasEffect(MobEffects.DARKNESS)) {
            p.addEffect(new MobEffectInstance(MobEffects.DARKNESS, 100, 0));
        }
        if (e.hasHazard("heat_exhaustion") && day && sky && !p.isInWater()
                && !p.hasEffect(MobEffects.FIRE_RESISTANCE)) {
            p.causeFoodExhaustion(0.08f);
        }
        if (e.hasHazard("thorns") && p.isSprinting() && p.getItemBySlot(EquipmentSlot.LEGS).isEmpty()
                && brush(level, p) && r.nextBoolean()) {
            hurt(p, level, s, "thorns", "was cut to ribbons by thorns", 1.0f);
        }
        if (e.hasHazard("mosquitoes") && !day && p.getItemBySlot(EquipmentSlot.HEAD).isEmpty() && r.nextInt(25) == 0) {
            if (hurt(p, level, s, "mosquitoes", "was bled dry by mosquitoes", 1.0f)) {
                level.playSound(null, p.blockPosition(), SoundEvents.BEE_LOOP_AGGRESSIVE, SoundSource.HOSTILE, 0.4f, 2.0f);
            }
        }
        if (e.hasHazard("ash_fall") && p.getItemBySlot(EquipmentSlot.HEAD).isEmpty() && r.nextInt(300) == 0) {
            p.addEffect(new MobEffectInstance(MobEffects.WEAKNESS, 60, 0));
            p.displayClientMessage(Component.literal("You cough on the ash").withStyle(ChatFormatting.GRAY), true);
        }
        // Poison stops at half a heart, so a sting never kills.
        if (e.hasHazard("stingers") && !day && inWater(level, p) && !(p.getVehicle() instanceof Boat)
                && r.nextInt(6) == 0 && !p.hasEffect(MobEffects.POISON)) {
            p.addEffect(new MobEffectInstance(MobEffects.POISON, 80, 0));
            level.playSound(null, p.blockPosition(), SoundEvents.PUFFER_FISH_STING, SoundSource.HOSTILE, 0.8f, 1.2f);
            firstTime(p, s, "stingers_on", "Jellyfish sting in the dark water. A boat keeps you out of reach.");
        }
        if (e.hasHazard("thunderheads") && LocalWeather.raining(level, p.blockPosition()) && r.nextInt(12) == 0) {
            thunder(p, level, r);
        }

        // ---- mild: no damage, ever ----
        if (e.hasHazard("miasma") && r.nextInt(500) == 0 && !p.hasEffect(MobEffects.CONFUSION)) {
            p.addEffect(new MobEffectInstance(MobEffects.CONFUSION, 100, 0));
            firstTime(p, s, "miasma_on", "The air here is thick and sour.");
        }
        if (e.hasHazard("pollen") && day && r.nextInt(400) == 0) {
            p.addEffect(new MobEffectInstance(MobEffects.MOVEMENT_SLOWDOWN, 40, 0));
            level.playSound(null, p.blockPosition(), SoundEvents.PANDA_SNEEZE, SoundSource.PLAYERS, 0.8f, 1.4f);
        }
        if (e.hasHazard("gusts") && p.getY() > 95 && sky && p.onGround() && r.nextInt(240) == 0) {
            gust(p, level, r);
        }
        if (e.hasHazard("tremors") && r.nextInt(900) == 0) {
            level.playSound(null, p.blockPosition(), SoundEvents.WARDEN_DIG, SoundSource.AMBIENT, 0.6f, 0.6f);
            level.sendParticles(new BlockParticleOption(ParticleTypes.FALLING_DUST, Blocks.GRAVEL.defaultBlockState()),
                    p.getX(), p.getY() + 2.5, p.getZ(), 30, 3, 0.5, 3, 0);
            p.displayClientMessage(Component.literal("The ground trembles").withStyle(ChatFormatting.GRAY), true);
        }
        if (e.hasHazard("whispers") && !day && r.nextInt(180) == 0) {
            p.playNotifySound(SoundEvents.AMBIENT_SOUL_SAND_VALLEY_MOOD.value(), SoundSource.AMBIENT, 0.7f,
                    0.7f + r.nextFloat() * 0.3f);
        }
    }

    // Out under the open sky: nothing above the player's head that stops movement - a roof of any
    // block, glass and leaves included, counts as cover. Read from the heightmap, so it is right the
    // moment a roof goes up (sky light lags a tick and lets glass through).
    static boolean exposed(ServerLevel level, net.minecraft.world.entity.Entity e) {
        final BlockPos eye = BlockPos.containing(e.getEyePosition());
        return level.getHeight(Heightmap.Types.MOTION_BLOCKING, eye.getX(), eye.getZ()) <= eye.getY();
    }

    // Daytime by the clock, the same moment for every check (Level#isDay lags a tick behind a time
    // change and turns false in a storm).
    static boolean day(ServerLevel level) {
        final long t = level.getDayTime() % 24000L;
        return t < 12300 || t > 23850;
    }

    static boolean inWater(ServerLevel level, ServerPlayer p) {
        return p.isInWater() || level.getFluidState(p.blockPosition()).is(net.minecraft.tags.FluidTags.WATER);
    }

    // At most one damaging hazard per player per second.
    static boolean hurt(ServerPlayer p, ServerLevel level, RegionTicker.State s, String type, String verb,
            float amount) {
        if (s.hurtThisSecond) {
            return false;
        }
        s.hurtThisSecond = true;
        return p.hurt(RegionDamage.of(level, type, verb, s.regionName), amount);
    }

    private static void firstTime(ServerPlayer p, RegionTicker.State s, String key, String text) {
        if (s.warned.add(key)) {
            p.displayClientMessage(Component.literal(text).withStyle(ChatFormatting.RED), true);
        }
    }

    // Anything that gives off heat within 5 blocks: fire, lava, magma, a lit campfire or furnace.
    static boolean heatNearby(ServerLevel level, BlockPos at) {
        final BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int dx = -5; dx <= 5; dx++) {
            for (int dy = -3; dy <= 3; dy++) {
                for (int dz = -5; dz <= 5; dz++) {
                    m.set(at.getX() + dx, at.getY() + dy, at.getZ() + dz);
                    final BlockState b = level.getBlockState(m);
                    if (b.is(BlockTags.FIRE) || b.is(Blocks.LAVA) || b.is(Blocks.MAGMA_BLOCK)
                            || (b.getBlock() instanceof CampfireBlock && b.getValue(CampfireBlock.LIT))
                            || (b.getBlock() instanceof AbstractFurnaceBlock && b.getValue(AbstractFurnaceBlock.LIT))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean brush(ServerLevel level, ServerPlayer p) {
        final BlockPos feet = p.blockPosition();
        for (BlockPos at : List.of(feet, feet.above())) {
            final BlockState b = level.getBlockState(at);
            if (b.is(BlockTags.LEAVES) || b.is(Blocks.SWEET_BERRY_BUSH) || b.is(BlockTags.REPLACEABLE_BY_TREES)) {
                return true;
            }
        }
        return false;
    }

    private static boolean fullHazmat(ServerPlayer p) {
        return is(p, EquipmentSlot.HEAD, "alexscaves:hazmat_mask") && is(p, EquipmentSlot.CHEST, "alexscaves:hazmat_chestplate")
                && is(p, EquipmentSlot.LEGS, "alexscaves:hazmat_leggings") && is(p, EquipmentSlot.FEET, "alexscaves:hazmat_boots");
    }

    private static boolean is(ServerPlayer p, EquipmentSlot slot, String id) {
        return BuiltInRegistries.ITEM.getKey(p.getItemBySlot(slot).getItem()).toString().equals(id);
    }

    // Alex's Caves' own radiation sickness when it is installed; plain wither (weaker) otherwise.
    private static void radiate(ServerPlayer p) {
        final Holder<MobEffect> effect = BuiltInRegistries.MOB_EFFECT
                .getHolder(ResourceLocation.fromNamespaceAndPath("alexscaves", "irradiated"))
                .<Holder<MobEffect>>map(h -> h).orElse(MobEffects.WITHER);
        final MobEffectInstance now = p.getEffect(effect);
        if (now == null || now.getDuration() < 60) {
            p.addEffect(new MobEffectInstance(effect, 200, 0));
        }
    }

    // One phantom dives at the player from above, unless two are already about.
    private static void phantom(ServerPlayer p, ServerLevel level) {
        if (level.getEntitiesOfClass(Phantom.class, p.getBoundingBox().inflate(48)).size() >= 2) {
            return;
        }
        final Phantom ph = EntityType.PHANTOM.create(level);
        if (ph == null) {
            return;
        }
        ph.moveTo(p.getX() + p.getRandom().nextInt(16) - 8, p.getY() + 20, p.getZ() + p.getRandom().nextInt(16) - 8,
                0, 0);
        ph.finalizeSpawn(level, level.getCurrentDifficultyAt(ph.blockPosition()), MobSpawnType.EVENT, null);
        level.addFreshEntity(ph);
    }

    // Lightning somewhere 12 to 40 blocks off, through vanilla's rod search, and never within
    // 10 blocks of any player.
    private static void thunder(ServerPlayer p, ServerLevel level, RandomSource r) {
        final double angle = r.nextDouble() * Math.PI * 2;
        final double dist = 12 + r.nextDouble() * 28;
        final int x = (int) (p.getX() + Math.cos(angle) * dist);
        final int z = (int) (p.getZ() + Math.sin(angle) * dist);
        final BlockPos top = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, new BlockPos(x, 0, z));
        final BlockPos target = level.findLightningTargetAround(top);
        if (level.getNearestPlayer(target.getX(), target.getY(), target.getZ(), 10, false) != null) {
            return;
        }
        final LightningBolt bolt = EntityType.LIGHTNING_BOLT.create(level);
        if (bolt != null) {
            bolt.moveTo(Vec3.atBottomCenterOf(target));
            level.addFreshEntity(bolt);
        }
    }

    // A small push along the ground, only toward a spot with solid ground under it, so a gust can
    // never carry anyone off a ledge.
    private static void gust(ServerPlayer p, ServerLevel level, RandomSource r) {
        final double angle = r.nextDouble() * Math.PI * 2;
        final double dx = Math.cos(angle);
        final double dz = Math.sin(angle);
        for (int step = 1; step <= 3; step++) {
            final BlockPos ahead = BlockPos.containing(p.getX() + dx * step, p.getY() - 1, p.getZ() + dz * step);
            if (level.getBlockState(ahead).isAir() && level.getBlockState(ahead.below()).isAir()) {
                return;
            }
        }
        p.push(dx * 0.35, 0.05, dz * 0.35);
        p.hurtMarked = true;
        level.playSound(null, p.blockPosition(), SoundEvents.BREEZE_WIND_CHARGE_BURST.value(), SoundSource.AMBIENT,
                0.4f, 0.7f);
    }
}
