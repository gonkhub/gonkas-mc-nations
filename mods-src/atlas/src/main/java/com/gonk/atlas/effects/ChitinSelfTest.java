package com.gonk.atlas.effects;

import java.util.ArrayList;
import java.util.List;

import com.gonk.atlas.content.ChitinArrow;
import com.gonk.atlas.content.ChitinGear;

import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmithingRecipeInput;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.block.Blocks;
import net.neoforged.fml.ModList;

// Deep Chitin gear's part of /atlas selftest (#71).
final class ChitinSelfTest {
    private ChitinSelfTest() {
    }

    static List<String> run(ServerLevel level) {
        final List<String> out = new ArrayList<>();
        try {
            trident(out, level);
            arrow(out, level);
            bait(out);
            airTank(out, level);
        } catch (RuntimeException e) {
            out.add("FAIL  chitin gear exception: " + e);
        }
        return out;
    }

    // The smithing upgrade keeps what the trident had and adds the chitin's.
    private static void trident(List<String> out, ServerLevel level) {
        final ItemStack trident = new ItemStack(Items.TRIDENT);
        final var reg = level.registryAccess().registryOrThrow(Registries.ENCHANTMENT);
        trident.enchant(reg.getHolderOrThrow(Enchantments.LOYALTY), 3);
        trident.enchant(reg.getHolderOrThrow(Enchantments.IMPALING), 2);
        trident.set(DataComponents.CUSTOM_NAME, Component.literal("Old Faithful"));
        trident.setDamageValue(40);
        final var input = new SmithingRecipeInput(new ItemStack(ChitinGear.CHITIN_UPGRADE.get()), trident,
                new ItemStack(com.gonk.atlas.content.OceanContent.DEEP_CHITIN.get()));
        final var recipe = level.getRecipeManager().getRecipeFor(RecipeType.SMITHING, input, level);
        if (recipe.isEmpty()) {
            out.add("FAIL  no smithing recipe takes template + trident + Deep Chitin");
            return;
        }
        final ItemStack up = recipe.get().value().assemble(input, level.registryAccess());
        final boolean kept = up.getEnchantments().getLevel(reg.getHolderOrThrow(Enchantments.LOYALTY)) == 3
                && up.getEnchantments().getLevel(reg.getHolderOrThrow(Enchantments.IMPALING)) == 2
                && "Old Faithful".equals(up.getHoverName().getString()) && up.getDamageValue() == 40;
        out.add(check("the chitin upgrade keeps a trident's enchantments, name and wear", kept));
        out.add(check("an upgraded trident is chitin, with " + up.getMaxDamage() + " durability",
                up.is(Items.TRIDENT) && ChitinGear.isChitin(up) && up.getMaxDamage() == 1000));
        final ItemStack plain = new ItemStack(Items.TRIDENT);
        out.add(check("a plain trident is not chitin", !ChitinGear.isChitin(plain)));
    }

    private static void arrow(List<String> out, ServerLevel level) {
        final ChitinArrow a = new ChitinArrow(level, 0, 100, 0, new ItemStack(ChitinGear.CHITIN_ARROW.get()), null);
        out.add(check("a chitin arrow pierces 3 mobs (" + a.getPierceLevel() + ")", a.getPierceLevel() >= 3));
        final var type = level.registryAccess().registryOrThrow(Registries.DAMAGE_TYPE)
                .getHolderOrThrow(ChitinGear.CHITIN_ARROW_DAMAGE);
        out.add(check("chitin arrow damage ignores armor and is a projectile",
                type.is(DamageTypeTags.BYPASSES_ARMOR) && type.is(DamageTypeTags.IS_PROJECTILE)));
        out.add(check("chitin arrows go in a bow",
                new ItemStack(ChitinGear.CHITIN_ARROW.get()).is(net.minecraft.tags.ItemTags.ARROWS)));
        a.discard();
    }

    private static void bait(List<String> out) {
        if (!ModList.get().isLoaded("tide") || ChitinGear.CHITIN_BAIT == null) {
            out.add("SKIP  chitin bait (Tide not installed)");
            return;
        }
        final var tag = net.minecraft.tags.TagKey.create(Registries.ITEM, ResourceLocation.fromNamespaceAndPath("tide", "bait_items"));
        out.add(check("chitin bait is Tide bait", new ItemStack(ChitinGear.CHITIN_BAIT.get()).is(tag)));
    }

    // A worn backpack with the air tank: under water the player's air stays full while the tank
    // drains; once it is empty the player's own air goes; out of the water the tank refills.
    private static void airTank(List<String> out, ServerLevel level) {
        if (ChitinGear.AIR_TANK_UPGRADE == null) {
            out.add("SKIP  air tank upgrade (Traveler's Backpack not installed)");
            return;
        }
        BackpackTest.run(out, level);
    }

    static String check(String what, boolean ok) {
        return (ok ? "PASS  " : "FAIL  ") + what;
    }

    // Kept apart so Traveler's Backpack classes load only when it is installed.
    static final class BackpackTest {
        static void run(List<String> out, ServerLevel level) {
            final var p = SelfTest.fakePlayer(level, "atlas_selftest_diver");
            final ItemStack pack = new ItemStack(net.minecraft.core.registries.BuiltInRegistries.ITEM
                    .get(ResourceLocation.fromNamespaceAndPath("travelersbackpack", "standard")));
            final var upgrades = new java.util.ArrayList<ItemStack>();
            upgrades.add(new ItemStack(ChitinGear.AIR_TANK_UPGRADE.get()));
            pack.set(com.tiviacz.travelersbackpack.init.ModDataComponents.UPGRADES.get(),
                    com.tiviacz.travelersbackpack.components.BackpackContainerContents.fromItems(1, upgrades));
            com.tiviacz.travelersbackpack.capability.AttachmentUtils.equipBackpack(p, pack);
            out.add(check("a worn backpack with the air tank is fitted",
                    com.gonk.atlas.backpack.AirTank.fitted(p)));
            // A water column high in the sky, so nothing else is in the way.
            final BlockPos base = new BlockPos(2000, 250, 2000);
            level.getChunk(base);
            for (int dy = 0; dy < 4; dy++) {
                level.setBlock(base.above(dy), Blocks.WATER.defaultBlockState(), 3);
            }
            p.getPersistentData().remove("atlas_air_tank");
            p.setPos(base.getX() + 0.5, base.getY() + 1, base.getZ() + 0.5);
            p.baseTick();
            final int cap = com.gonk.atlas.backpack.AirTank.CAPACITY;
            for (int t = 0; t < cap - 1; t++) {
                p.setAirSupply(p.getAirSupply() - 1);
                com.gonk.atlas.backpack.AirTank.step(p);
            }
            final int left = com.gonk.atlas.backpack.AirTank.level(p);
            out.add(check("under water the tank drains while the player's air stays full (tank " + left + ", air "
                    + p.getAirSupply() + ")", p.isEyeInFluid(net.minecraft.tags.FluidTags.WATER) && left == 1
                    && p.getAirSupply() == p.getMaxAirSupply()));
            com.gonk.atlas.backpack.AirTank.step(p);
            p.setAirSupply(p.getAirSupply() - 1);
            com.gonk.atlas.backpack.AirTank.step(p);
            out.add(check("an empty tank leaves the player's own air to run down (air " + p.getAirSupply() + ")",
                    com.gonk.atlas.backpack.AirTank.level(p) == 0 && p.getAirSupply() < p.getMaxAirSupply()));
            for (int dy = 0; dy < 4; dy++) {
                level.setBlock(base.above(dy), Blocks.AIR.defaultBlockState(), 3);
            }
            p.baseTick();
            for (int t = 0; t < 100; t++) {
                com.gonk.atlas.backpack.AirTank.step(p);
            }
            out.add(check("out of the water the tank is full again in 5 seconds ("
                    + com.gonk.atlas.backpack.AirTank.level(p) + ")",
                    com.gonk.atlas.backpack.AirTank.level(p) == cap));
            com.tiviacz.travelersbackpack.capability.AttachmentUtils.equipBackpack(p, ItemStack.EMPTY);
        }
    }
}
