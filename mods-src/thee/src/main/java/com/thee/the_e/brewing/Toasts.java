package com.thee.the_e.brewing;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.thee.the_e.theE;
import com.thee.the_e.market.MarketData;

import net.minecraft.ChatFormatting;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.UseAnim;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.entity.living.LivingEntityUseItemEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

// TOASTS (thee 1.73.0, gonkhub/gonkas-mc-nations#129). DESIGN.md §1: the goal is connection;
// §8.2: a drink before a raid or an expedition.
//
// Players who finish a tavern drink within 30 seconds of the first one, and within 8 blocks of
// where the first one drank, are a toast. The moment a second player joins it, everyone in it gets
// Fellowship: five minutes for two, two more per extra person, twelve at most. Each later joiner
// refreshes it for all of them. Any drink counts, not only the same one; a player drinking alone
// gets nothing.
//
// A tavern drink is any item of Kaleidoscope Tavern, World Liquor or Dim Wine that is drunk (its
// use animation is DRINK), finished through LivingEntityUseItemEvent.Finish. A drink placed as a
// block is not drunk from: using it empty-handed only picks the bottle back up (BottleBlock,
// tavern 1.2.0), so the item is the only path. No class of those mods is touched, so a pack
// without them loads as before and simply never toasts.
//
// Fellowship is gentle and co-operative: half a heart every six seconds, and no hunger while it
// lasts. No combat stat. A registry entry; chat only, no packet.
// `toasts.enabled` in prices.json turns toasting off.
public final class Toasts {

    private static final DeferredRegister<MobEffect> EFFECTS = DeferredRegister.create(Registries.MOB_EFFECT, theE.MODID);

    public static final DeferredHolder<MobEffect, MobEffect> FELLOWSHIP = EFFECTS.register("fellowship", Fellowship::new);

    public static final Set<String> TAVERNS = Set.of("kaleidoscope_tavern", "kaleidoscope_world_liquor",
            "kaleidoscope_dim_wine");
    public static final long WINDOW_TICKS = 30L * 20L;
    public static final double RANGE = 8.0D;
    private static final int MINUTE = 60 * 20;
    private static final int BASE_TICKS = 5 * MINUTE;
    private static final int PER_EXTRA_TICKS = 2 * MINUTE;
    private static final int MAX_TICKS = 12 * MINUTE;
    // Half a heart every six seconds.
    static final int HEAL_EVERY_TICKS = 6 * 20;

    private static final Book BOOK = new Book();

    private Toasts() {
    }

    public static void init(IEventBus modEventBus) {
        EFFECTS.register(modEventBus);
        NeoForge.EVENT_BUS.addListener(Toasts::onDrinkFinished);
        NeoForge.EVENT_BUS.addListener((ServerStoppedEvent event) -> BOOK.clear());
    }

    public static boolean enabled() {
        return MarketData.config().toasts().enabled();
    }

    public static boolean isTavernDrink(ItemStack stack) {
        return !stack.isEmpty() && stack.getUseAnimation() == UseAnim.DRINK
                && TAVERNS.contains(BuiltInRegistries.ITEM.getKey(stack.getItem()).getNamespace());
    }

    // How long a toast of `toasters` people gives.
    public static int fellowshipTicks(int toasters) {
        return Math.min(MAX_TICKS, BASE_TICKS + PER_EXTRA_TICKS * Math.max(0, toasters - 2));
    }

    // "A toast! Ann, Bea and Cal raise their glasses."
    public static Component line(List<String> names) {
        final StringBuilder joined = new StringBuilder();
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) {
                joined.append(i == names.size() - 1 ? " and " : ", ");
            }
            joined.append(names.get(i));
        }
        return Component.literal("A toast! " + joined + " raise their glasses.").withStyle(ChatFormatting.GOLD);
    }

    private static void onDrinkFinished(final LivingEntityUseItemEvent.Finish event) {
        if (event.getEntity() instanceof ServerPlayer player && !(player instanceof FakePlayer)
                && isTavernDrink(event.getItem()) && enabled()) {
            drank(BOOK, player, player.server.getTickCount());
        }
    }

    // `player` has just finished a tavern drink at `now` (server ticks). Returns the toast they are
    // now part of. When they are a new member of a toast of two or more, everyone in it gets
    // Fellowship and the line.
    public static Toast drank(Book book, ServerPlayer player, long now) {
        final Book.Joined joined = book.join(player, now);
        final Toast toast = joined.toast();
        if (joined.isNew() && toast.size() >= 2) {
            final List<ServerPlayer> present = toast.present(player);
            final int ticks = fellowshipTicks(toast.size());
            final Component line = line(present.stream().map(p -> p.getGameProfile().getName()).toList());
            for (ServerPlayer member : present) {
                member.addEffect(new MobEffectInstance(FELLOWSHIP, ticks, 0, false, true, true));
                member.sendSystemMessage(line);
            }
        }
        return toast;
    }

    // ---- the toasts open right now ------------------------------------------------------------

    public static final class Toast {
        private final ResourceKey<Level> dimension;
        private final Vec3 origin;
        private final long started;
        private final Map<UUID, ServerPlayer> members = new LinkedHashMap<>();

        Toast(ServerPlayer first, long now) {
            this.dimension = first.level().dimension();
            this.origin = first.position();
            this.started = now;
            this.members.put(first.getUUID(), first);
        }

        public int size() {
            return members.size();
        }

        public boolean has(UUID player) {
            return members.containsKey(player);
        }

        boolean open(long now) {
            return now >= started && now - started <= WINDOW_TICKS;
        }

        boolean reaches(ServerPlayer player) {
            return player.level().dimension() == dimension && player.position().distanceToSqr(origin) <= RANGE * RANGE;
        }

        // Each member as they are now: a player who logged out and back in is a new object, and
        // one who logged out is left out.
        List<ServerPlayer> present(ServerPlayer any) {
            final List<ServerPlayer> out = new ArrayList<>();
            for (Map.Entry<UUID, ServerPlayer> entry : members.entrySet()) {
                final ServerPlayer live = any.server.getPlayerList().getPlayer(entry.getKey());
                if (live != null) {
                    out.add(live);
                } else if (!entry.getValue().isRemoved()) {
                    out.add(entry.getValue());
                }
            }
            return out;
        }
    }

    public static final class Book {
        private final List<Toast> open = new ArrayList<>();

        record Joined(Toast toast, boolean isNew) {
        }

        Joined join(ServerPlayer player, long now) {
            open.removeIf(toast -> !toast.open(now));
            for (Toast toast : open) {
                if (toast.has(player.getUUID())) {
                    return new Joined(toast, false);
                }
            }
            for (Toast toast : open) {
                if (toast.reaches(player)) {
                    toast.members.put(player.getUUID(), player);
                    return new Joined(toast, true);
                }
            }
            final Toast fresh = new Toast(player, now);
            open.add(fresh);
            return new Joined(fresh, true);
        }

        public void clear() {
            open.clear();
        }
    }

    // ---- what Fellowship does -----------------------------------------------------------------

    private static final class Fellowship extends MobEffect {
        Fellowship() {
            super(MobEffectCategory.BENEFICIAL, 0xDEA03A);
        }

        @Override
        public boolean shouldApplyEffectTickThisTick(int duration, int amplifier) {
            return true;
        }

        @Override
        public boolean applyEffectTick(LivingEntity entity, int amplifier) {
            if (entity.level().isClientSide) {
                return true;
            }
            if (entity instanceof Player player) {
                // Cleared each tick before the food bar reads it, so nothing done wears it down.
                player.getFoodData().setExhaustion(0.0F);
            }
            if (entity.tickCount % HEAL_EVERY_TICKS == 0 && entity.getHealth() < entity.getMaxHealth()) {
                entity.heal(1.0F);
            }
            return true;
        }
    }
}
