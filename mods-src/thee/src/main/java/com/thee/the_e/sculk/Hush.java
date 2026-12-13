package com.thee.the_e.sculk;

import com.thee.the_e.theE;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUtils;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.event.VanillaGameEvent;
import net.neoforged.neoforge.event.entity.living.MobEffectEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

// HUSH (thee 1.72.0, gonkhub/gonkas-mc-nations#118): the Sculk Crystal's consumable.
//
// Chosen by the user from the crystal menu, 2026-12-13 (docs/SCULK-CRYSTAL.md, item 1), and the
// counter to the Heart's shriek in the Heart-fight draft (docs/HEART-FIGHT.md): "a really
// difficult gimmick that's really hard to overcome, that you need a special type of potion for".
//
// Under Hush, for five minutes from a Hush Draught:
//   - you make no vibrations. Every game event you cause - steps, hits, blocks broken and placed,
//     projectiles - is never posted, so no sculk sensor, shrieker or catalyst hears it and no
//     Warden is woken or led by it. (A Warden still smells what stands next to it.)
//   - Darkness cannot be put on you, and drinking clears any you have.
//
// A CONSUMABLE ON PURPOSE (DESIGN 8.2): it is what carries recurring demand for the crystal.
// One crystal and two regional specialties make three, so the crate a group brews before an
// assault is bought from far away as well.
public final class Hush {

    public static final int DRAUGHT_TICKS = 5 * 60 * 20;
    public static final int COLOR = 0x2BC4CF;

    private static final DeferredRegister<MobEffect> EFFECTS = DeferredRegister.create(Registries.MOB_EFFECT, theE.MODID);

    public static final DeferredHolder<MobEffect, MobEffect> EFFECT = EFFECTS.register("hush",
            () -> new MobEffect(MobEffectCategory.BENEFICIAL, COLOR) {
            });

    public static final DeferredItem<Draught> DRAUGHT = theE.ITEMS.register("hush_draught",
            () -> new Draught(new Item.Properties().stacksTo(16)));

    private Hush() {
    }

    public static void init(IEventBus modEventBus) {
        EFFECTS.register(modEventBus);
        modEventBus.addListener(Hush::addToCreativeTab);
        NeoForge.EVENT_BUS.addListener(Hush::onGameEvent);
        NeoForge.EVENT_BUS.addListener(Hush::onEffectApplicable);
    }

    public static boolean hushed(Object entity) {
        return entity instanceof LivingEntity living && living.hasEffect(EFFECT);
    }

    private static void onGameEvent(final VanillaGameEvent event) {
        if (hushed(event.getCause())) {
            event.setCanceled(true);
        }
    }

    private static void onEffectApplicable(final MobEffectEvent.Applicable event) {
        if (event.getEffectInstance().is(MobEffects.DARKNESS) && hushed(event.getEntity())) {
            event.setResult(MobEffectEvent.Applicable.Result.DO_NOT_APPLY);
        }
    }

    private static void addToCreativeTab(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.FOOD_AND_DRINKS) {
            event.accept(DRAUGHT);
        }
    }

    // Drunk like a honey bottle: hands back the glass.
    public static final class Draught extends Item {

        public Draught(Properties properties) {
            super(properties);
        }

        @Override
        public ItemStack finishUsingItem(ItemStack stack, Level level, LivingEntity drinker) {
            if (!level.isClientSide) {
                drinker.removeEffect(MobEffects.DARKNESS);
                drinker.addEffect(new MobEffectInstance(EFFECT, DRAUGHT_TICKS));
            }
            if (drinker instanceof Player player && player.getAbilities().instabuild) {
                return stack;
            }
            stack.shrink(1);
            if (stack.isEmpty()) {
                return new ItemStack(Items.GLASS_BOTTLE);
            }
            if (drinker instanceof Player player && !player.getInventory().add(new ItemStack(Items.GLASS_BOTTLE))) {
                player.drop(new ItemStack(Items.GLASS_BOTTLE), false);
            }
            return stack;
        }

        @Override
        public int getUseDuration(ItemStack stack, LivingEntity entity) {
            return 32;
        }

        @Override
        public UseAnim getUseAnimation(ItemStack stack) {
            return UseAnim.DRINK;
        }

        @Override
        public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
            return ItemUtils.startUsingInstantly(level, player, hand);
        }
    }
}
