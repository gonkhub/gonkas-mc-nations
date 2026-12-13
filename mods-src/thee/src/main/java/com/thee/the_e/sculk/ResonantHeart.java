package com.thee.the_e.sculk;

import com.mojang.serialization.Codec;
import com.thee.the_e.theE;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.BuildCreativeModeTabContentsEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

// THE RESONANT HEART (thee 1.72.0, gonkhub/gonkas-mc-nations#118): a permanent upgrade for a
// player, paid in Sculk Crystals.
//
// The user, 2026-12-13, after Sculk Alloy was scrapped: the reward should sit outside gear
// progression, and "there should also be some type of permanent upgrade that a colony can gain
// access to, or a player ... it shouldn't be armor tools". Of the options in
// docs/SCULK-REWARDS.md: "P1 is good, the rest not so much."
//
// Eight crystals make one Resonant Heart. Using them adds one heart of max health for good, up to
// five. Each step costs twice the last: 1, 2, 4, 8 and 16 Resonant Hearts - 8, 16, 32, 64 and 128
// crystals, 248 for all five. The fifth is a server's worth of campaigning.
//
// IT IS THE PLAYER WHO IS CHANGED, NOT WHAT THEY WEAR. How many they have taken is an attachment
// on the player, copied on death, and the health is put back from it whenever they log in or
// respawn. Nothing about it can be dropped, traded or lost.
public final class ResonantHeart {

    public static final int MAX = 5;
    // Two health points: one heart.
    private static final double HEALTH_PER_STEP = 2.0D;
    private static final ResourceLocation MODIFIER = ResourceLocation.fromNamespaceAndPath(theE.MODID, "resonant_heart");

    private static final DeferredRegister<AttachmentType<?>> ATTACHMENTS =
            DeferredRegister.create(NeoForgeRegistries.Keys.ATTACHMENT_TYPES, theE.MODID);

    public static final DeferredHolder<AttachmentType<?>, AttachmentType<Integer>> TAKEN = ATTACHMENTS.register("resonant_hearts",
            () -> AttachmentType.builder(() -> 0).serialize(Codec.INT).copyOnDeath().build());

    public static final DeferredItem<Item> ITEM = theE.ITEMS.registerItem("resonant_heart", Heart::new,
            new Item.Properties().rarity(Rarity.EPIC).fireResistant());

    private ResonantHeart() {
    }

    public static void init(IEventBus modEventBus) {
        ATTACHMENTS.register(modEventBus);
        modEventBus.addListener(ResonantHeart::addToCreativeTab);
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerLoggedInEvent event) -> refresh(event.getEntity()));
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerRespawnEvent event) -> refresh(event.getEntity()));
        NeoForge.EVENT_BUS.addListener((PlayerEvent.PlayerChangedDimensionEvent event) -> refresh(event.getEntity()));
    }

    private static void addToCreativeTab(BuildCreativeModeTabContentsEvent event) {
        if (event.getTabKey() == CreativeModeTabs.INGREDIENTS) {
            event.accept(ITEM);
        }
    }

    public static int taken(LivingEntity entity) {
        return entity.getData(TAKEN);
    }

    // How many Resonant Hearts the next step costs: 1, 2, 4, 8, 16.
    public static int cost(int taken) {
        return 1 << taken;
    }

    // Puts this entity's max health in step with what it has taken.
    public static void refresh(LivingEntity entity) {
        final AttributeInstance health = entity.getAttribute(Attributes.MAX_HEALTH);
        if (health == null) {
            return;
        }
        final int taken = taken(entity);
        if (taken <= 0) {
            health.removeModifier(MODIFIER);
            return;
        }
        health.addOrUpdateTransientModifier(new AttributeModifier(MODIFIER, taken * HEALTH_PER_STEP,
                AttributeModifier.Operation.ADD_VALUE));
    }

    // Spends from `stack` for the next step, if it holds enough. The message says what happened.
    public static Component take(LivingEntity entity, ItemStack stack) {
        final int taken = taken(entity);
        if (taken >= MAX) {
            return Component.literal("Your heart can take no more. (" + MAX + " of " + MAX + ")");
        }
        final int cost = cost(taken);
        if (stack.getCount() < cost) {
            return Component.literal("The next heart takes " + cost + " Resonant Hearts at once; you hold " + stack.getCount() + ".");
        }
        stack.shrink(cost);
        entity.setData(TAKEN, taken + 1);
        refresh(entity);
        entity.heal((float) HEALTH_PER_STEP);
        return Component.literal("Your heart resonates: +1 heart for good (" + (taken + 1) + " of " + MAX + ")."
                + (taken + 1 < MAX ? " The next takes " + cost(taken + 1) + "." : ""));
    }

    public static final class Heart extends Item {

        public Heart(Properties properties) {
            super(properties);
        }

        @Override
        public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
            final ItemStack stack = player.getItemInHand(hand);
            if (!level.isClientSide) {
                final int before = taken(player);
                player.displayClientMessage(take(player, stack), true);
                if (taken(player) > before) {
                    level.playSound(null, player.blockPosition(), SoundEvents.WARDEN_HEARTBEAT, SoundSource.PLAYERS, 1.5F, 1.0F);
                    return InteractionResultHolder.consume(stack);
                }
                return InteractionResultHolder.fail(stack);
            }
            return InteractionResultHolder.success(stack);
        }

        @Override
        public void appendHoverText(ItemStack stack, Item.TooltipContext context, java.util.List<Component> lines,
                net.minecraft.world.item.TooltipFlag flag) {
            lines.add(Component.literal("Use to gain a heart for good, up to " + MAX + ".")
                    .withStyle(net.minecraft.ChatFormatting.GRAY));
            lines.add(Component.literal("Each takes twice as many as the last: 1, 2, 4, 8, 16.")
                    .withStyle(net.minecraft.ChatFormatting.DARK_GRAY));
        }
    }
}
