package com.thee.the_e.test;

import com.thee.the_e.sculk.Hush;
import com.thee.the_e.sculk.SculkAlloy;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlotGroup;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SmithingRecipeInput;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.VanillaGameEvent;

// WHAT SCULK CRYSTALS MAKE (thee 1.72.0, gonkhub/gonkas-mc-nations#118).
//   - every vanilla netherite piece, with the Sculk template and a Sculk Alloy ingot at a
//     smithing table, becomes its Sculk Alloy piece and keeps its enchantments
//   - the alloy is a step over netherite: a harder-hitting sword, tougher armour
//   - the ingot and the template have their crafting recipes
//   - Hush: a hushed zombie posts no game event and takes no Darkness, and the draught gives Hush
// The look (tints) and the Silent Gear coating need a client and Silent Gear: in-game checks.
final class SculkAlloyScenario {

    private SculkAlloyScenario() {
    }

    static void run(CommandSourceStack source, TheeTest.Report report) {
        final ServerLevel level = source.getServer().overworld();
        final var recipes = level.getRecipeManager();
        final String[] pieces = {"sword", "pickaxe", "axe", "shovel", "hoe", "helmet", "chestplate", "leggings", "boots"};
        int upgraded = 0;
        final StringBuilder missing = new StringBuilder();
        for (String piece : pieces) {
            final var base = new ItemStack(level.registryAccess().registryOrThrow(Registries.ITEM)
                    .get(net.minecraft.resources.ResourceLocation.withDefaultNamespace("netherite_" + piece)));
            final var input = new SmithingRecipeInput(new ItemStack(SculkAlloy.TEMPLATE.get()), base,
                    new ItemStack(SculkAlloy.INGOT.get()));
            final var made = recipes.getRecipeFor(RecipeType.SMITHING, input, level)
                    .map(holder -> holder.value().assemble(input, level.registryAccess())).orElse(ItemStack.EMPTY);
            final var expected = net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("thee", "sculk_alloy_" + piece);
            if (!made.isEmpty() && net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(made.getItem()).equals(expected)) {
                upgraded++;
            } else {
                missing.append(piece).append(' ');
            }
        }
        report.equal("all nine netherite pieces upgrade to Sculk Alloy at a smithing table", 9, upgraded);
        if (missing.length() > 0) {
            report.check("(which did not)", false, missing.toString());
        }

        final var sword = new ItemStack(Items.NETHERITE_SWORD);
        final var sharpness = level.registryAccess().registryOrThrow(Registries.ENCHANTMENT).getHolderOrThrow(Enchantments.SHARPNESS);
        sword.enchant(sharpness, 3);
        final var input = new SmithingRecipeInput(new ItemStack(SculkAlloy.TEMPLATE.get()), sword,
                new ItemStack(SculkAlloy.INGOT.get()));
        final var upgradedSword = recipes.getRecipeFor(RecipeType.SMITHING, input, level)
                .map(holder -> holder.value().assemble(input, level.registryAccess())).orElse(ItemStack.EMPTY);
        report.check("and keeps its enchantments", upgradedSword.getEnchantments().getLevel(sharpness) == 3,
                "got=" + upgradedSword);

        report.check("the Sculk Alloy sword hits harder than netherite",
                damage(new ItemStack(SculkAlloy.SWORD.get())) > damage(new ItemStack(Items.NETHERITE_SWORD)),
                "sculk=" + damage(new ItemStack(SculkAlloy.SWORD.get())) + " netherite=" + damage(new ItemStack(Items.NETHERITE_SWORD)));
        report.check("and its chestplate is tougher", SculkAlloy.CHESTPLATE.get().getToughness() > ((net.minecraft.world.item.ArmorItem) Items.NETHERITE_CHESTPLATE).getToughness(), "");
        report.check("the armour wears its sculk tint",
                new ItemStack(SculkAlloy.HELMET.get()).get(DataComponents.DYED_COLOR) != null, "");
        report.check("the ingot and template have recipes",
                recipes.byKey(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("thee", "sculk_alloy_ingot")).isPresent()
                        && recipes.byKey(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("thee", "sculk_upgrade_smithing_template")).isPresent()
                        && recipes.byKey(net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("thee", "sculk_upgrade_smithing_template_copy")).isPresent(), "");

        final BlockPos at = BlockPos.containing(level.getSharedSpawnPos().getCenter()).above(40);
        final Zombie zombie = EntityType.ZOMBIE.create(level);
        if (zombie == null) {
            report.skip("no zombie");
            return;
        }
        zombie.moveTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5);
        report.check("an unhushed zombie's step is posted", !posted(level, zombie), "");
        final ItemStack draught = new ItemStack(Hush.DRAUGHT.get(), 2);
        final ItemStack left = draught.finishUsingItem(level, zombie);
        report.check("drinking a Hush Draught gives Hush and uses one", zombie.hasEffect(Hush.EFFECT) && left.getCount() == 1,
                "left=" + left);
        report.check("a hushed zombie's step is never posted", posted(level, zombie), "");
        report.check("Darkness does not take on a hushed zombie",
                !zombie.addEffect(new MobEffectInstance(MobEffects.DARKNESS, 200)) && !zombie.hasEffect(MobEffects.DARKNESS), "");
        zombie.discard();
    }

    // True when the event was cancelled.
    private static boolean posted(ServerLevel level, Zombie zombie) {
        return NeoForge.EVENT_BUS.post(new VanillaGameEvent(level, GameEvent.STEP, zombie.position(),
                GameEvent.Context.of(zombie))).isCanceled();
    }

    private static double damage(ItemStack stack) {
        final double[] total = {0};
        stack.getAttributeModifiers().forEach(EquipmentSlotGroup.MAINHAND, (attribute, modifier) -> {
            if (attribute.is(Attributes.ATTACK_DAMAGE)) {
                total[0] += modifier.amount();
            }
        });
        return total[0];
    }
}
