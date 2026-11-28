package com.gonk.atlas.effects;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import com.gonk.atlas.roll.Effects;
import com.mojang.authlib.GameProfile;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.FakePlayerFactory;

// /atlas selftest (operators): runs each region hazard and its counter, and the player boons, on a
// fake player high above the world spawn, and reports pass or fail per check. For checking a build
// headless; it changes the time of day and places then removes a few blocks at the build limit.
public final class SelfTest {
    private SelfTest() {
    }

    private static Effects with(List<String> hazards, List<String> boons) {
        return new Effects(List.of(), 1, List.of(), 1, 1, 1, 0, 1, hazards, boons, List.of(), 0);
    }

    public static List<String> run(ServerLevel level) {
        final List<String> out = new ArrayList<>();
        // Load every class a region mixin targets, so a mixin that cannot apply fails here rather
        // than the first time a player fishes or a boiler updates.
        for (String cls : new String[] {"net.minecraft.world.entity.projectile.FishingHook",
                "net.minecraft.world.level.block.entity.BrewingStandBlockEntity",
                "net.minecraft.world.entity.vehicle.Boat", "net.minecraft.world.level.LocalMobCapCalculator",
                "com.simibubi.create.content.fluids.tank.BoilerData",
                "com.simibubi.create.content.contraptions.bearing.WindmillBearingBlockEntity",
                "com.simibubi.create.content.kinetics.waterwheel.WaterWheelBlockEntity",
                "com.simibubi.create.content.processing.basin.BasinBlockEntity",
                "com.li64.tide.registries.entities.misc.fishing.TideFishingHook",
                "mobchampions.event.MobChampionEventHandler"}) {
            try {
                Class.forName(cls, true, SelfTest.class.getClassLoader());
                out.add("PASS  loaded " + cls.substring(cls.lastIndexOf('.') + 1));
            } catch (ClassNotFoundException e) {
                out.add("SKIP  " + cls.substring(cls.lastIndexOf('.') + 1) + " (mod not installed)");
            } catch (Throwable t) {
                out.add("FAIL  " + cls + ": " + t);
            }
        }
        final FakePlayer p = FakePlayerFactory.get(level, new GameProfile(UUID.randomUUID(), "atlas_selftest"));
        final BlockPos at = new BlockPos(level.getSharedSpawnPos().getX(), level.getMaxBuildHeight() - 6,
                level.getSharedSpawnPos().getZ());
        final long time = level.getDayTime();
        try {
            p.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
            level.setBlockAndUpdate(at.below(), Blocks.STONE.defaultBlockState());
            final RegionTicker.State s = new RegionTicker.State();

            // Freezing: outdoors, nothing on, no heat - freezes. Leather boots or a lit campfire stop it.
            s.effects = with(List.of("freezing"), List.of());
            Hazards.tick(p, level, s);
            out.add(check("freezing outdoors", s.freezing));
            p.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.LEATHER_BOOTS));
            Hazards.tick(p, level, s);
            out.add(check("freezing stopped by leather", !s.freezing));
            p.setItemSlot(EquipmentSlot.FEET, ItemStack.EMPTY);
            level.setBlockAndUpdate(at.east(3), Blocks.CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, true));
            Hazards.tick(p, level, s);
            out.add(check("freezing stopped by a campfire", !s.freezing));
            level.setBlockAndUpdate(at.east(3), Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(at.above(3), Blocks.STONE.defaultBlockState());
            Hazards.tick(p, level, s);
            out.add(check("freezing stopped by a roof", !s.freezing));
            level.setBlockAndUpdate(at.above(3), Blocks.AIR.defaultBlockState());

            // Frostbite: only at night.
            s.effects = with(List.of("frostbite"), List.of());
            level.setDayTime(6000);
            Hazards.tick(p, level, s);
            out.add(check("frostbite off by day", !s.freezing));
            level.setDayTime(18000);
            Hazards.tick(p, level, s);
            out.add(check("frostbite on at night", s.freezing));
            level.setDayTime(6000);

            // Witchwater: poisons in water, not in a boat.
            s.effects = with(List.of("witchwater"), List.of());
            level.setBlockAndUpdate(at, Blocks.WATER.defaultBlockState());
            p.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
            p.updateFluidHeightAndDoFluidPushing();
            p.removeAllEffects();
            Hazards.tick(p, level, s);
            out.add(check("witchwater poisons in water", p.hasEffect(MobEffects.POISON)));
            p.removeAllEffects();
            final Boat boat = EntityType.BOAT.create(level);
            boat.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
            level.addFreshEntity(boat);
            p.startRiding(boat, true);
            Hazards.tick(p, level, s);
            // A fake player cannot always mount; then there is nothing to check.
            out.add(p.getVehicle() == boat ? check("witchwater harmless in a boat", !p.hasEffect(MobEffects.POISON))
                    : "SKIP  witchwater in a boat (the fake player could not mount)");
            p.stopRiding();
            boat.discard();
            p.removeAllEffects();
            p.addEffect(new MobEffectInstance(MobEffects.WATER_BREATHING, 200));
            Hazards.tick(p, level, s);
            out.add(check("witchwater harmless with water breathing", !p.hasEffect(MobEffects.POISON)));
            p.removeAllEffects();
            level.setBlockAndUpdate(at, Blocks.AIR.defaultBlockState());
            p.updateFluidHeightAndDoFluidPushing();

            // Scorching: catches fire after 10 exposed seconds, never with a helmet.
            s.effects = with(List.of("scorching"), List.of());
            s.scorch = 0;
            p.clearFire();
            for (int k = 0; k < 10; k++) {
                Hazards.tick(p, level, s);
            }
            out.add(check("scorching ignites after 10s in the sun", p.getRemainingFireTicks() > 0));
            p.clearFire();
            s.scorch = 0;
            p.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.LEATHER_HELMET));
            for (int k = 0; k < 12; k++) {
                Hazards.tick(p, level, s);
            }
            out.add(check("scorching stopped by a helmet", p.getRemainingFireTicks() <= 0));
            p.setItemSlot(EquipmentSlot.HEAD, ItemStack.EMPTY);

            // Heat exhaustion: drains hunger in the sun.
            s.effects = with(List.of("heat_exhaustion"), List.of());
            final float before = p.getFoodData().getExhaustionLevel();
            Hazards.tick(p, level, s);
            out.add(check("heat exhaustion drains hunger", p.getFoodData().getExhaustionLevel() > before));

            // Mild hazards never hurt: a thousand seconds of each, health untouched.
            p.setHealth(p.getMaxHealth());
            s.effects = with(List.of("miasma", "pollen", "tremors", "whispers", "sandstorm"), List.of());
            level.setDayTime(18000);
            for (int k = 0; k < 1000; k++) {
                s.hurtThisSecond = false;
                Hazards.tick(p, level, s);
            }
            level.setDayTime(6000);
            out.add(check("mild hazards never deal damage", p.getHealth() >= p.getMaxHealth()));
            p.removeAllEffects();

            // One damaging hazard per second at most.
            s.hurtThisSecond = false;
            final boolean first = Hazards.hurt(p, level, s, "thorns", "test", 0.0f) || s.hurtThisSecond;
            final boolean second = Hazards.hurt(p, level, s, "thorns", "test", 0.0f);
            out.add(check("second damaging hazard in one second is held back", first && !second));

            // Low gravity on and off.
            Boons.changed(p, Effects.NONE, with(List.of(), List.of("low_gravity")));
            final double g = p.getAttributeValue(Attributes.GRAVITY);
            Boons.changed(p, with(List.of(), List.of("low_gravity")), Effects.NONE);
            out.add(check("low gravity applied (" + String.format("%.3f", g) + ") and removed",
                    g < 0.08 && Math.abs(p.getAttributeValue(Attributes.GRAVITY) - 0.08) < 1e-6));

            // Alchemical springs: 1.5x duration, the name kept, never twice.
            final ItemStack swift = PotionContents.createItemStack(Items.POTION, Potions.SWIFTNESS);
            final ItemStack longer = AlchemicalSprings.extend(swift);
            final int base = swift.get(DataComponents.POTION_CONTENTS).getAllEffects().iterator().next().getDuration();
            final int ext = longer.get(DataComponents.POTION_CONTENTS).getAllEffects().iterator().next().getDuration();
            out.add(check("springs extend 1.5x (" + base + " -> " + ext + ")", ext == (int) (base * 1.5)));
            out.add(check("springs keep the potion's name (" + longer.getHoverName().getString() + ")",
                    longer.getHoverName().getString().equals(swift.getHoverName().getString())));
            out.add(check("springs never extend twice", AlchemicalSprings.extend(longer) == longer));

            // Region spawn lists survive vanilla's re-check (#46): NaturalSpawner looks the list up
            // again and calls contains() on its pick, by identity. Two lookups must agree.
            final BlockPos ground = level.getHeightmapPos(
                    net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, at);
            for (net.minecraft.world.entity.MobCategory cat : new net.minecraft.world.entity.MobCategory[] {
                    net.minecraft.world.entity.MobCategory.MONSTER, net.minecraft.world.entity.MobCategory.CREATURE}) {
                final var biome = level.getBiome(ground).value().getMobSettings().getMobs(cat);
                final var picked = net.neoforged.neoforge.event.EventHooks.getPotentialSpawns(level, cat, ground, biome).unwrap();
                final var again = net.neoforged.neoforge.event.EventHooks.getPotentialSpawns(level, cat, ground, biome).unwrap();
                final boolean kept = !picked.isEmpty() && picked.stream().allMatch(again::contains);
                out.add(check(cat.getName() + " spawn picks pass the re-check (" + picked.size() + " entries"
                        + (picked.equals(biome.unwrap()) ? ", region not applied" : "") + ")", kept));
            }
        } catch (RuntimeException e) {
            out.add("FAIL  exception: " + e);
        } finally {
            level.setDayTime(time);
            level.setBlockAndUpdate(at.below(), Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(at, Blocks.AIR.defaultBlockState());
        }
        return out;
    }

    private static String check(String name, boolean ok) {
        return (ok ? "PASS  " : "FAIL  ") + name;
    }
}
