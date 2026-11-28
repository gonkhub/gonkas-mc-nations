package com.gonk.atlas.effects;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.gonk.atlas.spawn.RegionSpawning;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.level.Level;

// Alchemical springs (#40): a potion made in the region lasts half again as long - and keeps that
// wherever it goes, because the longer durations are written into the item itself. The potion's
// name stays ("Potion of Swiftness"); its effects become custom effects with 1.5x duration (instant
// effects such as healing are left as they are), and it gets a lore line saying where it came from.
//
// Marked with custom data "atlas_springs", so brewing an extended potion again (into a splash
// potion, say) never extends it twice. Because the contents differ, an extended potion does not
// stack with an ordinary one of the same kind.
public final class AlchemicalSprings {
    private static final String MARK = "atlas_springs";

    private AlchemicalSprings() {
    }

    public static boolean here(Level level, BlockPos pos) {
        return RegionSpawning.at(level, pos.getX(), pos.getZ()).hasBoon("alchemical_springs");
    }

    // The stack with extended durations, or the same stack when there is nothing to extend.
    public static ItemStack extend(ItemStack stack) {
        final PotionContents contents = stack.get(DataComponents.POTION_CONTENTS);
        if (contents == null || stack.isEmpty() || marked(stack)) {
            return stack;
        }
        final List<MobEffectInstance> longer = new ArrayList<>();
        boolean changed = false;
        for (MobEffectInstance e : contents.getAllEffects()) {
            if (e.getEffect().value().isInstantenous() || e.isInfiniteDuration()) {
                longer.add(new MobEffectInstance(e));
            } else {
                longer.add(new MobEffectInstance(e.getEffect(), (int) (e.getDuration() * 1.5), e.getAmplifier(),
                        e.isAmbient(), e.isVisible(), e.showIcon()));
                changed = true;
            }
        }
        if (!changed) {
            return stack;
        }
        final ItemStack out = stack.copy();
        final Component name = out.getHoverName();
        out.set(DataComponents.POTION_CONTENTS,
                new PotionContents(Optional.empty(), Optional.of(contents.getColor()), List.copyOf(longer)));
        out.set(DataComponents.ITEM_NAME, name);
        out.set(DataComponents.LORE, new ItemLore(List.of(Component.literal("Brewed at alchemical springs (+50%)")
                .withStyle(net.minecraft.ChatFormatting.AQUA))));
        final CompoundTag tag = out.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
        tag.putBoolean(MARK, true);
        out.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        return out;
    }

    // A potion fluid (Create's): its potion is kept, so a bottle filled from it still has its name,
    // and the extended effects are added on top as custom effects - the longer one is what applies.
    public static net.neoforged.neoforge.fluids.FluidStack extend(net.neoforged.neoforge.fluids.FluidStack fluid) {
        final PotionContents contents = fluid.get(DataComponents.POTION_CONTENTS);
        if (contents == null || fluid.isEmpty()) {
            return fluid;
        }
        final CustomData data = fluid.get(DataComponents.CUSTOM_DATA);
        if (data != null && data.copyTag().getBoolean(MARK)) {
            return fluid;
        }
        final List<MobEffectInstance> longer = new ArrayList<>(contents.customEffects());
        if (contents.potion().isPresent()) {
            for (MobEffectInstance e : contents.potion().get().value().getEffects()) {
                if (!e.getEffect().value().isInstantenous() && !e.isInfiniteDuration()) {
                    longer.add(new MobEffectInstance(e.getEffect(), (int) (e.getDuration() * 1.5), e.getAmplifier(),
                            e.isAmbient(), e.isVisible(), e.showIcon()));
                }
            }
        }
        final net.neoforged.neoforge.fluids.FluidStack out = fluid.copy();
        out.set(DataComponents.POTION_CONTENTS, new PotionContents(contents.potion(), contents.customColor(),
                List.copyOf(longer)));
        final CompoundTag tag = new CompoundTag();
        tag.putBoolean(MARK, true);
        out.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        return out;
    }

    private static boolean marked(ItemStack stack) {
        final CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        return data != null && data.copyTag().getBoolean(MARK);
    }
}
