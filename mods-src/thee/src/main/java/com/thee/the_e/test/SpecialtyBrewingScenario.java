package com.thee.the_e.test;

import com.thee.the_e.brewing.SpecialtyBrewing;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.animal.horse.Horse;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.Potion;
import net.minecraft.world.item.alchemy.PotionBrewing;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;

// REGIONAL SPECIALTIES AT THE BREWING STAND (thee 1.72.0, docs/SPECIALTY-BREWING.md).
//   - redstone lengthens and glowstone strengthens every potion of thee's, as the user ruled
//   - the specialty routes, when atlas is loaded (it is not on this rig, so they are skipped)
//   - Featherfall takes all fall damage; Wayfarer speeds the ridden animal and stops after
final class SpecialtyBrewingScenario {

    private SpecialtyBrewingScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final ServerLevel level = source.getServer().overworld();
        final PotionBrewing brewing = source.getServer().potionBrewing();
        report.check("redstone lengthens Featherfall", brews(brewing, SpecialtyBrewing.FEATHERFALL, Items.REDSTONE, SpecialtyBrewing.LONG_FEATHERFALL), "");
        report.check("glowstone strengthens Wayfarer", brews(brewing, SpecialtyBrewing.WAYFARER, Items.GLOWSTONE_DUST, SpecialtyBrewing.STRONG_WAYFARER), "");
        report.check("redstone lengthens Cleansing", brews(brewing, SpecialtyBrewing.CLEANSING, Items.REDSTONE, SpecialtyBrewing.LONG_CLEANSING), "");
        report.check("Resistance: redstone and glowstone both work", brews(brewing, SpecialtyBrewing.RESISTANCE, Items.REDSTONE, SpecialtyBrewing.LONG_RESISTANCE)
                && brews(brewing, SpecialtyBrewing.RESISTANCE, Items.GLOWSTONE_DUST, SpecialtyBrewing.STRONG_RESISTANCE), "");
        report.check("Luck gets a long form from redstone", brews(brewing, Potions.LUCK, Items.REDSTONE, SpecialtyBrewing.LONG_LUCK), "");
        final var feather = BuiltInRegistries.ITEM.getOptional(ResourceLocation.fromNamespaceAndPath("atlas", "halcyon_feather"));
        if (feather.isPresent()) {
            report.check("a Halcyon Feather brews Featherfall", brews(brewing, Potions.AWKWARD, feather.get(), SpecialtyBrewing.FEATHERFALL), "");
        }

        final Zombie zombie = EntityType.ZOMBIE.create(level);
        final Horse horse = EntityType.HORSE.create(level);
        if (zombie == null || horse == null) {
            report.skip("no zombie or horse");
            return;
        }
        final var at = level.getSharedSpawnPos().above(60);
        zombie.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5);
        horse.moveTo(at.getX() + 3.5, at.getY(), at.getZ() + 0.5);
        zombie.addEffect(new MobEffectInstance(SpecialtyBrewing.FEATHERFALL_EFFECT, 200));
        final float before = zombie.getHealth();
        zombie.causeFallDamage(40.0F, 1.0F, level.damageSources().fall());
        report.check("Featherfall takes a forty-block fall without a scratch", zombie.getHealth() == before,
                "health " + before + " -> " + zombie.getHealth());

        final double base = horse.getAttributeValue(Attributes.MOVEMENT_SPEED);
        zombie.addEffect(new MobEffectInstance(SpecialtyBrewing.WAYFARER_EFFECT, 200));
        SpecialtyBrewing.wayfare(zombie, horse);
        final double riding = horse.getAttributeValue(Attributes.MOVEMENT_SPEED);
        report.check("Wayfarer makes the ridden animal faster", riding > base * 1.25, "base=" + base + " riding=" + riding);
        zombie.removeEffect(SpecialtyBrewing.WAYFARER_EFFECT);
        SpecialtyBrewing.wayfare(zombie, horse);
        report.check("and stops when it wears off", horse.getAttributeValue(Attributes.MOVEMENT_SPEED) == base, "");
        zombie.discard();
        horse.discard();
    }

    private static boolean brews(PotionBrewing brewing, Holder<Potion> from, Item ingredient, Holder<Potion> to) {
        final ItemStack potion = PotionContents.createItemStack(Items.POTION, from);
        final ItemStack reagent = new ItemStack(ingredient);
        if (!brewing.hasMix(potion, reagent)) {
            return false;
        }
        final ItemStack out = brewing.mix(reagent, potion);
        return out.getOrDefault(net.minecraft.core.component.DataComponents.POTION_CONTENTS, PotionContents.EMPTY).is(to);
    }
}
