package com.gonk.atlas.backpack;

import com.gonk.atlas.net.AtlasNetwork;
import com.tiviacz.travelersbackpack.capability.AttachmentUtils;
import com.tiviacz.travelersbackpack.components.BackpackContainerContents;
import com.tiviacz.travelersbackpack.init.ModDataComponents;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

// The Air Tank upgrade for Traveler's Backpack (#71). With it in a worn backpack, a player whose
// head is under water breathes from the tank first: their own air stays full until the tank is
// empty, then drains as usual. CAPACITY ticks of air (45 seconds); out of the water it refills,
// full again in REFILL_TICKS. The tank's level is the player's (persistent data), so it carries
// across relogs; the client is told it for the backpack screen's meter and the dive meter.
//
// Only loaded with Traveler's Backpack (ChitinGear checks ModList first).
public final class AirTank {
    public static final int CAPACITY = ClientAir.CAPACITY;
    static final int REFILL_TICKS = 5 * 20;
    private static final String KEY = "atlas_air_tank";
    private static final String SENT = "atlas_air_tank_sent";

    private AirTank() {
    }

    public static DeferredItem<? extends Item> register(DeferredRegister.Items items) {
        return items.register("air_tank_upgrade", () -> new AirTankUpgradeItem(new Item.Properties().stacksTo(1)));
    }

    public static void init() {
        NeoForge.EVENT_BUS.addListener(AirTank::onTick);
    }

    // True when the player wears a backpack with an air tank in its upgrade slots.
    public static boolean fitted(net.minecraft.world.entity.player.Player player) {
        final ItemStack pack = AttachmentUtils.getWearingBackpack(player);
        if (pack == null || pack.isEmpty()) {
            return false;
        }
        final BackpackContainerContents upgrades = pack.get(ModDataComponents.UPGRADES.get());
        if (upgrades == null) {
            return false;
        }
        for (ItemStack s : upgrades.getItems()) {
            if (s.getItem() instanceof AirTankUpgradeItem) {
                return true;
            }
        }
        return false;
    }

    public static int level(net.minecraft.world.entity.player.Player player) {
        final var data = player.getPersistentData();
        return data.contains(KEY) ? data.getInt(KEY) : CAPACITY;
    }

    private static void onTick(PlayerTickEvent.Post e) {
        if (e.getEntity() instanceof ServerPlayer p && p.isAlive()) {
            step(p);
        }
    }

    // One tick of the tank for this player. Public for the selftest, whose stand-in never ticks.
    public static void step(ServerPlayer p) {
        final boolean fitted = fitted(p);
        int air = level(p);
        if (fitted) {
            final boolean under = p.isEyeInFluid(FluidTags.WATER) && !p.hasEffect(MobEffects.WATER_BREATHING)
                    && !p.getAbilities().invulnerable;
            if (under) {
                if (air > 0) {
                    air--;
                    p.setAirSupply(p.getMaxAirSupply());
                }
            } else if (!p.isEyeInFluid(FluidTags.WATER)) {
                air = Math.min(CAPACITY, air + Math.max(1, CAPACITY / REFILL_TICKS));
            }
            p.getPersistentData().putInt(KEY, air);
        }
        // Tell the client every half second while it changes, and whenever the tank comes or goes.
        final int sent = p.getPersistentData().contains(SENT) ? p.getPersistentData().getInt(SENT) : -2;
        final int now = fitted ? air : -1;
        if (now != sent && (p.tickCount % 10 == 0 || now == -1 || sent == -1 || now == 0 || now == CAPACITY)) {
            p.getPersistentData().putInt(SENT, now);
            PacketDistributor.sendToPlayer(p, new AtlasNetwork.Air(now));
        }
    }
}
