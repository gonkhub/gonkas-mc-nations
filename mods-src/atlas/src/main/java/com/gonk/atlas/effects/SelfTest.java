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
        final FakePlayer p = fakePlayer(level, "atlas_selftest");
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

            // Sea hazards (#58), in the same pool of water.
            level.setBlockAndUpdate(at, Blocks.WATER.defaultBlockState());
            p.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
            p.updateFluidHeightAndDoFluidPushing();
            s.effects = with(List.of("frigid_water"), List.of());
            Hazards.tick(p, level, s);
            out.add(check("frigid water freezes a swimmer", s.freezing));
            p.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.LEATHER_BOOTS));
            Hazards.tick(p, level, s);
            out.add(check("frigid water stopped by leather", !s.freezing));
            p.setItemSlot(EquipmentSlot.FEET, ItemStack.EMPTY);
            p.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, 200));
            Hazards.tick(p, level, s);
            out.add(check("frigid water stopped by fire resistance", !s.freezing));
            p.removeAllEffects();
            s.effects = with(List.of("stingers"), List.of());
            level.setDayTime(6000);
            for (int k = 0; k < 200; k++) {
                Hazards.tick(p, level, s);
            }
            out.add(check("stingers quiet by day", !p.hasEffect(MobEffects.POISON)));
            level.setDayTime(18000);
            for (int k = 0; k < 200 && !p.hasEffect(MobEffects.POISON); k++) {
                Hazards.tick(p, level, s);
            }
            out.add(check("stingers sting swimmers at night", p.hasEffect(MobEffects.POISON)));
            p.removeAllEffects();
            final Boat seaBoat = EntityType.BOAT.create(level);
            seaBoat.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0, 0);
            level.addFreshEntity(seaBoat);
            p.startRiding(seaBoat, true);
            if (p.getVehicle() == seaBoat) {
                for (int k = 0; k < 200; k++) {
                    Hazards.tick(p, level, s);
                }
                out.add(check("stingers never reach a boat", !p.hasEffect(MobEffects.POISON)));
                s.effects = with(List.of("frigid_water"), List.of());
                Hazards.tick(p, level, s);
                out.add(check("frigid water harmless in a boat", !s.freezing));
            } else {
                out.add("SKIP  sea hazards in a boat (the fake player could not mount)");
            }
            p.stopRiding();
            seaBoat.discard();
            p.removeAllEffects();
            // Mild sea hazards are client-side only (boat speed, fog): never any damage.
            p.setHealth(p.getMaxHealth());
            s.effects = with(List.of("sea_fog"), List.of());
            for (int k = 0; k < 500; k++) {
                s.hurtThisSecond = false;
                Hazards.tick(p, level, s);
            }
            out.add(check("sea fog never deals damage", p.getHealth() >= p.getMaxHealth()));
            level.setDayTime(6000);

            // Sea boons (#58). isInWater is only refreshed on an entity tick.
            p.baseTick();
            s.effects = with(List.of(), List.of("dolphin_waters"));
            Boons.tick(p, level, s);
            out.add(check("dolphin waters give dolphin's grace in water", p.hasEffect(MobEffects.DOLPHINS_GRACE)));
            p.removeAllEffects();
            level.setBlockAndUpdate(at.above(), Blocks.WATER.defaultBlockState());
            // Eyes in water are only noticed on an entity tick.
            p.baseTick();
            if (p.isUnderWater()) {
                p.setAirSupply(100);
                s.effects = with(List.of(), List.of("deep_breath"));
                Boons.tick(p, level, s);
                out.add(check("deep breath gives back air under water (" + p.getAirSupply() + ")",
                        p.getAirSupply() > 100));
                s.effects = with(List.of(), List.of("bioluminescence"));
                level.setDayTime(18000);
                Boons.tick(p, level, s);
                out.add(check("bioluminescence lights the water at night", p.hasEffect(MobEffects.NIGHT_VISION)));
            } else {
                out.add("SKIP  deep breath and bioluminescence (the fake player's eyes are not under water)");
            }
            level.setDayTime(6000);
            p.removeAllEffects();
            p.setAirSupply(p.getMaxAirSupply());
            level.setBlockAndUpdate(at.above(), Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(at, Blocks.AIR.defaultBlockState());
            p.baseTick();
            p.clearFire();
            Boons.changed(p, Effects.NONE, with(List.of(), List.of("treasure_tides")));
            final double luck = p.getAttributeValue(Attributes.LUCK);
            Boons.changed(p, with(List.of(), List.of("treasure_tides")), Effects.NONE);
            out.add(check("treasure tides luck applied (" + luck + ") and removed",
                    luck == 2 && p.getAttributeValue(Attributes.LUCK) == 0));
            out.addAll(seas(level));
            out.addAll(OceanSelfTest.run(level));
            out.addAll(WeatherSelfTest.run(level));
            out.addAll(ChitinSelfTest.run(level));
            out.addAll(SpecialtySelfTest.run(level));
            out.addAll(ExplorerSelfTest.run(level));
            out.addAll(BottleSelfTest.run(level));
            out.addAll(ReachSelfTest.run(level));
            out.addAll(NamesSelfTest.run(level));
            out.addAll(com.gonk.atlas.proto.RegionTitlesSelfTest.run());

            // Scorching: catches fire after 10 exposed seconds, never with a helmet. Noon, so the test
            // does not depend on the hour the server happens to be at.
            level.setDayTime(6000);
            s.effects = with(List.of("scorching"), List.of());
            s.scorch = 0;
            p.clearFire();
            for (int k = 0; k < 10; k++) {
                Hazards.tick(p, level, s);
            }
            // Local weather (#61) may have a rain spell over the test spot right now; rain shades.
            if (p.isInWaterOrRain()) {
                out.add("SKIP  scorching ignites after 10s in the sun (a local rain spell is over the test spot)");
            } else {
                out.add(check("scorching ignites after 10s in the sun", p.getRemainingFireTicks() > 0));
            }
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
            s.effects = with(List.of("tremors", "sandstorm"), List.of());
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
            // Underground the region's monsters are added to the biome's, not swapped in (#69), and
            // that list must pass the same re-check.
            final BlockPos cave = ground.below(30);
            if (!level.canSeeSky(cave)) {
                final var cat = net.minecraft.world.entity.MobCategory.MONSTER;
                final var biome = level.getBiome(cave).value().getMobSettings().getMobs(cat);
                final var picked = net.neoforged.neoforge.event.EventHooks.getPotentialSpawns(level, cat, cave, biome).unwrap();
                final var again = net.neoforged.neoforge.event.EventHooks.getPotentialSpawns(level, cat, cave, biome).unwrap();
                out.add(check("underground monsters keep the biome's own mix (" + biome.unwrap().size() + " of "
                        + picked.size() + " entries)", picked.containsAll(biome.unwrap())
                        && picked.stream().allMatch(again::contains)));
            }
            // The pack-wide monster cap scale (#72) applies in the overworld on top of the region's.
            final net.minecraft.world.level.ChunkPos chunk = new net.minecraft.world.level.ChunkPos(ground);
            final double region = com.gonk.atlas.spawn.RegionSpawning.at(level, ground.getX(), ground.getZ()).monsterCap();
            final double scaled = com.gonk.atlas.spawn.RegionSpawning.monsterCap(level, chunk);
            out.add(check("monster cap scaled pack-wide (x" + scaled + " of region x" + region + ")",
                    Math.abs(scaled - region * com.gonk.atlas.AtlasConfig.MONSTER_CAP_SCALE.get()) < 1e-9));
        } catch (RuntimeException e) {
            out.add("FAIL  exception: " + e);
        } finally {
            level.setDayTime(time);
            level.setBlockAndUpdate(at.below(), Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(at, Blocks.AIR.defaultBlockState());
        }
        return out;
    }

    // The sea layout (#58): open ocean has a sea, land and the shelf do not, the starter zone is home
    // waters, lookups agree with themselves, and every sea type in the file can roll.
    private static List<String> seas(ServerLevel level) {
        final List<String> out = new ArrayList<>();
        final var g = com.gonk.atlas.world.WorldgenState.geometry();
        final var seas = com.gonk.atlas.world.WorldgenState.seas();
        if (g == null || seas == null) {
            out.add("SKIP  seas (atlas not running)");
            return out;
        }
        int land = 0;
        int open = 0;
        int landWithSea = 0;
        int openWithout = 0;
        int home = 0;
        final java.util.Set<String> rolled = new java.util.HashSet<>();
        for (int x = -60000; x <= 60000; x += 1500) {
            for (int z = -60000; z <= 60000; z += 1500) {
                final var s = g.sample(x, z);
                final var sea = g.sea(x, z, s);
                if (s.land()) {
                    land++;
                    landWithSea += sea == null ? 0 : 1;
                } else if (s.plate() == null) {
                    open++;
                    openWithout += sea == null ? 1 : 0;
                }
                if (sea != null) {
                    home += sea.home() ? 1 : 0;
                    rolled.add(seas.roll(sea).type().id());
                    if (!sea.equals(g.sea(x, z))) {
                        out.add("FAIL  sea lookup disagrees with itself at " + x + " " + z);
                        return out;
                    }
                }
            }
        }
        out.add(check("no land is at sea (" + land + " land points)", landWithSea == 0));
        out.add(check("all open ocean is in a sea (" + open + " open points)", openWithout == 0));
        out.add(check("home waters exist around spawn (" + home + " points)", home > 0));
        final var origin = g.sample(0, 0);
        out.add(check("spawn's own continent is land, not sea", g.sea(0, 0, origin) == null || !origin.land()));
        seaDiscovery(out, level, g);
        final List<String> missing = new ArrayList<>();
        for (var t : seas.types()) {
            if (!rolled.contains(t.id())) {
                missing.add(t.id());
            }
        }
        out.add((missing.isEmpty() ? "PASS  " : "INFO  ") + "sea types rolled across 120k x 120k: " + rolled.size()
                + (missing.isEmpty() ? "" : ", not seen: " + String.join(", ", missing)));
        return out;
    }

    // The selftest's stand-in player, the same one every run. FakePlayerFactory keeps every fake
    // player it makes until the level unloads, so a random UUID per run stranded a ServerPlayer
    // each time an operator ran this - the very leak #28 is hunting. Reused, it is reset to a
    // fresh player's state first, since the hazards and boons it ran last time leave marks.
    static FakePlayer fakePlayer(ServerLevel level, String name) {
        final FakePlayer p = FakePlayerFactory.get(level,
                new GameProfile(UUID.nameUUIDFromBytes(("atlas:" + name).getBytes(java.nio.charset.StandardCharsets.UTF_8)), name));
        p.removeAllEffects();
        p.clearFire();
        p.setTicksFrozen(0);
        p.setAirSupply(p.getMaxAirSupply());
        p.getInventory().clearContent();
        for (String key : List.copyOf(p.getPersistentData().getAllKeys())) {
            p.getPersistentData().remove(key);
        }
        p.setHealth(p.getMaxHealth());
        return p;
    }

    // A sea is found by the first player afloat in it, and its card then names them, so they can
    // rename it from the map (#63). Run on an undiscovered sea; the discovery is undone after.
    private static void seaDiscovery(List<String> out, ServerLevel level, com.gonk.atlas.geo.AtlasGeometry g) {
        final var names = com.gonk.atlas.world.AtlasNames.get(level.getServer());
        for (int i = 3; i <= 9; i++) {
            final double[] a = g.seaAnchor(i, -i);
            final var s = g.sample(a[0], a[1]);
            final var sea = g.sea(a[0], a[1], s);
            if (sea == null || sea.home()
                    || com.gonk.atlas.server.RegionInfoService.seaRegionFinder(level.getServer(), sea) != null
                    || com.gonk.atlas.server.RegionInfoService.oceanFinder(level.getServer(), g, sea) != null) {
                continue;
            }
            final net.neoforged.neoforge.common.util.FakePlayer p = net.neoforged.neoforge.common.util.FakePlayerFactory
                    .get(level, new com.mojang.authlib.GameProfile(java.util.UUID.fromString("a7a5e1f0-5ea0-4d15-9c0a-5a11025e1f00"), "atlas_selftest_sailor"));
            p.setPos(a[0], level.getSeaLevel(), a[1]);
            try {
                final boolean found = com.gonk.atlas.server.Discovery.discoverSea(p, g, s);
                final var card = com.gonk.atlas.server.RegionInfoService.sea(level.getServer(), sea);
                out.add(check("a sailor finds an undiscovered sea, and its card names them for renaming",
                        found && p.getUUID().toString().equals(card.regionFinderId())));
                out.add(check("the same sea is not found twice",
                        !com.gonk.atlas.server.Discovery.discoverSea(p, g, s)));
            } finally {
                names.forgetSeaRegionFinder(sea.i(), sea.j(), p.getUUID());
                if (com.gonk.atlas.server.RegionInfoService.inOcean(g, sea)) {
                    final var root = g.bodies().root(sea);
                    names.forgetSeaFinder(root.i(), root.j(), p.getUUID());
                }
                com.gonk.atlas.server.Renames.pushSea(level.getServer(), sea);
            }
            return;
        }
        out.add("SKIP  sea discovery: no undiscovered sea found to test");
    }

    private static String check(String name, boolean ok) {
        return (ok ? "PASS  " : "FAIL  ") + name;
    }
}
