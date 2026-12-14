package com.thee.the_e.test;

import java.util.List;

import com.github.ysbbbbbb.kaleidoscopetavern.datamap.data.DrinkEffectData;
import com.github.ysbbbbbb.kaleidoscopetavern.util.CocktailEffectHelper;
import com.thee.the_e.brewing.SpecialtyBrewing;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.Holder;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.items.ItemStackHandler;

// BREWED POTIONS IN THE SHAKER (thee 1.73.0, #123, mixin/CocktailPotionMixin).
//   - a potion from the brewing stand adds its effect to a cocktail: vanilla's Strength, and
//     thee's own Resistance
//   - a potion's extra effects still count, as they did before (Mob Champions' medkits)
//   - two of the same effect merge by the tavern's own rule: longer than either alone
final class CocktailScenario {

    private CocktailScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        if (!ModList.get().isLoaded("kaleidoscope_tavern")) {
            report.skip("Kaleidoscope Tavern is not loaded");
            return;
        }
        Tavern.run(report);
    }

    // Only touched once the tavern is known to be there.
    private static final class Tavern {

        static void run(TheeTest.Report report) {
            final ItemStack strength = PotionContents.createItemStack(Items.POTION, Potions.STRENGTH);
            final ItemStack resistance = PotionContents.createItemStack(Items.POTION, SpecialtyBrewing.RESISTANCE);
            final List<DrinkEffectData.Entry> both = collect(strength, resistance);
            report.check("a brewed Strength potion counts in the Shaker", has(both, MobEffects.DAMAGE_BOOST), both.toString());
            report.check("and thee's Resistance potion", has(both, MobEffects.DAMAGE_RESISTANCE), both.toString());

            final ItemStack medkit = new ItemStack(Items.POTION);
            medkit.set(net.minecraft.core.component.DataComponents.POTION_CONTENTS, new PotionContents(
                    java.util.Optional.empty(), java.util.Optional.empty(),
                    List.of(new net.minecraft.world.effect.MobEffectInstance(MobEffects.REGENERATION, 200, 2))));
            final List<DrinkEffectData.Entry> extras = collect(medkit);
            report.check("a potion's extra effects still count", has(extras, MobEffects.REGENERATION), extras.toString());

            final List<DrinkEffectData.Entry> merged = CocktailEffectHelper.mergeEffects(collect(strength, strength));
            final int single = seconds(collect(strength), MobEffects.DAMAGE_BOOST);
            final int twice = seconds(merged, MobEffects.DAMAGE_BOOST);
            report.check("two Strength potions merge into a longer one", merged.size() == 1 && twice > single,
                    "one=" + single + "s merged=" + twice + "s");
        }

        private static List<DrinkEffectData.Entry> collect(ItemStack... stacks) {
            final ItemStackHandler shaker = new ItemStackHandler(3);
            for (int i = 0; i < stacks.length; i++) {
                shaker.setStackInSlot(i, stacks[i].copy());
            }
            return CocktailEffectHelper.collectFromStorage(shaker).effects();
        }

        private static boolean has(List<DrinkEffectData.Entry> entries, Holder<MobEffect> effect) {
            return entries.stream().anyMatch(e -> e.effect().is(effect));
        }

        private static int seconds(List<DrinkEffectData.Entry> entries, Holder<MobEffect> effect) {
            return entries.stream().filter(e -> e.effect().is(effect)).mapToInt(DrinkEffectData.Entry::duration).max().orElse(0);
        }
    }
}
