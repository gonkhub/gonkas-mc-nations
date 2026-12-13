package com.thee.the_e.brewing;

import java.util.Optional;

import com.thee.the_e.theE;

import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.Potion;
import net.minecraft.world.item.alchemy.PotionBrewing;
import net.minecraft.world.item.alchemy.Potions;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.brewing.RegisterBrewingRecipesEvent;
import net.neoforged.neoforge.event.entity.EntityMountEvent;
import net.neoforged.neoforge.event.entity.living.LivingFallEvent;
import net.neoforged.neoforge.event.entity.living.MobEffectEvent;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

// REGIONAL SPECIALTIES AT THE BREWING STAND (thee 1.72.0). Design: docs/SPECIALTY-BREWING.md.
//
// The user's words, 2026-12-13: "it is only fitting thematically to have all of our region
// specialties be able to be used as a brewing ingredient ... some of the specialties can just be
// alternative ways to make existing potions." Ruled the same day: "make sure redstone and
// glowstone can always be substitutes ... If you want to increase the length, you can use
// redstone or whatever specialty you assigned"; Deep Diver and Bulwark scrapped.
//
// So every potion here lengthens with redstone AND its specialty, and strengthens with glowstone
// AND its specialty, where it has a strong form at all. The specialty is always an alternative,
// never the only way.
//
//   NEW EFFECTS   Featherfall: no fall damage.  Wayfarer: the animal you ride moves faster.
//                 Cleansing: Thaumaturge's harmful effects cannot take hold, and drinking clears
//                 them.
//   NEW POTIONS of effects that had none: Resistance, Absorption, Health Boost, Dolphin's Grace,
//                 Conduit Power; and a long Luck.
//   NEW ROUTES to potions that exist: Fire Resistance, Night Vision, Water Breathing, Swiftness,
//                 Leaping, Regeneration, Invisibility, Luck, and Alex's Caves' Haste.
//
// Specialties are atlas's items. thee does not depend on atlas: each is looked up by id when the
// brewing table is built, and a route whose item is missing is simply not added.
public final class SpecialtyBrewing {

    private static final DeferredRegister<MobEffect> EFFECTS = DeferredRegister.create(Registries.MOB_EFFECT, theE.MODID);
    private static final DeferredRegister<Potion> POTIONS = DeferredRegister.create(Registries.POTION, theE.MODID);

    public static final DeferredHolder<MobEffect, MobEffect> FEATHERFALL_EFFECT = EFFECTS.register("featherfall",
            () -> new MobEffect(MobEffectCategory.BENEFICIAL, 0xE8E2C8) {
            });
    public static final DeferredHolder<MobEffect, MobEffect> WAYFARER_EFFECT = EFFECTS.register("wayfarer",
            () -> new MobEffect(MobEffectCategory.BENEFICIAL, 0xC9894A) {
            });
    public static final DeferredHolder<MobEffect, MobEffect> CLEANSING_EFFECT = EFFECTS.register("cleansing",
            () -> new MobEffect(MobEffectCategory.BENEFICIAL, 0x9FE7C2) {
            });

    private static final int NORMAL = 3_600;
    private static final int LONG = 9_600;
    private static final int STRONG = 1_800;

    public static final DeferredHolder<Potion, Potion> FEATHERFALL = potion("featherfall", FEATHERFALL_EFFECT, NORMAL, 0);
    public static final DeferredHolder<Potion, Potion> LONG_FEATHERFALL = potion("long_featherfall", "featherfall", FEATHERFALL_EFFECT, LONG, 0);
    public static final DeferredHolder<Potion, Potion> WAYFARER = potion("wayfarer", WAYFARER_EFFECT, NORMAL, 0);
    public static final DeferredHolder<Potion, Potion> LONG_WAYFARER = potion("long_wayfarer", "wayfarer", WAYFARER_EFFECT, LONG, 0);
    public static final DeferredHolder<Potion, Potion> STRONG_WAYFARER = potion("strong_wayfarer", "wayfarer", WAYFARER_EFFECT, STRONG, 1);
    public static final DeferredHolder<Potion, Potion> CLEANSING = potion("cleansing", CLEANSING_EFFECT, NORMAL, 0);
    public static final DeferredHolder<Potion, Potion> LONG_CLEANSING = potion("long_cleansing", "cleansing", CLEANSING_EFFECT, LONG, 0);

    public static final DeferredHolder<Potion, Potion> RESISTANCE = potion("resistance", MobEffects.DAMAGE_RESISTANCE, NORMAL, 0);
    public static final DeferredHolder<Potion, Potion> LONG_RESISTANCE = potion("long_resistance", "resistance", MobEffects.DAMAGE_RESISTANCE, LONG, 0);
    public static final DeferredHolder<Potion, Potion> STRONG_RESISTANCE = potion("strong_resistance", "resistance", MobEffects.DAMAGE_RESISTANCE, STRONG, 1);
    public static final DeferredHolder<Potion, Potion> ABSORPTION = potion("absorption", MobEffects.ABSORPTION, NORMAL, 0);
    public static final DeferredHolder<Potion, Potion> LONG_ABSORPTION = potion("long_absorption", "absorption", MobEffects.ABSORPTION, LONG, 0);
    public static final DeferredHolder<Potion, Potion> STRONG_ABSORPTION = potion("strong_absorption", "absorption", MobEffects.ABSORPTION, STRONG, 1);
    public static final DeferredHolder<Potion, Potion> HEALTH_BOOST = potion("health_boost", MobEffects.HEALTH_BOOST, NORMAL, 0);
    public static final DeferredHolder<Potion, Potion> LONG_HEALTH_BOOST = potion("long_health_boost", "health_boost", MobEffects.HEALTH_BOOST, LONG, 0);
    public static final DeferredHolder<Potion, Potion> STRONG_HEALTH_BOOST = potion("strong_health_boost", "health_boost", MobEffects.HEALTH_BOOST, STRONG, 1);
    public static final DeferredHolder<Potion, Potion> DOLPHINS_GRACE = potion("dolphins_grace", MobEffects.DOLPHINS_GRACE, NORMAL, 0);
    public static final DeferredHolder<Potion, Potion> LONG_DOLPHINS_GRACE = potion("long_dolphins_grace", "dolphins_grace", MobEffects.DOLPHINS_GRACE, LONG, 0);
    public static final DeferredHolder<Potion, Potion> CONDUIT_POWER = potion("conduit_power", MobEffects.CONDUIT_POWER, NORMAL, 0);
    public static final DeferredHolder<Potion, Potion> LONG_CONDUIT_POWER = potion("long_conduit_power", "conduit_power", MobEffects.CONDUIT_POWER, LONG, 0);
    public static final DeferredHolder<Potion, Potion> LONG_LUCK = potion("long_luck", "luck", MobEffects.LUCK, LONG, 0);

    private static final ResourceLocation WAYFARER_SPEED = ResourceLocation.fromNamespaceAndPath(theE.MODID, "wayfarer");
    // A ridden animal's speed per level of Wayfarer, on top of its own.
    private static final double WAYFARER_PER_LEVEL = 0.3D;

    private SpecialtyBrewing() {
    }

    public static void init(IEventBus modEventBus) {
        EFFECTS.register(modEventBus);
        POTIONS.register(modEventBus);
        NeoForge.EVENT_BUS.addListener(SpecialtyBrewing::onBrewing);
        NeoForge.EVENT_BUS.addListener(SpecialtyBrewing::onFall);
        NeoForge.EVENT_BUS.addListener(SpecialtyBrewing::onTick);
        NeoForge.EVENT_BUS.addListener(SpecialtyBrewing::onMount);
        NeoForge.EVENT_BUS.addListener(SpecialtyBrewing::onEffectApplicable);
        NeoForge.EVENT_BUS.addListener(SpecialtyBrewing::onEffectAdded);
    }

    private static DeferredHolder<Potion, Potion> potion(String id, Holder<MobEffect> effect, int ticks, int amplifier) {
        return potion(id, id, effect, ticks, amplifier);
    }

    private static DeferredHolder<Potion, Potion> potion(String id, String name, Holder<MobEffect> effect, int ticks, int amplifier) {
        return POTIONS.register(id, () -> new Potion(name, new MobEffectInstance(effect, ticks, amplifier)));
    }

    // ---- the brewing table -------------------------------------------------------------------

    private static void onBrewing(final RegisterBrewingRecipesEvent event) {
        final PotionBrewing.Builder builder = event.getBuilder();
        // New effects: from an awkward potion and their region's specialty.
        family(builder, "halcyon_feather", FEATHERFALL, LONG_FEATHERFALL, "storm_glass", null, null);
        family(builder, "royal_llama_wool", WAYFARER, LONG_WAYFARER, "meadow_wax", STRONG_WAYFARER, null);
        family(builder, "cleansed_taint", CLEANSING, LONG_CLEANSING, "coast_crystal", null, null);
        // Effects that had no potion.
        family(builder, "redwood_burl", RESISTANCE, LONG_RESISTANCE, null, STRONG_RESISTANCE, "lodestone_heart");
        family(builder, "root_amber", ABSORPTION, LONG_ABSORPTION, null, STRONG_ABSORPTION, "primeval_amber");
        family(builder, "giants_seed", HEALTH_BOOST, LONG_HEALTH_BOOST, null, STRONG_HEALTH_BOOST, "plateau_sugar");
        family(builder, "songshell", DOLPHINS_GRACE, LONG_DOLPHINS_GRACE, "coral_rose", null, null);
        family(builder, "deepling_idol", CONDUIT_POWER, LONG_CONDUIT_POWER, "storm_pearl", null, null);
        // Other ways to vanilla's own; their redstone and glowstone steps are vanilla's.
        route(builder, "everfrost", Potions.FIRE_RESISTANCE);
        route(builder, "lumen_oil", Potions.NIGHT_VISION);
        route(builder, "ice_pearl", Potions.WATER_BREATHING);
        route(builder, "storm_fleece", Potions.SWIFTNESS);
        route(builder, "shire_gel", Potions.LEAPING);
        route(builder, "blossom_perfume", Potions.REGENERATION);
        route(builder, "barrens_glass", Potions.INVISIBILITY);
        route(builder, "sunken_coin", Potions.LUCK);
        // Luck had no long form; tide gold is its region's way, redstone the usual one.
        builder.addMix(Potions.LUCK, Items.REDSTONE, LONG_LUCK);
        specialty("tide_gold").ifPresent(item -> builder.addMix(Potions.LUCK, item, LONG_LUCK));
        // Alex's Caves brews Haste; a second way in, and a second way up.
        foreign("alexscaves", "haste").ifPresent(haste -> {
            specialty("fulgurite").ifPresent(item -> builder.addMix(Potions.AWKWARD, item, haste));
            foreign("alexscaves", "strong_haste").ifPresent(strong ->
                    specialty("lodestone_heart").ifPresent(item -> builder.addMix(haste, item, strong)));
        });
    }

    // A potion of thee's own: brewed from an awkward potion and `base`; lengthened by redstone or
    // `longer`; strengthened by glowstone or `stronger`, when it has a strong form.
    private static void family(PotionBrewing.Builder builder, String base, Holder<Potion> normal, Holder<Potion> lengthened,
            String longer, Holder<Potion> strengthened, String stronger) {
        specialty(base).ifPresent(item -> builder.addMix(Potions.AWKWARD, item, normal));
        builder.addMix(normal, Items.REDSTONE, lengthened);
        if (longer != null) {
            specialty(longer).ifPresent(item -> builder.addMix(normal, item, lengthened));
        }
        if (strengthened != null) {
            builder.addMix(normal, Items.GLOWSTONE_DUST, strengthened);
            if (stronger != null) {
                specialty(stronger).ifPresent(item -> builder.addMix(normal, item, strengthened));
            }
        }
    }

    private static void route(PotionBrewing.Builder builder, String specialty, Holder<Potion> potion) {
        specialty(specialty).ifPresent(item -> builder.addMix(Potions.AWKWARD, item, potion));
    }

    private static Optional<Item> specialty(String id) {
        return BuiltInRegistries.ITEM.getOptional(ResourceLocation.fromNamespaceAndPath("atlas", id));
    }

    private static Optional<Holder.Reference<Potion>> foreign(String namespace, String id) {
        return BuiltInRegistries.POTION.getHolder(ResourceLocation.fromNamespaceAndPath(namespace, id));
    }

    // ---- what the new effects do ---------------------------------------------------------------

    private static void onFall(final LivingFallEvent event) {
        if (event.getEntity().hasEffect(FEATHERFALL_EFFECT)) {
            event.setDamageMultiplier(0.0F);
        }
    }

    private static void onTick(final EntityTickEvent.Post event) {
        if (event.getEntity() instanceof LivingEntity rider && !rider.level().isClientSide
                && rider.getVehicle() instanceof LivingEntity mount) {
            wayfare(rider, mount);
        }
    }

    // Keeps the mount's speed in step with its rider's Wayfarer: on while it lasts, off after.
    public static void wayfare(LivingEntity rider, LivingEntity mount) {
        final AttributeInstance speed = mount.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speed == null) {
            return;
        }
        final MobEffectInstance wayfarer = rider.getEffect(WAYFARER_EFFECT);
        if (wayfarer == null) {
            speed.removeModifier(WAYFARER_SPEED);
            return;
        }
        speed.addOrUpdateTransientModifier(new AttributeModifier(WAYFARER_SPEED,
                WAYFARER_PER_LEVEL * (wayfarer.getAmplifier() + 1), AttributeModifier.Operation.ADD_MULTIPLIED_BASE));
    }

    private static void onMount(final EntityMountEvent event) {
        if (event.isDismounting() && event.getEntityBeingMounted() instanceof LivingEntity mount) {
            final AttributeInstance speed = mount.getAttribute(Attributes.MOVEMENT_SPEED);
            if (speed != null) {
                speed.removeModifier(WAYFARER_SPEED);
            }
        }
    }

    // What Cleansing keeps off: every harmful effect of Thaumaturge's.
    public static boolean cleanses(Holder<MobEffect> effect) {
        return effect.value().getCategory() == MobEffectCategory.HARMFUL
                && effect.unwrapKey().map(key -> key.location().getNamespace().equals("thaumaturge")).orElse(false);
    }

    private static void onEffectApplicable(final MobEffectEvent.Applicable event) {
        if (cleanses(event.getEffectInstance().getEffect()) && event.getEntity().hasEffect(CLEANSING_EFFECT)) {
            event.setResult(MobEffectEvent.Applicable.Result.DO_NOT_APPLY);
        }
    }

    private static void onEffectAdded(final MobEffectEvent.Added event) {
        if (!event.getEffectInstance().is(CLEANSING_EFFECT)) {
            return;
        }
        final LivingEntity entity = event.getEntity();
        entity.getActiveEffects().stream().map(MobEffectInstance::getEffect).filter(SpecialtyBrewing::cleanses).toList()
                .forEach(entity::removeEffect);
    }
}
